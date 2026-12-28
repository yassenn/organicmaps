#include "testing/testing.hpp"

#include "map/road_closure.hpp"

#include "indexer/feature_decl.hpp"

#include "geometry/mercator.hpp"

#include "base/exception.hpp"

#include <algorithm>
#include <string>
#include <utility>
#include <vector>

namespace road_closure_tests
{
using road_closure::ClosedSegment;
using road_closure::Closure;
using road_closure::Road;

using Metres = std::vector<std::pair<double, double>>;  // North and east of a fixed place.
using Segments = std::vector<std::pair<uint32_t, uint16_t>>;  // Roads in the order of adding, and segments.

FeatureID Id(size_t index) { return {MwmSet::MwmId(), static_cast<uint32_t>(index)}; }

Segments ToSegments(std::vector<ClosedSegment> const & closed)
{
  Segments res;
  for (auto const & [id, segment] : closed)
    res.emplace_back(id.m_index, segment);
  return res;
}

ms::LatLon Place(double north, double east) { return {40.0 + north / 111132.0, -4.0 + east / (111320.0 * 0.7660444)}; }

enum Kind { TwoWay, OneWay, Roundabout };

struct Map
{
  void Add(std::string const & ref, Metres const & points, Kind kind = TwoWay)
  {
    Road road;
    road.m_id = Id(m_roads.size());
    road.m_ref = ref;
    road.m_isOneWay = kind != TwoWay;
    road.m_isRoundabout = kind == Roundabout;
    for (auto const & [north, east] : points)
      road.m_points.push_back(mercator::FromLatLon(Place(north, east)));
    m_roads.push_back(std::move(road));
  }

  Segments Find(ms::LatLon const & from, ms::LatLon const & to, std::string const & number, bool isBothWays = false) const
  {
    // Every road, however far: the search must look at the distance itself.
    return ToSegments(road_closure::FindClosedSegments({from, to, number, isBothWays},
                                                       [this](m2::PointD const &, double) { return m_roads; }));
  }

