#pragma once

#include "routing/segment.hpp"
#include "routing/truck/truck_area.hpp"
#include "routing/truck/truck_limit.hpp"

#include "geometry/latlon.hpp"

#include <cstdint>
#include <functional>
#include <optional>
#include <set>
#include <string>
#include <unordered_map>
#include <utility>
#include <vector>

#include "3party/skarupke/bytell_hash_map.hpp"

namespace routing
{
class RoadGeometry;
}  // namespace routing

namespace routing::truck
{
/// Knows which road segments a truck may not pass. The limits come without road ids, as lines of OpenStreetMap
/// points, so a road has a limit only where the two lines coincide within a rounding error and point the same way: a
/// road above, below or beside it does not. The rules are those of TruckRoute.kt in the Android app, which warns about
/// the limits on the final route; here they are applied to one road at a time.
/// Not thread safe: belongs to one router.
class RoadLimits
{
public:
  /// \returns bytes of the area's file or nullopt if there is none.
  using AreaLoader = std::function<std::optional<std::string>(std::string const & areaName)>;
  /// \returns road numbers of the segment's road ("A-7;E-15"). Asked only for roads which have a limit by their lines.
  using RoadNumbersGetter = std::function<std::string(Segment const &)>;

  RoadLimits(Profile const & profile, AreaLoader areaLoader, RoadNumbersGetter roadNumbersGetter);

  /// Reads the files which come with the app.
  static std::optional<std::string> LoadAreaFromResources(std::string const & areaName);

  Profile const & GetProfile() const { return m_profile; }

  /// What stops the truck on a segment is a mask with a bit for every kind of limit: a low bridge on a narrow road is
  /// one more reason not to go there.
  static constexpr uint8_t GetStop(LimitKind kind) { return static_cast<uint8_t>(1U << static_cast<uint8_t>(kind)); }
  /// The truck does not fit there. Others are limits it may not break.
  static bool IsTooBig(uint8_t stops)
  {
    return (stops & (GetStop(LimitKind::Height) | GetStop(LimitKind::Width))) != 0;
  }

  /// |destinations| are the points of the nearest roads to the finish and to the stops ahead. Limits which let trucks
  /// with a destination there pass do not stop the truck around a destination that is on such a road. Call it after
  /// ClearRoads().
  void SetDestinations(std::vector<ms::LatLon> const & destinations);

  /// |getRoad()| returns the geometry of the road with |segment|, it is asked for once per road.
  template <class GetRoadFn>
  uint8_t GetStops(Segment const & segment, GetRoadFn && getRoad)
  {
    uint64_t const key = (static_cast<uint64_t>(segment.GetMwmId()) << 32) | segment.GetFeatureId();
    auto it = m_roads.find(key);
    if (it == m_roads.end())
      it = m_roads.emplace(key, FindRoad(segment, getRoad())).first;
    return it->second == 0 ? 0 : GetStopsOfRoad(it->second - 1, segment);
  }

  /// Forgets the roads (their ids may mean other roads after a map update), but not the limits.
  void ClearRoads();

private:
  // Two masks for every segment of a road: if driven forward, backward.
  using Flags = std::vector<uint8_t>;

  uint8_t GetStopsOfRoad(uint32_t index, Segment const & segment) const;
  uint32_t FindRoad(Segment const & segment, RoadGeometry const & road);
  void LoadArea(ms::LatLon const & point);
  bool IsOnDestinationRoad(ms::LatLon const & point);
  bool IsNearDestination(RoadGeometry const & road, uint32_t segmentIdx) const;
  void CollectNear(RoadGeometry const & road, std::vector<uint32_t> & near);

  Profile const m_profile;
  AreaLoader const m_areaLoader;
  RoadNumbersGetter const m_roadNumbersGetter;

  std::set<std::pair<int, int>> m_loadedAreas;
  std::pair<int, int> m_lastArea;
  std::vector<Stretch> m_stretches;
  std::unordered_map<uint64_t, std::vector<uint32_t>> m_grid;

  // By mwm and feature. 0 if there are no limits, else index in |m_flags| + 1.
  ska::bytell_hash_map<uint64_t, uint32_t> m_roads;
  std::vector<Flags> m_flags;
  std::vector<ms::LatLon> m_destinations;
};

/// The digits of each road number: "N-340", "N340" and "ES:N/340" are written by different hands.
std::set<std::string> GetRoadNumberDigits(std::string const & roadNumbers);
}  // namespace routing::truck
