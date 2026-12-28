#include "testing/testing.hpp"

#include "routing/drive_history.hpp"
#include "routing/route.hpp"
#include "routing/routing_helpers.hpp"

#include "routing/routing_tests/tools.hpp"

#include "geometry/mercator.hpp"
#include "geometry/point_with_altitude.hpp"

#include <algorithm>
#include <cmath>
#include <string>
#include <utility>
#include <vector>

namespace drive_history_tests
{
using namespace routing;

LocalMoment constexpr kTuesdayRush{2, 8.5, 10};
LocalMoment constexpr kTuesdayNoon{2, 12.5, 10};
LocalMoment constexpr kSundayRush{0, 8.5, 10};

// A made-up straight road to the north.
m2::PointD RoadPoint(double metres, double lon = 1.0)
{
  return mercator::FromLatLon(41.0 + metres / 111195.0, lon);
}

DriveHistory::Stretch MakeStretch(double atM, LocalMoment const & moment, double ratio, double lon = 1.0)
{
  return {RoadPoint(atM, lon), RoadPoint(atM + 500.0, lon), moment, 60.0, 60.0 * ratio};
}

double GetFactor(DriveHistory const & history, double atM, LocalMoment const & moment, double lon = 1.0)
{
  return history.GetFactor(RoadPoint(atM, lon), RoadPoint(atM + 500.0, lon), moment);
}

UNIT_TEST(DriveHistory_NothingLearned)
{
  DriveHistory const history;
  TEST_EQUAL(GetFactor(history, 0, kTuesdayRush), 1.0, ());
}

UNIT_TEST(DriveHistory_SameRoadAndHour)
{
  DriveHistory history;
  double last = 1.0;
  for (int i = 0; i < 20; ++i)
  {
    history.Learn(MakeStretch(0, kTuesdayRush, 2.0));
    double const factor = GetFactor(history, 0, kTuesdayRush);
    // Every drive brings it closer, a single one does not turn everything over.
    TEST_GREATER(factor, last, (i));
    TEST_LESS(factor - last, 0.35, (i));
    TEST_LESS(factor, 2.1, (i));
    last = factor;
  }
  TEST_GREATER(last, 1.8, ());

  for (int i = 0; i < 300; ++i)
  {
    history.Learn(MakeStretch(0, kTuesdayRush, 2.0));
    TEST_ALMOST_EQUAL_ABS(GetFactor(history, 0, kTuesdayRush), 2.0, 0.1, (i));
  }
}

UNIT_TEST(DriveHistory_SlowRoadAmongFastOnes)
{
  DriveHistory history;
  for (int i = 0; i < 200; ++i)
  {
    history.Learn(MakeStretch(0, kTuesdayRush, 3.0));
    for (int road = 1; road < 8; ++road)
      history.Learn(MakeStretch(600.0 * road, kTuesdayNoon, 1.0));
  }
  TEST_ALMOST_EQUAL_ABS(GetFactor(history, 0, kTuesdayRush), 3.0, 0.15, ());
  TEST_ALMOST_EQUAL_ABS(GetFactor(history, 1200, kTuesdayNoon), 1.0, 0.05, ());
}

UNIT_TEST(DriveHistory_AlwaysSlowRoadInRush)
{
  DriveHistory history;
  for (int i = 0; i < 40; ++i)
  {
    history.Learn(MakeStretch(0, kTuesdayNoon, 2.0));
    for (int road = 1; road < 8; ++road)
    {
      history.Learn(MakeStretch(600.0 * road, kTuesdayNoon, 1.0));
      history.Learn(MakeStretch(600.0 * road, kTuesdayRush, 2.0));
    }
  }
  // Never driven in the rush hour: slower than at noon, but not twice as slow as the others.
  double const factor = GetFactor(history, 0, kTuesdayRush);
  TEST_GREATER(factor, 2.0, ());
  TEST_LESS(factor, 3.1, ());
}

UNIT_TEST(DriveHistory_ForgetsRareRoads)
{
  DriveHistory history;
  for (int i = 0; i < 5; ++i)
    history.Learn(MakeStretch(0, kTuesdayRush, 2.0));
  double const before = GetFactor(history, 0, kTuesdayRush);
  auto const countRoads = [&history]
  {
    std::string const data = history.Serialize();
    size_t count = 0;
    for (size_t pos = data.find("road "); pos != std::string::npos; pos = data.find("road ", pos + 1))
      ++count;
    return count;
  };
  // More roads than are kept, each driven once.
  for (int i = 0; i < 60000; ++i)
  {
    auto const from = m2::PointD(-89.997 + 0.006 * (i % 300), -59.998 + 0.006 * (i / 300));
    history.Learn({from, from + m2::PointD(0.0, 0.001), kTuesdayNoon, 60.0, 60.0});
  }
  TEST_ALMOST_EQUAL_ABS(GetFactor(history, 0, kTuesdayRush), before, 0.05, ());
  // Only the half with the least driving goes, not every road driven once.
  TEST_GREATER(countRoads(), 20000, ());
  TEST_LESS(countRoads(), 60000, ());
}

UNIT_TEST(DriveHistory_OneAccident)
{
  DriveHistory history;
  for (int i = 0; i < 10; ++i)
    history.Learn(MakeStretch(300.0 * i, kTuesdayRush, 3.0));
  // Another street in the same area.
  TEST_LESS(GetFactor(history, 4200, kTuesdayRush), 1.5, ());
  TEST_LESS(GetFactor(history, 4200, kTuesdayNoon), 1.4, ());
}

UNIT_TEST(DriveHistory_HoursAndWeekdays)
{
  DriveHistory history;
  for (int i = 0; i < 20; ++i)
  {
    history.Learn(MakeStretch(0, kTuesdayRush, 2.0));
    history.Learn(MakeStretch(0, kTuesdayNoon, 1.0));
    history.Learn(MakeStretch(0, kSundayRush, 0.8));
  }
  TEST_GREATER(GetFactor(history, 0, kTuesdayRush), 1.7, ());
  TEST_ALMOST_EQUAL_ABS(GetFactor(history, 0, kTuesdayNoon), 1.0, 0.15, ());
  TEST_LESS(GetFactor(history, 0, kSundayRush), 0.95, ());
  // Another workday is closer to Tuesday than Sunday is.
  TEST_GREATER(GetFactor(history, 0, {4, 8.5, 10}), 1.5, ());
}

UNIT_TEST(DriveHistory_SimilarPlaces)
{
  DriveHistory history;
  // The streets around are slow, the one at 1500 m was never driven.
  for (int i = 0; i < 20; ++i)
    for (double const atM : {0.0, 700.0, 2500.0})
      history.Learn(MakeStretch(atM, kTuesdayRush, 1.8));
  TEST_GREATER(GetFactor(history, 1500, kTuesdayRush), 1.5, ());
  // Another city learns only a bit.
  double const elsewhere = GetFactor(history, 0, kTuesdayRush, 5.0);
  TEST_GREATER(elsewhere, 1.0, ());
  TEST_LESS(elsewhere, 1.35, ());
}

UNIT_TEST(DriveHistory_Direction)
{
  DriveHistory history;
  for (int i = 0; i < 20; ++i)
  {
    history.Learn({RoadPoint(0), RoadPoint(500), kTuesdayRush, 60.0, 150.0});
    history.Learn({RoadPoint(500), RoadPoint(0), kTuesdayRush, 60.0, 60.0});
  }
  double const there = history.GetFactor(RoadPoint(0), RoadPoint(500), kTuesdayRush);
  double const back = history.GetFactor(RoadPoint(500), RoadPoint(0), kTuesdayRush);
  TEST_GREATER(there, back + 0.8, ());
}

UNIT_TEST(DriveHistory_FollowsChanges)
{
  DriveHistory history;
  for (int i = 0; i < 100; ++i)
    history.Learn(MakeStretch(0, kTuesdayRush, 2.0));
  for (int i = 0; i < 40; ++i)
    history.Learn(MakeStretch(0, kTuesdayRush, 1.0));
  TEST_ALMOST_EQUAL_ABS(GetFactor(history, 0, kTuesdayRush), 1.0, 0.2, ());
}

UNIT_TEST(DriveHistory_PartOfMonth)
{
  DriveHistory history;
  LocalMoment const begin{2, 8.5, 3};
  LocalMoment const end{2, 8.5, 28};
  for (int i = 0; i < 300; ++i)
  {
    history.Learn(MakeStretch(0, begin, 1.2));
    history.Learn(MakeStretch(0, end, 1.0));
  }
  TEST_GREATER(GetFactor(history, 0, begin), GetFactor(history, 0, end) + 0.08, ());
}

UNIT_TEST(DriveHistory_Mistakes)
{
  DriveHistory history;
  history.Learn(MakeStretch(0, kTuesdayRush, 0.01));
  history.Learn(MakeStretch(0, kTuesdayRush, 100.0));
  history.Learn({RoadPoint(0), RoadPoint(500), kTuesdayRush, 0.0, 60.0});
  TEST_EQUAL(GetFactor(history, 0, kTuesdayRush), 1.0, ());
}

UNIT_TEST(DriveHistory_DisableAndErase)
{
  DriveHistory history;
  for (int i = 0; i < 10; ++i)
    history.Learn(MakeStretch(0, kTuesdayRush, 2.0));
  history.AddTrip({1000, 600.0, 500.0, 700.0});
  double const learned = GetFactor(history, 0, kTuesdayRush);

  history.SetEnabled(false);
  history.Learn(MakeStretch(0, kTuesdayRush, 4.0));
  history.AddTrip({2000, 600.0, 500.0, 700.0});
  TEST_EQUAL(GetFactor(history, 0, kTuesdayRush), 1.0, ());

  history.SetEnabled(true);
  TEST_EQUAL(GetFactor(history, 0, kTuesdayRush), learned, ());
  TEST_EQUAL(history.GetTrips().size(), 1, ());

  history.Erase();
  TEST_EQUAL(GetFactor(history, 0, kTuesdayRush), 1.0, ());
  TEST(history.GetTrips().empty(), ());
}

UNIT_TEST(DriveHistory_Serialize)
{
  DriveHistory history;
  for (int i = 0; i < 10; ++i)
    history.Learn(MakeStretch(100.0 * i, kTuesdayRush, 1.7));
  history.AddTrip({1000, 600.5, 500.0, 700.0});

  DriveHistory copy;
  TEST(copy.Deserialize(history.Serialize()), ());
  TEST_ALMOST_EQUAL_ABS(GetFactor(copy, 0, kTuesdayRush), GetFactor(history, 0, kTuesdayRush), 0.001, ());
  TEST(copy.GetTrips() == history.GetTrips(), ());

  for (auto const * broken : {"", "something else", "drives1\nroad 12", "drives1\ntrip 1 2 x 4", "drives1\nwhat 1"})
  {
    TEST(!copy.Deserialize(broken), (broken));
    TEST_EQUAL(copy.GetTrips().size(), 1, (broken));
  }
}

// Weeks of driving to work and back over made-up roads: the promised times get closer to the real ones.
UNIT_TEST(DriveHistory_ErrorGoesDown)
{
  size_t constexpr kStretches = 16;
  auto const realRatio = [](size_t stretch, LocalMoment const & m, int day)
  {
    double const road = 0.9 + 0.1 * (stretch % 5);
    bool const isRush = m.m_weekday != 0 && m.m_weekday != 6 && m.m_hour < 10.0;
    // Another traffic light or another jam every day.
    double const chance = 0.15 * std::sin(12.9898 * stretch + 78.233 * day);
    return road * (isRush ? 1.5 : 1.0) + chance;
  };

  DriveHistory history;
  std::vector<double> weekErrors;
  for (int week = 0; week < 6; ++week)
  {
    double error = 0.0;
    for (int weekday = 1; weekday <= 5; ++weekday)
    {
      for (double const hour : {8.5, 18.5})
      {
        int const day = 7 * week + weekday;
        LocalMoment const moment{weekday, hour, day % 30 + 1};
        double promised = 0.0;
        double actual = 0.0;
        for (size_t i = 0; i < kStretches; ++i)
        {
          promised += 60.0 * GetFactor(history, 500.0 * i, moment);
          actual += 60.0 * realRatio(i, moment, day);
        }
        for (size_t i = 0; i < kStretches; ++i)
          history.Learn(MakeStretch(500.0 * i, moment, realRatio(i, moment, day)));
        error += std::abs(promised - actual) / actual / 10.0;
      }
    }
    weekErrors.push_back(error);
  }
  TEST_LESS(weekErrors[1], weekErrors[0], (weekErrors));
  TEST_LESS(weekErrors.back(), 0.06, (weekErrors));
}

int64_t constexpr kDeparture = 1800000000;

// 5 km to the north at the calculated speed of 10 m/s.
Route MakeRoute(bool hasCalculatedTimes = true)
{
  size_t constexpr kSegments = 50;
  std::vector<m2::PointD> points = {RoadPoint(0)};
  std::vector<double> times;
  for (size_t i = 0; i < kSegments; ++i)
  {
    // As in the real routes the first segment is only a point.
    points.push_back(RoadPoint(100.0 * i));
    times.push_back(10.0 * i);
  }

  std::vector<RouteSegment> segments;
  RouteSegmentsFrom({}, points, {}, {}, segments);
  FillSegmentInfo(times, segments);

  Route route;
  route.SetRoutingSettings(GetRoutingSettings(VehicleType::Car));
  route.SetGeometry(points.begin(), points.end());
  route.SetSubroutes(std::vector<Route::SubrouteAttrs>(
      {Route::SubrouteAttrs(geometry::PointWithAltitude(points.front(), 0),
                            geometry::PointWithAltitude(points.back(), 0), 0, segments.size())}));
  route.SetRouteSegments(std::move(segments));
  if (hasCalculatedTimes)
    route.SetCalculatedTimes(std::move(times), kDeparture);
  return route;
}

class Drive
{
public:
  explicit Drive(bool hasCalculatedTimes = true)
    : m_route(MakeRoute(hasCalculatedTimes))
    , m_recorder(m_history, [this]() { ++m_savesCount; })
  {}

