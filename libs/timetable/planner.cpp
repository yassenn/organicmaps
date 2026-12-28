#include "timetable/planner.hpp"

#include "base/assert.hpp"
#include "base/stl_helpers.hpp"

#include <algorithm>
#include <cmath>
#include <limits>
#include <tuple>
#include <unordered_map>

namespace timetable
{
namespace
{
int32_t constexpr kNever = std::numeric_limits<int32_t>::max();
uint32_t constexpr kNoTrip = std::numeric_limits<uint32_t>::max();
uint32_t constexpr kNoPosition = std::numeric_limits<uint32_t>::max();
int32_t constexpr kMaxTravelMinutes = 72 * 60;
int32_t constexpr kMinutesInDay = 24 * 60;
size_t constexpr kMaxSearches = 8;
size_t constexpr kMaxVariants = 3;
int64_t constexpr kChangeWorthSeconds = 10 * 60;

/// How long before the departure one has to be there.
int32_t GetBoardingMinutes(Kind kind, Trip const & trip)
{
  if (trip.m_headway == Timetable::kNoClock)
    return Planner::kNoClockMinutes;
  switch (kind)
  {
  case Kind::Ferry: return Planner::kFerryMinutes;
  case Kind::Air: return Planner::kAirMinutes;
  default: return 0;
  }
}

bool HasSameRides(Journey const & a, Journey const & b)
{
  return std::equal(a.m_legs.begin(), a.m_legs.end(), b.m_legs.begin(), b.m_legs.end(), [](Leg const & x, Leg const & y)
  { return x.m_isWalk == y.m_isWalk && x.m_file == y.m_file && x.m_from == y.m_from && x.m_to == y.m_to; });
}

/// Which one of two equal ways to show: the first one from the start on, or the last one before the end.
bool IsBefore(Journey const & a, Journey const & b, bool isArriveBy)
{
  return isArriveBy ? a.m_start > b.m_start : a.m_start < b.m_start;
}

bool HasFarAccess(Kind kind)
{
  return kind == Kind::Rail || kind == Kind::Ferry || kind == Kind::Coach || kind == Kind::Air;
}
}  // namespace

std::string DebugPrint(Status status)
{
  switch (status)
  {
  case Status::Ok: return "Ok";
  case Status::NoStopsNearStart: return "NoStopsNearStart";
  case Status::NoStopsNearFinish: return "NoStopsNearFinish";
  case Status::OutOfDate: return "OutOfDate";
  case Status::NoTrips: return "NoTrips";
  case Status::Cancelled: return "Cancelled";
  }
  UNREACHABLE();
}

/// What all searches of one query share.
class Planner::Context
{
public:
  struct Neighbour
  {
    StopId m_stop;
    uint32_t m_minutes;  // From here to there or back: the estimate is the same.
  };

  Context(Planner const & planner, Query const & query) : m_planner(planner), m_query(query)
  {
    m_from = planner.FindAccess(query.m_from);
    m_to = planner.FindAccess(query.m_to);
  }

  bool IsCancelled() const { return m_query.m_isCancelled && m_query.m_isCancelled(); }

  /// Minutes of a walk or kNever.
  int32_t GetWalk(StopId from, StopId to, uint32_t estimate) const
  {
    if (!m_query.m_walks.empty())
      if (auto const it = m_query.m_walks.find({from, to}); it != m_query.m_walks.end())
        return it->second.m_isPossible ? static_cast<int32_t>(it->second.m_minutes) : kNever;
    return static_cast<int32_t>(estimate);
  }

