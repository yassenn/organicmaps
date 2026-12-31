#pragma once

#include "drape_frontend/buildings/cells_file.hpp"

#include "geometry/point2d.hpp"

#include <array>
#include <cstdint>
#include <memory>
#include <optional>
#include <string>
#include <vector>

class FeatureType;

/// Numbers of lanes as tagged in OpenStreetMap. Empty is unknown, there are no guesses.
struct RoadLanes
{
  /// On a one-way road these are the lanes forward.
  std::optional<uint8_t> m_total;
  /// Along the points of the feature, and against them.
  std::optional<uint8_t> m_forward;
  std::optional<uint8_t> m_backward;
  /// In the middle, for turns from both directions.
  std::optional<uint8_t> m_bothWays;

  bool IsUnknown() const { return !m_total && !m_forward && !m_backward && !m_bothWays; }
  bool operator==(RoadLanes const &) const = default;
};

std::string DebugPrint(RoadLanes const & lanes);

/// The optional file of lanes, made by tools/python/lanes. It holds points on the roads, because the maps don't have
/// the ids of OpenStreetMap, so it suits maps of any version. Thread safe.
class RoadLanesPack
{
public:
  static std::string const kFileName;

  /// @return nullptr when it is not such a file.
  static std::unique_ptr<RoadLanesPack> Open(std::unique_ptr<Reader> reader);
  /// The file of the app, nullptr without it.
  static RoadLanesPack * GetDefault();

  /// @param road     Points of the road in mercator.
  /// @param highway  Second part of the type: "primary", "motorway_link", ...
  /// @param at       Where on the road.
  RoadLanes Get(std::vector<m2::PointD> const & road, std::string const & highway, m2::PointD const & at);

private:
  struct Point
  {
    uint16_t m_x = 0;
    uint16_t m_y = 0;
    uint8_t m_direction = 0;
    uint8_t m_class = 0;
    std::array<uint8_t, 4> m_lanes = {};
  };
  // Sorted by row and x.
  using Cell = std::vector<Point>;

  static Cell Decode(std::string const & bytes);

  std::unique_ptr<df::CellsFile> m_file;
  df::CellsCache<Cell> m_cache;
};

/// @return the lanes of the road at the place, unknown when |ft| is not a road or there is no file.
RoadLanes GetRoadLanes(FeatureType & ft, m2::PointD const & at);
