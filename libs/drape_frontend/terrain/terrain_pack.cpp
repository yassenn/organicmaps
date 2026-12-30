#include "drape_frontend/terrain/terrain_pack.hpp"

#include "platform/platform.hpp"

#include "coding/reader.hpp"
#include "coding/zlib.hpp"

#include "geometry/mercator.hpp"

#include "base/logging.hpp"
#include "base/math.hpp"

#include <algorithm>
#include <cmath>
#include <cstring>

namespace df
{
namespace
{
uint32_t constexpr kVersion = 1;
uint32_t constexpr kMaxLevels = 16;
uint32_t constexpr kMaxZoom = 15;
uint32_t constexpr kIndexEntrySize = 20;
uint32_t constexpr kSamplesInTile = TerrainPack::kTileSide * TerrainPack::kTileSide;
// 12 MB of decoded tiles: a patch of the finest level needs up to 81 of them.
size_t constexpr kMaxCachedTiles = 96;
// More levels than a 16 bit zoom leaves room for can't be, see MakeCacheKey().
uint64_t constexpr kLevelShift = 58;
// A cell is the mean of at most this many samples in a row: the levels are 4 times apart.
uint32_t constexpr kMaxTapsInRow = 4;

template <typename T>
T ReadLE(uint8_t const *& p)
{
  T value;
  memcpy(&value, p, sizeof(T));
  p += sizeof(T);
  return value;
}

double WorldToTiles(uint32_t zoom)
{
  return static_cast<double>(1u << zoom) / mercator::Bounds::kRangeX;
}
}  // namespace

std::string const TerrainPack::kFileName = "terrain.sctr";

// Samples of a level around a rect: the tiles of it side by side, and how much of the level is there to take.
class TerrainPack::Mosaic
{
public:
  Mosaic(TerrainPack & pack, size_t levelIndex, m2::PointD const & origin, double step, uint32_t side)
    : m_zoom(pack.m_levels[levelIndex].m_zoom)
    , m_samplesInWorld(static_cast<double>(kTileSide) * (1u << m_zoom))
  {
    // One sample of margin on every side for the bilinear filter.
    double const size = step * side;
    m_minX = static_cast<int64_t>(std::floor(ToSampleX(origin.x))) - 1;
    m_maxX = static_cast<int64_t>(std::floor(ToSampleX(origin.x + size))) + 2;
    // The rows go down, the mercator up.
    m_minY = static_cast<int64_t>(std::floor(ToSampleY(origin.y + size))) - 1;
    m_maxY = static_cast<int64_t>(std::floor(ToSampleY(origin.y))) + 2;
    // Nothing is over the poles: one row of zeros there is enough.
    auto const rows = static_cast<int64_t>(m_samplesInWorld);
    m_minY = math::Clamp(m_minY, int64_t{-1}, rows - 1);
    m_maxY = math::Clamp(m_maxY, int64_t{0}, rows);

    int64_t const tileSide = kTileSide;
    m_minTileX = FloorDiv(m_minX, tileSide);
    m_minTileY = FloorDiv(m_minY, tileSide);
    m_tilesX = static_cast<size_t>(FloorDiv(m_maxX, tileSide) - m_minTileX + 1);
    m_tilesY = static_cast<size_t>(FloorDiv(m_maxY, tileSide) - m_minTileY + 1);

    m_width = static_cast<size_t>(m_maxX - m_minX + 1);
    m_height = static_cast<size_t>(m_maxY - m_minY + 1);
    m_samples.assign(m_width * m_height, 0);

    // A tile more on every side: a corner needs the four tiles around it.
    std::vector<uint8_t> present((m_tilesX + 2) * (m_tilesY + 2), 0);
    Level const & level = pack.m_levels[levelIndex];
    for (size_t ty = 0; ty < m_tilesY + 2; ++ty)
    {
      for (size_t tx = 0; tx < m_tilesX + 2; ++tx)
      {
        int64_t const x = m_minTileX + static_cast<int64_t>(tx) - 1;
        int64_t const y = m_minTileY + static_cast<int64_t>(ty) - 1;
        bool const isInside = tx > 0 && ty > 0 && tx <= m_tilesX && ty <= m_tilesY;
        if (!isInside)
        {
          present[ty * (m_tilesX + 2) + tx] = pack.HasTile(level, x, y);
          continue;
        }
        TilePtr tile;
        if (!pack.GetTile(levelIndex, x, y, tile))
          continue;
        present[ty * (m_tilesX + 2) + tx] = 1;
        if (tile != nullptr)
          Copy(*tile, x, y);
      }
    }

    m_isComplete = true;
    m_cornerWeights.resize((m_tilesX + 1) * (m_tilesY + 1));
    for (size_t cy = 0; cy <= m_tilesY; ++cy)
    {
      for (size_t cx = 0; cx <= m_tilesX; ++cx)
      {
        uint8_t const * p = &present[cy * (m_tilesX + 2) + cx];
        bool const isAllAround = p[0] && p[1] && p[m_tilesX + 2] && p[m_tilesX + 3];
        m_cornerWeights[cy * (m_tilesX + 1) + cx] = isAllAround ? 1.0f : 0.0f;
        m_isComplete = m_isComplete && isAllAround;
      }
    }
  }