  void MoveTo(double metres, double speedMpS, bool isOnRoute = true)
  {
    while (m_atM < metres)
    {
      m_atM = std::min(metres, m_atM + speedMpS);
      m_time += 1.0;
      Send(isOnRoute);
    }
  }

  void Stay(int seconds)
  {
    for (int i = 0; i < seconds; ++i)
    {
      m_time += 1.0;
      Send();
    }
  }

  void Send(bool isOnRoute = true)
  {
    auto const point = RoadPoint(m_atM);
    location::GpsInfo info;
    info.m_latitude = mercator::YToLat(point.y);
    info.m_longitude = mercator::XToLon(point.x);
    info.m_horizontalAccuracy = 5;
    info.m_timestamp = m_time;
    TEST(m_route.MoveIterator(info), (m_atM));
    m_recorder.OnPosition(isOnRoute ? &m_route : nullptr, point, m_time);
  }

  double GetFactorHere() const { return GetFactor(m_history, 1000.0, ToLocalMoment(static_cast<int64_t>(m_time))); }

  DriveHistory m_history;
  Route m_route;
  DriveRecorder m_recorder;
  int m_savesCount = 0;
  double m_atM = 0.0;
  double m_time = kDeparture;
};

UNIT_TEST(DriveRecorder_SlowDrive)
{
  Drive drive;
  drive.Send();
  drive.MoveTo(4900, 5.0);
  TEST(drive.m_history.GetTrips().empty(), ());
  drive.m_recorder.OnArrived(drive.m_time);

  auto const trips = drive.m_history.GetTrips();
  TEST_EQUAL(trips.size(), 1, ());
  TEST_ALMOST_EQUAL_ABS(trips[0].m_promisedS, 487.0, 3.0, ());
  TEST_ALMOST_EQUAL_ABS(trips[0].m_calculatedS, 487.0, 3.0, ());
  TEST_ALMOST_EQUAL_ABS(trips[0].m_actualS, 974.0, 6.0, ());
  TEST_GREATER(drive.GetFactorHere(), 1.1, ());
  TEST_EQUAL(drive.m_savesCount, 1, ());
}

UNIT_TEST(DriveRecorder_BreakTeachesNothing)
{
  Drive drive;
  drive.Send();
  drive.MoveTo(2100, 10.0);
  drive.Stay(1200);
  drive.MoveTo(4900, 10.0);
  drive.m_recorder.OnArrived(drive.m_time);
  TEST(drive.m_history.GetTrips().empty(), ());
  TEST_ALMOST_EQUAL_ABS(drive.GetFactorHere(), 1.0, 0.03, ());
  // The rest of the drive counts.
  TEST_EQUAL(drive.m_savesCount, 1, ());
}

UNIT_TEST(DriveRecorder_WaitBeforeDeparture)
{
  Drive drive;
  drive.Send();
  drive.Stay(600);
  drive.MoveTo(4900, 10.0);
  drive.m_recorder.OnArrived(drive.m_time);
  auto const trips = drive.m_history.GetTrips();
  TEST_EQUAL(trips.size(), 1, ());
  TEST_ALMOST_EQUAL_ABS(trips[0].m_actualS, 487.0, 5.0, ());
}

UNIT_TEST(DriveRecorder_WaitInFrontOfTheGarage)
{
  Drive drive;
  drive.Send();
  drive.MoveTo(60, 5.0);
  drive.Stay(600);
  drive.MoveTo(4900, 10.0);
  drive.m_recorder.OnArrived(drive.m_time);
  auto const trips = drive.m_history.GetTrips();
  TEST_EQUAL(trips.size(), 1, ());
  TEST_ALMOST_EQUAL_ABS(trips[0].m_actualS, 481.0, 5.0, ());
}

UNIT_TEST(DriveRecorder_LongStopLaterNearTheStart)
{
  Drive drive;
  drive.Send();
  // A slow start: the stop begins long after the departure, although still near it.
  drive.MoveTo(200, 2.0);
  drive.Stay(600);
  drive.MoveTo(4900, 10.0);
  drive.m_recorder.OnArrived(drive.m_time);
  // A break and not a new departure, so the trip isn't kept.
  TEST(drive.m_history.GetTrips().empty(), ());
}

UNIT_TEST(DriveRecorder_EstimatedPositionsInTunnel)
{
  Drive drive;
  drive.Send();
  drive.MoveTo(1000, 10.0);
  double const before = drive.GetFactorHere();
  // The session passes no route with the estimated positions, however slow they are.
  drive.MoveTo(3000, 4.0, false /* isOnRoute */);
  TEST_ALMOST_EQUAL_ABS(drive.GetFactorHere(), before, 0.001, ());
  drive.MoveTo(4900, 10.0);
  drive.m_recorder.OnArrived(drive.m_time);
  TEST_ALMOST_EQUAL_ABS(drive.GetFactorHere(), 1.0, 0.03, ());
  // The trip itself has real times at both ends.
  TEST_EQUAL(drive.m_history.GetTrips().size(), 1, ());
}

UNIT_TEST(DriveRecorder_PredictedPositions)
{
  Drive drive;
  drive.Send();
  double constexpr kSpeedMpS = 5.0;
  while (drive.m_atM < 4900.0)
  {
    drive.MoveTo(drive.m_atM + kSpeedMpS, kSpeedMpS);
    // The next measured position comes a bit late, after a prediction for a later moment.
    double const atM = drive.m_atM;
    double const time = drive.m_time;
    drive.m_atM += kSpeedMpS * 1.05;
    drive.m_time += 1.05;
    drive.Send();
    drive.m_atM = atM;
    drive.m_time = time;
  }
  // As much as without predictions: no stretch is lost.
  TEST_GREATER(drive.GetFactorHere(), 1.1, ());
}

UNIT_TEST(DriveRecorder_ShortStopsTeachNothing)
{
  Drive drive;
  drive.Send();
  // The driver starts the navigation and gets ready.
  drive.Stay(150);
  drive.MoveTo(1200, 10.0);
  // Someone gets out.
  drive.Stay(150);
  drive.MoveTo(4900, 10.0);
  for (double const atM : {0.0, 1000.0, 2000.0})
    TEST_ALMOST_EQUAL_ABS(GetFactor(drive.m_history, atM, ToLocalMoment(kDeparture)), 1.0, 0.05, (atM));
}

UNIT_TEST(DriveRecorder_RedLightCounts)
{
  Drive drive;
  // From here the middle of the stretch with the light is far from the borders of the road cells.
  drive.m_atM = 200.0;
  drive.Send();
  drive.MoveTo(1200, 10.0);
  drive.Stay(80);
  drive.MoveTo(4900, 10.0);
  TEST_GREATER(GetFactor(drive.m_history, 750.0, ToLocalMoment(kDeparture)), 1.2, ());
}

UNIT_TEST(DriveRecorder_PlannedForAnotherHour)
{
  Drive drive;
  drive.m_time += 2 * 3600;
  drive.Send();
  drive.MoveTo(4900, 5.0);
  drive.m_recorder.OnArrived(drive.m_time);
  TEST_EQUAL(drive.GetFactorHere(), 1.0, ());
}

UNIT_TEST(DriveRecorder_AbandonedTrip)
{
  Drive drive;
  drive.Send();
  drive.MoveTo(3000, 5.0);
  drive.m_recorder.OnStopped();
  // The driven roads count, the trip does not.
  TEST(drive.m_history.GetTrips().empty(), ());
  TEST_GREATER(drive.GetFactorHere(), 1.05, ());
  TEST_EQUAL(drive.m_savesCount, 1, ());
}

UNIT_TEST(DriveRecorder_NotACarRoute)
{
  Drive drive(false /* hasCalculatedTimes */);
  drive.Send();
  drive.MoveTo(4900, 5.0);
  drive.m_recorder.OnArrived(drive.m_time);
  TEST(drive.m_history.GetTrips().empty(), ());
  TEST_EQUAL(drive.GetFactorHere(), 1.0, ());
  TEST_EQUAL(drive.m_savesCount, 0, ());
}
}  // namespace drive_history_tests
