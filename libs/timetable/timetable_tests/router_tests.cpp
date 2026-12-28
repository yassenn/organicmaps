#include "testing/testing.hpp"

#include "timetable/timetable_tests/test_file.hpp"

#include "routing/route.hpp"
#include "routing/routing_helpers.hpp"
#include "routing/timetable_router.hpp"

#include "platform/platform.hpp"

#include "geometry/mercator.hpp"

#include <filesystem>
#include <fstream>
#include <functional>

namespace timetable_router_tests
{
using namespace routing;
using timetable::Kind;
using timetable::Timetable;
using timetable_tests::Builder;

int64_t constexpr kDay = int64_t{Builder::kFirstDay + 2} * 86400;

int64_t At(int hours, int minutes)
{
  return kDay + hours * 3600 + minutes * 60;
}

/// Answers each request with a line to the finish that takes the given time.
class FakeRouter : public IRouter
{
public:
  using Fn = std::function<std::pair<RouterResultCode, double>(m2::PointD const & from, m2::PointD const & to)>;
  explicit FakeRouter(Fn fn) : m_fn(std::move(fn)) {}

  std::string GetName() const override { return "fake"; }
  void ClearState() override {}
  void SetGuides(GuidesTracks &&) override {}
  RouterResultCode CalculateRoute(Checkpoints const & points, m2::PointD const &, bool, bool,
                                  RouterDelegate const & delegate, RoutesResult & result) override
  {
    auto const [code, seconds] = m_fn(points.GetStart(), points.GetFinish());
    if (code != RouterResultCode::NoError)
      return code;
    geometry::PointWithAltitude const from(points.GetStart()), to(points.GetFinish());
    std::vector<RouteSegment> segments;
    for (auto const & p : {from, geometry::PointWithAltitude((from.GetPoint() + to.GetPoint()) / 2), to})
      segments.emplace_back(Segment(kFakeNumMwmId, 0, 0, false), turns::TurnItem(), p, RouteSegment::RoadNameInfo());
    FillSegmentInfo({0, seconds / 2, seconds}, segments);
    Route route;
    route.SetRouteSegments(std::move(segments));
    route.SetSubroutes(std::vector<RouteBase::SubrouteAttrs>{{from, to, 0, 3}});
    result.MakeFrom(GetName(), std::move(route));
    delegate.OnRouteAdded(result);  // Like the real one, before it returns.
    return code;
  }
  bool FindClosestProjectionToRoad(m2::PointD const &, m2::PointD const &, double, EdgeProj &) override
  {
    return false;
  }

private:
  Fn m_fn;
};

/// A folder with timetables that is removed afterwards.
class Folder
{
public:
  Folder() : m_path(GetPlatform().TmpDir() + "timetable_router_test") { std::filesystem::create_directories(m_path); }
  ~Folder()
  {
    std::error_code ignored;
    std::filesystem::remove_all(m_path, ignored);
  }
  void Write(std::string const & name, std::vector<uint8_t> const & data) const
  {
    std::ofstream(m_path + "/" + name, std::ios::binary)
        .write(reinterpret_cast<char const *>(data.data()), static_cast<std::streamsize>(data.size()));
  }

  std::string const m_path;
};

ms::LatLon const kA(40.0, -3.0), kB(40.0, -2.8);
Checkpoints const kTrip(mercator::FromLatLon(40.003, -3.0), mercator::FromLatLon(40.003, -2.8));

std::vector<uint8_t> MakeTrains()
{
  Builder builder;
  auto const a = builder.AddStop(kA.m_lat, kA.m_lon, "A"), b = builder.AddStop(kB.m_lat, kB.m_lon, "B");
  std::vector<Builder::TestTrip> trips;
  for (uint16_t start : {485, 510, 540})
  {
    uint16_t const end = start + 20;
    trips.push_back({{{start, start}, {end, end}}, {2}, "T"});
  }
  builder.AddPattern(Kind::Rail, {a, b}, trips);
  return builder.Build();
}

struct Env
{
  /// |walk| is for the pedestrian router.
  explicit Env(FakeRouter::Fn walk)
    : m_store(std::make_shared<TimetableStore>(m_folder.m_path))
    , m_router(m_store,
               std::make_unique<FakeRouter>(
                   [this](auto const &, auto const &)
  {
    ++m_transitRequests;
    return std::pair(RouterResultCode::NoError, 1000.0);
  }),
               [walk] { return std::make_unique<FakeRouter>(walk); })
  {}