  bool IsComplete() const { return m_isComplete; }

  double ToSampleX(double mercatorX) const
  {
    return (mercatorX - mercator::Bounds::kMinX) / mercator::Bounds::kRangeX * m_samplesInWorld - 0.5;
  }

  double ToSampleY(double mercatorY) const
  {
    return (mercator::Bounds::kMaxY - mercatorY) / mercator::Bounds::kRangeY * m_samplesInWorld - 0.5;
  }

  /// Height in units by the bilinear filter, |x| and |y| in samples of the level.
  float GetHeight(double x, double y) const
  {
    x = math::Clamp(x - static_cast<double>(m_minX), 0.0, static_cast<double>(m_width - 1) - 1e-6);
    y = math::Clamp(y - static_cast<double>(m_minY), 0.0, static_cast<double>(m_height - 1) - 1e-6);
    auto const ix = static_cast<size_t>(x);
    auto const iy = static_cast<size_t>(y);
    auto const fx = static_cast<float>(x - static_cast<double>(ix));
    auto const fy = static_cast<float>(y - static_cast<double>(iy));
    int16_t const * p = &m_samples[iy * m_width + ix];
    float const top = static_cast<float>(p[0]) + (static_cast<float>(p[1]) - static_cast<float>(p[0])) * fx;
    float const bottom = static_cast<float>(p[m_width]) +
                         (static_cast<float>(p[m_width + 1]) - static_cast<float>(p[m_width])) * fx;
    return top + (bottom - top) * fy;
  }

  /// How much of this level to take at the point, the rest is for the coarser one: 0 where it has no tile, and
  /// growing from there over a tile that has all its neighbours.
  float GetWeight(double x, double y) const
  {
    if (m_isComplete)
      return 1.0f;
    double const tx = math::Clamp((x + 0.5) / kTileSide - static_cast<double>(m_minTileX), 0.0,
                                  static_cast<double>(m_tilesX) - 1e-9);
    double const ty = math::Clamp((y + 0.5) / kTileSide - static_cast<double>(m_minTileY), 0.0,
                                  static_cast<double>(m_tilesY) - 1e-9);
    auto const ix = static_cast<size_t>(tx);
    auto const iy = static_cast<size_t>(ty);
    auto const fx = static_cast<float>(tx - static_cast<double>(ix));
    auto const fy = static_cast<float>(ty - static_cast<double>(iy));
    float const * w = &m_cornerWeights[iy * (m_tilesX + 1) + ix];
    float const top = w[0] + (w[1] - w[0]) * fx;
    float const bottom = w[m_tilesX + 1] + (w[m_tilesX + 2] - w[m_tilesX + 1]) * fx;
    return top + (bottom - top) * fy;
  }