  std::vector<Neighbour> const & GetNeighbours(StopId stop)
  {
    auto const [it, isNew] = m_neighbours.try_emplace(stop);
    if (!isNew)
      return it->second;
    ms::LatLon const point = m_planner.GetPoint(stop);
    bool const isMajor = m_planner.IsMajor(stop);
    for (size_t file = 0; file < m_planner.m_files.size(); ++file)
    {
      m_planner.m_files[file]->ForEachStopNear(point, isMajor ? kFarTransferM : kTransferM,
                                               [&](uint32_t s, double meters)
      {
        StopId const other = m_planner.m_firstStop[file] + s;
        if (other != stop && (meters <= kTransferM || m_planner.IsMajor(other)))
          it->second.push_back({other, EstimateWalkMinutes(meters)});
      });
    }
    return it->second;
  }

  Planner const & m_planner;
  Query const & m_query;
  std::vector<std::pair<StopId, double>> m_from, m_to;
  bool m_isNoClockAllowed = false;

private:
  std::unordered_map<StopId, std::vector<Neighbour>> m_neighbours;
};

/// Searches from the start on (kForward), or from the finish back in time. Backwards all times are negated, so in both
/// directions the smaller value is the better one: "enter" is the first event of a ride in the direction of the search.
template <bool kForward>
class Planner::Search
{
public:
  explicit Search(Context & context)
    : m_context(context)
    , m_planner(context.m_planner)
    , m_bestLeave(m_planner.m_firstStop.back(), kNever)
    , m_bestReady(m_planner.m_firstStop.back(), kNever)
    , m_targetWalk(m_planner.m_firstStop.back(), kNever)
    , m_firstPosition(m_planner.m_firstPattern.back(), kNoPosition)
  {
    for (auto const & [stop, meters] : kForward ? context.m_to : context.m_from)
    {
      uint32_t const estimate = EstimateWalkMinutes(meters);
      m_targetWalk[stop] =
          kForward ? context.GetWalk(stop, kFinish, estimate) : context.GetWalk(kStart, stop, estimate);
    }
  }

  struct Target
  {
    int32_t m_value = kNever;
    StopId m_stop = 0;
  };

  /// The best value at the target with exactly n rides, when it is better than with fewer ones.
  /// |other| is the search in the other direction whose result this one refines: a stop that it could not reach in time
  /// is of no use here.
  std::vector<std::pair<size_t, int32_t>> Run(int32_t time, size_t maxRides, Search<!kForward> const * other = nullptr)
  {
    m_otherLeave = other ? other->m_bestLeave.data() : nullptr;
    std::fill(m_bestLeave.begin(), m_bestLeave.end(), kNever);
    std::fill(m_bestReady.begin(), m_bestReady.end(), kNever);
    m_rounds.resize(std::max(m_rounds.size(), maxRides + 1));
    for (size_t i = 0; i <= maxRides; ++i)
    {
      auto & round = m_rounds[i];
      round.m_ready.assign(m_bestReady.size(), {});
      round.m_leave.assign(m_bestReady.size(), {});
      round.m_target = {};
    }

    int32_t const begin = kForward ? time : -time;
    m_limit = begin + kMaxTravelMinutes;
    m_marked.clear();
    for (auto const & [stop, meters] : kForward ? m_context.m_from : m_context.m_to)
    {
      uint32_t const estimate = EstimateWalkMinutes(meters);
      int32_t const walk =
          kForward ? m_context.GetWalk(kStart, stop, estimate) : m_context.GetWalk(stop, kFinish, estimate);
      if (walk != kNever)
        SetReady(0, stop, begin + walk, kForward ? kStart : kFinish);
    }

    std::vector<std::pair<size_t, int32_t>> found;
    for (size_t round = 1; round <= maxRides && !m_marked.empty(); ++round)
    {
      if (m_context.IsCancelled())
        return {};
      Ride(round);
      if (auto const & target = m_rounds[round].m_target; target.m_value != kNever)
        found.emplace_back(round, kForward ? target.m_value : -target.m_value);
      if (round != maxRides)
        Change(round);
    }
    return found;
  }