  std::vector<Road> m_roads;
};

UNIT_TEST(RoadClosure_FollowsTheBendsOfTheRoad)
{
  Map map;
  map.Add("N-340", {{0, 0}, {500, 0}, {800, 700}, {1200, 900}});
  map.Add("N-340", {{1200, 900}, {1600, 300}, {2000, 0}, {3000, 0}});
  map.Add("", {{800, 0}, {800, 700}, {800, 1500}});        // a side road that joins in the middle
  map.Add("CM-10", {{1000, -500}, {1000, 0}, {1000, 90}});  // on the straight line between the ends
  // Reported 10 m beside the road, from the first segment to the last but one.
  Segments const expected = {{0, 0}, {0, 1}, {0, 2}, {1, 0}, {1, 1}};
  TEST_EQUAL(map.Find(Place(200, 10), Place(1900, 65), "N-340"), expected, ());
  // Drawn the other way round.
  TEST_EQUAL(map.Find(Place(1900, 65), Place(200, 10), "N-340"), expected, ());
}

UNIT_TEST(RoadClosure_LeavesTheOpenCarriagewayOpen)
{
  Map map;
  map.Add("A-7;E-15", {{0, 10}, {1000, 60}, {2000, 10}}, OneWay);   // north
  map.Add("A-7;E-15", {{2000, 0}, {1000, 50}, {0, 0}}, OneWay);     // south
  map.Add("A-7", {{2000, 10}, {4000, 10}}, OneWay);
  map.Add("A-7", {{4000, 0}, {2000, 0}}, OneWay);
  // The reported ends are nearer to the southbound side.
  TEST_EQUAL(map.Find(Place(300, 0), Place(3000, 0), "A-7"), (Segments{{0, 0}, {0, 1}, {2, 0}}), ());
  TEST_EQUAL(map.Find(Place(3000, 10), Place(300, 10), "A-7"), (Segments{{1, 0}, {1, 1}, {3, 0}}), ());
  TEST_EQUAL(map.Find(Place(300, 0), Place(3000, 0), "A-7", true /* isBothWays */),
             (Segments{{0, 0}, {0, 1}, {1, 0}, {1, 1}, {2, 0}, {3, 0}}), ());
}

UNIT_TEST(RoadClosure_WithinOneSegment)
{
  Map map;
  map.Add("A-7", {{0, 10}, {1000, 10}}, OneWay);
  map.Add("A-7", {{1000, 0}, {0, 0}}, OneWay);
  TEST_EQUAL(map.Find(Place(200, 5), Place(700, 5), "A-7"), (Segments{{0, 0}}), ());
  TEST_EQUAL(map.Find(Place(700, 5), Place(200, 5), "A-7"), (Segments{{1, 0}}), ());
}

UNIT_TEST(RoadClosure_PassesARoundaboutButLeavesItOpen)
{
  Map map;
  map.Add("N-1", {{0, 0}, {970, 0}});
  map.Add("", {{970, 0}, {1000, 30}, {1030, 0}, {1000, -30}, {970, 0}}, Roundabout);
  map.Add("N-1", {{1030, 0}, {2000, 0}});
  map.Add("N-9", {{1000, 30}, {1000, 900}});
  TEST_EQUAL(map.Find(Place(100, 0), Place(1900, 0), "N-1"), (Segments{{0, 0}, {2, 0}}), ());
  TEST_EQUAL(map.Find(Place(1900, 0), Place(100, 0), "N-1"), (Segments{{0, 0}, {2, 0}}), ());
}

UNIT_TEST(RoadClosure_DoesNotTurnRoundAtARoundabout)
{
  Map map;
  map.Add("N-1", {{0, 50}, {970, 0}}, OneWay);
  map.Add("", {{970, 0}, {1000, 30}, {1030, 0}, {1000, -30}, {970, 0}}, Roundabout);
  map.Add("N-1", {{970, 0}, {900, -20}, {0, -20}}, OneWay);
  // Beside the way back only: that carriageway is not closed from here to there.
  TEST(map.Find(Place(100, 45), Place(400, -30), "N-1").empty(), ());
}

UNIT_TEST(RoadClosure_ClosesBothCopiesAtTheBorderOfTwoMaps)
{
  Map map;
  map.Add("N-1", {{0, 0}, {1000, 0}});
  map.Add("N-1", {{1000, 0}, {1500, 0}, {2000, 0}});
  map.Add("N-1", {{1000, 0.2}, {1500, 0.2}, {2000, 0.2}});  // the other map's copy
  map.Add("N-1", {{2000, 0.2}, {3000, 0}});
  TEST_EQUAL(map.Find(Place(100, 0), Place(2900, 0), "N-1"),
             (Segments{{0, 0}, {1, 0}, {1, 1}, {2, 0}, {2, 1}, {3, 0}}), ());
}

UNIT_TEST(RoadClosure_NothingWithoutAWayOnThatRoad)
{
  Map map;
  map.Add("N-1", {{0, 0}, {1000, 0}});
  map.Add("", {{1000, 0}, {1100, 0}});  // the number is missing here
  map.Add("N-1", {{1100, 0}, {2000, 0}});
  TEST(map.Find(Place(100, 0), Place(1900, 0), "N-1").empty(), ());
  TEST(map.Find(Place(100, 0), Place(900, 0), "N-2").empty(), ());
  TEST(map.Find(Place(100, 0), Place(900, 0), "").empty(), ());
  TEST(map.Find(Place(100, 0), Place(900, 0), "E-5").empty(), ());
  TEST(map.Find(Place(100, 60), Place(900, 60), "N-1").empty(), ());  // too far from the road
  TEST(map.Find(Place(100, 0), Place(100, 0), "N-1").empty(), ());    // a place, not a stretch
  TEST_EQUAL(map.Find(Place(100, 0), Place(900, 0), "N1"), (Segments{{0, 0}}), ());
}

UNIT_TEST(RoadClosure_NoLongWayRound)
{
  // The road comes back 200 m farther on, 8 km later: not the stretch between the two places.
  Map map;
  map.Add("N-1", {{0, 0}, {0, 4000}, {200, 4000}, {200, 0}});
  TEST(map.Find(Place(0, 5), Place(200, 5), "N-1").empty(), ());
}

UNIT_TEST(RoadClosure_EachIsReadOnceWhileTheMapsAreTheSame)
{
  Map map;
  map.Add("N-1", {{0, 0}, {500, 0}, {1000, 0}});
  map.Add("", {{500, -500}, {500, 500}});
  size_t reads = 0;
  road_closure::Finder finder([&](m2::PointD const &, double)
  {
    ++reads;
    return map.m_roads;
  });

  Closure const stretch{Place(100, 0), Place(900, 0), "N-1"};
  Closure const place{Place(499, 100), Place(499, 100), ""};
  Closure const nowhere{Place(5000, 0), Place(5000, 0), ""};
  Segments const expected = {{0, 0}, {0, 1}, {1, 0}};
  TEST_EQUAL(ToSegments(finder.Find({stretch, place, nowhere}, 1)), expected, ());
  auto const first = reads;
  TEST_GREATER(first, 0, ());
  TEST_EQUAL(ToSegments(finder.Find({stretch, place, nowhere}, 1)), expected, ());
  TEST_EQUAL(reads, first, ());

  // One more is read alone, and one that is over is forgotten.
  Closure const other{Place(200, 0), Place(200, 0), ""};
  TEST_EQUAL(ToSegments(finder.Find({stretch, other}, 1)), (Segments{{0, 0}, {0, 1}, {0, 0}}), ());
  TEST_EQUAL(reads, first + 1, ());

  // Another map was added.
  finder.Find({stretch, other}, 2);
  TEST_GREATER(reads, first + 1, ());
}

UNIT_TEST(RoadClosure_AStretchThatCannotBeFollowedIsClosedAtItsEnds)
{
  Map map;
  map.Add("N-1", {{0, 0}, {500, 0}, {1000, 0}});
  road_closure::Finder finder([&](m2::PointD const &, double) { return map.m_roads; });
  TEST_EQUAL(ToSegments(finder.Find({{Place(100, 0), Place(900, 0), ""}}, 1)), (Segments{{0, 0}, {0, 1}}), ());
}

UNIT_TEST(RoadClosure_AFailedReadIsTriedAgain)
{
  Map map;
  map.Add("N-1", {{0, 0}, {1000, 0}});
  bool isBroken = true;
  road_closure::Finder finder([&](m2::PointD const &, double)
  {
    if (isBroken)
      MYTHROW(RootException, ("no map"));
    return map.m_roads;
  });
  std::vector<Closure> const closures = {{Place(100, 0), Place(900, 0), "N-1"}};
  TEST(finder.Find(closures, 1).empty(), ());
  isBroken = false;
  TEST_EQUAL(ToSegments(finder.Find(closures, 1)), (Segments{{0, 0}}), ());
}

UNIT_TEST(RoadClosure_OrderOfClosures)
{
  Closure const a{Place(0, 0), Place(1, 0), "N-1"};
  Closure const b{Place(0, 0), Place(1, 0), "N-2"};
  Closure const c{Place(0, 0), Place(1, 0), "N-1", true};
  TEST(a < b && !(b < a), ());
  TEST(a < c && !(c < a), ());
  TEST(!(a < a), ());
}
}  // namespace road_closure_tests
