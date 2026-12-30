#include "testing/testing.hpp"

#include "map/extrapolation/extrapolator.hpp"

#include "geometry/distance_on_sphere.hpp"
#include "geometry/mercator.hpp"

#include "platform/location.hpp"
#include "platform/platform.hpp"

#include "base/math.hpp"

#include <algorithm>
#include <chrono>
#include <cmath>
#include <optional>

namespace
{
using namespace location;
using namespace extrapolation;

void TestGpsInfo(GpsInfo const & tested, GpsInfo const & expected)
{
  double constexpr kEpsilon = 1e-5;
  TEST_EQUAL(tested.m_source, expected.m_source, ());
  TEST(AlmostEqualAbs(tested.m_latitude, expected.m_latitude, kEpsilon), ());
  TEST(AlmostEqualAbs(tested.m_longitude, expected.m_longitude, kEpsilon), ());
  TEST(AlmostEqualAbs(tested.m_horizontalAccuracy, expected.m_horizontalAccuracy, kEpsilon), ());
  TEST(AlmostEqualAbs(tested.m_altitude, expected.m_altitude, kEpsilon), ());
  TEST(AlmostEqualAbs(tested.m_verticalAccuracy, expected.m_verticalAccuracy, kEpsilon), ());
  TEST(AlmostEqualAbs(tested.m_bearing, expected.m_bearing, kEpsilon), ());
  TEST(AlmostEqualAbs(tested.m_speed, expected.m_speed, kEpsilon), ());
}

GpsInfo GetGpsInfo(double timestampS, double lat, double lon, double altitude, double speed)
{
  return GpsInfo{EAppleNative,
                 timestampS,
                 lat,
                 lon,
                 10.0 /* m_horizontalAccuracy */,
                 altitude,
                 10.0 /* m_verticalAccuracy */,
                 0.0 /* m_bearing */,
                 speed};
}

UNIT_TEST(LinearExtrapolation)
{
  GpsInfo const loc1 = GetGpsInfo(0.0 /* timestampS */, 1.0 /* m_latitude */, 1.0 /* m_longitude */,
                                  1.0 /* m_altitude */, 10.0 /* m_speed */);
  GpsInfo const loc2 = GetGpsInfo(1.0 /* timestampS */, 1.01 /* m_latitude */, 1.01 /* m_longitude */,
                                  2.0 /* m_altitude */, 12.0 /* m_speed */);

  // 0 ms after |point2|.
  TestGpsInfo(LinearExtrapolation(loc1, loc2, 0 /* timeAfterPoint2Ms */), loc2);

  // 100 ms after |point2|.
  {
    GpsInfo const expected = GetGpsInfo(1.1 /* timestampS */, 1.011 /* m_latitude */, 1.011 /* m_longitude */,
                                        2.1 /* m_altitude */, 12.2 /* m_speed */);
    TestGpsInfo(LinearExtrapolation(loc1, loc2, 100 /* timeAfterPoint2Ms */), expected);
  }

  // 200 ms after |point2|.
  {
    GpsInfo const expected = GetGpsInfo(1.2 /* timestampS */, 1.012 /* m_latitude */, 1.012 /* m_longitude */,
                                        2.2 /* m_altitude */, 12.4 /* m_speed */);
    TestGpsInfo(LinearExtrapolation(loc1, loc2, 200 /* timeAfterPoint2Ms */), expected);
  }

  // 1000 ms after |point2|.
  {
    GpsInfo const expected = GetGpsInfo(2.0 /* timestampS */, 1.02 /* m_latitude */, 1.02 /* m_longitude */,
                                        3.0 /* m_altitude */, 14.0 /* m_speed */);
    TestGpsInfo(LinearExtrapolation(loc1, loc2, 1000 /* timeAfterPoint2Ms */), expected);
  }
}

GpsInfo GetMovingInfo(double timestampS, double speed, double bearing)
{
  auto info = GetGpsInfo(timestampS, 36.7 /* lat */, -4.4 /* lon */, 0.0 /* altitude */, speed);
  info.m_bearing = bearing;
  return info;
}

double DistanceM(GpsInfo const & a, GpsInfo const & b)
{
  return ms::DistanceOnEarth(a.GetLatLon(), b.GetLatLon());
}

/// Fixes of a car going north from the start, |now| is when they come.
GpsInfo GetFixAt(double timestampS, double metersNorth, double speed)
{
  auto info = GetMovingInfo(timestampS, speed, 0.0);
  info.m_horizontalAccuracy = 3.0;
  info.m_latitude += metersNorth / 111194.9;
  return info;
}

double GetMetersNorth(GpsInfo const & info)
{
  return (info.m_latitude - 36.7) * 111194.9;
}

UNIT_TEST(MotionPredictor_EvenSpeed)
{
  MotionPredictor predictor;
  TEST(!predictor.Move(0.0, nullptr, true).IsValid(), ());
  predictor.OnFix(GetFixAt(0.0, 0.0, 20.0), 100.0, nullptr);
  auto const res = predictor.Move(100.5, nullptr, true);
  TEST_ALMOST_EQUAL_ABS(GetMetersNorth(res), 10.0, 0.05, ());
  TEST_ALMOST_EQUAL_ABS(res.m_timestamp, 0.5, 1e-9, ());
  TEST_ALMOST_EQUAL_ABS(res.m_bearing, 0.0, 1e-9, ());
  TEST_ALMOST_EQUAL_ABS(res.m_speed, 20.0, 1e-9, ());
}

UNIT_TEST(MotionPredictor_FixIsOld)
{
  MotionPredictor predictor;
  auto fix = GetFixAt(0.0, 0.0, 20.0);
  fix.m_ageS = 0.3;
  predictor.OnFix(fix, 100.0, nullptr);
  auto const res = predictor.Move(100.0, nullptr, true);
  TEST_ALMOST_EQUAL_ABS(GetMetersNorth(res), 6.0, 0.05, ());
  TEST_ALMOST_EQUAL_ABS(res.m_timestamp, 0.3, 1e-9, ());
}

UNIT_TEST(MotionPredictor_BrakesToStop)
{
  // 4 m/s^2 from 4 m/s: stands after a second and 2 metres, and stays there.
  MotionPredictor predictor;
  predictor.OnFix(GetFixAt(0.0, -6.0, 8.0), 100.0, nullptr);
  predictor.OnFix(GetFixAt(1.0, 0.0, 4.0), 101.0, nullptr);
  for (double const t : {1.0, 1.5, 1.9})
  {
    auto const res = predictor.Move(101.0 + t, nullptr, true);
    // The first prediction knew nothing of the brakes, a part of its error is left.
    TEST_ALMOST_EQUAL_ABS(GetMetersNorth(res), 2.0, 0.7, (t));
    TEST_ALMOST_EQUAL_ABS(res.m_speed, 0.0, 0.05, (t));
  }
}

// The receiver says 20 m/s, on the map it is 21.
UNIT_TEST(MotionPredictor_LearnsSpeed)
{
  MotionPredictor predictor;
  double error = 0.0;
  for (int i = 0; i < 60; ++i)
  {
    if (i > 0)
      error = i * 21.0 - GetMetersNorth(predictor.Move(100.0 + i, nullptr, true));
    if (i == 1)
      TEST_ALMOST_EQUAL_ABS(error, 1.0, 0.05, ());
    predictor.OnFix(GetFixAt(i, i * 21.0, 20.0), 100.0 + i, nullptr);
    for (double t = 0.2; t < 0.9; t += 0.2)
      predictor.Move(100.0 + i + t, nullptr, true);
  }
  TEST_LESS(std::fabs(error), 0.3, ());
}

UNIT_TEST(MotionPredictor_DifferenceIsMadeUpForSmoothly)
{
  // Each fix is 4 m before or after where the car is.
  MotionPredictor predictor;
  double last = 0.0;
  for (int i = 0; i < 100; ++i)
  {
    double const t = i * 0.2;
    if (i % 5 == 0)
    {
      double const error = i % 10 == 0 ? 4.0 : -4.0;
      predictor.OnFix(GetFixAt(t, t * 15.0 + error, 15.0), 100.0 + t, nullptr);
    }
    double const north = GetMetersNorth(predictor.Move(100.0 + t, nullptr, true));
    if (i > 0)
    {
      TEST_GREATER(north - last, 0.2 * 15.0 * 0.55, (i));
      TEST_LESS(north - last, 0.2 * 15.0 * 1.45, (i));
    }
    last = north;
  }
}

UNIT_TEST(MotionPredictor_Outlier)
{
  MotionPredictor predictor;
  auto const north = [&](double t) { return GetMetersNorth(predictor.Move(100.0 + t, nullptr, true)); };
  for (int i = 0; i < 5; ++i)
    predictor.OnFix(GetFixAt(i, i * 10.0, 10.0), 100.0 + i, nullptr);
  TEST_ALMOST_EQUAL_ABS(north(4.5), 45.0, 0.3, ());
  // One wrong fix changes nothing, after the second one the car is there.
  predictor.OnFix(GetFixAt(5, 150.0, 10.0), 105.0, nullptr);
  TEST_ALMOST_EQUAL_ABS(north(5.5), 55.0, 0.3, ());
  predictor.OnFix(GetFixAt(6, 160.0, 10.0), 106.0, nullptr);
  TEST_ALMOST_EQUAL_ABS(north(6.5), 165.0, 0.3, ());

  // Out of a tunnel, 60 m behind the estimate.
  auto estimate = GetFixAt(7, 170.0, 10.0);
  estimate.m_source = EPredictor;
  predictor.OnFix(estimate, 107.0, nullptr);
  predictor.OnFix(GetFixAt(8, 120.0, 10.0), 108.0, nullptr);
  TEST_ALMOST_EQUAL_ABS(north(8.5), 125.0, 0.5, ());
}

UNIT_TEST(MotionPredictor_TwoProviders)
{
  // 50 ms apart and 3 m from each other: neither a car with 60 m/s nor sudden braking.
  MotionPredictor predictor;
  predictor.OnFix(GetFixAt(0.95, 3.0, 12.0), 100.95, nullptr);
  predictor.OnFix(GetFixAt(1.0, 0.0, 10.0), 101.0, nullptr);
  double const from = GetMetersNorth(predictor.Move(101.0, nullptr, true));
  double const to = GetMetersNorth(predictor.Move(102.0, nullptr, true));
  TEST_ALMOST_EQUAL_ABS(to - from, 10.0, 0.5, ());
}

UNIT_TEST(MotionPredictor_WithoutSpeed)
{
  MotionPredictor predictor;
  for (int i = 0; i < 4; ++i)
  {
    auto fix = GetFixAt(i, i * 11.0, -1.0);
    fix.m_bearing = -1.0;
    predictor.OnFix(fix, 100.0 + i, nullptr);
  }
  auto const res = predictor.Move(103.4, nullptr, true);
  TEST_ALMOST_EQUAL_ABS(GetMetersNorth(res), 33.0 + 4.4, 0.5, ());
  TEST(!res.HasSpeed(), ());
}

/// North for 100 m, then east.
class CornerRoad : public Road
{
public:
  uint64_t GetId() const override { return m_id; }
  std::optional<double> Find(GpsInfo const & info) const override
  {
    double const north = GetMetersNorth(info);
    double const east = DistanceM(info, GetFixAt(0, north, 0.0));
    return north < 100.0 - east ? north : 100.0 + east;
  }
  std::optional<Point> At(double distM) const override
  {
    auto const corner = GetFixAt(0, std::min(distM, 100.0), 0.0);
    auto const pt = mercator::FromLatLon(corner.m_latitude, corner.m_longitude);
    if (distM <= 100.0)
      return Point{pt, 0.0};
    return Point{mercator::GetSmPoint(pt, distM - 100.0, 0.0), 90.0};
  }