  Journey GetJourney(size_t round) const
  {
    Journey journey;
    std::vector<Leg> legs;  // In the direction of the search, from its end.
    StopId stop = m_rounds[round].m_target.m_stop;
    StopId next = kForward ? kFinish : kStart;
    for (; round > 0; --round)
    {
      auto const & leave = m_rounds[round].m_leave[stop];
      AddWalk(legs, stop, next);
      auto const [file, pattern] = m_planner.GetFileAndPattern(leave.m_pattern);
      auto const & timetable = *m_planner.m_files[file];
      auto const & info = timetable.m_patterns[pattern];
      auto const & trip = timetable.m_trips[leave.m_trip];
      int64_t const origin = timetable.GetDayOrigin(timetable.GetPatternZone(info), leave.m_day);
      Leg leg;
      leg.m_file = file;
      leg.m_pattern = pattern;
      leg.m_trip = leave.m_trip;
      leg.m_day = leave.m_day;
      leg.m_board = kForward ? leave.m_enter : leave.m_leave;
      leg.m_alight = kForward ? leave.m_leave : leave.m_enter;
      leg.m_from = m_planner.GetStopOfPattern(file, pattern, leg.m_board);
      leg.m_to = m_planner.GetStopOfPattern(file, pattern, leg.m_alight);
      leg.m_start = (origin + timetable.GetDeparture(trip, leg.m_board)) * 60;
      leg.m_end = (origin + timetable.GetArrival(trip, leg.m_alight)) * 60;
      legs.push_back(leg);
      next = kForward ? leg.m_from : leg.m_to;
      stop = m_rounds[round - 1].m_ready[next].m_from;
      ++journey.m_rides;
      // A ride without a clock has no timetable that could end.
      if (trip.m_headway != Timetable::kNoClock)
      {
        uint32_t const until = timetable.GetValidUntil(info.m_feed);
        journey.m_validUntil = journey.m_validUntil == 0 ? until : std::min(journey.m_validUntil, until);
      }
    }
    AddWalk(legs, stop, next);
    if (kForward)
      std::reverse(legs.begin(), legs.end());

    // The first walk ends when it is time to board, the others start when the ride before them ends.
    for (size_t i = 0; i < legs.size(); ++i)
    {
      if (!legs[i].m_isWalk)
        continue;
      int64_t const duration = legs[i].m_end;
      if (i == 0)
        legs[i].m_end =
            legs[1].m_start - int64_t{GetBoardingMinutes(m_planner.GetKind(legs[1]), m_planner.GetTrip(legs[1]))} * 60;
      else
        legs[i].m_end = legs[i - 1].m_end + duration;
      legs[i].m_start = legs[i].m_end - duration;
    }
    for (auto const & leg : legs)
      if (leg.m_isWalk)
        journey.m_walkSeconds += leg.m_end - leg.m_start;
    journey.m_firstUnknown = std::find_if(legs.begin(), legs.end(), [this](Leg const & leg)
    { return !leg.m_isWalk && m_planner.GetTrip(leg).m_headway == Timetable::kNoClock; }) -
                             legs.begin();
    journey.m_start = legs.front().m_start;
    journey.m_end = legs.back().m_end;
    journey.m_legs = std::move(legs);
    return journey;
  }

private:
  struct Ready
  {
    int32_t m_value = kNever;
    StopId m_from = 0;
  };
  struct Leave
  {
    uint32_t m_pattern = 0, m_trip = 0;
    uint16_t m_day = 0, m_enter = 0, m_leave = 0;
  };
  struct Round
  {
    std::vector<Ready> m_ready;
    std::vector<Leave> m_leave;
    Target m_target;
  };

  bool IsUsefulReady(StopId stop, int32_t value) const
  {
    // The other search counts time the other way round.
    return value < m_bestReady[stop] && value <= m_limit && (!m_otherLeave || m_otherLeave[stop] <= -value);
  }

