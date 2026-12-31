#pragma once

#include "drape_frontend/buildings/cells_file.hpp"

#include "geometry/point2d.hpp"
#include "geometry/rect2d.hpp"

#include <cstdint>
#include <functional>
#include <memory>
#include <string>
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
  /// The file of the app, opened by the first call. nullptr without it.
  static OutlinesPack * GetDefault();

  /// The outlines whose centre is in |rect|, without its right and top sides: each is in one of the tiles side by side.
  void ForEach(m2::RectD const & rect, std::function<void(Outline const &)> const & fn);

private:
  using Outlines = std::vector<Outline>;

  Outlines Decode(std::string const & bytes, uint32_t x, uint32_t y) const;

  std::unique_ptr<CellsFile> m_file;
  CellsCache<Outlines> m_cache;
};

/// Indices of the points of the triangles that fill a clockwise outline without self-intersections, clockwise too.
std::vector<uint32_t> TriangulateOutline(std::vector<m2::PointD> const & points);

/// Two or three storeys for a building of unknown height, one for a shed or a garage.
int GetDefaultStoreys(double areaM2, uint32_t hash);
}  // namespace df