  uint64_t m_id = 1;
};

UNIT_TEST(MotionPredictor_FollowsRoad)
{
  CornerRoad road;
  MotionPredictor predictor;
  auto const corner = GetFixAt(0, 100.0, 0.0);
  predictor.OnFix(GetFixAt(0, 95.0, 10.0), 100.0, &road);
  auto res = predictor.Move(101.0, &road, true);
  TEST_ALMOST_EQUAL_ABS(DistanceM(corner, res), 5.0, 0.1, ());
  TEST_ALMOST_EQUAL_ABS(GetMetersNorth(res), 100.0, 0.1, ("Round the corner"));
  TEST_ALMOST_EQUAL_ABS(res.m_bearing, 90.0, 1e-9, ());

  // Another route, and then none.
  road.m_id = 2;
  res = predictor.Move(101.5, &road, true);
  TEST_ALMOST_EQUAL_ABS(DistanceM(corner, res), 10.0, 0.2, ());
  road.m_id = 0;
  res = predictor.Move(101.6, &road, true);
  TEST_ALMOST_EQUAL_ABS(DistanceM(corner, res), 11.0, 6.0, ());
}

UNIT_TEST(MotionPredictor_PedestrianIsNotPredicted)
{
  MotionPredictor predictor;
  predictor.OnFix(GetFixAt(0, 20.0, 0.0), 100.0, nullptr);
  TEST(!predictor.IsDriving(100.0), ());
  predictor.Move(100.2, nullptr, false);
  // The fix itself, at once.
  auto const fix = GetFixAt(1, 0.0, 1.4);
  predictor.OnFix(fix, 101.0, nullptr);
  auto const res = predictor.Move(101.6, nullptr, predictor.IsDriving(101.6));
  TestGpsInfo(res, fix);
  TEST_EQUAL(res.m_timestamp, fix.m_timestamp, ());

  // A place without a speed 15 m away is not a drive.
  predictor.OnFix(GetFixAt(1.9, 15.0, -1.0), 101.9, nullptr);
  TEST(!predictor.IsDriving(101.9), ());

  // A car, and in a jam it still is one for a while.
  predictor.OnFix(GetFixAt(2, 5.0, 5.0), 102.0, nullptr);
  predictor.OnFix(GetFixAt(3, 7.0, 1.0), 103.0, nullptr);
  TEST(predictor.IsDriving(103.0), ());
  TEST(!predictor.IsDriving(113.0), ());
}

UNIT_TEST(MotionPredictor_TimeDoesNotGoBack)
{
  // Also with fixes that are left out or come late.
  MotionPredictor predictor;
  double last = 0.0;
  for (int i = 0; i < 40; ++i)
  {
    double const t = i * 0.2;
    if (i % 5 == 0)
    {
      auto fix = GetFixAt(t - 0.3, t * 10.0 + (i % 15 == 0 ? 200.0 : 0.0), 10.0);
      fix.m_ageS = 0.3;
      predictor.OnFix(fix, 100.0 + t, nullptr);
    }
    double const time = predictor.Move(100.0 + t, nullptr, true).m_timestamp;
    if (i > 0)
      TEST_ALMOST_EQUAL_ABS(time - last, 0.2, 1e-6, (i));
    last = time;
  }
}

UNIT_TEST(MotionPredictor_WithoutBearing)
{
  MotionPredictor predictor;
  auto const fix = [](double t)
  {
    auto info = GetFixAt(t, -t * 10.0, 10.0);
    info.m_bearing = -1.0;
    return info;
  };
  // The direction is not known yet: neither north nor anywhere else.
  predictor.OnFix(fix(0), 100.0, nullptr);
  auto res = predictor.Move(100.5, nullptr, true);
  TEST(!res.HasBearing(), ());
  TEST_ALMOST_EQUAL_ABS(GetMetersNorth(res), 0.0, 0.01, ());
  TEST_ALMOST_EQUAL_ABS(GetMetersNorth(predictor.Move(100.9, nullptr, true)), 0.0, 0.01, ());
  for (int i = 1; i < 4; ++i)
    predictor.OnFix(fix(i), 100.0 + i, nullptr);
  res = predictor.Move(103.5, nullptr, true);
  TEST_ALMOST_EQUAL_ABS(res.m_bearing, 180.0, 0.01, ());
  TEST_ALMOST_EQUAL_ABS(GetMetersNorth(res), -35.0, 0.5, ());
}

UNIT_TEST(MotionPredictor_SpeedOfInterleavedProviders)
{
  // Every other fix has no speed: the learned correction is not added to itself.
  MotionPredictor predictor;
  for (int i = 0; i < 40; ++i)
  {
    predictor.OnFix(GetFixAt(i, i * 21.0, 20.0), 100.0 + i, nullptr);
    predictor.OnFix(GetFixAt(i + 0.2, (i + 0.2) * 21.0, -1.0), 100.2 + i, nullptr);
  }
  TEST_LESS(predictor.Move(139.5, nullptr, true).m_speed, 22.1, ());
}

UNIT_TEST(MotionPredictor_TunnelEstimateMovesBack)
{
  MotionPredictor predictor;
  auto const estimate = [](double t, double north)
  {
    auto info = GetFixAt(t, north, 10.0);
    info.m_source = EPredictor;
    info.m_horizontalAccuracy = 60.0;
    return info;
  };
  for (int i = 0; i < 5; ++i)
    predictor.OnFix(estimate(i, i * 10.0), 100.0 + i, nullptr);
  TEST_ALMOST_EQUAL_ABS(GetMetersNorth(predictor.Move(104.5, nullptr, true)), 45.0, 0.1, ());
  predictor.OnFix(estimate(5, -10.0), 105.0, nullptr);
  TEST_ALMOST_EQUAL_ABS(GetMetersNorth(predictor.Move(105.5, nullptr, true)), -5.0, 0.1, ());
}

UNIT_TEST(MotionPredictor_FixesBesideTheRoad)
{
  // 30 m beside the road all the time: the car is seen braking at once.
  CornerRoad road;
  MotionPredictor predictor;
  auto const fix = [](double t, double north, double speed)
  {
    auto info = GetFixAt(t, north, speed);
    info.m_longitude -= 30.0 / (111194.9 * std::cos(math::DegToRad(36.7)));
    return info;
  };
  predictor.OnFix(fix(0, 0.0, 10.0), 100.0, &road);
  predictor.OnFix(fix(1, 10.0, 10.0), 101.0, &road);
  predictor.OnFix(fix(2, 20.0, 10.0), 102.0, &road);
  predictor.OnFix(fix(3, 28.0, 6.0), 103.0, &road);
  TEST_ALMOST_EQUAL_ABS(predictor.Move(103.0, &road, true).m_speed, 6.0, 0.5, ());
}

UNIT_TEST(Extrapolator_UpdatesUntilFixesEnd)
{
  Platform::ThreadRunner runner;
  int count = 0;
  Extrapolator extrapolator([&count](GpsInfo const & info)
  {
    TEST(info.IsValid(), ());
    ++count;
  });
  auto const wait = [](int ms)
  {
    GetPlatform().RunDelayedTask(Platform::Thread::Background, std::chrono::milliseconds(ms),
                                 [] { GetPlatform().RunTask(Platform::Thread::Gui, [] { testing::StopEventLoop(); }); });
    testing::RunEventLoop();
  };
  extrapolator.OnLocationUpdate(GpsInfo());
  wait(300);
  TEST_EQUAL(count, 0, ());

  extrapolator.OnLocationUpdate(GetFixAt(0, 0.0, 10.0));
  extrapolator.OnLocationUpdate(GetFixAt(0.1, 1.0, 10.0));
  wait(2500);
  // One chain of updates, not one for every fix.
  TEST_GREATER(count, 3, ());
  TEST_LESS(count, 12, ());

  int const before = count;
  wait(500);
  TEST_EQUAL(count, before, ("They have ended"));
  extrapolator.OnLocationUpdate(GetFixAt(3, 30.0, 10.0));
  wait(300);
  TEST_GREATER(count, before, ("They start again"));
  wait(2300);
}

UNIT_TEST(AreCoordsGoodForExtrapolation)
{
  double constexpr kAltitude = 1.0;
  double constexpr kSpeed = 10.0;
  {
    GpsInfo loc1;
    GpsInfo loc2;
    TEST(!AreCoordsGoodForExtrapolation(loc1, loc2), ("Locations are not valid."));
  }
  {
    GpsInfo const loc1 = GetGpsInfo(0.0 /* timestamp */, 10.0 /* lat */, 179.999999 /* lon */, kAltitude, kSpeed);
    GpsInfo const loc2 = GetGpsInfo(1.0 /* timestamp */, 10.0 /* lat */, -179.999999 /* lon */, kAltitude, kSpeed);
    TEST(!AreCoordsGoodForExtrapolation(loc1, loc2), ("Crossing meridian 180."));
  }
  {
    GpsInfo const loc1 = GetGpsInfo(0.0 /* timestamp */, 10.0 /* lat */, 179.999997 /* lon */, kAltitude, kSpeed);
    GpsInfo const loc2 = GetGpsInfo(1.0 /* timestamp */, 10.0 /* lat */, 179.999999 /* lon */, kAltitude, kSpeed);
    TEST(!AreCoordsGoodForExtrapolation(loc1, loc2), ("Near meridian 180."));
  }
  {
    GpsInfo const loc1 = GetGpsInfo(0.0 /* timestamp */, 10.0 /* lat */, 179.999995 /* lon */, kAltitude, kSpeed);
    GpsInfo const loc2 = GetGpsInfo(1.0 /* timestamp */, 10.0 /* lat */, 179.999996 /* lon */, kAltitude, kSpeed);
    TEST(AreCoordsGoodForExtrapolation(loc1, loc2), ("Near meridian 180 but ok."));
  }
  {
    GpsInfo const loc1 = GetGpsInfo(0.0 /* timestamp */, 10.0 /* lat */, -179.999997 /* lon */, kAltitude, kSpeed);
    GpsInfo const loc2 = GetGpsInfo(1.0 /* timestamp */, 10.0 /* lat */, -179.999999 /* lon */, kAltitude, kSpeed);
    TEST(!AreCoordsGoodForExtrapolation(loc1, loc2), ("Near meridian -180."));
  }
  {
    GpsInfo const loc1 = GetGpsInfo(0.0 /* timestamp */, 89.9997 /* lat */, -10.0 /* lon */, kAltitude, kSpeed);
    GpsInfo const loc2 = GetGpsInfo(1.0 /* timestamp */, 89.9999 /* lat */, -10.0 /* lon */, kAltitude, kSpeed);
    TEST(!AreCoordsGoodForExtrapolation(loc1, loc2), ("Close to North Pole."));
  }
  {
    GpsInfo const loc1 = GetGpsInfo(0.0 /* timestamp */, 89.9997 /* lat */, -10.0 /* lon */, kAltitude, kSpeed);
    GpsInfo const loc2 = GetGpsInfo(1.0 /* timestamp */, 89.9998 /* lat */, -10.0 /* lon */, kAltitude, kSpeed);
    TEST(AreCoordsGoodForExtrapolation(loc1, loc2), ("Close to North Pole but ok."));
  }
  {
    GpsInfo const loc1 = GetGpsInfo(0.0 /* timestamp */, -89.9997 /* lat */, -10.0 /* lon */, kAltitude, kSpeed);
    GpsInfo const loc2 = GetGpsInfo(1.0 /* timestamp */, -89.9999 /* lat */, -10.0 /* lon */, kAltitude, kSpeed);
    TEST(!AreCoordsGoodForExtrapolation(loc1, loc2), ("Close to South Pole."));
  }
  {
    GpsInfo const loc1 = GetGpsInfo(0.0 /* timestamp */, -89.9997 /* lat */, -10.0 /* lon */, kAltitude, kSpeed);
    GpsInfo const loc2 = GetGpsInfo(1.0 /* timestamp */, -89.9998 /* lat */, -10.0 /* lon */, kAltitude, kSpeed);
    TEST(AreCoordsGoodForExtrapolation(loc1, loc2), ("Close to South Pole but ok."));
  }
  {
    GpsInfo const loc1 = GetGpsInfo(0.0 /* timestamp */, 10.0 /* lat */, -179.999995 /* lon */, kAltitude, kSpeed);
    GpsInfo const loc2 = GetGpsInfo(1.0 /* timestamp */, 10.0 /* lat */, -179.999996 /* lon */, kAltitude, kSpeed);
    TEST(AreCoordsGoodForExtrapolation(loc1, loc2), ("Near meridian -180 but ok."));
  }
  {
    GpsInfo const loc1 = GetGpsInfo(0.0 /* timestamp */, 1.0 /* lat */, 10.0 /* lon */, kAltitude, kSpeed);
    GpsInfo const loc2 = GetGpsInfo(1.0 /* timestamp */, 2.0 /* lat */, 10.0 /* lon */, kAltitude, kSpeed);
    TEST(!AreCoordsGoodForExtrapolation(loc1, loc2), ("Locations are too far."));
  }
  {
    GpsInfo const loc1 = GetGpsInfo(0.0 /* timestamp */, 1.0 /* lat */, 1.0 /* lon */, kAltitude, kSpeed);
    GpsInfo const loc2 = GetGpsInfo(1.0 /* timestamp */, 1.0 /* lat */, 1.00001 /* lon */, kAltitude, kSpeed);
    TEST(AreCoordsGoodForExtrapolation(loc1, loc2), ("Locations are close enough."));
  }
  {
    GpsInfo const loc1 = GetGpsInfo(0.0 /* timestamp */, 1.0 /* lat */, 1.0 /* lon */, kAltitude, kSpeed);
    GpsInfo const loc2 = GetGpsInfo(0.0 /* timestamp */, 1.0 /* lat */, 1.00001 /* lon */, kAltitude, kSpeed);
    TEST(!AreCoordsGoodForExtrapolation(loc1, loc2), ("Time is the same."));
  }
  {
    GpsInfo const loc1 = GetGpsInfo(0.0 /* timestamp */, 1.0 /* lat */, 1.0 /* lon */, kAltitude, kSpeed);
    GpsInfo const loc2 = GetGpsInfo(3.0 /* timestamp */, 1.0 /* lat */, 1.00001 /* lon */, kAltitude, kSpeed);
    TEST(!AreCoordsGoodForExtrapolation(loc1, loc2), ("Too rare locations."));
  }
}
}  // namespace
