#pragma once

#include "timetable/timetable.hpp"

#include "geometry/latlon.hpp"

#include <cstdint>
#include <functional>
#include <map>
#include <memory>
#include <optional>
#include <string>
#include <utility>
#include <vector>

namespace timetable
{
/// A stop of one of the files of the planner. The start and the finish of the trip have numbers of their own.
using StopId = uint32_t;
StopId constexpr kStart = 0xFFFFFFFE;
StopId constexpr kFinish = 0xFFFFFFFF;

/// Walks measured on the map, which replace the straight-line estimates of the planner.
struct Walk
{
  bool m_isPossible = true;
  uint32_t m_minutes = 0;
};
using Walks = std::map<std::pair<StopId, StopId>, Walk>;

struct Query
{
  ms::LatLon m_from, m_to;
  int64_t m_time = 0;  // UTC, seconds.
  bool m_isArriveBy = false;
  size_t m_maxJourneys = 5;
  Walks m_walks;
  std::function<bool()> m_isCancelled;
};

struct Leg
{
  bool m_isWalk = false;
  int64_t m_start = 0, m_end = 0;  // UTC, seconds.
  StopId m_from = kStart, m_to = kFinish;

  // For a walk.
  double m_straightMeters = 0;
  bool m_isEstimate = false;  // Straight-line estimate, not measured on the map.

  // For a ride.
  size_t m_file = 0;
  uint32_t m_pattern = 0, m_trip = 0, m_day = 0, m_board = 0, m_alight = 0;

  bool operator==(Leg const &) const = default;
};

struct Journey
{
  std::vector<Leg> m_legs;
  int64_t m_start = 0, m_end = 0;  // UTC, seconds.
  int64_t m_walkSeconds = 0;
  size_t m_rides = 0;
  /// The first leg whose times are not known: a ride without a clock, and everything after it. The number of legs if none.
  size_t m_firstUnknown = 0;
  uint32_t m_validUntil = 0;  // Days since 1970-01-01: the first of the used timetables to end.
};

enum class Status
{
  Ok,
  NoStopsNearStart,
  NoStopsNearFinish,
  OutOfDate,  // There are stops, but the timetables of one side don't cover the date.
  NoTrips,
  Cancelled
};

std::string DebugPrint(Status status);

struct Result
{
  Status m_status = Status::NoTrips;
  std::vector<Journey> m_journeys;  // By departure.
};

/// Finds trips by the clock in the timetables of several regions at once, so that a trip can cross a border.
/// The search is RAPTOR: round n finds the best time at each stop with n vehicles.
class Planner
{
public:
  using Files = std::vector<std::shared_ptr<Timetable const>>;

  static size_t constexpr kMaxRides = 6;
  static double constexpr kWalkMetersInMinute = 75.0;
  static double constexpr kWalkDetour = 1.2;
  static double constexpr kAccessM = 1200.0;
  static double constexpr kFarAccessM = 3500.0;     // To a train, ferry or coach, or when nothing is closer.
  static double constexpr kTransferM = 800.0;
  static double constexpr kFarTransferM = 2500.0;   // Between trains, ferries and coaches.
  static uint32_t constexpr kChangeMinutes = 2;     // On top of a walk.
  static uint32_t constexpr kFerryMinutes = 30;     // To be on board before it leaves.
  static uint32_t constexpr kAirMinutes = 60;
  static uint32_t constexpr kNoClockMinutes = 90;   // Instead of kFerryMinutes when the time of the ferry is not known.
  static int32_t constexpr kMaxWaitMinutes = 36 * 60;

  explicit Planner(Files files);

  /// Can be called from several threads.
  Result Find(Query const & query) const;

  Files const & GetFiles() const { return m_files; }
  std::pair<size_t, uint32_t> GetFileAndStop(StopId stop) const;
  Kind GetKind(Leg const & ride) const;
  Trip const & GetTrip(Leg const & ride) const;
  Stop const & GetStop(StopId stop) const;
  ms::LatLon GetPoint(StopId stop) const;
  std::string GetStopName(StopId stop) const;
  int32_t GetClockOffset(StopId stop, int64_t utcSeconds) const;
  StopId GetStopOfPattern(size_t file, uint32_t pattern, uint32_t position) const;

  static uint32_t EstimateWalkMinutes(double straightMeters);

private:
  template <bool kForward>
  class Search;
  class Context;

  std::pair<size_t, uint32_t> GetFileAndPattern(uint32_t pattern) const;
  bool IsMajor(StopId stop) const { return m_isMajor[stop]; }
  std::vector<Journey> FindJourneys(Context & context) const;
  std::vector<std::pair<StopId, double>> FindAccess(ms::LatLon const & point) const;
  bool IsOutOfDate(std::vector<std::pair<StopId, double>> const & stops, int64_t time) const;

  Files m_files;
  std::vector<uint32_t> m_firstStop, m_firstPattern;  // Of each file, and the total at the end.
  std::vector<bool> m_isMajor;                        // The stop has a train, ferry, coach or plane.
};
}  // namespace timetable
