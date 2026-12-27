#pragma once

#include "timetable/timetable.hpp"

#include "geometry/point2d.hpp"

#include <cstdint>
#include <string>
#include <vector>

namespace routing
{
/// When the user wants to travel.
struct TimetableTime
{
  bool m_isNow = true;
  bool m_isArriveBy = false;
  int64_t m_time = 0;  // UTC, seconds. Not used with m_isNow.

  bool operator==(TimetableTime const &) const = default;
};

/// Why there are trips from a timetable, or none, in which case the times of the route are only estimates.
/// Mirrored by value in Java, see TimetableInfo.kt.
enum class TimetableStatus : uint8_t
{
  NotUsed = 0,  // Not a public transport route.
  Trips = 1,
  NoTimetable = 2,  // None on the phone, or none for this place.
  OutOfDate = 3,
  NoTrips = 4,
  StopsOnTheWay = 5,  // Such routes are not searched in timetables.
};

/// A trip by the clock, ready to be shown.
struct TimetableTrip
{
  struct Stop
  {
    std::string m_name;
    m2::PointD m_point;
    int64_t m_time = 0;         // UTC, seconds.
    int32_t m_clockOffset = 0;  // Of the clock at the stop to UTC, seconds.
  };

  struct Leg
  {
    bool m_isWalk = false;
    bool m_isEstimate = false;  // A walk that could not be measured on the map.
    int64_t m_start = 0, m_end = 0;
    double m_meters = 0;
    size_t m_endSegment = 0;  // The leg ends before this segment of the route and starts where the one before ended.

    // For a ride.
    timetable::Kind m_kind = timetable::Kind::Other;
    std::string m_line, m_headsign, m_operator;
    std::string m_color;          // "#RRGGBB" or empty.
    uint32_t m_everyMinutes = 0;  // Leaves about every so many minutes. 0 for an exact time.
    bool m_isTimeUnknown = false;
    std::vector<Stop> m_stops;  // With the first and the last one. For a walk only these two.
  };

  std::vector<Leg> m_legs;
  int64_t m_start = 0, m_end = 0;
  int64_t m_walkSeconds = 0;
  size_t m_rides = 0;
  size_t m_firstUnknown = 0;  // From this leg on no time may be shown. The number of legs if all are known.
  uint32_t m_validUntil = 0;  // Days since 1970-01-01.
  std::vector<timetable::FeedInfo> m_feeds;

  bool IsTimeKnown() const { return m_firstUnknown == m_legs.size(); }
};
}  // namespace routing
