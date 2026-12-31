#include "drape_frontend/buildings/outlines_pack.hpp"

#include "coding/byte_stream.hpp"
#include "coding/varint.hpp"

#include "geometry/mercator.hpp"

#include "base/math.hpp"

#include <algorithm>
#include <cmath>
#include <numeric>

namespace df
{
namespace
{
double Cross(m2::PointD const & a, m2::PointD const & b, m2::PointD const & c)
{
  return m2::CrossProduct(b - a, c - a);
}
}  // namespace

std::string const OutlinesPack::kFileName = "buildings.sctr";

// static
std::unique_ptr<OutlinesPack> OutlinesPack::Open(std::unique_ptr<Reader> reader)
{
  auto file = CellsFile::Open(std::move(reader), "SCBL");
  if (file == nullptr)
    return nullptr;
  auto pack = std::make_unique<OutlinesPack>();
  pack->m_file = std::move(file);
  return pack;
}

// static
OutlinesPack * OutlinesPack::GetDefault()
{
  static auto const pack = OpenPackOfApp<OutlinesPack>();
  return pack.get();
}

void OutlinesPack::ForEach(m2::RectD const & rect, std::function<void(Outline const &)> const & fn)
{
  double const cellSize = m_file->GetCellSize();
  double const lastCell = m_file->GetCellsInRow() - 1.0;
  auto const toCell = [cellSize, lastCell](double distance)
  { return static_cast<uint32_t>(math::Clamp(std::floor(distance / cellSize), 0.0, lastCell)); };
  // The rows go down, the mercator up.
  // The right side is not in the rect, and most rects are tiles that end where a cell does.
  uint32_t const minX = toCell(rect.minX() - mercator::Bounds::kMinX);
  uint32_t const maxX = std::max(minX, toCell(rect.maxX() - mercator::Bounds::kMinX - cellSize * 1e-6));
  uint32_t const maxY = toCell(mercator::Bounds::kMaxY - rect.minY());
  for (uint32_t y = toCell(mercator::Bounds::kMaxY - rect.maxY()); y <= maxY; ++y)
  {
    for (uint32_t x = minX; x <= maxX; ++x)
    {
      if (!m_file->Has(x, y))
        continue;
      auto const cell = m_cache.Get(CellsFile::MakeKey(x, y), [&]
      { return std::make_shared<Outlines const>(Decode(*m_file->Read(x, y), x, y)); });
      for (auto const & outline : *cell)
      {
        m2::RectD box;
        for (auto const & pt : outline.m_points)
          box.Add(pt);
        m2::PointD const center = box.Center();
        if (center.x >= rect.minX() && center.x < rect.maxX() && center.y >= rect.minY() && center.y < rect.maxY())
          fn(outline);
      }
    }
  }
}

OutlinesPack::Outlines OutlinesPack::Decode(std::string const & bytes, uint32_t x, uint32_t y) const
{
  double const unit = m_file->GetUnit();
  m2::PointD const corner = m_file->GetCorner(x, y);
  double const metresInUnit =
      unit / mercator::MetersToMercator(1.0) * std::cos(math::DegToRad(mercator::YToLat(corner.y)));

  Outlines outlines;
  ArrayByteSource source(bytes.data());
  auto const * end = reinterpret_cast<uint8_t const *>(bytes.data()) + bytes.size();
  m2::PointI first(0, 0);
  while (source.PtrUint8() < end)
  {
    Outline outline;
    outline.m_points.resize(ReadVarUint<uint32_t>(source));
    m2::PointI pt = first;
    double doubledArea = 0.0;
    for (size_t i = 0; i < outline.m_points.size(); ++i)
    {
      pt.x += ReadVarInt<int32_t>(source);
      pt.y += ReadVarInt<int32_t>(source);
      if (i == 0)
        first = pt;
      outline.m_points[i] = corner + m2::PointD(pt.x, -pt.y) * unit;
      if (i >= 2)
        doubledArea += Cross(outline.m_points[0], outline.m_points[i - 1], outline.m_points[i]) / (unit * unit);
    }
    if (doubledArea > 0.0)
      std::reverse(outline.m_points.begin(), outline.m_points.end());
    outline.m_areaM2 = std::fabs(doubledArea) * 0.5 * metresInUnit * metresInUnit;
    outline.m_hash = static_cast<uint32_t>(first.x) * 73856093u ^ static_cast<uint32_t>(first.y) * 19349663u;
    outlines.push_back(std::move(outline));
  }
  return outlines;
}

std::vector<uint32_t> TriangulateOutline(std::vector<m2::PointD> const & points)
{
  std::vector<uint32_t> triangles;
  if (points.size() < 3)
    return triangles;
  triangles.reserve((points.size() - 2) * 3);

  // Cuts off the corners that have no other point inside.
  std::vector<uint32_t> left(points.size());
  std::iota(left.begin(), left.end(), 0);
  while (left.size() > 3)
  {
    size_t const n = left.size();
    auto const isEar = [&](size_t i)
    {
      uint32_t const ia = left[(i + n - 1) % n], ib = left[i], ic = left[(i + 1) % n];
      m2::PointD const &a = points[ia], &b = points[ib], &c = points[ic];
      if (Cross(a, b, c) >= 0.0)
        return false;
      return std::none_of(left.begin(), left.end(), [&](uint32_t j)
      {
        if (j == ia || j == ib || j == ic)
          return false;
        m2::PointD const & p = points[j];
        return Cross(a, b, p) <= 0.0 && Cross(b, c, p) <= 0.0 && Cross(c, a, p) <= 0.0;
      });
    };
    size_t i = 0;
    while (i < n && !isEar(i))
      ++i;
    // Only points on one line are left, or the outline touches itself: any corner will do.
    i %= n;
    triangles.insert(triangles.end(), {left[(i + n - 1) % n], left[i], left[(i + 1) % n]});
    left.erase(left.begin() + static_cast<std::ptrdiff_t>(i));
  }
  triangles.insert(triangles.end(), left.begin(), left.end());
  return triangles;
}

int GetDefaultStoreys(double areaM2, uint32_t hash)
{
  double constexpr kMinAreaOfHouseM2 = 30.0;
  if (areaM2 < kMinAreaOfHouseM2)
    return 1;
  // The upper bits of the product depend on all bits of the hash.
  return 2 + static_cast<int>((hash * 2654435769u) >> 31);
}
}  // namespace df
