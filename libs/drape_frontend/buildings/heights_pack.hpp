#pragma once

#include "drape_frontend/buildings/cells_file.hpp"

#include "geometry/rect2d.hpp"

#include <array>
#include <cstdint>
#include <memory>
#include <optional>
#include <string>
#include <vector>

namespace df
{
/// The optional file of estimated numbers of storeys, for the buildings whose height the maps do not know. Made by
/// tools/python/buildings/build_heights_pack.py, which describes the layout. Thread safe.
class HeightsPack
{
public:
  static std::string const kFileName;

  /// @return nullptr when it is not such a file.
  static std::unique_ptr<HeightsPack> Open(std::unique_ptr<Reader> reader);
  /// The file of the app, opened by the first call. nullptr without it.
  static HeightsPack * GetDefault();

  /// @param box The bounding box of a building in mercator.
  std::optional<int> GetStoreys(m2::RectD const & box);

private:
  /// The buildings are in squares, for a fast search.
  static int constexpr kSquaresInRow = 32;

  struct Building
  {
    uint16_t m_x = 0;
    uint16_t m_y = 0;
    // Half of the bounding box.
    uint16_t m_halfX = 0;
    uint16_t m_halfY = 0;
    uint8_t m_storeys = 0;
  };

  struct Cell
  {
    std::vector<Building> m_buildings;
    // Where the buildings of each square begin, and the end of the last one.
    std::array<uint32_t, kSquaresInRow * kSquaresInRow + 1> m_squares{};
  };

  Cell Decode(std::string const & bytes) const;

  std::unique_ptr<CellsFile> m_file;
  CellsCache<Cell> m_cache;
};
}  // namespace df