  bool SetReady(size_t round, StopId stop, int32_t value, StopId from)
  {
    if (!IsUsefulReady(stop, value))
      return false;
    m_bestReady[stop] = value;
    m_rounds[round].m_ready[stop] = {value, from};
    m_marked.push_back(stop);
    return true;
  }

  void Ride(size_t round)
  {
    m_patterns.clear();
    for (StopId const stop : m_marked)
    {
      auto const [file, local] = m_planner.GetFileAndStop(stop);
      uint32_t const base = m_planner.m_firstPattern[file];
      for (auto const & call : m_planner.m_files[file]->GetStopCalls(local))
      {
        uint32_t & first = m_firstPosition[base + call.m_pattern];
        if (first == kNoPosition)
        {
          m_patterns.push_back(base + call.m_pattern);
          first = call.m_position;
        }
        else
          first = kForward ? std::min(first, call.m_position) : std::max(first, call.m_position);
      }
    }
    m_marked.clear();
    m_improved.clear();
    for (uint32_t const id : m_patterns)
    {
      RidePattern(round, id, m_firstPosition[id]);
      m_firstPosition[id] = kNoPosition;
    }
  }

  void RidePattern(size_t round, uint32_t id, uint32_t first)
  {
    auto const [file, index] = m_planner.GetFileAndPattern(id);
    auto const & timetable = *m_planner.m_files[file];
    auto const & pattern = timetable.m_patterns[index];
    // A pattern has either only trips with a clock or only trips without it.
    if (!m_context.m_isNoClockAllowed && timetable.m_trips[pattern.m_firstTrip].m_headway == Timetable::kNoClock)
      return;
    uint32_t const zone = timetable.GetPatternZone(pattern);

    // The first moment when somebody may enter tells the service days to look at.
    int32_t earliest = kNever;
    auto const & ready = m_rounds[round - 1].m_ready;
    for (int32_t p = static_cast<int32_t>(first); p >= 0 && p < pattern.m_calls; p += kForward ? 1 : -1)
      earliest = std::min(earliest, ready[m_planner.GetStopOfPattern(file, index, p)].m_value);
    if (earliest == kNever)
      return;
    int32_t const from = kForward ? earliest : -earliest - kMaxWaitMinutes;
    int32_t const to = from + kMaxWaitMinutes;
    int32_t const today = from / kMinutesInDay - static_cast<int32_t>(timetable.GetFirstDay());
    int32_t const begin = std::max(0, today - pattern.m_lastEnd / kMinutesInDay - 1);
    int32_t const end =
        std::min(static_cast<int32_t>(timetable.GetDays()) - 1, today + kMaxWaitMinutes / kMinutesInDay + 2);
    for (int32_t day = begin; day <= end; ++day)
    {
      int32_t const origin = static_cast<int32_t>(timetable.GetDayOrigin(zone, day));
      if (origin + pattern.m_lastEnd >= from && origin + pattern.m_firstStart <= to)
        RideDay(round, id, timetable, file, index, first, day, origin);
    }
  }

