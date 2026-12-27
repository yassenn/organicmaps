#include "testing/testing.hpp"

#include "routing/route.hpp"
#include "routing/route_heights.hpp"
#include "routing/routing_helpers.hpp"

#include "routing/routing_tests/tools.hpp"

#include "platform/location.hpp"

#include "geometry/mercator.hpp"

#include <algorithm>
#include <cmath>
#include <functional>
#include <limits>
#include <optional>
#include <vector>

namespace route_heights_tests
{
using namespace routing;

using Height = RouteHeights::Height;

struct TestRoad
{
  /// Whole meters, as in the maps.
  TestRoad(double lengthM, double stepM, std::function<double(double)> const & height)
  {
    for (double d = 0.0; d < lengthM + stepM / 2; d += stepM)
    {
      m_distancesM.push_back(d);
      m_heights.push_back(std::round(height(d)));
    }
    m_isAboveGround.assign(m_heights.size() - 1, false);
  }

  void ForEachPoint(double fromM, double toM, std::function<void(size_t)> const & fn) const
  {
    for (size_t i = 0; i < m_distancesM.size(); ++i)
      if (m_distancesM[i] >= fromM && m_distancesM[i] <= toM)
        fn(i);
  }

  void Forget(double fromM, double toM)
  {
    ForEachPoint(fromM, toM, [this](size_t i) { m_heights[i].reset(); });
  }

  RouteHeights Get() const { return RouteHeights(m_distancesM, m_heights, m_isAboveGround); }

