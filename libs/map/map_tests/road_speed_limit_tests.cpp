#include "testing/testing.hpp"

#include "map/road_speed_limit.hpp"

#include "geometry/mercator.hpp"

#include <string>
#include <utility>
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

// Metres north and east of a fixed place, as a mercator point.
m2::PointD At(double north, double east)
{
  return mercator::FromLatLon(40.0 + north / 111132.0, -4.0 + east / (111320.0 * 0.7660444));
}

using Metres = std::vector<std::pair<double, double>>;

road_speed_limit::NumberedRoad Numbered(std::string const & ref, Metres const & points, bool isUnsure = false)
{
  road_speed_limit::NumberedRoad road;
  for (auto const & [north, east] : points)
    road.m_points.push_back(At(north, east));
  road.m_ref = ref;
  road.m_isUnsure = isUnsure;
  return road;
}

// The road number for a driver at (north, east) metres.
std::string NumberAt(std::vector<road_speed_limit::NumberedRoad> const & roads, double north, double east,
                     double bearing)
{
  return road_speed_limit::SureRoadNumber(roads, At(north, east), bearing);
}

UNIT_TEST(RoadNumber_OnOneRoad)
{
  auto const n340 = Numbered("N-340", {{-1000, 0}, {1000, 0}});
  TEST_EQUAL(NumberAt({n340}, 0, 5, 0), "N-340", ());
  TEST_EQUAL(NumberAt({n340}, 0, -5, 182), "N-340", ());
  // Off the road, across it, direction not known, no road at all, a road without a number.
  TEST_EQUAL(NumberAt({n340}, 0, 24, 0), "", ());
  TEST_EQUAL(NumberAt({n340}, 0, 5, 90), "", ());
  TEST_EQUAL(NumberAt({n340}, 0, 5, -1), "", ());
  TEST_EQUAL(NumberAt({}, 0, 0, 0), "", ());
  TEST_EQUAL(NumberAt({Numbered("", {{-1000, 0}, {1000, 0}})}, 0, 0, 0), "", ());
  TEST_EQUAL(NumberAt({Numbered("E-15", {{-1000, 0}, {1000, 0}})}, 0, 0, 0), "", ());
}

UNIT_TEST(RoadNumber_ARoadAlongsideIsADoubt)
{
  auto const n340 = Numbered("N-340", {{-1000, 0}, {1000, 0}});
  // A service road, a motorway and the road's own other carriageway.
  TEST_EQUAL(NumberAt({n340, Numbered("", {{-1000, 18}, {1000, 18}})}, 0, 2, 0), "", ());
  TEST_EQUAL(NumberAt({n340, Numbered("AP-7", {{-1000, 25}, {1000, 25}})}, 0, 2, 0), "", ());
  TEST_EQUAL(NumberAt({n340, Numbered("N-340", {{1000, 12}, {-1000, 12}})}, 0, 2, 0), "N-340", ());
  // Farther than 30 m from the car they are other roads.
  TEST_EQUAL(NumberAt({n340, Numbered("AP-7", {{-1000, 40}, {1000, 40}})}, 0, 2, 0), "N-340", ());
  TEST_EQUAL(NumberAt({n340, Numbered("", {{-1000, 40}, {1000, 40}})}, 0, 2, 0), "N-340", ());
}

UNIT_TEST(RoadNumber_AtAJunctionAndAtABridge)
{
  auto const n340 = Numbered("N-340", {{-1000, 0}, {1000, 0}});
  auto const crossing = Numbered("CV-13", {{0, -1000}, {0, 1000}});
  // On the junction, or over or under the other road: in doubt. A street that crosses is none.
  for (double const north : {-25.0, 0.0, 25.0})
    TEST_EQUAL(NumberAt({n340, crossing}, north, 3, 0), "", (north));
  TEST_EQUAL(NumberAt({n340, crossing}, -40, 3, 0), "N-340", ());
  TEST_EQUAL(NumberAt({n340, Numbered("", {{0, -1000}, {0, 1000}})}, 0, 3, 0), "N-340", ());
}

UNIT_TEST(RoadNumber_SlipRoadRoundaboutBridge)
{
  auto const slip = Numbered("A-7", {{-500, 0}, {500, 0}}, true /* isUnsure */);
  TEST_EQUAL(NumberAt({slip}, 0, 3, 0), "", ());
  // Leaving the A-7 by it: in doubt from the start.
  auto const a7 = Numbered("A-7", {{-1000, -8}, {1000, -8}});
  TEST_EQUAL(NumberAt({a7, slip}, 0, 1, 0), "", ());
}

UNIT_TEST(RoadNumber_TwoNumbersOnOneRoad)
{
  auto const both = Numbered("A-7;E-15;N-340", {{-1000, 0}, {0, 0}});
  TEST_EQUAL(NumberAt({both}, -500, 3, 0), "A-7;E-15;N-340", ());
  // It goes on with one of them only, and then with another.
  TEST_EQUAL(NumberAt({both, Numbered("N 340", {{0, 0}, {1000, 0}})}, -10, 3, 0), "A-7;E-15;N-340", ());
  TEST_EQUAL(NumberAt({both, Numbered("E-15;N-332", {{0, 0}, {1000, 0}})}, -10, 3, 0), "", ());
}

UNIT_TEST(RoadNumber_PlainNumbers)
{
  using road_speed_limit::PlainNumbers;
  TEST_EQUAL(PlainNumbers(""), "", ());
  TEST_EQUAL(PlainNumbers("N-340"), "N-340", ());
  TEST_EQUAL(PlainNumbers("ES:A-road/A-62;e-road/E 80"), "A-62;E 80", ());
  TEST_EQUAL(PlainNumbers("N-340/A-7"), "N-340/A-7", ());
  TEST_EQUAL(PlainNumbers("N-VI/A-6;GL:AG-highway/AG-55"), "N-VI/A-6;AG-55", ());
  TEST_EQUAL(PlainNumbers("ma:national/N1/N6"), "N1/N6", ());
  TEST_EQUAL(PlainNumbers("ma:national/N1/N6;N1/ma:national/N6"), "N1/N6;N1/ma:national/N6", ());
  TEST_EQUAL(PlainNumbers("ES:CL:Básica/CL-517;;ES. N-road/"), "CL-517", ());
}

UNIT_TEST(RoadNumber_NumbersWithin)
{
  std::vector<road_speed_limit::NumberedRoad> const roads{
      Numbered("N-340", {{-1000, 0}, {0, 0}}), Numbered("N-340", {{0, 0}, {1000, 0}}),
      Numbered("CV-13", {{0, 0}, {0, 1000}}, true /* isUnsure */), Numbered("", {{0, 0}, {0, -1000}}),
      Numbered("AP-7", {{-1000, 150}, {1000, 150}})};
  TEST_EQUAL(road_speed_limit::NumbersWithin(roads, At(20, 20), 100.0), "CV-13;N-340", ());
  TEST_EQUAL(road_speed_limit::NumbersWithin(roads, At(5000, 0), 100.0), "", ());
}
}  // namespace road_speed_limit_tests
