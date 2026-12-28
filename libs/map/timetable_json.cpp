#include "map/timetable_json.hpp"

#include "map/transit/transit_display.hpp"

#include "base/assert.hpp"
#include "base/logging.hpp"
#include "base/stl_helpers.hpp"

#include <algorithm>
#include <cmath>
#include <cstdint>
#include <vector>

#include <glaze/json.hpp>

namespace timetable_json
{
struct Stop
{
  std::string name;
  int64_t time = 0;
  int32_t offset = 0;
};

struct Leg
{
  bool walk = false;
  bool estimate = false;
  bool unknown = false;
  int64_t start = 0, end = 0;
  int32_t meters = 0;
  uint32_t type = 0;  // TransitType
  std::string line, headsign, agency, color;
  uint32_t every = 0;
  std::vector<Stop> stops;
};

struct Source
{
  std::string name, licence, licenceUrl, credit, creditUrl;
  uint32_t fetched = 0;
  uint32_t firstEnd = 0, lastEnd = 0;  // Of the operators whose data ends first and last. 0 without times.
  bool unofficial = false;
};

struct Trip
{
  uint32_t index = 0;
  bool active = false;
  int64_t start = 0, end = 0;
  int64_t walk = 0;
  uint32_t rides = 0;
  uint32_t firstUnknown = 0;
  uint32_t validUntil = 0;
  bool unofficial = false;
  std::vector<Leg> legs;
};

struct Info
{
  uint32_t status = 0;
  bool isNow = true;
  bool isArriveBy = false;
  int64_t time = 0;
  std::vector<Trip> trips;
};
}  // namespace timetable_json

namespace
{
std::string Write(auto const & value)
{
  std::string json;
  if (auto const error = glz::write_json(value, json); error)
  {
    LOG(LERROR, ("Can't write the timetables for the screen"));
    return {};
  }
  return json;
}
}  // namespace

std::string GetTimetableJson(routing::RoutesResult const & result, routing::TimetableTime const & time)
{
  using namespace timetable_json;
  if (result.m_timetableStatus == routing::TimetableStatus::NotUsed)
    return {};

  Info info{static_cast<uint32_t>(result.m_timetableStatus), time.m_isNow, time.m_isArriveBy, time.m_time, {}};
  for (size_t i = 0; i < result.m_routes.size(); ++i)
  {
    auto const & route = result.m_routes[i];
    Trip trip;
    trip.index = static_cast<uint32_t>(i);
    trip.active = i == result.m_activeIdx;
    if (auto const & found = route.GetTimetableTrip())
    {
      trip.start = found->m_start;
      trip.end = found->m_end;
      trip.walk = found->m_walkSeconds;
      trip.rides = static_cast<uint32_t>(found->m_rides);
      trip.firstUnknown = static_cast<uint32_t>(found->m_firstUnknown);
      trip.validUntil = found->m_validUntil;
      for (auto const & leg : found->m_legs)
      {
        Leg out{leg.m_isWalk,
                leg.m_isEstimate,
                leg.m_isTimeUnknown,
                leg.m_start,
                leg.m_end,
                static_cast<int32_t>(std::lround(leg.m_meters)),
                static_cast<uint32_t>(leg.m_isWalk ? TransitType::Pedestrian : GetTransitType(leg.m_kind)),
                leg.m_line,
                leg.m_headsign,
                leg.m_operator,
                leg.m_color,
                leg.m_everyMinutes,
                {}};
        for (auto const & stop : leg.m_stops)
          out.stops.push_back({stop.m_name, stop.m_time, stop.m_clockOffset});
        trip.legs.push_back(std::move(out));
      }
      trip.unofficial = base::AnyOf(found->m_feeds, [](auto const & feed) { return feed.m_isUnofficial; });
    }
    else
    {
      // A route from the map, only its duration is known.
      trip.end = std::lround(route.GetTotalTimeSec());
    }
    info.trips.push_back(std::move(trip));
  }

  return Write(info);
}

std::string GetTimetableSourcesJson(std::vector<timetable::FeedInfo> const & feeds)
{
  std::vector<timetable_json::Source> sources;
  for (auto const & feed : feeds)
  {
    // The operators of a source are apart when their data ends on different days.
    uint32_t const until = feed.m_hasNoTimes ? 0 : feed.m_validUntil;
    auto const it = std::find_if(sources.begin(), sources.end(), [&feed](auto const & s)
    { return s.name == feed.m_name && s.credit == feed.m_credit && s.fetched == feed.m_fetched; });
    if (it != sources.end())
    {
      it->firstEnd = std::min(it->firstEnd, until);
      it->lastEnd = std::max(it->lastEnd, until);
      continue;
    }
    sources.push_back({feed.m_name, feed.m_licence, feed.m_licenceUrl, feed.m_credit, feed.m_creditUrl, feed.m_fetched,
                       until, until, feed.m_isUnofficial});
  }
  return Write(sources);
}