  std::vector<double> m_distancesM;
  std::vector<Height> m_heights;
  std::vector<bool> m_isAboveGround;
};

double GetMaxGrade(RouteHeights const & heights, double fromM, double toM)
{
  double res = 0.0;
  for (double d = fromM; d <= toM; d += 5.0)
  {
    auto const grade = heights.GetGrade(d);
    TEST(grade.has_value(), (d));
    res = std::max(res, std::fabs(*grade));
  }
  return res;
}

UNIT_TEST(RouteHeights_ClimbAndDescent)
{
  // 1 km up by 6%, 1 km down by 8%.
  auto const height = [](double d) { return d < 1000.0 ? 100.0 + 0.06 * d : 160.0 - 0.08 * (d - 1000.0); };
  for (double const step : {5.0, 37.0, 250.0})
  {
    TestRoad const road(2000.0, step, height);
    auto const heights = road.Get();
    for (double const d : {200.0, 500.0, 800.0})
      TEST_ALMOST_EQUAL_ABS(*heights.GetGrade(d), 0.06, 0.006, (step, d));
    for (double const d : {1300.0, 1500.0, 1800.0})
      TEST_ALMOST_EQUAL_ABS(*heights.GetGrade(d), -0.08, 0.006, (step, d));

    TEST_EQUAL(heights.GetAltitudes().size(), road.m_heights.size(), ());
    TEST_EQUAL(heights.GetAltitudes().front(), 100, ());

    // From one to the other without a jump.
    for (double d = 0.0; d < 1990.0; d += 10.0)
      TEST_LESS(std::fabs(*heights.GetGrade(d + 10.0) - *heights.GetGrade(d)), 0.025, (step, d));
  }
}

UNIT_TEST(RouteHeights_TheWayBackIsReversed)
{
  auto const height = [](double d) { return 300.0 + 40.0 * std::sin(d / 300.0); };
  double constexpr kLength = 3000.0;
  auto const there = TestRoad(kLength, 20.0, height).Get();
  auto const back = TestRoad(kLength, 20.0, [&](double d) { return height(kLength - d); }).Get();
  for (double d = 0.0; d <= kLength; d += 50.0)
    TEST_ALMOST_EQUAL_ABS(*there.GetGrade(d), -*back.GetGrade(kLength - d), 1e-3, (d));
}

UNIT_TEST(RouteHeights_NoiseIsNotAHill)
{
  // A level road with an error of 2 m at each point.
  int i = 0;
  auto const heights = TestRoad(3000.0, 15.0, [&i](double) { return 50.0 + (i++ * 7 % 5) - 2.0; }).Get();
  TEST_LESS(GetMaxGrade(heights, 0.0, 3000.0), 0.03, ());

  // Level is exactly level.
  TEST_EQUAL(GetMaxGrade(TestRoad(3000.0, 15.0, [](double) { return 50.0; }).Get(), 0.0, 3000.0), 0.0, ());
}

UNIT_TEST(RouteHeights_BridgeAndTunnel)
{
  // The ground is 40 m below a long bridge, or above a tunnel.
  for (double const depth : {-40.0, 40.0})
  {
    TestRoad road(3000.0, 20.0, [depth](double d) { return d > 1000.0 && d < 1600.0 ? 100.0 + depth : 100.0; });
    TEST_GREATER(GetMaxGrade(road.Get(), 900.0, 1700.0), 0.1, ());

    road.ForEachPoint(1000.0, 1580.0, [&road](size_t i) { road.m_isAboveGround[i] = true; });
    auto const heights = road.Get();
    TEST_LESS(GetMaxGrade(heights, 0.0, 3000.0), 1e-6, ());
    for (auto const altitude : heights.GetAltitudes())
      TEST_EQUAL(altitude, 100, ());
  }

  // A tunnel that climbs, also longer than the gaps that are filled elsewhere.
  TestRoad tunnel(4000.0, 20.0, [](double d) { return 100.0 + 0.04 * d + (d > 1000.0 && d < 3000.0 ? 300.0 : 0.0); });
  tunnel.ForEachPoint(1000.0, 2980.0, [&tunnel](size_t i) { tunnel.m_isAboveGround[i] = true; });
  TEST_ALMOST_EQUAL_ABS(*tunnel.Get().GetGrade(2000.0), 0.04, 0.003, ());

  // The route starts on a bridge.
  TestRoad start(1000.0, 20.0, [](double d) { return d < 200.0 ? 20.0 : 60.0; });
  start.ForEachPoint(0.0, 180.0, [&start](size_t i) { start.m_isAboveGround[i] = true; });
  TEST_LESS(GetMaxGrade(start.Get(), 0.0, 1000.0), 1e-6, ());
}

UNIT_TEST(RouteHeights_SpikesAndImpossibleGrades)
{
  // A short bridge the map does not know.
  auto const spike = TestRoad(2000.0, 10.0, [](double d) { return d >= 1000.0 && d <= 1030.0 ? 75.0 : 100.0; }).Get();
  TEST_LESS(GetMaxGrade(spike, 0.0, 2000.0), 0.02, ());

  // A cliff.
  auto const cliff = TestRoad(2000.0, 10.0, [](double d) { return d < 1000.0 ? 0.0 : 500.0; }).Get();
  TEST_LESS_OR_EQUAL(GetMaxGrade(cliff, 0.0, 2000.0), RouteHeights::kMaxGrade + 1e-6, ());
}

UNIT_TEST(RouteHeights_MissingData)
{
  auto const climb = [](double d) { return 0.05 * d; };

  // Nothing at all: no zeros instead.
  TestRoad nothing(2000.0, 20.0, climb);
  nothing.Forget(0.0, 2000.0);
  TEST(nothing.Get().GetAltitudes().empty(), ());
  for (double const d : {0.0, 1000.0, 2000.0})
    TEST(!nothing.Get().GetGrade(d), (d));

  // The ways from the start to the road and from it to the finish, and a short gap.
  TestRoad ends(2000.0, 20.0, climb);
  ends.Forget(0.0, 60.0);
  ends.Forget(900.0, 1000.0);
  ends.Forget(1950.0, 2000.0);
  auto const filled = ends.Get();
  TEST_EQUAL(filled.GetAltitudes().size(), ends.m_heights.size(), ());
  TEST_ALMOST_EQUAL_ABS(*filled.GetGrade(950.0), 0.05, 0.005, ());

  // A map without heights in the middle.
  TestRoad middle(10000.0, 20.0, climb);
  middle.Forget(3000.0, 7000.0);
  auto const parts = middle.Get();
  TEST(parts.GetAltitudes().empty(), ());
  TEST(!parts.GetGrade(5000.0), ());
  for (double const d : {1000.0, 2900.0, 7100.0, 9000.0})
    TEST_ALMOST_EQUAL_ABS(*parts.GetGrade(d), 0.05, 0.01, (d));
}

UNIT_TEST(RouteHeights_ShortRoutes)
{
  TEST(!RouteHeights().GetGrade(0.0), ());
  TEST(!RouteHeights({0.0}, {5.0}, {}).GetGrade(0.0), ());
  // Too short for a grade, but there is a chart.
  RouteHeights const small({0.0, 10.0}, {5.0, 6.0}, {false});
  TEST(!small.GetGrade(5.0), ());
  TEST_EQUAL(small.GetAltitudes().size(), 2, ());
  // Points at one place.
  RouteHeights const same({0.0, 0.0, 100.0, 100.0}, {5.0, 5.0, 10.0, 10.0}, {false, false, false});
  TEST_ALMOST_EQUAL_ABS(*same.GetGrade(50.0), 0.05, 0.02, ());
  // Outside of the route.
  TEST(same.GetGrade(-10.0).has_value(), ());
  TEST(same.GetGrade(1000.0).has_value(), ());
}

location::GpsInfo GetGps(m2::PointD const & point)
{
  location::GpsInfo info;
  info.m_latitude = mercator::YToLat(point.y);
  info.m_longitude = mercator::XToLon(point.x);
  info.m_horizontalAccuracy = 2;
  return info;
}

Route MakeRoute(std::vector<m2::PointD> const & points)
{
  std::vector<Segment> segments;
  std::vector<double> times;
  for (uint32_t i = 0; i + 1 < points.size(); ++i)
  {
    segments.emplace_back(0, 0, i, true);
    times.push_back(i * 10.0);
  }
  std::vector<RouteSegment> routeSegments;
  RouteSegmentsFrom(segments, points, {}, {}, routeSegments);
  FillSegmentInfo(times, routeSegments);

  Route route;
  route.SetRoutingSettings(GetRoutingSettings(VehicleType::Car));
  route.SetRouteSegments(std::move(routeSegments));
  route.SetGeometry(points.begin(), points.end());
  route.SetSubroutes(std::vector<Route::SubrouteAttrs>(
      {Route::SubrouteAttrs(geometry::PointWithAltitude(points.front()), geometry::PointWithAltitude(points.back()), 0,
                            segments.size())}));
  return route;
}

UNIT_TEST(RouteHeights_GradeOfTheMatchedPosition)
{
  // About 1.1 km each.
  std::vector<m2::PointD> const points = {{0.0, 0.0}, {0.0, 0.01}, {0.0, 0.02}, {0.0, 0.03}};
  auto route = MakeRoute(points);

  // The distances are those of the followed line, with its first segment.
  RouteRoads const roads(route);
  TEST_EQUAL(roads.m_points.size(), points.size(), ());
  TEST_EQUAL(roads.m_segments.size(), points.size() - 1, ());
  TEST_EQUAL(roads.m_distancesM.size(), points.size(), ());
  TEST_ALMOST_EQUAL_ABS(roads.m_distancesM.back(), route.GetTotalDistanceMeters(), 1e-3, ());
  TEST_GREATER(roads.m_distancesM[1], 1000.0, ());

  auto const getGrade = [&route](m2::PointD const & position)
  {
    auto info = GetGps(position);
    route.MoveIterator(info);
    location::RouteMatchingInfo matching;
    route.MatchLocationToRoute(info, matching);
    return matching.GetRoadGrade();
  };

  // The heights are not here yet, and these zeros are not heights.
  TEST(!getGrade({0.0, 0.001}), ());
  TEST(!route.HaveAltitudes(), ());

  // Level, up, down.
  route.SetHeights(RouteHeights(roads.m_distancesM, {100.0, 100.0, 200.0, 100.0}, {false, false, false}));
  TEST_ALMOST_EQUAL_ABS(*getGrade({0.0, 0.005}), 0.0, 1e-3, ());
  TEST_ALMOST_EQUAL_ABS(*getGrade({0.0, 0.015}), 0.09, 0.005, ());
  TEST_ALMOST_EQUAL_ABS(*getGrade({0.0, 0.025}), -0.09, 0.005, ());
  // Off the route.
  TEST(!getGrade({0.01, 0.025}), ());
}
}  // namespace route_heights_tests
