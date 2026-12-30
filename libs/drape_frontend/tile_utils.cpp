#include "drape_frontend/tile_utils.hpp"

#include "indexer/scales.hpp"

#include "geometry/mercator.hpp"

#include "base/assert.hpp"

#include <algorithm>
#include <array>
#include <cmath>
#include <limits>

namespace df
{
CoverageResult CalcTilesCoverage(m2::RectD const & rect, int targetZoom,
                                 std::function<void(int, int)> const & processTile)
{
  ASSERT_GREATER(targetZoom, 0, ());
  double const rectSize = mercator::Bounds::kRangeX / (1 << (targetZoom - 1));

  CoverageResult result;
  result.m_minTileX = static_cast<int>(floor(rect.minX() / rectSize));
  result.m_maxTileX = static_cast<int>(ceil(rect.maxX() / rectSize));
  result.m_minTileY = static_cast<int>(floor(rect.minY() / rectSize));
  result.m_maxTileY = static_cast<int>(ceil(rect.maxY() / rectSize));

  if (processTile)
    result.ForEach(processTile);

  return result;
}

namespace
{
// The coarsest tiles are of this level.
int constexpr kMinCoarseZoom = 3;
// The seen part of the map is taken a little larger, for what comes into the view next.
double constexpr kGroundExtension = 1.04;

// The coarser levels of a view whose map is drawn up to the depth: one for every doubling of it but the first.
int GetMaxCoarserLevels(double farDepth)
{
  return std::max(kMaxCoarserLevels, static_cast<int>(std::ceil(std::log2(farDepth) - 1e-9)) - 1);
}

int GetCoarserLevels(double depth, double coarserDepth, double farDepth, int maxLevels)
{
  // The end of the drawn map.
  if (depth >= farDepth)
    return maxLevels + 1;
  int levels = 0;
  for (double d = coarserDepth; depth >= d && levels < maxLevels; d *= 2.0)
    ++levels;
  return levels;
}

class DistanceCoverage
{
public:
  DistanceCoverage(ScreenBase const & screen, int tileZoom, TTilesCollection & tiles, double coarserDepth)
    : m_screen(screen)
    , m_coarserDepth(coarserDepth)
    , m_tileZoom(tileZoom)
    , m_dataZoom(ClipTileZoomByMaxDataZoom(tileZoom))
    , m_maxLevels(GetMaxCoarserLevels(screen.GetFarDepth()))
    , m_minZoom(std::max(std::min(m_dataZoom, kMinCoarseZoom), m_dataZoom - m_maxLevels))
    , m_ground(screen.GetVisibleGround())
    , m_tiles(tiles)
  {
    m2::PointD center(0.0, 0.0);
    for (auto const & pt : m_ground)
      center += pt * 0.25;
    for (auto & pt : m_ground)
    {
      pt = center + (pt - center) * kGroundExtension;
      m_bounds.Add(pt);
    }
    m_center = center;
  }

  void Run()
  {
    double const size = GetTileSize(m_minZoom);
    int const minX = static_cast<int>(floor(m_bounds.minX() / size));
    int const maxX = static_cast<int>(ceil(m_bounds.maxX() / size));
    int const minY = static_cast<int>(floor(m_bounds.minY() / size));
    int const maxY = static_cast<int>(ceil(m_bounds.maxY() / size));
    for (int y = minY; y < maxY; ++y)
      for (int x = minX; x < maxX; ++x)
        Process(x, y, m_minZoom);
  }

private:
  static double GetTileSize(int zoom) { return mercator::Bounds::kRangeX / (1 << (zoom - 1)); }

  bool IsSeen(m2::RectD const & rect) const
  {
    if (!rect.IsIntersect(m_bounds))
      return false;
    std::array<m2::PointD, 4> const corners = {rect.LeftBottom(), rect.RightBottom(), rect.RightTop(), rect.LeftTop()};
    for (size_t i = 0; i < m_ground.size(); ++i)
    {
      m2::PointD const & a = m_ground[i];
      m2::PointD const side = m_ground[(i + 1) % m_ground.size()] - a;
      double const inside = m2::CrossProduct(side, m_center - a);
      bool isOutside = true;
      for (auto const & corner : corners)
      {
        if (m2::CrossProduct(side, corner - a) * inside >= 0.0)
        {
          isOutside = false;
          break;
        }
      }
      if (isOutside)
        return false;
    }
    return true;
  }

  void Process(int x, int y, int zoom)
  {
    double const size = GetTileSize(zoom);
    m2::RectD const rect(x * size, y * size, (x + 1) * size, (y + 1) * size);
    // Nothing is beyond the poles.
    if (!IsSeen(rect) || rect.minY() >= mercator::Bounds::kMaxY || rect.maxY() <= mercator::Bounds::kMinY)
      return;

    // The depth is linear, so the nearest point of the tile is one of its corners. The tiles around the eye have
    // corners behind it: they are for the next level.
    double depth = std::numeric_limits<double>::max();
    for (auto const & corner : {rect.LeftBottom(), rect.RightBottom(), rect.RightTop(), rect.LeftTop()})
      depth = std::min(depth, m_screen.GetDepth(corner));
    int const levels = GetCoarserLevels(depth, m_coarserDepth, m_screen.GetFarDepth(), m_maxLevels);
    if (zoom + levels >= m_dataZoom)
    {
      // What is farther than the map is drawn has no tiles. Where there are no tiles coarse enough, as in the
      // views of the whole countries, the coarsest ones go on.
      if (levels <= m_maxLevels)
        m_tiles.emplace(x, y, static_cast<uint8_t>(zoom == m_dataZoom ? m_tileZoom : zoom));
      return;
    }
    for (int dy = 0; dy < 2; ++dy)
      for (int dx = 0; dx < 2; ++dx)
        Process(2 * x + dx, 2 * y + dy, zoom + 1);
  }

  ScreenBase const & m_screen;
  double const m_coarserDepth;
  int const m_tileZoom;
  int const m_dataZoom;
  int const m_maxLevels;
  int const m_minZoom;
  std::array<m2::PointD, 4> m_ground;
  m2::PointD m_center;
  m2::RectD m_bounds;
  TTilesCollection & m_tiles;
};
}  // namespace

void CalcTilesCoverageByDistance(ScreenBase const & screen, int tileZoom, TTilesCollection & tiles, double coarserDepth)
{
  ASSERT_GREATER(tileZoom, 0, ());
  // From 1 on everything in the view would be coarser.
  ASSERT_GREATER(coarserDepth, 1.0, ());
  DistanceCoverage(screen, tileZoom, tiles, coarserDepth).Run();
}

bool IsNeighbours(TileKey const & tileKey1, TileKey const & tileKey2)
{
  return !((tileKey1.m_x == tileKey2.m_x) && (tileKey1.m_y == tileKey2.m_y)) &&
         (abs(tileKey1.m_x - tileKey2.m_x) < 2) && (abs(tileKey1.m_y - tileKey2.m_y) < 2);
}

int ClipTileZoomByMaxDataZoom(int zoom)
{
  return std::min(zoom, scales::GetUpperScale());
}

TileKey GetTileKeyByPoint(m2::PointD const & pt, int zoom)
{
  ASSERT_GREATER(zoom, 0, ());
  double const rectSize = mercator::Bounds::kRangeX / (1 << (zoom - 1));
  return TileKey(static_cast<int>(floor(pt.x / rectSize)), static_cast<int>(floor(pt.y / rectSize)), zoom);
}
}  // namespace df