  void RideDay(size_t round, uint32_t id, Timetable const & timetable, size_t file, uint32_t index, uint32_t first,
               uint32_t day, int32_t origin)
  {
    auto const & pattern = timetable.m_patterns[index];
    auto const trips = timetable.m_trips.subspan(pattern.m_firstTrip, pattern.m_trips);
    int32_t const count = static_cast<int32_t>(trips.size());
    int32_t const early =
        GetBoardingMinutes(static_cast<Kind>(timetable.m_lines[pattern.m_line].m_kind), trips.front());
    auto const enterValue = [&](Trip const & trip, uint32_t p)
    {
      return kForward ? origin + static_cast<int32_t>(timetable.GetDeparture(trip, p)) - early
                      : -(origin + static_cast<int32_t>(timetable.GetArrival(trip, p)));
    };
    auto const leaveValue = [&](Trip const & trip, uint32_t p)
    {
      return kForward ? origin + static_cast<int32_t>(timetable.GetArrival(trip, p))
                      : -(origin + static_cast<int32_t>(timetable.GetDeparture(trip, p)) - early);
    };
    uint32_t constexpr kCantEnter = kForward ? Timetable::kNoBoarding : Timetable::kNoAlighting;
    uint32_t constexpr kCantLeave = kForward ? Timetable::kNoAlighting : Timetable::kNoBoarding;

    auto const & ready = m_rounds[round - 1].m_ready;
    auto & leaves = m_rounds[round].m_leave;
    auto & target = m_rounds[round].m_target;
    int32_t current = -1;
    uint32_t enter = 0;
    for (int32_t p = static_cast<int32_t>(first); p >= 0 && p < pattern.m_calls; p += kForward ? 1 : -1)
    {
      uint32_t const call = timetable.m_calls[pattern.m_firstCall + p];
      StopId const stop = m_planner.m_firstStop[file] + (call & Timetable::kStopMask);
      if (current >= 0 && !(call & kCantLeave))
      {
        int32_t const value = leaveValue(trips[current], p);
        if (value < m_bestLeave[stop] && value < m_limit)
        {
          m_bestLeave[stop] = value;
          leaves[stop] = {id, pattern.m_firstTrip + static_cast<uint32_t>(current), static_cast<uint16_t>(day),
                          static_cast<uint16_t>(enter), static_cast<uint16_t>(p)};
          m_improved.push_back(stop);
          if (m_targetWalk[stop] != kNever && value + m_targetWalk[stop] < m_limit)
          {
            m_limit = value + m_targetWalk[stop];
            target = {m_limit, stop};
          }
        }
      }
      if ((call & kCantEnter) || ready[stop].m_value == kNever)
        continue;
      int32_t const value = ready[stop].m_value;
      if (current >= 0 && enterValue(trips[current], p) < value)
        continue;
      // Trips are in the order of time at every stop, but not all of them run on this day.
      if (kForward)
      {
        int32_t const last = current >= 0 ? current : count;
        auto const it = std::partition_point(trips.begin(), trips.begin() + last,
                                             [&](Trip const & trip) { return enterValue(trip, p) < value; });
        for (int32_t i = static_cast<int32_t>(it - trips.begin()); i < last; ++i)
        {
          if (timetable.IsActive(trips[i], day))
          {
            current = i;
            enter = p;
            break;
          }
        }
      }
      else
      {
        auto const it = std::partition_point(trips.begin() + (current + 1), trips.end(),
                                             [&](Trip const & trip) { return enterValue(trip, p) >= value; });
        for (int32_t i = static_cast<int32_t>(it - trips.begin()) - 1; i > current; --i)
        {
          if (timetable.IsActive(trips[i], day))
          {
            current = i;
            enter = p;
            break;
          }
        }
      }
    }
  }

  /// After a ride: another vehicle at the same stop or a walk to a stop near it.
  void Change(size_t round)
  {
    base::SortUnique(m_improved);
    for (StopId const stop : m_improved)
    {
      int32_t const value = m_bestLeave[stop];
      if (value >= m_limit)
        continue;
      auto const same = GetTransfer(stop, stop);
      if (same != kNever)
        SetReady(round, stop, value + std::max(same, static_cast<int32_t>(kChangeMinutes)), stop);
      for (auto const & [other, estimate] : m_context.GetNeighbours(stop))
      {
        int32_t const walk =
            kForward ? m_context.GetWalk(stop, other, estimate) : m_context.GetWalk(other, stop, estimate);
        if (walk == kNever || !IsUsefulReady(other, value + walk + static_cast<int32_t>(kChangeMinutes)))
          continue;
        int32_t const wait = kForward ? GetTransfer(stop, other) : GetTransfer(other, stop);
        if (wait != kNever)
          SetReady(round, other, value + std::max(walk + static_cast<int32_t>(kChangeMinutes), wait), stop);
      }
    }
  }

