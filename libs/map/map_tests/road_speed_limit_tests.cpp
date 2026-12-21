#include "testing/testing.hpp"

#include "map/road_speed_limit.hpp"

#include "geometry/mercator.hpp"

#include <vector>

namespace road_speed_limit_tests
{
using road_speed_limit::PickNearestRoad;
using road_speed_limit::Road;

// A road from (lat0, lon0) to (lat1, lon1), as two mercator points.
Road MakeRoad(double lat0, double lon0, double lat1, double lon1)
{
  return Road{{mercator::FromLatLon(lat0, lon0), mercator::FromLatLon(lat1, lon1)}};
}

UNIT_TEST(RoadSpeedLimit_PicksTheNearerOfTwoParallelRoads)
{
  // Two north-south roads ~8 m and ~25 m east of the driver.
  std::vector<Road> const roads{MakeRoad(41.0, 2.0003, 41.01, 2.0003), MakeRoad(41.0, 2.0001, 41.01, 2.0001)};
  auto const match = PickNearestRoad(roads, mercator::FromLatLon(41.005, 2.0), 0.0 /* north */, 40.0);
  TEST(match, ());
  TEST_EQUAL(match->m_index, 1, ());
  TEST_LESS(match->m_distanceM, 10.0, ());
}

UNIT_TEST(RoadSpeedLimit_DirectionFollowsTheBearing)
{
  std::vector<Road> const roads{MakeRoad(41.0, 2.0, 41.01, 2.0)};  // drawn south to north
  auto const pt = mercator::FromLatLon(41.005, 2.00005);
  TEST(PickNearestRoad(roads, pt, 10.0, 40.0)->m_forward, ());
  TEST(!PickNearestRoad(roads, pt, 185.0, 40.0)->m_forward, ());
  // Unknown bearing (no GPS course): forward.
  TEST(PickNearestRoad(roads, pt, -1.0, 40.0)->m_forward, ());
}

UNIT_TEST(RoadSpeedLimit_NothingWhenNoRoadIsClose)
{
  std::vector<Road> const roads{MakeRoad(41.0, 2.001, 41.01, 2.001)};  // ~84 m away
  TEST(!PickNearestRoad(roads, mercator::FromLatLon(41.005, 2.0), 0.0, 40.0), ());
  TEST(!PickNearestRoad({}, mercator::FromLatLon(41.005, 2.0), 0.0, 40.0), ());
}

UNIT_TEST(RoadSpeedLimit_AtACrossingPrefersTheRoadAlongTheTravel)
{
  // Driving north on a road ~6 m away, just next to an east-west road ~3 m away.
  std::vector<Road> const roads{MakeRoad(41.00503, 1.99, 41.00503, 2.01), MakeRoad(41.0, 2.00007, 41.01, 2.00007)};
  auto const match = PickNearestRoad(roads, mercator::FromLatLon(41.005, 2.0), 2.0, 40.0);
  TEST(match, ());
  TEST_EQUAL(match->m_index, 1, ());
}
UNIT_TEST(RoadSpeedLimit_ReportsTheNearestSegmentOfTheRoad)
{
  // One road with three ~111 m segments going north: a closure reported next to the middle one.
  Road const road{{mercator::FromLatLon(41.0, 2.0), mercator::FromLatLon(41.001, 2.0),
                   mercator::FromLatLon(41.002, 2.0), mercator::FromLatLon(41.003, 2.0)}};
  auto const match = PickNearestRoad({road}, mercator::FromLatLon(41.0015, 2.00005), -1.0, 25.0);
  TEST(match, ());
  TEST_EQUAL(match->m_segmentIdx, 1, ());
}
}  // namespace road_speed_limit_tests