  double GetSamplesInMercator() const { return m_samplesInWorld / mercator::Bounds::kRangeX; }

private:
  static int64_t FloorDiv(int64_t a, int64_t b) { return a >= 0 ? a / b : -((-a + b - 1) / b); }

  void Copy(Tile const & tile, int64_t tileX, int64_t tileY)
  {
    int64_t const tileSide = kTileSide;
    int64_t const x0 = std::max(m_minX, tileX * tileSide);
    int64_t const x1 = std::min(m_maxX, tileX * tileSide + tileSide - 1);
    int64_t const y0 = std::max(m_minY, tileY * tileSide);
    int64_t const y1 = std::min(m_maxY, tileY * tileSide + tileSide - 1);
    if (x0 > x1)
      return;
    for (int64_t y = y0; y <= y1; ++y)
    {
      memcpy(&m_samples[static_cast<size_t>(y - m_minY) * m_width + static_cast<size_t>(x0 - m_minX)],
             &tile[static_cast<size_t>(y - tileY * tileSide) * kTileSide + static_cast<size_t>(x0 - tileX * tileSide)],
             static_cast<size_t>(x1 - x0 + 1) * sizeof(int16_t));
    }
  }

  uint32_t const m_zoom;
  double const m_samplesInWorld;
  int64_t m_minX = 0;
  int64_t m_maxX = 0;
  int64_t m_minY = 0;
  int64_t m_maxY = 0;
  int64_t m_minTileX = 0;
  int64_t m_minTileY = 0;
  size_t m_tilesX = 0;
  size_t m_tilesY = 0;
  size_t m_width = 0;
  size_t m_height = 0;
  std::vector<int16_t> m_samples;
  std::vector<float> m_cornerWeights;
  bool m_isComplete = false;
};

// static
std::unique_ptr<TerrainPack> TerrainPack::Open(std::unique_ptr<Reader> reader)
{
  uint32_t constexpr kHeaderSize = 20;
  if (reader == nullptr || reader->Size() < kHeaderSize)
    return nullptr;

  uint8_t header[kHeaderSize];
  reader->Read(0, header, kHeaderSize);
  uint8_t const * p = header;
  if (memcmp(p, "SCTR", 4) != 0)
    return nullptr;
  p += 4;
  auto const version = ReadLE<uint32_t>(p);
  auto const metresInUnit = ReadLE<float>(p);
  auto const tileSide = ReadLE<uint32_t>(p);
  auto const levelsCount = ReadLE<uint32_t>(p);
  if (version != kVersion || tileSide != kTileSide || levelsCount == 0 || levelsCount > kMaxLevels ||
      !(metresInUnit > 0.0f))
  {
    LOG(LWARNING, ("Unsupported file of ground heights:", version, tileSide, levelsCount, metresInUnit));
    return nullptr;
  }

  std::unique_ptr<TerrainPack> pack(new TerrainPack());
  pack->m_metresInUnit = metresInUnit;
  uint64_t const size = reader->Size();
  uint64_t pos = kHeaderSize;
  for (uint32_t i = 0; i < levelsCount; ++i)
  {
    uint8_t levelHeader[8];
    if (pos + sizeof(levelHeader) > size)
      return nullptr;
    reader->Read(pos, levelHeader, sizeof(levelHeader));
    pos += sizeof(levelHeader);
    p = levelHeader;
    Level level;
    level.m_zoom = ReadLE<uint32_t>(p);
    auto const tilesCount = ReadLE<uint32_t>(p);
    uint64_t const indexSize = static_cast<uint64_t>(tilesCount) * kIndexEntrySize;
    if (level.m_zoom > kMaxZoom || pos + indexSize > size ||
        (!pack->m_levels.empty() && level.m_zoom >= pack->m_levels.back().m_zoom))
    {
      return nullptr;
    }

    std::vector<uint8_t> index(static_cast<size_t>(indexSize));
    if (!index.empty())
      reader->Read(pos, index.data(), index.size());
    pos += indexSize;
    p = index.data();
    level.m_tiles.reserve(tilesCount);
    for (uint32_t j = 0; j < tilesCount; ++j)
    {
      auto const x = ReadLE<uint32_t>(p);
      auto const y = ReadLE<uint32_t>(p);
      TileEntry entry;
      entry.m_offset = ReadLE<uint64_t>(p);
      entry.m_size = ReadLE<uint32_t>(p);
      if (entry.m_offset + entry.m_size > size)
        return nullptr;
      level.m_tiles.emplace(MakeKey(x, y), entry);
    }
    pack->m_levels.push_back(std::move(level));
  }
  pack->m_reader = std::move(reader);
  return pack;
}

// static
std::unique_ptr<TerrainPack> TerrainPack::OpenDefault()
{
  try
  {
    auto pack = Open(GetPlatform().GetReader(kFileName));
    if (pack == nullptr)
      LOG(LWARNING, ("The file of ground heights is broken:", kFileName));
    return pack;
  }
  catch (RootException const &)
  {
    LOG(LINFO, ("No file of ground heights:", kFileName));
    return nullptr;
  }
}

bool TerrainPack::HasTile(Level const & level, int64_t x, int64_t y) const
{
  int64_t const tilesInRow = int64_t{1} << level.m_zoom;
  if (y < 0 || y >= tilesInRow)
    return false;
  x = ((x % tilesInRow) + tilesInRow) % tilesInRow;
  return level.m_tiles.count(MakeKey(static_cast<uint32_t>(x), static_cast<uint32_t>(y))) != 0;
}

bool TerrainPack::GetTile(size_t levelIndex, int64_t x, int64_t y, TilePtr & tile)
{
  Level const & level = m_levels[levelIndex];
  int64_t const tilesInRow = int64_t{1} << level.m_zoom;
  if (y < 0 || y >= tilesInRow)
    return false;
  x = ((x % tilesInRow) + tilesInRow) % tilesInRow;
  uint64_t const key = MakeKey(static_cast<uint32_t>(x), static_cast<uint32_t>(y));
  auto const it = level.m_tiles.find(key);
  if (it == level.m_tiles.end())
    return false;
  if (it->second.m_size == 0)
  {
    tile = nullptr;
    return true;
  }

  // The zoom is under 16, so x and y take 16 bits each.
  uint64_t const cacheKey = (static_cast<uint64_t>(levelIndex) << kLevelShift) | key;
  auto const cached = m_cache.find(cacheKey);
  if (cached != m_cache.end())
  {
    m_usage.splice(m_usage.begin(), m_usage, cached->second.m_usage);
    tile = cached->second.m_tile;
    return true;
  }

  tile = Decode(it->second);
  m_usage.push_front(cacheKey);
  m_cache[cacheKey] = {tile, m_usage.begin()};
  if (m_cache.size() > kMaxCachedTiles)
  {
    m_cache.erase(m_usage.back());
    m_usage.pop_back();
  }
  return true;
}

TerrainPack::TilePtr TerrainPack::Decode(TileEntry const & entry) const
{
  std::string packed(entry.m_size, '\0');
  m_reader->Read(entry.m_offset, packed.data(), packed.size());
  std::string bytes;
  bytes.reserve(2 * kSamplesInTile);
  coding::ZLib::Inflate const inflate(coding::ZLib::Inflate::Format::ZLib);
  // The file comes with the app, see the error handling policy: a broken one may crash.
  CHECK(inflate(packed.data(), packed.size(), std::back_inserter(bytes)), ("Broken tile of ground heights"));
  CHECK_EQUAL(bytes.size(), 2 * kSamplesInTile, ());

  auto tile = std::make_shared<Tile>(kSamplesInTile);
  auto const * low = reinterpret_cast<uint8_t const *>(bytes.data());
  uint8_t const * high = low + kSamplesInTile;
  int16_t * out = tile->data();
  for (uint32_t y = 0; y < kTileSide; ++y)
  {
    for (uint32_t x = 0; x < kTileSide; ++x)
    {
      uint32_t const i = y * kTileSide + x;
      uint32_t const zigzag = low[i] | (static_cast<uint32_t>(high[i]) << 8);
      int32_t const residual = static_cast<int32_t>(zigzag >> 1) ^ -static_cast<int32_t>(zigzag & 1);
      int32_t predicted = 0;
      if (x > 0 && y > 0)
        predicted = out[i - 1] + out[i - kTileSide] - out[i - kTileSide - 1];
      else if (x > 0)
        predicted = out[i - 1];
      else if (y > 0)
        predicted = out[i - kTileSide];
      out[i] = static_cast<int16_t>(predicted + residual);
    }
  }
  return tile;
}

void TerrainPack::SampleLevel(size_t levelIndex, m2::PointD const & origin, double step, uint32_t side,
                              std::vector<float> & heights)
{
  Mosaic const mosaic(*this, levelIndex, origin, step, side);

  std::vector<float> coarser;
  if (!mosaic.IsComplete() && levelIndex + 1 < m_levels.size())
    SampleLevel(levelIndex + 1, origin, step, side, coarser);

  double const samplesInStep = step * mosaic.GetSamplesInMercator();
  auto const taps = static_cast<uint32_t>(math::Clamp(std::lround(samplesInStep), 1L, long{kMaxTapsInRow}));
  heights.resize(static_cast<size_t>(side) * side);
  for (uint32_t j = 0; j < side; ++j)
  {
    for (uint32_t i = 0; i < side; ++i)
    {
      double const x = mosaic.ToSampleX(origin.x + (i + 0.5) * step);
      double const y = mosaic.ToSampleY(origin.y + (j + 0.5) * step);
      float sum = 0.0f;
      for (uint32_t ty = 0; ty < taps; ++ty)
        for (uint32_t tx = 0; tx < taps; ++tx)
          sum += mosaic.GetHeight(x + ((tx + 0.5) / taps - 0.5) * samplesInStep,
                                  y + ((ty + 0.5) / taps - 0.5) * samplesInStep);

      float height = sum / static_cast<float>(taps * taps) * m_metresInUnit;
      float const weight = mosaic.GetWeight(x, y);
      size_t const index = static_cast<size_t>(j) * side + i;
      if (weight < 1.0f)
        height = height * weight + (coarser.empty() ? 0.0f : coarser[index] * (1.0f - weight));
      heights[index] = height;
    }
  }
}

void TerrainPack::Sample(m2::PointD const & origin, double step, uint32_t side, std::vector<float> & heights)
{
  ASSERT_GREATER(step, 0.0, ());
  ASSERT_GREATER(side, 0, ());
  // The coarsest level that is not coarser than the cells, or the finest one for cells smaller than its samples.
  size_t levelIndex = 0;
  for (size_t i = 0; i < m_levels.size(); ++i)
  {
    double const sampleSize = 1.0 / (kTileSide * WorldToTiles(m_levels[i].m_zoom));
    if (sampleSize <= step * 1.01)
      levelIndex = i;
  }

  std::lock_guard<std::mutex> lock(m_mutex);
  SampleLevel(levelIndex, origin, step, side, heights);
}

double TerrainPack::GetHeight(m2::PointD const & pt)
{
  double const sampleSize = 1.0 / (kTileSide * WorldToTiles(m_levels.front().m_zoom));
  std::vector<float> heights;
  std::lock_guard<std::mutex> lock(m_mutex);
  // A cell of nearly no size is a point, and the bilinear filter does the rest.
  double const step = sampleSize * 1e-3;
  SampleLevel(0, pt - m2::PointD(step, step) * 0.5, step, 1, heights);
  return heights[0];
}
}  // namespace df