  /// Minutes that the timetable asks for between two stops, 0 when it says nothing.
  int32_t GetTransfer(StopId from, StopId to) const
  {
    auto const [file, a] = m_planner.GetFileAndStop(from);
    auto const [otherFile, b] = m_planner.GetFileAndStop(to);
    if (file != otherFile)
      return 0;
    auto const & transfers = m_planner.m_files[file]->m_transfers;
    auto const it =
        std::lower_bound(transfers.begin(), transfers.end(), std::pair(a, b),
                         [](Transfer const & t, auto const & key) { return std::pair(t.m_from, t.m_to) < key; });
    if (it == transfers.end() || it->m_from != a || it->m_to != b)
      return 0;
    return it->m_type == Timetable::kTransferNotPossible ? kNever : it->m_minutes;
  }

  /// Adds the walk between two places; |stop| is the one nearer to the beginning of the search.
  /// Its duration is in m_end until the times are known.
  void AddWalk(std::vector<Leg> & legs, StopId stop, StopId next) const
  {
    if (stop == next)
      return;
    Leg leg;
    leg.m_isWalk = true;
    leg.m_from = kForward ? stop : next;
    leg.m_to = kForward ? next : stop;
    auto const & query = m_context.m_query;
    ms::LatLon const from = leg.m_from == kStart ? query.m_from : m_planner.GetPoint(leg.m_from);
    ms::LatLon const to = leg.m_to == kFinish ? query.m_to : m_planner.GetPoint(leg.m_to);
    leg.m_straightMeters = Timetable::QuickDistance(from, to);
    leg.m_isEstimate = !query.m_walks.contains({leg.m_from, leg.m_to});
    leg.m_end = int64_t{m_context.GetWalk(leg.m_from, leg.m_to, EstimateWalkMinutes(leg.m_straightMeters))} * 60;
    legs.push_back(leg);
  }

  template <bool>
  friend class Search;

