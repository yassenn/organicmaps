#pragma once

#include "coding/reader.hpp"

#include "geometry/point2d.hpp"
#include "geometry/rect2d.hpp"

#include <cstdint>
#include <functional>
#include <list>
#include <memory>
#include <mutex>
#include <string>
#include <unordered_map>
#include <vector>

namespace df
{
/// The file of building outlines that the maps do not have, made by tools/python/buildings/build_buildings_pack.py,
/// which describes the layout. Thread safe.
class OutlinesPack
{
public:
  static std::string const kFileName;

  struct Outline
  {
    /// Mercator points, clockwise: as the triangles of areas go.
    std::vector<m2::PointD> m_points;
    double m_areaM2 = 0.0;
    /// The same for the outline in every tile and zoom level.
    uint32_t m_hash = 0;
  };

  /// @return nullptr when it is not such a file.
  static std::unique_ptr<OutlinesPack> Open(std::unique_ptr<Reader> reader);
  /// The file from the writable folder or from the resources, opened by the first call. nullptr without it.
  static OutlinesPack * GetDefault();

  /// The outlines whose centre is in |rect|, without its right and top sides: each is in one of the tiles side by side.
  void ForEach(m2::RectD const & rect, std::function<void(Outline const &)> const & fn);

private:
  struct CellEntry
  {
    uint32_t m_offset = 0;
    uint32_t m_size = 0;
  };

  using Outlines = std::vector<Outline>;
  using OutlinesPtr = std::shared_ptr<Outlines const>;

  OutlinesPack() = default;

  static uint64_t MakeKey(uint32_t x, uint32_t y) { return (static_cast<uint64_t>(y) << 32) | x; }
  /// @return nullptr when there is nothing in the cell.
  OutlinesPtr GetCell(uint32_t x, uint32_t y);
  OutlinesPtr Decode(CellEntry const & entry, uint32_t x, uint32_t y) const;

  std::unique_ptr<Reader> m_reader;
  double m_cellSize = 0.0;
  uint32_t m_cellsInRow = 0;
  std::unordered_map<uint64_t, CellEntry> m_cells;

  mutable std::mutex m_readMutex;
  std::mutex m_mutex;  // Of the cache.
  // The last used first.
  std::list<std::pair<uint64_t, OutlinesPtr>> m_cache;
};

/// Indices of the points of the triangles that fill a clockwise outline without self-intersections, clockwise too.
std::vector<uint32_t> TriangulateOutline(std::vector<m2::PointD> const & points);

/// Two or three storeys for a building of unknown height, one for a shed or a garage.
int GetDefaultStoreys(double areaM2, uint32_t hash);
}  // namespace df
