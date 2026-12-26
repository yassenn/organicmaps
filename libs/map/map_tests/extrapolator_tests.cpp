#include "testing/testing.hpp"

#include "map/extrapolation/extrapolator.hpp"

#include "geometry/distance_on_sphere.hpp"

#include "platform/location.hpp"

#include "base/math.hpp"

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

UNIT_TEST(PredictMotion)
{
  // Even speed, to the east.
  {
    auto const last = GetMovingInfo(1.0, 20.0, 90.0);
    auto const res = PredictMotion(GetMovingInfo(0.0, 20.0, 90.0), last, 500);
    TEST_ALMOST_EQUAL_ABS(DistanceM(last, res), 10.0, 0.05, ());
    TEST_GREATER(res.m_longitude, last.m_longitude, ());
    TEST_ALMOST_EQUAL_ABS(res.m_latitude, last.m_latitude, 1e-9, ());
    TEST_ALMOST_EQUAL_ABS(res.m_timestamp, 1.5, 1e-9, ());
    TEST_ALMOST_EQUAL_ABS(res.m_bearing, 90.0, 1e-9, ());
    TEST_ALMOST_EQUAL_ABS(DistanceM(last, PredictMotion(GpsInfo(), last, 0)), 0.0, 1e-3, ("Starts at the fix"));
  }
  // Brakes with 4 m/s^2 from 4 m/s: stands after a second and 2 metres, and stays there.
  {
    auto const last = GetMovingInfo(1.0, 4.0, 0.0);
    for (uint64_t const ms : {1000, 1500, 1900})
    {
      auto const res = PredictMotion(GetMovingInfo(0.0, 8.0, 0.0), last, ms);
      TEST_ALMOST_EQUAL_ABS(DistanceM(last, res), 2.0, 0.05, (ms));
      TEST_ALMOST_EQUAL_ABS(res.m_speed, 0.0, 1e-9, (ms));
    }
  }
  // Stands.
  TEST_ALMOST_EQUAL_ABS(DistanceM(GetMovingInfo(1.0, 0.0, 0.0),
                                  PredictMotion(GetMovingInfo(0.0, 0.0, 0.0), GetMovingInfo(1.0, 0.0, 0.0), 1000)),
                        0.0, 1e-3, ());
  // Two providers, 50 ms apart and 3 m beside each other: not a car with 60 m/s, and no sudden braking.
  {
    auto other = GetMovingInfo(0.95, 12.0, 0.0);
    other.m_latitude += 3.0 / 111194.9;
    auto const last = GetMovingInfo(1.0, 10.0, 0.0);
    auto const res = PredictMotion(other, last, 1000);
    TEST_ALMOST_EQUAL_ABS(DistanceM(last, res), 10.0, 0.05, ());
    TEST_GREATER(res.m_latitude, last.m_latitude, ());
  }
  // Without a speed as before.
  {
    auto a = GetMovingInfo(0.0, -1.0, 0.0);
    auto b = GetMovingInfo(1.0, -1.0, 0.0);
    b.m_latitude += 0.0001;
    TestGpsInfo(PredictMotion(a, b, 400), LinearExtrapolation(a, b, 400));
    TestGpsInfo(PredictMotion(GpsInfo(), b, 400), b);
  }
}

UNIT_TEST(Extrapolator_IsPredicted)
{
  auto const walking = GetMovingInfo(0.0, 1.4, 0.0);
  auto const driving = GetMovingInfo(0.0, 8.0, 0.0);
  using Mode = Extrapolator::Mode;
  TEST(!Extrapolator::IsPredicted(Mode::Off, driving), ());
  TEST(!Extrapolator::IsPredicted(Mode::Driving, walking), ());
  TEST(Extrapolator::IsPredicted(Mode::Driving, driving), ());
  TEST(Extrapolator::IsPredicted(Mode::Always, walking), ());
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
