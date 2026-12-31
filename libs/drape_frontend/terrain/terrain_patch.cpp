#include "drape_frontend/terrain/terrain_patch.hpp"

#include "geometry/mercator.hpp"

#include "base/assert.hpp"
#include "base/math.hpp"

#include <algorithm>
#include <cmath>
#include <limits>

namespace df
{
namespace
{
uint32_t constexpr kHeightMask = (1u << TerrainPatch::kHeightBits) - 1;
uint32_t constexpr kRiseMask = (1u << TerrainPatch::kRiseBits) - 1;
uint32_t constexpr kTunnelShift = TerrainPatch::kHeightBits + TerrainPatch::kRiseBits;
uint32_t constexpr kDirectionShift = kTunnelShift + 1;
// The bilinear filter reads up to 1.42 texels away from a point of the axis of a structure.
double constexpr kStructureHalfWidth = 1.6;
// The sun of the shading: from the north-west, half way up.
double constexpr kLightX = -0.5;
double constexpr kLightY = 0.5;
double constexpr kLightZ = 0.70710678;
// Slopes are shaded as if they were steeper on coarse texels, where the mean ground is nearly flat.
double constexpr kTrueShadeTexelMetres = 100.0;
double constexpr kMaxShadeExaggeration = 16.0;

double Lerp(double a, double b, double t)
{
  return a + (b - a) * t;
}

// Of two directions of a half turn.
double GetDirectionsDiff(double a, double b)
{
  double constexpr kAll = TerrainPatch::kDirections;
  return std::fabs(std::fmod(a - b + 1.5 * kAll, kAll) - 0.5 * kAll);
}
}  // namespace

TerrainPatch::TerrainPatch(m2::PointD const & origin, double texelSize, std::vector<float> const & heights,
                           std::vector<TerrainStructure> const & structures,
                           std::shared_ptr<TerrainPatch const> farPart)
  : m_origin(origin)
  , m_texelSize(texelSize)
  , m_farPart(std::move(farPart))
{
  ASSERT(m_farPart == nullptr || (m_farPart->GetOrigin().EqualDxDy(GetFarOrigin(origin, texelSize), 1e-9) &&
                                  std::fabs(m_farPart->GetTexelSize() - texelSize * kFarTexels) < 1e-9 * texelSize),
         ());
  size_t constexpr kCount = static_cast<size_t>(kSide) * kSide;
  CHECK_EQUAL(heights.size(), kCount, ());
  ASSERT_GREATER(texelSize, 0.0, ());

  m_texels.resize(kCount);
  for (size_t i = 0; i < kCount; ++i)
    m_texels[i] = ToGroundTexel(ToUnits(heights[i]));

  if (!structures.empty())
  {
    std::vector<float> distances(kCount, std::numeric_limits<float>::max());
    // The lines on the ground only have to do with what is already there.
    for (bool const isGround : {false, true})
    {
      for (auto const & structure : structures)
        if (structure.m_isGround == isGround)
          Rasterize(structure, distances);
    }
  }

  BuildShade(heights);
}

m2::RectD TerrainPatch::GetRect() const
{
  double const size = m_texelSize * kSide;
  return {m_origin.x, m_origin.y, m_origin.x + size, m_origin.y + size};
}

// static
uint32_t TerrainPatch::ToUnits(double metres)
{
  return static_cast<uint32_t>(
      math::Clamp(std::lround((metres - kMinHeight) / kMetresInUnit), 0L, static_cast<long>(kHeightMask)));
}

// static
double TerrainPatch::ToDirection(double radians)
{
  double const halfTurns = radians / math::pi;
  return (halfTurns - std::floor(halfTurns)) * kDirections;
}

double TerrainPatch::GetTexelHeight(uint32_t x, uint32_t y, double direction) const
{
  uint32_t const texel = m_texels[static_cast<size_t>(y) * kSide + x];
  uint32_t units = texel & kHeightMask;
  uint32_t const structure = texel >> kDirectionShift;
  if (direction >= 0.0 && structure != 0)
  {
    if (GetDirectionsDiff(direction, structure - 0.5) <= kDirectionTolerance)
      units = units + ((texel >> kHeightBits) & kRiseMask) - kGroundRise;
  }
  return units * kMetresInUnit + kMinHeight;
}

// static
m2::PointD TerrainPatch::GetFarOrigin(m2::PointD const & origin, double texelSize)
{
  double const shift = 0.5 * kSide * (kFarTexels - 1) * texelSize;
  return {origin.x - shift, origin.y - shift};
}

double TerrainPatch::GetOwnHeight(double x, double y, double direction) const
{
  // As terrainHeight() of the shaders: the texels are at the centers of their cells, the edge goes on outside.
  double const maxIndex = kSide - 1;
  x = math::Clamp(x, 0.0, maxIndex);
  y = math::Clamp(y, 0.0, maxIndex);
  auto const ix = std::min(static_cast<uint32_t>(x), kSide - 2);
  auto const iy = std::min(static_cast<uint32_t>(y), kSide - 2);
  double const fx = x - ix;
  double const fy = y - iy;
  double const bottom = Lerp(GetTexelHeight(ix, iy, direction), GetTexelHeight(ix + 1, iy, direction), fx);
  double const top = Lerp(GetTexelHeight(ix, iy + 1, direction), GetTexelHeight(ix + 1, iy + 1, direction), fx);
  return Lerp(bottom, top, fy);
}

double TerrainPatch::GetHeight(m2::PointD const & pt, double direction) const
{
  if (direction >= 0.0)
    direction = ToDirection(direction);

  // As terrainZ() of the shaders.
  double const x = (pt.x - m_origin.x) / m_texelSize - 0.5;
  double const y = (pt.y - m_origin.y) / m_texelSize - 0.5;
  if (m_farPart == nullptr)
    return GetOwnHeight(x, y, direction);

  double const maxIndex = kSide - 1;
  double const inside = std::min(std::min(x, y), maxIndex - std::max(x, y));
  double height = 0.0;
  if (inside > 0.0)
    height = GetOwnHeight(x, y, direction);
  if (inside < kBlendTexels)
  {
    double const farHeight = m_farPart->GetHeight(pt, kGround);
    double const t = math::Clamp(inside / kBlendTexels, 0.0, 1.0);
    height = Lerp(farHeight, height, t * t * (3.0 - 2.0 * t));
  }
  return height;
}

bool TerrainPatch::IsInTunnel(m2::PointD const & pt, double direction) const
{
  double const x = (pt.x - m_origin.x) / m_texelSize;
  double const y = (pt.y - m_origin.y) / m_texelSize;
  if (x < 0.0 || y < 0.0 || x >= kSide || y >= kSide)
    return false;
  uint32_t const texel = m_texels[static_cast<size_t>(y) * kSide + static_cast<size_t>(x)];
  return ((texel >> kTunnelShift) & 1) != 0 &&
         GetDirectionsDiff(ToDirection(direction), (texel >> kDirectionShift) - 0.5) <= kDirectionTolerance;
}

// static
bool TerrainPatch::HasFarPart(double texelSize)
{
  return texelSize * kFarTexels * kSide <= 12.0 * mercator::Bounds::kRangeX;
}

std::vector<uint32_t> TerrainPatch::GetAllTexels() const
{
  std::vector<uint32_t> texels = m_texels;
  if (m_farPart != nullptr)
  {
    texels.insert(texels.end(), m_farPart->m_texels.begin(), m_farPart->m_texels.end());
    return texels;
  }
  // The same as without it: the heights of the edge.
  texels.reserve(2 * m_texels.size());
  m2::PointD const farOrigin = GetFarOrigin(m_origin, m_texelSize);
  double const farTexel = m_texelSize * kFarTexels;
  for (uint32_t y = 0; y < kSide; ++y)
  {
    for (uint32_t x = 0; x < kSide; ++x)
    {
      uint32_t const units =
          ToUnits(GetHeight({farOrigin.x + (x + 0.5) * farTexel, farOrigin.y + (y + 0.5) * farTexel}, kGround));
      texels.push_back(ToGroundTexel(units));
    }
  }
  return texels;
}

void TerrainPatch::Rasterize(TerrainStructure const & structure, std::vector<float> & distances)
{
  ASSERT(structure.m_isGround || structure.m_points.size() == structure.m_heights.size(), ());
  for (size_t i = 0; i + 1 < structure.m_points.size(); ++i)
  {
    // In texels, the centers of the cells being whole numbers.
    m2::PointD const p1 = (structure.m_points[i] - m_origin) / m_texelSize - m2::PointD(0.5, 0.5);
    m2::PointD const p2 = (structure.m_points[i + 1] - m_origin) / m_texelSize - m2::PointD(0.5, 0.5);
    double const maxIndex = kSide - 1;
    double const minX = std::min(p1.x, p2.x) - kStructureHalfWidth;
    double const maxX = std::max(p1.x, p2.x) + kStructureHalfWidth;
    double const minY = std::min(p1.y, p2.y) - kStructureHalfWidth;
    double const maxY = std::max(p1.y, p2.y) + kStructureHalfWidth;
    if (maxX < 0.0 || maxY < 0.0 || minX > maxIndex || minY > maxIndex)
      continue;

    m2::PointD const axis = structure.m_points[i + 1] - structure.m_points[i];
    double const length = (p2 - p1).Length();
    if (length == 0.0)
      continue;
    uint32_t const direction =
        1 + std::min(static_cast<uint32_t>(ToDirection(std::atan2(axis.y, axis.x))), kDirections - 1);

    auto const x0 = static_cast<uint32_t>(std::max(0.0, std::ceil(minX)));
    auto const x1 = static_cast<uint32_t>(std::min(maxIndex, std::floor(maxX)));
    auto const y0 = static_cast<uint32_t>(std::max(0.0, std::ceil(minY)));
    auto const y1 = static_cast<uint32_t>(std::min(maxIndex, std::floor(maxY)));
    for (uint32_t y = y0; y <= y1; ++y)
    {
      for (uint32_t x = x0; x <= x1; ++x)
      {
        m2::PointD const p(x, y);
        double const t = math::Clamp(m2::DotProduct(p - p1, p2 - p1) / (length * length), 0.0, 1.0);
        auto const distance = static_cast<float>((p1 + (p2 - p1) * t).Length(p));
        size_t const index = static_cast<size_t>(y) * kSide + x;
        // The nearest structure takes the texel.
        if (distance > kStructureHalfWidth || distance >= distances[index])
          continue;
        if (structure.m_isGround)
        {
          uint32_t const other = m_texels[index] >> kDirectionShift;
          if (other != 0 && GetDirectionsDiff(direction, other) <= kDirectionTolerance)
          {
            uint32_t const ground = m_texels[index] & kHeightMask;
            m_texels[index] = ToGroundTexel(ground);
            distances[index] = distance;
          }
          continue;
        }
        distances[index] = distance;
        double const height =
            Lerp(static_cast<double>(structure.m_heights[i]), static_cast<double>(structure.m_heights[i + 1]), t);
        uint32_t const ground = m_texels[index] & kHeightMask;
        auto const rise = static_cast<uint32_t>(
            math::Clamp(static_cast<int>(ToUnits(height)) - static_cast<int>(ground) + static_cast<int>(kGroundRise), 0,
                        static_cast<int>(kRiseMask)));
        m_texels[index] = ground | (rise << kHeightBits) | (uint32_t{structure.m_isTunnel} << kTunnelShift) |
                          (direction << kDirectionShift);
        m_hasStructures = true;
      }
    }
  }
}

void TerrainPatch::BuildShade(std::vector<float> const & heights)
{
  double const centerY = mercator::ClampY(m_origin.y + 0.5 * m_texelSize * kSide);
  double const cosLat = std::max(0.05, std::cos(math::DegToRad(mercator::YToLat(centerY))));
  double const texelMetres = m_texelSize / mercator::Bounds::kDegreesInMeter * cosLat;
  double const exaggeration = math::Clamp(std::sqrt(texelMetres / kTrueShadeTexelMetres), 1.0, kMaxShadeExaggeration);
  // Of the height difference over two texels.
  auto const slopeFactor = static_cast<float>(exaggeration / (2.0 * texelMetres));

  m_shade.resize(heights.size());
  for (uint32_t y = 0; y < kSide; ++y)
  {
    uint32_t const up = std::min(y + 1, kSide - 1);
    uint32_t const down = y == 0 ? 0 : y - 1;
    for (uint32_t x = 0; x < kSide; ++x)
    {
      uint32_t const right = std::min(x + 1, kSide - 1);
      uint32_t const left = x == 0 ? 0 : x - 1;
      float const dx = (heights[y * kSide + right] - heights[y * kSide + left]) * slopeFactor;
      float const dy = (heights[up * kSide + x] - heights[down * kSide + x]) * slopeFactor;
      // The normal of the ground is (-dx, -dy, 1).
      double const light = (-dx * kLightX - dy * kLightY + kLightZ) / std::sqrt(dx * dx + dy * dy + 1.0f);
      m_shade[y * kSide + x] = static_cast<uint8_t>(math::Clamp(std::lround(light / kLightZ * kFlatShade), 0L, 255L));
    }
  }
}
}  // namespace df