  Context & m_context;
  Planner const & m_planner;
  int32_t const * m_otherLeave = nullptr;
  std::vector<int32_t> m_bestLeave, m_bestReady, m_targetWalk;
  std::vector<uint32_t> m_firstPosition;  // For each pattern: where the first passenger may enter in this round.
  std::vector<uint32_t> m_patterns;
  std::vector<StopId> m_marked, m_improved;
  std::vector<Round> m_rounds;
  int32_t m_limit = kNever;  // Nothing later is of use: the best value at the target so far.
};

Planner::Planner(Files files) : m_files(std::move(files))
{
  m_firstStop.push_back(0);
  m_firstPattern.push_back(0);
  for (auto const & file : m_files)
  {
    m_firstStop.push_back(m_firstStop.back() + static_cast<uint32_t>(file->m_stops.size()));
    m_firstPattern.push_back(m_firstPattern.back() + static_cast<uint32_t>(file->m_patterns.size()));
  }
  m_isMajor.resize(m_firstStop.back());
  for (size_t i = 0; i < m_files.size(); ++i)
    for (auto const & pattern : m_files[i]->m_patterns)
      if (HasFarAccess(static_cast<Kind>(m_files[i]->m_lines[pattern.m_line].m_kind)))
        for (uint32_t const call : m_files[i]->m_calls.subspan(pattern.m_firstCall, pattern.m_calls))
          m_isMajor[m_firstStop[i] + (call & Timetable::kStopMask)] = true;
}

uint32_t Planner::EstimateWalkMinutes(double straightMeters)
{
  // A few meters are not worth a minute.
  return static_cast<uint32_t>(std::max(0.0, std::ceil(straightMeters * kWalkDetour / kWalkMetersInMinute - 0.1)));
}

Trip const & Planner::GetTrip(Leg const & ride) const
{
  return m_files[ride.m_file]->m_trips[ride.m_trip];
}

Kind Planner::GetKind(Leg const & ride) const
{
  auto const & file = *m_files[ride.m_file];
  return static_cast<Kind>(file.m_lines[file.m_patterns[ride.m_pattern].m_line].m_kind);
}

std::pair<size_t, uint32_t> Planner::GetFileAndStop(StopId stop) const
{
  size_t file = 0;
  while (stop >= m_firstStop[file + 1])
    ++file;
  return {file, stop - m_firstStop[file]};
}

std::pair<size_t, uint32_t> Planner::GetFileAndPattern(uint32_t pattern) const
{
  size_t file = 0;
  while (pattern >= m_firstPattern[file + 1])
    ++file;
  return {file, pattern - m_firstPattern[file]};
}

Stop const & Planner::GetStop(StopId stop) const
{
  auto const [file, local] = GetFileAndStop(stop);
  return m_files[file]->m_stops[local];
}

ms::LatLon Planner::GetPoint(StopId stop) const
{
  auto const [file, local] = GetFileAndStop(stop);
  return m_files[file]->GetPoint(local);
}

std::string Planner::GetStopName(StopId stop) const
{
  auto const [file, local] = GetFileAndStop(stop);
  return std::string(m_files[file]->GetString(m_files[file]->m_stops[local].m_name));
}

int32_t Planner::GetClockOffset(StopId stop, int64_t utcSeconds) const
{
  auto const [file, local] = GetFileAndStop(stop);
  return m_files[file]->GetClockOffset(local, utcSeconds);
}

StopId Planner::GetStopOfPattern(size_t file, uint32_t pattern, uint32_t position) const
{
  auto const & timetable = *m_files[file];
  return m_firstStop[file] +
         (timetable.m_calls[timetable.m_patterns[pattern].m_firstCall + position] & Timetable::kStopMask);
}

std::vector<std::pair<StopId, double>> Planner::FindAccess(ms::LatLon const & point) const
{
  std::vector<std::pair<StopId, double>> near, far;
  for (size_t file = 0; file < m_files.size(); ++file)
  {
    m_files[file]->ForEachStopNear(point, kFarAccessM, [&](uint32_t local, double meters)
    {
      StopId const stop = m_firstStop[file] + local;
      (meters <= kAccessM || IsMajor(stop) ? near : far).emplace_back(stop, meters);
    });
  }
  return near.empty() ? far : near;
}

bool Planner::IsOutOfDate(std::vector<std::pair<StopId, double>> const & stops, int64_t time) const
{
  int64_t const day = time / (kMinutesInDay * 60);
  return base::AllOf(stops, [&](auto const & stop)
  {
    auto const & file = *m_files[GetFileAndStop(stop.first).first];
    auto const & feed = file.m_feeds[GetStop(stop.first).m_feed];
    return day > feed.m_validUntil || day + 1 < file.GetFirstDay();
  });
}

Result Planner::Find(Query const & query) const
{
  Result result;
  Context context(*this, query);
  if (context.m_from.empty() || context.m_to.empty())
  {
    result.m_status = context.m_from.empty() ? Status::NoStopsNearStart : Status::NoStopsNearFinish;
    return result;
  }
  if (IsOutOfDate(context.m_from, query.m_time) || IsOutOfDate(context.m_to, query.m_time))
  {
    result.m_status = Status::OutOfDate;
    return result;
  }

  // A crossing whose times nobody knows is only offered when there is no way with known times.
  result.m_journeys = FindJourneys(context);
  if (result.m_journeys.empty() && !context.IsCancelled())
  {
    context.m_isNoClockAllowed = true;
    result.m_journeys = FindJourneys(context);
  }
  if (context.IsCancelled())
    return {Status::Cancelled, {}};
  result.m_status = result.m_journeys.empty() ? Status::NoTrips : Status::Ok;
  return result;
}

std::vector<Journey> Planner::FindJourneys(Context & context) const
{
  auto const & query = context.m_query;
  // One search finds the best times for each number of changes. A search back from each of them makes the trip as short
  // as possible, without needless waiting at the start. Then the next trips are searched from there on.
  Search<true> forward(context);
  Search<false> backward(context);
  std::vector<Journey> found;
  auto const add = [&found](Journey && journey)
  {
    if (!base::AnyOf(found, [&](Journey const & other) { return other.m_legs == journey.m_legs; }))
      found.push_back(std::move(journey));
  };
  auto const step = [&](auto & first, auto & second, int32_t time) -> std::optional<int32_t>
  {
    auto variants = first.Run(time, kMaxRides);
    // The last ones have more changes and are the best in time, the first one has the fewest changes.
    if (variants.size() > kMaxVariants)
      variants.erase(variants.begin() + 1, variants.end() - (kMaxVariants - 1));
    std::optional<int32_t> next;
    for (auto const & [rides, best] : variants)
    {
      auto const tight = second.Run(best, rides, &first);
      if (tight.empty())
        continue;
      add(second.GetJourney(tight.back().first));
      int32_t const edge = tight.back().second;
      if (!next)
        next = edge;
      else
        next = query.m_isArriveBy ? std::max(*next, edge) : std::min(*next, edge);
    }
    return next;
  };

  int32_t time = static_cast<int32_t>(query.m_isArriveBy ? query.m_time / 60 : (query.m_time + 59) / 60);
  for (size_t i = 0; i < kMaxSearches; ++i)
  {
    auto const next = query.m_isArriveBy ? step(backward, forward, time) : step(forward, backward, time);
    if (context.IsCancelled())
      return {};
    if (!next)
      break;
    time = query.m_isArriveBy ? std::min(time, *next) - 1 : std::max(time, *next) + 1;

    // A trip is of no use when another one starts later, ends earlier and is not more of an effort,
    // or when it is faster to walk. Nobody walks over the water, so a trip with a ferry always stays.
    int64_t const onFoot = int64_t{EstimateWalkMinutes(Timetable::QuickDistance(query.m_from, query.m_to))} * 60;
    auto const hasFerry = [&](Journey const & journey)
    {
      return base::AnyOf(journey.m_legs, [&](Leg const & leg) { return !leg.m_isWalk && GetKind(leg) == Kind::Ferry; });
    };
    std::vector<Journey> useful;
    for (auto const & a : found)
    {
      bool const isUseless =
          (a.m_end - a.m_start >= onFoot && !hasFerry(a)) || base::AnyOf(found, [&](Journey const & b)
      {
        // Without a clock the same way at another hour is not another trip.
        if (a.m_firstUnknown != a.m_legs.size() && HasSameRides(a, b))
          return IsBefore(b, a, query.m_isArriveBy);
        if (b.m_start < a.m_start || b.m_end > a.m_end)
          return false;
        // One more change is better than a long walk.
        auto const effort = [](Journey const & j)
        { return static_cast<int64_t>(j.m_rides) * kChangeWorthSeconds + j.m_walkSeconds; };
        return effort(b) < effort(a) || (effort(b) == effort(a) && (b.m_start != a.m_start || b.m_end != a.m_end));
      });
      if (!isUseless)
        useful.push_back(a);
    }
    found = std::move(useful);
    if (found.size() >= query.m_maxJourneys)
      break;
  }

  std::sort(found.begin(), found.end(), [](Journey const & a, Journey const & b)
  { return std::tie(a.m_start, a.m_end, a.m_rides) < std::tie(b.m_start, b.m_end, b.m_rides); });
  if (found.size() > query.m_maxJourneys)
  {
    if (query.m_isArriveBy)
      found.erase(found.begin(), found.end() - query.m_maxJourneys);
    else
      found.resize(query.m_maxJourneys);
  }
  return found;
}
}  // namespace timetable
