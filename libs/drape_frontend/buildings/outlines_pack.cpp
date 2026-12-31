#include "drape_frontend/buildings/outlines_pack.hpp"

#include "platform/platform.hpp"

#include "coding/byte_stream.hpp"
#include "coding/varint.hpp"
#include "coding/zlib.hpp"

#include "geometry/mercator.hpp"

#include "base/logging.hpp"
#include "base/math.hpp"

#include <algorithm>
#include <cmath>
#include <cstring>
#include <iterator>
#include <numeric>

namespace df
{
namespace
{
uint32_t constexpr kOutlinesVersion = 1;
uint32_t constexpr kMaxOutlinesZoom = 20;
uint32_t constexpr kOutlinesHeaderSize = 16;
uint32_t constexpr kCellEntrySize = 16;
double constexpr kUnitsInCell = 4096.0;
// The cells are about a kilometre wide: those of a view from close, some hundred KB each in the middle of a city.
size_t constexpr kMaxCachedCells = 24;

double Cross(m2::PointD const & a, m2::PointD const & b, m2::PointD const & c)
{
  return m2::CrossProduct(b - a, c - a);
}
}  // namespace

std::string const OutlinesPack::kFileName = "buildings.sctr";

// static
std::unique_ptr<OutlinesPack> OutlinesPack::Open(std::unique_ptr<Reader> reader)
{
  if (reader == nullptr || reader->Size() < kOutlinesHeaderSize)
    return nullptr;

  char magic[4];
  reader->Read(0, magic, sizeof(magic));
  uint32_t header[3];  // Version, zoom, number of cells.
  reader->Read(sizeof(magic), header, sizeof(header));
  if (memcmp(magic, "SCBL", sizeof(magic)) != 0 || header[0] != kOutlinesVersion || header[1] > kMaxOutlinesZoom ||
      kOutlinesHeaderSize + static_cast<uint64_t>(header[2]) * kCellEntrySize > reader->Size())
  {
    return nullptr;
  }

  std::unique_ptr<OutlinesPack> pack(new OutlinesPack());
  pack->m_cellsInRow = 1u << header[1];
  pack->m_cellSize = mercator::Bounds::kRangeX / pack->m_cellsInRow;

  std::vector<uint32_t> index(static_cast<size_t>(header[2]) * 4);
  if (!index.empty())
    reader->Read(kOutlinesHeaderSize, index.data(), index.size() * sizeof(uint32_t));
  pack->m_cells.reserve(header[2]);
  for (size_t i = 0; i < index.size(); i += 4)
    pack->m_cells.emplace(MakeKey(index[i], index[i + 1]), CellEntry{index[i + 2], index[i + 3]});
  pack->m_reader = std::move(reader);
  return pack;
}

// static
OutlinesPack * OutlinesPack::GetDefault()
{
  static std::unique_ptr<OutlinesPack> const pack = []() -> std::unique_ptr<OutlinesPack>
  {
    try
    {
      auto res = Open(GetPlatform().GetReader(kFileName));
      if (res == nullptr)
        LOG(LWARNING, ("The file of building outlines is broken:", kFileName));
      return res;
    }
    catch (RootException const &)
    {
      LOG(LINFO, ("No file of building outlines:", kFileName));
      return nullptr;
    }
  }();
  return pack.get();
}

void OutlinesPack::ForEach(m2::RectD const & rect, std::function<void(Outline const &)> const & fn)
{
  auto const toCell = [this](double distance)
  {
    return static_cast<uint32_t>(math::Clamp(std::floor(distance / m_cellSize), 0.0, m_cellsInRow - 1.0));
  };
  // The rows go down, the mercator up.
  // The right side is not in the rect, and most rects are tiles that end where a cell does.
  uint32_t const minX = toCell(rect.minX() - mercator::Bounds::kMinX);
  uint32_t const maxX = std::max(minX, toCell(rect.maxX() - mercator::Bounds::kMinX - m_cellSize * 1e-6));
  uint32_t const maxY = toCell(mercator::Bounds::kMaxY - rect.minY());
  for (uint32_t y = toCell(mercator::Bounds::kMaxY - rect.maxY()); y <= maxY; ++y)
  {
    for (uint32_t x = minX; x <= maxX; ++x)
    {
      auto const cell = GetCell(x, y);
      if (cell == nullptr)
        continue;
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

OutlinesPack::OutlinesPtr OutlinesPack::GetCell(uint32_t x, uint32_t y)
{
  uint64_t const key = MakeKey(x, y);
  auto const entry = m_cells.find(key);
  if (entry == m_cells.end())
    return nullptr;

  {
    std::lock_guard<std::mutex> lock(m_mutex);
    auto const it =
        std::find_if(m_cache.begin(), m_cache.end(), [key](auto const & cell) { return cell.first == key; });
    if (it != m_cache.end())
    {
      m_cache.splice(m_cache.begin(), m_cache, it);
      return it->second;
    }
  }

  // The other threads do not wait for it. Two of them may decode the same cell, which is rare and harmless.
  auto cell = Decode(entry->second, x, y);
  std::lock_guard<std::mutex> lock(m_mutex);
  m_cache.emplace_front(key, cell);
  if (m_cache.size() > kMaxCachedCells)
    m_cache.pop_back();
  return cell;
}

OutlinesPack::OutlinesPtr OutlinesPack::Decode(CellEntry const & entry, uint32_t x, uint32_t y) const
{
  std::string packed(entry.m_size, '\0');
  {
    // The readers of files have a cache of pages without a lock.
    std::lock_guard<std::mutex> lock(m_readMutex);
    m_reader->Read(entry.m_offset, packed.data(), packed.size());
  }
  std::string bytes;
  coding::ZLib::Inflate const inflate(coding::ZLib::Inflate::Format::ZLib);
  // The file comes with the app, see the error handling policy: a broken one may crash.
  CHECK(inflate(packed.data(), packed.size(), std::back_inserter(bytes)), ("Broken cell of building outlines"));

  double const unit = m_cellSize / kUnitsInCell;
  m2::PointD const corner(mercator::Bounds::kMinX + x * m_cellSize, mercator::Bounds::kMaxY - y * m_cellSize);
  double const metresInUnit =
      unit / mercator::MetersToMercator(1.0) * std::cos(math::DegToRad(mercator::YToLat(corner.y)));

  auto outlines = std::make_shared<Outlines>();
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
    outlines->push_back(std::move(outline));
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
