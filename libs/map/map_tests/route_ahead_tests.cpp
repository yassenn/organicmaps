#include "testing/testing.hpp"

#include "map/route_ahead.hpp"

#include "geometry/mercator.hpp"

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

UNIT_TEST(RouteAhead_WholeSegmentsAroundTheCar)
{
  auto const points = Collect(100 /* behindM */, 100 /* aheadM */);
  TEST_EQUAL(points.size(), 4, ());
  TEST_ALMOST_EQUAL_ABS(points.front().m_point.m_lon, 1.0, 1e-9, ());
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
}  // namespace route_ahead_tests
