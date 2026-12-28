#pragma once

#include "coding/reader.hpp"

#include "geometry/latlon.hpp"

#include <cstdint>
#include <functional>
#include <memory>
#include <span>
#include <string>
#include <string_view>
#include <utility>
#include <vector>

/// Timetables of public transport, made by tools/python/timetables and searched without a connection.
namespace timetable
{
/// Do not change the order: the numbers are in the files, see KINDS in ttformat.py.
enum class Kind : uint8_t
{
  Tram,
  Subway,
  Rail,
  Bus,
  Ferry,
  CableTram,
  AerialLift,
  Funicular,
  Trolleybus,
  Monorail,
  Coach,
  Air,
  Other,
  Count
};

/// The records of the file, as they are on disk.
struct Feed
{
  uint32_t m_name, m_licence, m_licenceUrl, m_credit, m_creditUrl, m_sourceUrl;
  uint32_t m_validFrom, m_validUntil, m_fetched;  // Days since 1970-01-01.
  uint32_t m_flags;
};
struct Zone
{
  uint32_t m_name, m_changesBegin, m_changesEnd;
};
struct ZoneChange
{
  int64_t m_utc;
  int32_t m_offset, m_reserved;
};
struct Agency
{
  uint32_t m_name, m_url;
  uint16_t m_feed, m_zone;
};
struct Line
{
  uint16_t m_agency;
  uint8_t m_kind, m_hasColor;
  uint16_t m_gtfsType, m_reserved;
  uint32_t m_shortName, m_longName, m_color, m_textColor;
};
struct Stop
{
  int32_t m_lat, m_lon;  // Degrees * 1e6.
  uint32_t m_name, m_platform, m_station;
  uint16_t m_feed, m_zone;
};
struct Cell
{
  uint32_t m_key, m_firstStop;
};
/// Trips of a line that call at the same stops and do not overtake each other.
struct Pattern
{
  uint32_t m_line, m_firstCall;
  uint16_t m_calls, m_feed;
  uint32_t m_firstTrip, m_trips, m_shape;
  uint16_t m_firstStart, m_lastEnd;  // Minutes of the service day.
};
struct Trip
{
  // Headway is 0 for an exact time, Timetable::kNoClock when nobody knows the time, otherwise "about every n minutes".
  uint16_t m_start, m_headway;
  uint32_t m_service, m_profile, m_headsign, m_name;
};
struct StopCall
{
  uint32_t m_pattern, m_position;
};
struct Transfer
{
  uint32_t m_from, m_to;
  uint16_t m_minutes, m_type;  // Type 3: not possible.
};

struct FeedInfo
{
  std::string m_name, m_licence, m_licenceUrl, m_credit, m_creditUrl;
  uint32_t m_validFrom = 0, m_validUntil = 0, m_fetched = 0;
  bool m_isUnofficial = false;
  bool m_hasNoTimes = false;  // Only ferries without a clock, so no date it would be valid until.
};

/// One file. Everything is checked when it is opened, so that a damaged file can't lead outside of it later.
/// Can be used from several threads.
class Timetable
{
public:
  DECLARE_EXCEPTION(BadFile, RootException);

  static uint32_t constexpr kNoBoarding = 1U << 31;
  static uint32_t constexpr kNoAlighting = 1U << 30;
  static uint32_t constexpr kStopMask = kNoAlighting - 1;
  static uint16_t constexpr kTransferNotPossible = 3;
  /// The times of such a trip are only for the search and must not be shown.
  static uint16_t constexpr kNoClock = 0xFFFF;

  /// Maps the file to memory. Throws BadFile or Reader::Exception.
  explicit Timetable(std::string const & path);
  explicit Timetable(std::unique_ptr<MemoryRegion> region);

  std::string const & GetRegion() const { return m_region; }
  uint32_t GetFirstDay() const { return m_firstDay; }
  uint32_t GetDays() const { return m_days; }