  RoutesResult Find(int64_t time, bool isArriveBy = false, Checkpoints const & points = kTrip)
  {
    m_store->SetTime({false, isArriveBy, time});
    RoutesResult result;
    TEST_EQUAL(m_router.CalculateRoute(points, {}, false, true, m_delegate, result), RouterResultCode::NoError, ());
    TEST(result.IsValid(), ());
    return result;
  }

  Folder m_folder;
  std::shared_ptr<TimetableStore> m_store;
  int m_transitRequests = 0;
  RouterDelegate m_delegate;
  TimetableRouter m_router;
};

UNIT_TEST(TimetableRouter_MeasuredWalkMissesTheFirstTrain)
{
  // 330 m in a straight line, but the way on the map takes 20 minutes. The train at 8:05 can't be caught at 8:00.
  Env env([](auto const &, auto const &) { return std::pair(RouterResultCode::NoError, 1200.0); });
  env.m_folder.Write("x.sctt", MakeTrains());
  auto const result = env.Find(At(8, 0));
  TEST_EQUAL(static_cast<int>(result.m_timetableStatus), static_cast<int>(TimetableStatus::Trips), ());
  auto const & route = result.GetActive();
  auto const & trip = *route.GetTimetableTrip();
  TEST_EQUAL(trip.m_legs.size(), 3, ());
  TEST_EQUAL(trip.m_legs[1].m_start, At(8, 30), ());
  TEST_EQUAL(trip.m_start, At(8, 10), ());
  TEST_EQUAL(trip.m_end, At(9, 10), ());
  TEST(!trip.m_legs[0].m_isEstimate && !trip.m_legs[2].m_isEstimate, ());
  TEST_EQUAL(trip.m_legs[1].m_stops.front().m_name, "A", ());
  TEST_EQUAL(trip.m_legs[1].m_stops.back().m_time, At(8, 50), ());
  TEST_EQUAL(trip.m_feeds.size(), 1, ());
  TEST(trip.IsTimeKnown(), ());

  // The line on the map: each leg has its part, and the time runs with it.
  auto const & segments = route.GetRouteSegments();
  TEST_EQUAL(trip.m_legs.back().m_endSegment, segments.size(), ());
  TEST_ALMOST_EQUAL_ABS(segments[trip.m_legs[0].m_endSegment - 1].GetTimeFromBeginningSec(), 1200.0, 1.0, ());
  TEST_ALMOST_EQUAL_ABS(segments[trip.m_legs[1].m_endSegment - 1].GetTimeFromBeginningSec(), 2400.0, 1.0, ());
  TEST_ALMOST_EQUAL_ABS(route.GetTotalTimeSec(), 3600.0, 1.0, ());
  TEST(segments.back().GetJunction().GetPoint().EqualDxDy(kTrip.GetFinish(), 1e-6), ());

  // The app asks each built route for its next turn.
  double meters = 0;
  turns::TurnItem turn;
  Route(route).GetNearestTurn(meters, turn);
  TEST_EQUAL(turn.m_pedestrianTurn, turns::PedestrianDirection::ReachedYourDestination, ());
  TEST_GREATER(meters, 0, ());
}

UNIT_TEST(TimetableRouter_FileIsReplacedDuringASearch)
{
  // The download is written next to the file in use and gets its name when it is whole.
  Folder const folder;
  TimetableStore store(folder.m_path);
  folder.Write("x.sctt", MakeTrains());
  auto const old = store.GetPlanner();
  TEST(old, ());

  timetable::Query query;
  query.m_from = {40.003, -3.0};
  query.m_to = {40.003, -2.8};
  query.m_time = At(8, 0);
  size_t checks = 0;
  query.m_isCancelled = [&]
  {
    if (++checks == 1)
    {
      folder.Write("x.sctt.download", Builder().Build());  // Without any trip.
      TEST(store.GetPlanner() == old, ("A download is not a timetable yet"));
      std::filesystem::rename(folder.m_path + "/x.sctt.download", folder.m_path + "/x.sctt");
      TEST(store.GetPlanner() != old, ());
    }
    return false;
  };
  auto const during = old->Find(query);
  TEST_GREATER(checks, 0, ());
  TEST(during.m_status == timetable::Status::Ok && !during.m_journeys.empty(), (during.m_status));
  TEST(store.GetPlanner()->Find(query).m_status == timetable::Status::NoStopsNearStart, ());
}

UNIT_TEST(TimetableRouter_StopsWithTheSearchItIsPartOf)
{
  RouterDelegate whole, part;
  part.SetParent(whole);
  part.SetTimeout(1000);
  TEST(!part.IsCancelled() && !part.GetCancellable().IsCancelled(), ());
  whole.Cancel();
  TEST(part.IsCancelled() && part.GetCancellable().IsCancelled(), ());
}

UNIT_TEST(TimetableRouter_NoMapKeepsTheEstimate)
{
  Env env([](auto const &, auto const &) { return std::pair(RouterResultCode::NeedMoreMaps, 0.0); });
  env.m_folder.Write("x.sctt", MakeTrains());
  auto const result = env.Find(At(8, 0));
  auto const & trip = *result.GetActive().GetTimetableTrip();
  TEST(trip.m_legs[0].m_isEstimate, ());
  TEST_EQUAL(trip.m_legs[1].m_start, At(8, 30), ());  // 6 minutes to the station, the train of 8:05 is gone.

  auto const byNine = env.Find(At(9, 0), true /* isArriveBy */);
  for (auto const & route : byNine.m_routes)
    if (route.GetTimetableTrip())
      TEST_LESS_OR_EQUAL(route.GetTimetableTrip()->m_end, At(9, 0), ());
}

UNIT_TEST(TimetableRouter_WithoutTripsTheOldRouteStays)
{
  Env env([](auto const &, auto const &) { return std::pair(RouterResultCode::RouteNotFound, 0.0); });
  auto const status = [&](int64_t time, Checkpoints const & points = kTrip)
  {
    env.m_transitRequests = 0;
    std::vector<TimetableStatus> given;
    env.m_delegate.SetRouteAddedCallback([&given](RoutesResult const & r) { given.push_back(r.m_timetableStatus); });
    auto const result = env.Find(time, false, points);
    TEST_EQUAL(given.size(), 1, ());
    TEST(given[0] == result.m_timetableStatus && env.m_store->GetLastStatus() == given[0], ());
    TEST(!result.GetActive().GetTimetableTrip(), ());
    TEST_EQUAL(env.m_transitRequests, 1, ());
    return static_cast<int>(result.m_timetableStatus);
  };
  TEST_EQUAL(status(At(8, 0)), static_cast<int>(TimetableStatus::NoTimetable), ());

  env.m_folder.Write("bad.sctt", {1, 2, 3});
  TEST_EQUAL(status(At(8, 0)), static_cast<int>(TimetableStatus::NoTimetable), ());

  // A new file is noticed without a restart. Nobody can walk to its station: there is no way.
  env.m_folder.Write("x.sctt", MakeTrains());
  TEST_EQUAL(status(At(8, 0)), static_cast<int>(TimetableStatus::NoTrips), ());
  TEST_EQUAL(status(At(8, 0) + int64_t{300} * 86400), static_cast<int>(TimetableStatus::OutOfDate), ());

  // Stops on the way are not searched in timetables.
  TEST_EQUAL(status(At(8, 0), Checkpoints({kTrip.GetStart(), mercator::FromLatLon(40.0, -2.9), kTrip.GetFinish()})),
             static_cast<int>(TimetableStatus::StopsOnTheWay), ());
}
}  // namespace timetable_router_tests
