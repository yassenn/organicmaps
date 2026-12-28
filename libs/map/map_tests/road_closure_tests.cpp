#include "testing/testing.hpp"

#include "map/road_closure.hpp"

#include "indexer/feature_decl.hpp"

#include "geometry/mercator.hpp"

#include "base/exception.hpp"

#include <chrono>
#include <set>
#include <string>
#include <thread>
#include <utility>
#include <vector>

namespace road_closure_tests
{
using road_closure::ClosedSegments;
using road_closure::Closure;
using road_closure::Direction;
using road_closure::Road;

using Metres = std::vector<std::pair<double, double>>;  // North and east of a fixed place.

FeatureID Id(size_t index) { return {MwmSet::MwmId(), static_cast<uint32_t>(index)}; }

// "0.1>" is the second segment of the road added first, closed for who drives in the order of its points.
std::string ToString(ClosedSegments const & closed)
{
  std::string res;
  for (auto const & [id, segment, isForward] : closed)
  {
    res += res.empty() ? "" : " ";
    res += std::to_string(id.m_index) + "." + std::to_string(segment) + (isForward ? ">" : "<");
  }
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

  std::string Find(ms::LatLon const & from, ms::LatLon const & to, std::string const & number,
                   Direction direction = Direction::OneWay) const
  {
    return ToString(road_closure::FindClosedSegments({from, to, number, direction}, Reader()));
  }

  // Every road, however far: the search must look at the distance itself.
  road_closure::RoadsAround Reader() const
  {
    return [this](m2::PointD const &, double) { return m_roads; };
  }

  std::vector<Road> m_roads;
};

UNIT_TEST(RoadClosure_FollowsTheBendsOfTheRoad)
{
  Map map;
  map.Add("N-340", {{0, 0}, {500, 0}, {800, 700}, {1200, 900}});
  map.Add("N-340", {{1200, 900}, {1600, 300}, {2000, 0}, {3000, 0}});
  map.Add("", {{800, 0}, {800, 700}, {800, 1500}});         // a side road that joins in the middle
  map.Add("CM-10", {{1000, -500}, {1000, 0}, {1000, 90}});  // on the straight line between the ends
  // Reported 10 m beside the road, from the first segment to the last but one.
  auto const from = Place(200, 10);
  auto const to = Place(1900, 65);
  TEST_EQUAL(map.Find(from, to, "N-340"), "0.0> 0.1> 0.2> 1.0> 1.1>", ());
  TEST_EQUAL(map.Find(to, from, "N-340"), "0.0< 0.1< 0.2< 1.0< 1.1<", ());
  std::string const both = "0.0< 0.0> 0.1< 0.1> 0.2< 0.2> 1.0< 1.0> 1.1< 1.1>";
  TEST_EQUAL(map.Find(from, to, "N-340", Direction::BothWays), both, ());
  // There is one carriageway only: that is the closed one.
  TEST_EQUAL(map.Find(from, to, "N-340", Direction::Unknown), both, ());
}

UNIT_TEST(RoadClosure_LeavesTheOpenCarriagewayOpen)
{
  Map map;
  map.Add("A-7;E-15", {{0, 10}, {1000, 60}, {2000, 10}}, OneWay);  // north
  map.Add("A-7;E-15", {{2000, 0}, {1000, 50}, {0, 0}}, OneWay);    // south
  map.Add("A-7", {{2000, 10}, {4000, 10}}, OneWay);
  map.Add("A-7", {{4000, 0}, {2000, 0}}, OneWay);
  // The reported ends are nearer to the southbound side.
  TEST_EQUAL(map.Find(Place(300, 0), Place(3000, 0), "A-7"), "0.0> 0.1> 2.0>", ());
  TEST_EQUAL(map.Find(Place(3000, 10), Place(300, 10), "A-7"), "1.0> 1.1> 3.0>", ());
  TEST_EQUAL(map.Find(Place(300, 0), Place(3000, 0), "A-7", Direction::BothWays),
             "0.0> 0.1> 1.0> 1.1> 2.0> 3.0>", ());
  // Which of the two is closed is not known: the nearest one, at the ends only.
  TEST_EQUAL(map.Find(Place(300, 0), Place(3000, 0), "A-7", Direction::Unknown), "1.1< 1.1> 3.0< 3.0>", ());
}

UNIT_TEST(RoadClosure_WithinOneSegment)
{
  Map map;
  map.Add("A-7", {{0, 10}, {1000, 10}}, OneWay);
  map.Add("A-7", {{1000, 0}, {0, 0}}, OneWay);
  map.Add("N-1", {{0, 500}, {1000, 500}});
  TEST_EQUAL(map.Find(Place(200, 5), Place(700, 5), "A-7"), "0.0>", ());
  TEST_EQUAL(map.Find(Place(700, 5), Place(200, 5), "A-7"), "1.0>", ());
  TEST_EQUAL(map.Find(Place(200, 505), Place(700, 505), "N-1"), "2.0>", ());
  TEST_EQUAL(map.Find(Place(700, 505), Place(200, 505), "N-1"), "2.0<", ());
}

UNIT_TEST(RoadClosure_LeavesTheRoadOpenUpToWhereItBegins)
{
  Map map;
  map.Add("N-1", {{0, 0}, {500, 0}, {1000, 300}, {1500, 300}});
  // Exactly at the bend, and beside it on its outer side, where both segments are as near.
  TEST_EQUAL(map.Find(Place(500, 0), Place(1000, 300), "N-1"), "0.1>", ());
  TEST_EQUAL(map.Find(Place(501, -9), Place(999, 309), "N-1"), "0.1>", ());
  TEST_EQUAL(map.Find(Place(999, 309), Place(501, -9), "N-1"), "0.1<", ());
  TEST_EQUAL(map.Find(Place(450, 0), Place(1050, 300), "N-1"), "0.0> 0.1> 0.2>", ());
}

UNIT_TEST(RoadClosure_PassesARoundaboutButLeavesItOpen)
{
  Map map;
  map.Add("N-1", {{0, 0}, {970, 0}});
  map.Add("", {{970, 0}, {1000, 30}, {1030, 0}, {1000, -30}, {970, 0}}, Roundabout);
  map.Add("N-1", {{1030, 0}, {2000, 0}});
  map.Add("N-9", {{1000, 30}, {1000, 900}});
  TEST_EQUAL(map.Find(Place(100, 0), Place(1900, 0), "N-1"), "0.0> 2.0>", ());
  TEST_EQUAL(map.Find(Place(1900, 0), Place(100, 0), "N-1"), "0.0< 2.0<", ());
}

UNIT_TEST(RoadClosure_DoesNotTurnRoundAtARoundabout)
{
  Map map;
  map.Add("N-1", {{0, 50}, {970, 0}}, OneWay);
  map.Add("", {{970, 0}, {1000, 30}, {1030, 0}, {1000, -30}, {970, 0}}, Roundabout);
  map.Add("N-1", {{970, 0}, {900, -20}, {0, -20}}, OneWay);
  // The second end is beside the way back, which is open: only the first end is closed.
  TEST_EQUAL(map.Find(Place(100, 45), Place(400, -90), "N-1"), "0.0>", ());
}

UNIT_TEST(RoadClosure_ClosesBothCopiesAtTheBorderOfTwoMaps)
{
  Map map;
  map.Add("N-1", {{0, 0}, {1000, 0}});
  map.Add("N-1", {{1000, 0}, {1500, 0}, {2000, 0}});
  map.Add("N-1", {{2000, 0.2}, {1500, 0.2}, {1000, 0.2}});  // the other map's copy, drawn the other way round
  map.Add("N-1", {{2000, 0.2}, {3000, 0}});
  TEST_EQUAL(map.Find(Place(100, 0), Place(2900, 0), "N-1"), "0.0> 1.0> 1.1> 2.0< 2.1< 3.0>", ());
}

UNIT_TEST(RoadClosure_ClosedAtTheEndsWithoutAWayOnThatRoad)
{
  Map map;
  map.Add("N-1", {{0, 0}, {1000, 0}});
  map.Add("", {{1000, 0}, {1100, 0}});  // the number is missing here
  map.Add("N-1", {{1100, 0}, {2000, 0}});
  map.Add("", {{100, -200}, {100, 6}, {100, 200}});  // crosses, and is nearer to the reported end
  auto const from = Place(100, 5);
  TEST_EQUAL(map.Find(from, Place(1900, 0), "N-1"), "0.0> 2.0>", ());
  TEST_EQUAL(map.Find(Place(1900, 0), from, "N-1"), "0.0< 2.0<", ());
  TEST_EQUAL(map.Find(from, Place(1900, 0), "N-1", Direction::BothWays), "0.0< 0.0> 2.0< 2.0>", ());
  TEST_EQUAL(map.Find(from, Place(1900, 0), "N1"), "0.0> 2.0>", ());
  // Nothing tells which road it is: the nearest.
  TEST_EQUAL(map.Find(Place(500, 5), Place(500, 5), "", Direction::Unknown), "0.0< 0.0>", ());
  TEST_EQUAL(map.Find(Place(500, 60), Place(500, 60), "", Direction::Unknown), "", ());
}

UNIT_TEST(RoadClosure_NoEndOnTheOpenCarriageway)
{
  // The closed carriageway is not in the map there.
  Map map;
  map.Add("A-7", {{2000, 0}, {0, 0}}, OneWay);
  TEST_EQUAL(map.Find(Place(100, 5), Place(1900, 5), "A-7"), "", ());
  TEST_EQUAL(map.Find(Place(1900, 5), Place(100, 5), "A-7"), "0.0>", ());
}

UNIT_TEST(RoadClosure_NoRoadWithAnotherNumberAtTheEnds)
{
  Map map;
  map.Add("CM-10", {{0, 10}, {1000, 10}});
  map.Add("", {{0, 30}, {1000, 30}});
  TEST_EQUAL(map.Find(Place(500, 0), Place(500, 0), "N-340", Direction::Unknown), "1.0< 1.0>", ());
  map.m_roads.pop_back();
  TEST_EQUAL(map.Find(Place(500, 0), Place(500, 0), "N-340", Direction::Unknown), "", ());
}

UNIT_TEST(RoadClosure_DirectionIsOpenWhereAnEndLiesAcross)
{
  // The road cannot be followed, and at its first end it runs west, a little back, before it turns north.
  Map map;
  map.Add("N-1", {{0, 0}, {-100, -500}});
  map.Add("N-1", {{3000, 0}, {4000, 0}});
  TEST_EQUAL(map.Find(Place(-50, -250), Place(3500, 0), "N-1"), "0.0< 0.0> 1.0>", ());
  map.m_roads[0].m_isOneWay = true;
  TEST_EQUAL(map.Find(Place(-50, -250), Place(3500, 0), "N-1"), "1.0>", ());
}

UNIT_TEST(RoadClosure_BothSidesOfAnEndThatLiesAcross)
{
  // A dual carriageway that cannot be followed, and runs across the line between the ends at the first.
  Map map;
  map.Add("A-7", {{0, 0}, {-100, -500}}, OneWay);
  map.Add("A-7", {{-100, -480}, {0, 20}}, OneWay);
  map.Add("A-7", {{3000, 0}, {4000, 0}});
  TEST_EQUAL(map.Find(Place(-50, -250), Place(3500, 0), "A-7", Direction::BothWays),
             "0.0< 0.0> 1.0> 2.0< 2.0>", ());
}

UNIT_TEST(RoadClosure_RemembersWhatTheRouteWasBuiltWith)
{
  using Blocks = std::set<int>;
  road_closure::RouteBlocks<Blocks> blocks;
  TEST(!blocks.OnRouteReady({1}, true), ());
  TEST_EQUAL(blocks.BuiltWith(), Blocks({1}), ());
  // Two more while the next one is built: it knows of neither.
  blocks.OnChangeWhileBuilding({1});
  blocks.OnChangeWhileBuilding({1, 2});
  TEST(blocks.OnRouteReady({1, 2, 3}, true), ());
  TEST_EQUAL(blocks.BuiltWith(), Blocks({1}), ());
  // Looked at once, and the one after that knows them all.
  TEST(!blocks.OnRouteReady({1, 2, 3}, true), ());
  TEST_EQUAL(blocks.BuiltWith(), Blocks({1, 2, 3}), ());
  // The old route stays when no other could be built.
  blocks.OnChangeWhileBuilding({1, 2, 3});
  TEST(blocks.OnRouteReady({4}, false), ());
  TEST_EQUAL(blocks.BuiltWith(), Blocks({1, 2, 3}), ());
}

UNIT_TEST(RoadClosure_FindsTheFartherCarriageway)
{
  Map map;
  map.Add("A-7", {{0, 60}, {2000, 60}}, OneWay);
  map.Add("A-7", {{2000, 0}, {0, 0}}, OneWay);
  TEST_EQUAL(map.Find(Place(100, 0), Place(1900, 0), "A-7", Direction::BothWays), "0.0> 1.0>", ());
}

UNIT_TEST(RoadClosure_APlaceOfADualCarriageway)
{
  Map map;
  map.Add("A-7", {{0, 20}, {2000, 20}}, OneWay);
  map.Add("A-7", {{2000, 0}, {0, 0}}, OneWay);
  TEST_EQUAL(map.Find(Place(500, 0), Place(500, 0), "A-7", Direction::BothWays), "0.0> 1.0< 1.0>", ());
  TEST_EQUAL(map.Find(Place(500, 0), Place(500, 0), "A-7", Direction::Unknown), "1.0< 1.0>", ());
}

UNIT_TEST(RoadClosure_NoLongWayRound)
{
  // The road comes back 200 m farther on, 8 km later: not the stretch between the two places.
  Map map;
  map.Add("N-1", {{0, 0}, {0, 2000}, {0, 4000}, {200, 4000}, {200, 2000}, {200, 0}});
  TEST_EQUAL(map.Find(Place(0, 25), Place(200, 25), "N-1", Direction::Unknown), "0.0< 0.0> 0.4< 0.4>", ());
}

UNIT_TEST(RoadClosure_EachIsReadOnceWhileTheMapsAreTheSame)
{
  using namespace std::chrono_literals;
  Map map;
  map.Add("N-1", {{0, 0}, {500, 0}, {1000, 0}});
  map.Add("", {{500, -500}, {500, 500}});
  size_t reads = 0;
  road_closure::Finder finder([&](m2::PointD const &, double)
  {
    ++reads;
    return map.m_roads;
  });

  Closure const stretch{Place(100, 0), Place(900, 0), "N-1", Direction::OneWay};
  Closure const place{Place(499, 100), Place(499, 100), "", Direction::Unknown};
  Closure const nowhere{Place(5000, 0), Place(5000, 0), "", Direction::Unknown};
  std::vector<Closure> const closures{stretch, place, nowhere};
  std::string const expected = "0.0> 0.1> 1.0< 1.0>";

  // Asking reads nothing: it is for the UI thread.
  TEST_EQUAL(ToString(finder.Get(closures)), "", ());
  TEST_EQUAL(reads, 0, ());

  // Without time one at a time, and what is found counts at once.
  TEST(!finder.Read(closures, 1, 0ms), ());
  TEST_EQUAL(ToString(finder.Get(closures)), "0.0> 0.1>", ());
  TEST(!finder.Read(closures, 1, 0ms), ());
  TEST(finder.Read(closures, 1, 0ms), ());
  TEST_EQUAL(ToString(finder.Get(closures)), expected, ());

  auto const first = reads;
  TEST_GREATER(first, 0, ());
  TEST(finder.Read(closures, 1, 1min), ());
  TEST_EQUAL(ToString(finder.Get(closures)), expected, ());
  TEST_EQUAL(reads, first, ());

  // One more is read alone, and one that is over does not count.
  Closure const other{Place(200, 0), Place(200, 0), "", Direction::Unknown};
  TEST(finder.Read({stretch, other}, 1, 1min), ());
  TEST_EQUAL(ToString(finder.Get({stretch, other})), "0.0< 0.0> 0.1>", ());
  TEST_EQUAL(reads, first + 1, ());

  // Another map was added: all are read again, and until then what was found stays.
  map.m_roads.pop_back();
  TEST(!finder.Read(closures, 2, 0ms), ());
  TEST_EQUAL(ToString(finder.Get(closures)), expected, ());
  TEST(finder.Read(closures, 2, 1min), ());
  TEST_EQUAL(ToString(finder.Get(closures)), "0.0> 0.1>", ());
}

UNIT_TEST(RoadClosure_AFailedReadIsTriedAgain)
{
  using namespace std::chrono_literals;
  Map map;
  map.Add("N-1", {{0, 0}, {1000, 0}});
  bool isBroken = true;
  size_t failures = 0;
  road_closure::Finder finder([&](m2::PointD const &, double)
  {
    if (isBroken)
    {
      ++failures;
      MYTHROW(RootException, ("no map"));
    }
    return map.m_roads;
  }, 200ms);
  std::vector<Closure> const closures = {{Place(100, 0), Place(900, 0), "N-1", Direction::OneWay},
                                         {Place(200, 0), Place(900, 0), "N-1", Direction::OneWay}};
  // Without time one at a time, and it comes to an end.
  TEST(!finder.Read(closures, 1, 0ms), ());
  TEST(finder.Read(closures, 1, 0ms), ());
  TEST(finder.Read(closures, 1, 0ms), ());
  TEST_EQUAL(ToString(finder.Get(closures)), "", ());
  TEST_EQUAL(failures, 2, ());
  isBroken = false;
  std::this_thread::sleep_for(250ms);
  TEST(finder.Read(closures, 1, 1min), ());
  TEST_EQUAL(ToString(finder.Get(closures)), "0.0>", ());
}
}  // namespace road_closure_tests
