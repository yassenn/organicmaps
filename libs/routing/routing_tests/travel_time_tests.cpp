#include "testing/testing.hpp"

#include "routing/drive_history.hpp"
#include "routing/travel_time.hpp"

#include "geometry/mercator.hpp"

#include "base/math.hpp"

#include <memory>

namespace travel_time_tests
{
using namespace routing;

m2::PointD const kCenter = mercator::FromLatLon(41.39, 2.17);
LocalMoment constexpr kTuesdayMorning{2, 8.0};
LocalMoment constexpr kTuesdayNight{2, 4.0};

TravelTime::Piece MakePiece(double lengthM, double drivingS, bool lights = false)
{
  TravelTime::Piece piece;
  piece.m_end = kCenter;
  piece.m_lengthM = lengthM;
  piece.m_drivingS = drivingS;
  piece.m_hasLightsAtEnd = lights;
  return piece;
}

UNIT_TEST(TravelTime_NoLightsNoCity)
{
  TravelTime time({}, kTuesdayMorning);
  TEST_ALMOST_EQUAL_ABS(time.Add(MakePiece(1000, 60)), 60.0, 1e-9, ());
  TEST_ALMOST_EQUAL_ABS(time.Add(MakePiece(500, 30)), 90.0, 1e-9, ());
  TEST_EQUAL(time.GetLightsCount(), 0, ());
}

UNIT_TEST(TravelTime_LightsAddTime)
{
  TravelTime time({}, kTuesdayMorning);
  TEST_GREATER(time.Add(MakePiece(1000, 60, true)), 62.0, ());
  time.Add(MakePiece(200, 15, true));
  TEST_EQUAL(time.GetLightsCount(), 2, ());
}

// A street with lights at every corner is not stopped at each of them.
UNIT_TEST(TravelTime_CloseLightsWaitLess)
{
  auto const getWait = [](double distanceM)
  {
    TravelTime time({}, kTuesdayMorning);
    double const first = time.Add(MakePiece(1000, 60, true));
    return time.Add(MakePiece(distanceM, 10, true)) - first - 10.0;
  };
  TEST_GREATER(getWait(100), 0.0, ());
  TEST_ALMOST_EQUAL_ABS(getWait(200), 2 * getWait(100), 1e-9, ());
  TEST_GREATER(getWait(1000), 3 * getWait(100), ());
  TEST_ALMOST_EQUAL_ABS(getWait(1000), getWait(3000), 1e-9, ());
}

// A crossing often has lights before it, on it and after it.
UNIT_TEST(TravelTime_OneCrossingIsOneWait)
{
  TravelTime time({}, kTuesdayMorning);
  double const first = time.Add(MakePiece(1000, 60, true));
  TEST_ALMOST_EQUAL_ABS(time.Add(MakePiece(20, 2, true)), first + 2.0, 1e-9, ());
  TEST_ALMOST_EQUAL_ABS(time.Add(MakePiece(20, 2, true)), first + 4.0, 1e-9, ());
  TEST_EQUAL(time.GetLightsCount(), 1, ());
}

UNIT_TEST(TravelTime_CongestedCityByPopulation)
{
  TEST(!MakeCongestedCity(kCenter, 50000), ());
  auto const small = MakeCongestedCity(kCenter, 110000);
  auto const middle = MakeCongestedCity(kCenter, 580000);
  auto const big = MakeCongestedCity(kCenter, 1600000);
  TEST(small && middle && big, ());
  TEST_LESS(small->m_delayShare, middle->m_delayShare, ());
  TEST_LESS(middle->m_delayShare, big->m_delayShare, ());
  TEST_LESS(small->m_radiusM, big->m_radiusM, ());
}

UNIT_TEST(TravelTime_RushHourInCity)
{
  auto const city = *MakeCongestedCity(kCenter, 1600000);
  auto const drive = [&city](LocalMoment const & departure)
  { return TravelTime({city}, departure).Add(MakePiece(5000, 600)); };

  double const morning = drive(kTuesdayMorning);
  double const night = drive(kTuesdayNight);
  double const sunday = drive({0, 8.0});
  TEST_GREATER(morning, 900.0, ());
  TEST_LESS(night, 650.0, ());
  TEST_GREATER(night, 600.0, ());
  TEST_LESS(sunday, 700.0, ());
}

UNIT_TEST(TravelTime_FarFromCityAndFerry)
{
  auto const city = *MakeCongestedCity(kCenter, 1600000);

  auto far = MakePiece(5000, 600);
  far.m_end = mercator::FromLatLon(42.39, 2.17);
  TEST_ALMOST_EQUAL_ABS(TravelTime({city}, kTuesdayMorning).Add(far), 600.0, 1e-9, ());

  auto ferry = MakePiece(5000, 600);
  ferry.m_isRoad = false;
  TEST_ALMOST_EQUAL_ABS(TravelTime({city}, kTuesdayMorning).Add(ferry), 600.0, 1e-9, ());
}

// The city is met at the hour the car gets there, on the next day too.
UNIT_TEST(TravelTime_HourOfArrival)
{
  auto const city = *MakeCongestedCity(kCenter, 1600000);
  // Friday 20:00 plus 12 hours of road: Saturday morning, much quieter than Friday morning.
  TravelTime time({city}, {5, 20.0});
  auto road = MakePiece(1000000, 12 * 3600);
  road.m_end = mercator::FromLatLon(36.0, -5.0);
  double const before = time.Add(road);
  TEST_ALMOST_EQUAL_ABS(before, 12 * 3600.0, 1e-9, ());
  double const inCity = time.Add(MakePiece(5000, 600)) - before;
  TEST_ALMOST_EQUAL_ABS(inCity, 600 * (1 + city.m_delayShare * GetTrafficLevel(6, 8.0)), 1e-6, ());
}

UNIT_TEST(TravelTime_TrafficLevelIsContinuous)
{
  for (int day = 0; day < 7; ++day)
  {
    for (int minute = 0; minute < 24 * 60; ++minute)
    {
      double const level = GetTrafficLevel(day, minute / 60.0);
      double const next =
          minute + 1 < 24 * 60 ? GetTrafficLevel(day, (minute + 1) / 60.0) : GetTrafficLevel((day + 1) % 7, 0.0);
      TEST(level >= 0.0 && level <= 2.0, (day, minute, level));
      TEST_ALMOST_EQUAL_ABS(level, next, 0.02, (day, minute));
    }
  }
}

UNIT_TEST(TravelTime_LearnedFromDrives)
{
  auto const history = std::make_shared<DriveHistory>();
  auto const point = [](double metres) { return mercator::FromLatLon(41.0 + metres / 111195.0, 1.0); };
  for (int i = 0; i < 30; ++i)
    for (double at = 0.0; at < 5000.0; at += 500.0)
      history->Learn({point(at), point(at + 500.0), kTuesdayMorning, 50.0, 100.0});

  TravelTime time({}, kTuesdayMorning, history);
  for (int i = 1; i <= 50; ++i)
  {
    auto piece = MakePiece(100, 10);
    piece.m_end = point(100.0 * i);
    time.Add(piece);
  }
  // What is learned next must not depend on what is already known.
  TEST_ALMOST_EQUAL_ABS(time.GetCalculatedTimeS(), 500.0, 1e-9, ());
  TEST_GREATER(time.GetTimeS(), 850.0, ());
  TEST_LESS(time.GetTimeS(), 1150.0, ());
}
}  // namespace travel_time_tests