  std::span<Feed const> m_feeds;
  std::span<Zone const> m_zones;
  std::span<ZoneChange const> m_zoneChanges;
  std::span<uint32_t const> m_dayOrigins;
  std::span<Agency const> m_agencies;
  std::span<Line const> m_lines;
  std::span<Stop const> m_stops;
  std::span<Cell const> m_cells;
  std::span<Pattern const> m_patterns;
  std::span<uint32_t const> m_calls;
  std::span<Trip const> m_trips;
  std::span<uint16_t const> m_profiles;
  std::span<uint32_t const> m_services;
  std::span<uint32_t const> m_stopCallsIndex;
  std::span<StopCall const> m_stopCalls;
  std::span<Transfer const> m_transfers;

  std::string_view GetString(uint32_t offset) const;
  FeedInfo GetFeed(size_t index) const;
  uint32_t GetValidUntil(size_t feed) const { return m_feeds[feed].m_validUntil; }
  /// The day when the data of a quarter of the operators with known times has ended: time for a newer file.
  uint32_t GetUsefulUntil() const;

  ms::LatLon GetPoint(uint32_t stop) const { return {m_stops[stop].m_lat * 1e-6, m_stops[stop].m_lon * 1e-6}; }
  uint32_t GetPatternZone(Pattern const & pattern) const { return m_agencies[m_lines[pattern.m_line].m_agency].m_zone; }
  /// The utc minute from which the times of the service day |day| (counted from GetFirstDay()) count.
  uint32_t GetDayOrigin(uint32_t zone, uint32_t day) const { return m_dayOrigins[zone * m_days + day] / 60; }
  bool IsActive(Trip const & trip, uint32_t day) const
  {
    return (m_services[trip.m_service * m_serviceWords + day / 32] >> (day % 32)) & 1;
  }
  uint32_t GetArrival(Trip const & trip, uint32_t position) const
  {
    return trip.m_start + m_profiles[trip.m_profile + 2 * position];
  }
  uint32_t GetDeparture(Trip const & trip, uint32_t position) const
  {
    return trip.m_start + m_profiles[trip.m_profile + 2 * position + 1];
  }
  std::span<StopCall const> GetStopCalls(uint32_t stop) const
  {
    return m_stopCalls.subspan(m_stopCallsIndex[stop], m_stopCallsIndex[stop + 1] - m_stopCallsIndex[stop]);
  }

  /// Seconds between the clock at the stop and UTC.
  int32_t GetClockOffset(uint32_t stop, int64_t utcSeconds) const;

  /// Calls |fn| with the number and the distance in meters of each stop within |radiusM|.
  void ForEachStopNear(ms::LatLon const & point, double radiusM, auto && fn) const
  {
    ForEachStopRange(point, radiusM, [&](uint32_t begin, uint32_t end)
    {
      for (uint32_t stop = begin; stop < end; ++stop)
        if (double const distance = QuickDistance(point, GetPoint(stop)); distance <= radiusM)
          fn(stop, distance);
    });
  }

  /// The way of the vehicle on the map between two stops of a pattern. Straight between the stops without a shape.
  std::vector<ms::LatLon> GetPath(uint32_t pattern, uint32_t from, uint32_t to) const;

  /// Precise enough for the distances that people walk, and much faster than the exact one.
  static double QuickDistance(ms::LatLon const & a, ms::LatLon const & b);

private:
  using RangeFn = std::function<void(uint32_t begin, uint32_t end)>;
  void ForEachStopRange(ms::LatLon const & point, double radiusM, RangeFn const & fn) const;
  void Open();
  void Check() const;
  std::vector<ms::LatLon> ReadShape(uint32_t offset) const;

  std::unique_ptr<MemoryRegion> m_memory;
  std::span<uint8_t const> m_strings, m_shapes;
  std::string m_region;
  uint32_t m_firstDay = 0, m_days = 0, m_serviceWords = 0;
};
}  // namespace timetable
