#include "testing/testing.hpp"

#include "map/route_ahead.hpp"

#include "geometry/mercator.hpp"

#include <utility>
#include <vector>

namespace route_ahead_tests
{
// Five segments of 100 m, the car is 50 m into the third one. The fourth one is in a tunnel.
std::vector<m2::PointD> const kPoints = {{0, 0}, {1, 0}, {2, 0}, {3, 0}, {4, 0}, {5, 0}};
std::vector<double> const kDistancesM = {100, 200, 300, 400, 500};

std::vector<route_ahead::Point> Collect(double behindM, double aheadM, size_t current = 2, double currentM = 250,
                                        size_t end = 5)
{
  return route_ahead::Collect(kPoints, kDistancesM, end, current, currentM, behindM, aheadM,
                              [](size_t i) { return i == 3; });
}

UNIT_TEST(RouteAhead_AroundTheCar)
{
  auto const points = Collect(100 /* behindM */, 100 /* aheadM */);
  TEST_EQUAL(points.size(), 4, ());
  TEST_ALMOST_EQUAL_ABS(points.front().m_point.m_lon, 1.5, 1e-9, ());
  TEST_ALMOST_EQUAL_ABS(points.back().m_point.m_lon, 4.0, 1e-9, ());
  TEST(!points[0].m_isTunnel, ());
  TEST(!points[1].m_isTunnel, ());
  TEST(points[2].m_isTunnel, ());
  TEST(!points[3].m_isTunnel, ());
}

UNIT_TEST(RouteAhead_EndsOfTheRoute)
{
  TEST_EQUAL(Collect(10000, 10000).size(), kPoints.size(), ());
  TEST_EQUAL(Collect(10000, 10000, 4, 500).size(), kPoints.size(), ());
  TEST_EQUAL(Collect(0, 0, 0, 0).size(), 2, ());
  TEST(Collect(100, 100, 5, 500).empty(), ());
  // The next stop is after the third segment.
  TEST_ALMOST_EQUAL_ABS(Collect(0, 10000, 2, 250, 3).back().m_point.m_lon, 3.0, 1e-9, ());
  TEST(route_ahead::Collect({}, {}, 0, 0, 0, 100, 100, [](size_t) { return true; }).empty(), ());
}

UNIT_TEST(RouteAhead_SegmentsToAvoid)
{
  using Range = std::pair<size_t, size_t>;
  auto const avoid = [](double currentM, double gapM, double lengthM, size_t end = 5)
  { return route_ahead::SegmentsToAvoid(kDistancesM, end, currentM, gapM, lengthM); };

  // The car is at 50 m; the room to turn off ends at 150 m, in the second segment.
  TEST_EQUAL(avoid(50, 100, 100), Range(2, 3), ());
  TEST_EQUAL(avoid(50, 100, 10000), Range(2, 5), ());
  // A short stretch is one segment at least, unless none begins there.
  TEST_EQUAL(avoid(50, 100, 60), Range(2, 3), ());
  // At a joint the next segment is the first.
  TEST_EQUAL(avoid(100, 100, 100), Range(2, 3), ());
  // Nothing begins behind the gap.
  Range const none = avoid(450, 100, 1000);
  TEST_EQUAL(none.first, none.second, ());
  Range const past = avoid(500, 0, 1000);
  TEST_EQUAL(past.first, past.second, ());
  Range const empty = route_ahead::SegmentsToAvoid({}, 0, 0, 100, 1000);
  TEST_EQUAL(empty.first, empty.second, ());
}
}  // namespace route_ahead_tests
