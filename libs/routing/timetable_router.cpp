#include "routing/timetable_router.hpp"

#include "routing/route.hpp"
#include "routing/routing_helpers.hpp"

#include "geometry/mercator.hpp"

#include "base/logging.hpp"
#include "base/scope_guard.hpp"
#include "base/stl_helpers.hpp"
#include "base/timer.hpp"

#include <algorithm>
#include <cmath>
#include <ctime>
#include <iomanip>
#include <sstream>

namespace routing
{
using namespace timetable;

namespace
{
double constexpr kMinMeasuredWalkM = 30.0;
// A platform may have no way on the map to a stop next to it, although people simply walk there.
double constexpr kSurelyWalkableM = 150.0;
size_t constexpr kMaxSearches = 12;
double constexpr kMaxMeasureSec = 8.0;
uint32_t constexpr kMaxOneWalkSec = 3;
// The local lines of a city without a timetable may be faster than what the timetables know.
double constexpr kMaxLocalTripM = 60000.0;

TimetableStatus GetStatus(Status status)
{
  switch (status)
  {
  case Status::Ok: return TimetableStatus::Trips;
  case Status::NoStopsNearStart:
  case Status::NoStopsNearFinish: return TimetableStatus::NoTimetable;
  case Status::OutOfDate: return TimetableStatus::OutOfDate;
  case Status::NoTrips:
  case Status::Cancelled: return TimetableStatus::NoTrips;
  }
  UNREACHABLE();
}

std::string GetColor(Line const & line)
{
  if (!line.m_hasColor)
    return {};
  std::ostringstream os;
  os << '#' << std::uppercase << std::hex << std::setw(6) << std::setfill('0') << (line.m_color & 0xFFFFFF);
  return os.str();
}

bool HasVehicle(RouteBase const & route)
{
  return base::AnyOf(route.GetRouteSegments(), [](RouteSegment const & s) { return s.HasTransitInfo(); });
}

/// Collects the points of the trip with their times.
class RouteBuilder
{
public:
  explicit RouteBuilder(m2::PointD const & start) : m_start(start) { Add(start, 0); }

  /// Adds the way of a leg, the time in proportion to the distance. Returns the length in meters.
  double AddLeg(std::vector<m2::PointD> const & path, double begin, double end)
  {
    double length = 0;
    m2::PointD last = m_last;
    for (auto const & point : path)
    {
      length += mercator::DistanceOnEarth(last, point);
      last = point;
    }
    double passed = 0;
    for (auto const & point : path)
    {
      if (point.EqualDxDy(m_last, mercator::kPointEqualityEps))
        continue;
      passed += mercator::DistanceOnEarth(m_last, point);
      Add(point, length > 0 ? begin + (end - begin) * std::min(passed / length, 1.0) : end);
    }
    return length;
  }

  size_t GetCount() const { return m_segments.size(); }

  RouteBase Finish(double totalSeconds)
  {
    // Whoever looks for the next turn relies on this one.
    auto const count = static_cast<uint32_t>(m_segments.size());
    m_segments.pop_back();
    AddSegment(turns::TurnItem(count, turns::PedestrianDirection::ReachedYourDestination), m_last);

    m_times.back() = std::max(m_times.back(), totalSeconds);
    FillSegmentInfo(m_times, m_segments);
    Route route;
    geometry::PointWithAltitude const start(m_start), finish(m_last);
    route.SetRouteSegments(std::move(m_segments));
    route.SetSubroutes(std::vector<RouteBase::SubrouteAttrs>{{start, finish, 0, count}});
    return static_cast<RouteBase &&>(route);
  }

private:
  void Add(m2::PointD const & point, double time)
  {
    auto const index = static_cast<uint32_t>(m_segments.size() + 1);
    AddSegment(turns::TurnItem(index, turns::PedestrianDirection::None), point);
    m_times.push_back(m_times.empty() ? time : std::max(time, m_times.back()));
    m_last = point;
  }

  void AddSegment(turns::TurnItem const & turn, m2::PointD const & point)
  {
    m_segments.emplace_back(Segment(kFakeNumMwmId, 0, 0, false), turn, geometry::PointWithAltitude(point),
                            RouteSegment::RoadNameInfo());
  }

