#pragma once

#include "coding/reader.hpp"

#include "geometry/point2d.hpp"

#include <cstdint>
#include <list>
#include <memory>
#include <mutex>
#include <string>
#include <unordered_map>
#include <vector>

namespace df
{
/// The file of ground heights, made by tools/python/terrain/build_terrain_pack.py, which describes the layout:
/// levels of tiles in the Web Mercator tiling, finest first. Where a level has no tile, the next coarser one is
/// taken, with a smooth change between them. Thread safe.
class TerrainPack
{
public:
  static std::string const kFileName;
  static uint32_t constexpr kTileSide = 256;

  /// @return nullptr when it is not such a file.
  static std::unique_ptr<TerrainPack> Open(std::unique_ptr<Reader> reader);
  /// The file from the writable folder or from the resources, nullptr without it.
  static std::unique_ptr<TerrainPack> OpenDefault();

  /// Heights above the sea in metres at the mercator points origin + (i + 0.5, j + 0.5) * step, 0 <= i, j < side,
  /// row by row from j = 0. A height is the mean of the ground in its step x step cell.
  void Sample(m2::PointD const & origin, double step, uint32_t side, std::vector<float> & heights);

  /// Height above the sea in metres at the mercator point, from the finest level there.
  double GetHeight(m2::PointD const & pt);

  size_t GetLevelsCount() const { return m_levels.size(); }

private:
  struct TileEntry
  {
    uint64_t m_offset = 0;
    uint32_t m_size = 0;
  };

  struct Level
  {
    uint32_t m_zoom = 0;
    std::unordered_map<uint64_t, TileEntry> m_tiles;
  };

  using Tile = std::vector<int16_t>;
  // nullptr is a tile of sea.
  using TilePtr = std::shared_ptr<Tile const>;

  struct CachedTile
  {
    TilePtr m_tile;
    std::list<uint64_t>::iterator m_usage;
  };

  class Mosaic;

  TerrainPack() = default;

  static uint64_t MakeKey(uint32_t x, uint32_t y) { return (static_cast<uint64_t>(y) << 32) | x; }
  bool HasTile(Level const & level, int64_t x, int64_t y) const;
  /// @return false when the level has no such tile.
  bool GetTile(size_t levelIndex, int64_t x, int64_t y, TilePtr & tile);
  TilePtr Decode(TileEntry const & entry) const;

  void SampleLevel(size_t levelIndex, m2::PointD const & origin, double step, uint32_t side,
                   std::vector<float> & heights);

  std::unique_ptr<Reader> m_reader;
  float m_metresInUnit = 1.0f;
  std::vector<Level> m_levels;

  std::mutex m_mutex;
  std::unordered_map<uint64_t, CachedTile> m_cache;
  std::list<uint64_t> m_usage;
};
}  // namespace df