  m2::PointD const m_start;
  m2::PointD m_last;
  std::vector<RouteSegment> m_segments;
  std::vector<double> m_times;
};
}  // namespace

TimetableRouter::TimetableRouter(std::shared_ptr<TimetableStore> store, std::unique_ptr<IRouter> transit,
                                 MakeRouterFn makePedestrian)
  : m_store(std::move(store))
  , m_transit(std::move(transit))
  , m_makePedestrian(std::move(makePedestrian))
{
  CHECK(m_store && m_transit && m_makePedestrian, ());
}

void TimetableRouter::ClearState()
{
  m_transit->ClearState();
  m_pedestrian.reset();
}

void TimetableRouter::SetGuides(GuidesTracks && guides)
{
  m_transit->SetGuides(std::move(guides));
}

bool TimetableRouter::FindClosestProjectionToRoad(m2::PointD const & point, m2::PointD const & direction, double radius,
                                                  EdgeProj & proj)
{
  return m_transit->FindClosestProjectionToRoad(point, direction, radius, proj);
}

std::optional<TimetableRouter::MeasuredWalk> TimetableRouter::MeasureWalk(m2::PointD const & from,
                                                                          m2::PointD const & to, double straightMeters,
                                                                          uint32_t timeoutSec,
                                                                          RouterDelegate const & parent)
{
  if (!m_pedestrian)
  {
    m_pedestrian = m_makePedestrian();
    m_pedestrian->KeepGraph(true);
  }

  // Not the delegate of the whole search: neither the progress nor the route of a walk is for the user.
  RouterDelegate delegate;
  delegate.SetParent(parent);
  delegate.SetTimeout(timeoutSec);
  RoutesResult result;
  auto const code = m_pedestrian->CalculateRoute(Checkpoints(from, to), {}, false /* adjustToPrevRoute */,
                                                 false /* needAlternatives */, delegate, result);
  MeasuredWalk walk;
  if (code == RouterResultCode::RouteNotFound && !delegate.IsCancelled() && straightMeters > kSurelyWalkableM)
  {
    walk.m_walk.m_isPossible = false;
    return walk;
  }
  if ((code != RouterResultCode::NoError && code != RouterResultCode::HasWarnings) || !result.IsValid())
    return {};

  auto const & route = result.GetActive();
  walk.m_walk.m_minutes = static_cast<uint32_t>(std::ceil(route.GetTotalTimeSec() / 60));
  walk.m_path.push_back(from);
  route.ForEachPoint([&walk](geometry::PointWithAltitude const & p) { walk.m_path.push_back(p.GetPoint()); });
  walk.m_path.push_back(to);
  return walk;
}

Result TimetableRouter::FindTrips(Planner const & planner, Query & query, MeasuredWalks & walks,
                                  RouterDelegate const & delegate)
{
  base::Timer timer;
  auto result = planner.Find(query);
  // The walks of one search share the road graph, the next search loads it anew.
  SCOPE_GUARD(dropGraph, [this]
  {
    if (m_pedestrian)
      m_pedestrian->KeepGraph(false);
  });
  if (m_pedestrian)
    m_pedestrian->KeepGraph(true);
  // The search estimates the walks. The ones it wants to use are measured on the map and it searches again, so that
  // the first vehicle can really be caught.
  for (size_t i = 1; i < kMaxSearches && result.m_status == Status::Ok; ++i)
  {
    bool isChanged = false;
    for (auto const & journey : result.m_journeys)
    {
      for (auto const & leg : journey.m_legs)
      {
        double const left = kMaxMeasureSec - timer.ElapsedSeconds();
        WalkKey const key(leg.m_from, leg.m_to);
        if (!leg.m_isWalk || leg.m_straightMeters < kMinMeasuredWalkM || walks.contains(key) || left < 1.0)
          continue;
        if (delegate.IsCancelled())
          return {Status::Cancelled, {}};

        auto const point = [&](StopId stop)
        {
          return mercator::FromLatLon(stop == kStart    ? query.m_from
                                      : stop == kFinish ? query.m_to
                                                        : planner.GetPoint(stop));
        };
        auto measured = MeasureWalk(point(leg.m_from), point(leg.m_to), leg.m_straightMeters,
                                    std::min(kMaxOneWalkSec, static_cast<uint32_t>(left)), delegate);
        if (measured)
        {
          query.m_walks[key] = measured->m_walk;
          isChanged = true;
        }
        walks.emplace(key, measured ? std::move(*measured) : MeasuredWalk());
      }
    }
    if (!isChanged)
      break;
    result = planner.Find(query);
  }
  return result;
}

RouteBase TimetableRouter::MakeRoute(Planner const & planner, Query const & query, Journey const & journey,
                                     MeasuredWalks const & walks)
{
  auto trip = std::make_shared<TimetableTrip>();
  trip->m_start = journey.m_start;
  trip->m_end = journey.m_end;
  trip->m_walkSeconds = journey.m_walkSeconds;
  trip->m_rides = journey.m_rides;
  trip->m_firstUnknown = journey.m_firstUnknown;
  trip->m_validUntil = journey.m_validUntil;

  RouteBuilder builder(mercator::FromLatLon(query.m_from));
  std::vector<std::pair<size_t, uint32_t>> feeds;
  for (auto const & leg : journey.m_legs)
  {
    TimetableTrip::Leg shown;
    shown.m_isWalk = leg.m_isWalk;
    shown.m_isEstimate = leg.m_isEstimate && leg.m_straightMeters >= kMinMeasuredWalkM;
    shown.m_start = leg.m_start;
    shown.m_end = leg.m_end;

    std::vector<m2::PointD> path;
    auto const addStop = [&](StopId stop, int64_t time)
    {
      // The start and the finish have no name and no clock of their own.
      ms::LatLon const point = stop == kStart ? query.m_from : stop == kFinish ? query.m_to : planner.GetPoint(stop);
      bool const isStop = stop != kStart && stop != kFinish;
      shown.m_stops.push_back({isStop ? planner.GetStopName(stop) : std::string(), mercator::FromLatLon(point), time,
                               isStop ? planner.GetClockOffset(stop, time) : 0});
    };

    if (leg.m_isWalk)
    {
      addStop(leg.m_from, leg.m_start);
      addStop(leg.m_to, leg.m_end);
      if (auto const it = walks.find({leg.m_from, leg.m_to}); it != walks.end())
        path = it->second.m_path;
      if (path.empty())
        path = {shown.m_stops.front().m_point, shown.m_stops.back().m_point};
    }
    else
    {
      auto const & file = *planner.GetFiles()[leg.m_file];
      auto const & pattern = file.m_patterns[leg.m_pattern];
      auto const & line = file.m_lines[pattern.m_line];
      auto const & agency = file.m_agencies[line.m_agency];
      auto const & times = planner.GetTrip(leg);

      shown.m_kind = planner.GetKind(leg);
      shown.m_line = file.GetString(line.m_shortName);
      if (shown.m_line.empty())
        shown.m_line = file.GetString(line.m_longName);
      shown.m_headsign = file.GetString(times.m_headsign);
      shown.m_operator = file.GetString(agency.m_name);
      shown.m_color = GetColor(line);
      shown.m_isTimeUnknown = times.m_headway == Timetable::kNoClock;
      shown.m_everyMinutes = shown.m_isTimeUnknown ? 0 : times.m_headway;

      int64_t const origin = leg.m_start - int64_t{file.GetDeparture(times, leg.m_board)} * 60;
      for (uint32_t i = leg.m_board; i <= leg.m_alight; ++i)
      {
        auto const minute = i == leg.m_board ? file.GetDeparture(times, i) : file.GetArrival(times, i);
        addStop(planner.GetStopOfPattern(leg.m_file, leg.m_pattern, i), origin + int64_t{minute} * 60);
      }
      for (auto const & point : file.GetPath(leg.m_pattern, leg.m_board, leg.m_alight))
        path.push_back(mercator::FromLatLon(point));

      std::pair<size_t, uint32_t> const feed(leg.m_file, agency.m_feed);
      if (!base::IsExist(feeds, feed))
      {
        feeds.push_back(feed);
        trip->m_feeds.push_back(file.GetFeed(agency.m_feed));
      }
    }

    shown.m_meters = builder.AddLeg(path, leg.m_start - journey.m_start, leg.m_end - journey.m_start);
    shown.m_endSegment = builder.GetCount();
    trip->m_legs.push_back(std::move(shown));
  }

  // The clock at the start and at the finish is the one of the stop next to them.
  auto & legs = trip->m_legs;
  if (legs.size() > 1)
  {
    if (legs.front().m_isWalk)
      legs.front().m_stops.front().m_clockOffset = legs.front().m_stops.back().m_clockOffset;
    if (legs.back().m_isWalk)
      legs.back().m_stops.back().m_clockOffset = legs.back().m_stops.front().m_clockOffset;
  }

  auto route = builder.Finish(static_cast<double>(journey.m_end - journey.m_start));
  route.SetTimetableTrip(std::move(trip));
  return route;
}

RouterResultCode TimetableRouter::CalculateRoute(Checkpoints const & checkpoints, m2::PointD const & startDirection,
                                                 bool adjustToPrevRoute, bool needAlternatives,
                                                 RouterDelegate const & delegate, RoutesResult & result)
{
  auto status = TimetableStatus::StopsOnTheWay;
  std::vector<RouteBase> trips;
  auto const & points = checkpoints.GetPoints();
  if (points.size() == 2)
  {
    status = TimetableStatus::NoTimetable;
    if (auto const planner = m_store->GetPlanner())
    {
      auto const time = m_store->GetTime();
      Query query;
      query.m_from = mercator::ToLatLon(points.front());
      query.m_to = mercator::ToLatLon(points.back());
      query.m_time = time.m_isNow ? static_cast<int64_t>(std::time(nullptr)) : time.m_time;
      query.m_isArriveBy = !time.m_isNow && time.m_isArriveBy;
      query.m_isCancelled = [&delegate] { return delegate.IsCancelled(); };

      MeasuredWalks walks;
      auto const found = FindTrips(*planner, query, walks, delegate);
      if (delegate.IsCancelled())
        return RouterResultCode::Cancelled;
      status = GetStatus(found.m_status);
      for (auto const & journey : found.m_journeys)
        trips.push_back(MakeRoute(*planner, query, journey, walks));
      LOG(LINFO, ("Timetable trips:", trips.size(), "status:", found.m_status, "measured walks:", walks.size()));
    }
  }

  m_store->SetLastStatus(status);
  // Before the search: the router may give the route to the user before it returns.
  result.m_timetableStatus = status;
  if (trips.empty())
    return m_transit->CalculateRoute(checkpoints, startDirection, adjustToPrevRoute, needAlternatives, delegate,
                                     result);

  // The timetables may lack the subway of a city. Its route from the map is offered too when it is faster.
  if (mercator::DistanceOnEarth(points.front(), points.back()) < kMaxLocalTripM)
  {
    double best = std::numeric_limits<double>::max();
    for (auto const & trip : trips)
      best = std::min(best, trip.GetTotalTimeSec());

    RouterDelegate localDelegate;
    localDelegate.SetParent(delegate);
    localDelegate.SetTimeout(static_cast<uint32_t>(kMaxMeasureSec));
    RoutesResult local;
    auto const code = m_transit->CalculateRoute(checkpoints, startDirection, false /* adjustToPrevRoute */,
                                                false /* needAlternatives */, localDelegate, local);
    if (delegate.IsCancelled())
      return RouterResultCode::Cancelled;
    if (code == RouterResultCode::NoError && local.IsValid() && HasVehicle(local.GetActive()) &&
        local.GetActive().GetTotalTimeSec() < best)
    {
      trips.push_back(std::move(local.GetActive()));
    }
  }

  result.m_routerName = GetName();
  result.m_routes = std::move(trips);
  result.m_activeIdx = 0;
  return RouterResultCode::NoError;
}
}  // namespace routing
