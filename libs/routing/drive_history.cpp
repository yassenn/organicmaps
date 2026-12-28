#include "routing/drive_history.hpp"

#include "routing/route.hpp"

#include "geometry/mercator.hpp"

#include "base/math.hpp"

#include <algorithm>
#include <cmath>
#include <locale>
#include <sstream>
#include <utility>

namespace routing
{
namespace
{
// About 500 m and 5 km in Spain, in mercator units.
double constexpr kRoadCell = 0.006;
double constexpr kAreaCell = 0.06;

// How many seconds of driving it takes to trust a place or an hour as much as what is known around it.
double constexpr kEverywherePriorS = 1800.0;
double constexpr kAreaPriorS = 1200.0;
double constexpr kAreaHourPriorS = 900.0;
double constexpr kRoadPriorS = 300.0;
double constexpr kRoadHourPriorS = 200.0;
double constexpr kMonthPriorS = 7200.0;

// How many seconds of driving are remembered: the older ones fade out.
double constexpr kEverywhereMemoryS = 36000.0;
double constexpr kAreaMemoryS = 18000.0;
double constexpr kAreaHourMemoryS = 7200.0;
double constexpr kRoadMemoryS = 1800.0;
double constexpr kRoadHourMemoryS = 900.0;

// The jams of one city say little about the roads elsewhere, the driver's own style says something.
double constexpr kElsewhereShare = 0.5;
double constexpr kMaxElsewhereChange = 0.15;
double constexpr kMaxMonthChange = 0.15;
double constexpr kMinFactor = 0.5;
double constexpr kMaxFactor = 4.0;

// A stretch out of these limits is a mistake of the GPS or not a drive.
double constexpr kMinRatio = 0.25;
double constexpr kMaxRatio = 10.0;

size_t constexpr kMaxTimes = 100000;
size_t constexpr kMaxTrips = 200;

std::string const kHeader = "drives1";

enum class Level : uint64_t
{
  Everywhere,
  Area,
  AreaHour,  // workdays together, Saturdays, Sundays
  Road,
  RoadHour,
  RoadWeekdayHour,
  Month
};

uint64_t MakeKey(Level level, uint64_t x = 0, uint64_t y = 0, uint64_t direction = 0, uint64_t day = 0,
                 uint64_t hours = 0)
{
  return (((((static_cast<uint64_t>(level) << 17 | x) << 17 | y) << 2 | direction) << 3 | day) << 4) | hours;
}

// The streets of many cities run along the diagonals or along the parallels and meridians. The limits
// between the 4 directions are as far as possible from both.
uint64_t GetDirection(m2::PointD const & from, m2::PointD const & to)
{
  double const quarters = (math::RadToDeg(std::atan2(to.y - from.y, to.x - from.x)) + 360.0 - 22.5) / 90.0;
  return static_cast<uint64_t>(quarters) % 4;
}

uint64_t GetCell(double coordinate, double size)
{
  return static_cast<uint64_t>(std::clamp((coordinate + 180.0) / size, 0.0, 131071.0));
}

double ClampChange(double factor, double maxChange)
{
  return std::clamp(factor, 1.0 - maxChange, 1.0 + maxChange);
}
}  // namespace

struct DriveHistory::Keys
{
  Key m_everywhere;
  Key m_area;
  Key m_areaHour;
  Key m_road;
  Key m_roadHour;
  Key m_roadWeekdayHour;
  Key m_month;
};

// static
DriveHistory::Keys DriveHistory::MakeKeys(m2::PointD const & from, m2::PointD const & to, LocalMoment const & moment)
{
  auto const middle = (from + to) / 2.0;
  uint64_t const areaX = GetCell(middle.x, kAreaCell);
  uint64_t const areaY = GetCell(middle.y, kAreaCell);
  uint64_t const x = GetCell(middle.x, kRoadCell);
  uint64_t const y = GetCell(middle.y, kRoadCell);
  uint64_t const direction = GetDirection(from, to);

  auto const weekday = static_cast<uint64_t>(moment.m_weekday);
  uint64_t const dayKind = weekday == 0 ? 0 : (weekday == 6 ? 2 : 1);
  auto const hours = static_cast<uint64_t>(moment.m_hour / 2.0);
  // The beginning, the middle and the end of the month.
  auto const monthPart = static_cast<uint64_t>(std::clamp((moment.m_monthday - 1) / 10, 0, 2));

  return {MakeKey(Level::Everywhere),
          MakeKey(Level::Area, areaX, areaY),
          MakeKey(Level::AreaHour, areaX, areaY, 0, dayKind, hours),
          MakeKey(Level::Road, x, y, direction),
          MakeKey(Level::RoadHour, x, y, direction, dayKind, hours),
          MakeKey(Level::RoadWeekdayHour, x, y, direction, weekday, hours),
          MakeKey(Level::Month, 0, 0, 0, monthPart)};
}

void DriveHistory::Add(Key key, double calculatedS, double actualS, double memoryS)
{
  auto & times = m_times[key];
  times.m_calculatedS += calculatedS;
  times.m_actualS += actualS;
  if (times.m_calculatedS > memoryS)
  {
    times.m_actualS *= memoryS / times.m_calculatedS;
    times.m_calculatedS = memoryS;
  }
}

DriveHistory::Times DriveHistory::Get(Key key) const
{
  auto const it = m_times.find(key);
  return it == m_times.end() ? Times() : it->second;
}

// static
double DriveHistory::Blend(Times const & times, double prior, double priorS)
{
  return (times.m_actualS + prior * priorS) / (times.m_calculatedS + priorS);
}

// static
double DriveHistory::BlendRest(Times const & times, Times const & part, double prior, double priorS)
{
  double const calculatedS = times.m_calculatedS - part.m_calculatedS;
  if (calculatedS <= 0.0)
    return prior;
  // The part may remember other drives than the whole, as the old ones fade out at another pace.
  double const actualS =
      std::clamp(times.m_actualS - part.m_actualS, kMinFactor * calculatedS, kMaxFactor * calculatedS);
  return Blend({calculatedS, actualS}, prior, priorS);
}

double DriveHistory::GetPlaceFactor(Keys const & keys) const
{
  auto const area = Get(keys.m_area);
  auto const areaHour = Get(keys.m_areaHour);
  auto const road = Get(keys.m_road);
  auto const roadHour = Get(keys.m_roadHour);
  auto const roadWeekdayHour = Get(keys.m_roadWeekdayHour);

  // Every step starts from what the other places or hours say. Without taking its own drives out of
  // them, a single drive would count at every step and turn everything over.
  double const everywhere = BlendRest(Get(keys.m_everywhere), area, 1.0, kEverywherePriorS);
  double const elsewhere = ClampChange(1.0 + kElsewhereShare * (everywhere - 1.0), kMaxElsewhereChange);
  double const otherRoads = BlendRest(area, road, elsewhere, kAreaPriorS);
  double const otherRoadsNow = BlendRest(areaHour, roadHour, otherRoads, kAreaHourPriorS);
  double const otherHours = BlendRest(road, roadHour, otherRoads, kRoadPriorS);
  // The hour changes this road as it changes the others.
  double const now = otherHours * otherRoadsNow / otherRoads;
  double const otherDays = BlendRest(roadHour, roadWeekdayHour, now, kRoadHourPriorS);
  return Blend(roadWeekdayHour, otherDays, kRoadHourPriorS);
}

void DriveHistory::Learn(Stretch const & stretch)
{
  double const calculatedS = stretch.m_calculatedS;
  double const actualS = stretch.m_actualS;
  if (calculatedS <= 0.0 || actualS < kMinRatio * calculatedS || actualS > kMaxRatio * calculatedS)
    return;

  std::lock_guard lock(m_mutex);
  if (!m_isEnabled)
    return;

  auto const keys = MakeKeys(stretch.m_from, stretch.m_to, stretch.m_moment);
  // The part of the month explains only what the place and the hour do not.
  Add(keys.m_month, calculatedS * GetPlaceFactor(keys), actualS, kEverywhereMemoryS);
  Add(keys.m_everywhere, calculatedS, actualS, kEverywhereMemoryS);
  Add(keys.m_area, calculatedS, actualS, kAreaMemoryS);
  Add(keys.m_areaHour, calculatedS, actualS, kAreaHourMemoryS);
  Add(keys.m_road, calculatedS, actualS, kRoadMemoryS);
  Add(keys.m_roadHour, calculatedS, actualS, kRoadHourMemoryS);
  Add(keys.m_roadWeekdayHour, calculatedS, actualS, kRoadHourMemoryS);
  Shrink();
}

void DriveHistory::Shrink()
{
  // The places with the least driving go first.
  for (double minS = 60.0; m_times.size() > kMaxTimes; minS *= 2.0)
    std::erase_if(m_times, [minS](auto const & item) { return item.second.m_calculatedS < minS; });
}

double DriveHistory::GetFactor(m2::PointD const & from, m2::PointD const & to, LocalMoment const & moment) const
{
  std::lock_guard lock(m_mutex);
  if (!m_isEnabled || m_times.empty())
    return 1.0;

  auto const keys = MakeKeys(from, to, moment);
  double const month = ClampChange(Blend(Get(keys.m_month), 1.0, kMonthPriorS), kMaxMonthChange);
  return std::clamp(GetPlaceFactor(keys) * month, kMinFactor, kMaxFactor);
}

void DriveHistory::AddTrip(Trip const & trip)
{
  std::lock_guard lock(m_mutex);
  if (!m_isEnabled)
    return;
  m_trips.push_back(trip);
  if (m_trips.size() > kMaxTrips)
    m_trips.erase(m_trips.begin());
}

std::vector<DriveHistory::Trip> DriveHistory::GetTrips() const
{
  std::lock_guard lock(m_mutex);
  return m_trips;
}

void DriveHistory::SetEnabled(bool enabled)
{
  std::lock_guard lock(m_mutex);
  m_isEnabled = enabled;
}

bool DriveHistory::IsEnabled() const
{
  std::lock_guard lock(m_mutex);
  return m_isEnabled;
}

void DriveHistory::Erase()
{
  std::lock_guard lock(m_mutex);
  m_times.clear();
  m_trips.clear();
}

std::string DriveHistory::Serialize() const
{
  // Whole tenths of a second: no trouble with the decimal separators of languages.
  auto const tenths = [](double s) { return std::to_string(std::llround(s * 10.0)); };

  std::lock_guard lock(m_mutex);
  std::string res = kHeader + "\n";
  for (auto const & t : m_trips)
  {
    res += "trip " + std::to_string(t.m_startTime) + " " + tenths(t.m_promisedS) + " " + tenths(t.m_calculatedS) + " " +
           tenths(t.m_actualS) + "\n";
  }
  for (auto const & [key, t] : m_times)
    res += "road " + std::to_string(key) + " " + tenths(t.m_calculatedS) + " " + tenths(t.m_actualS) + "\n";
  return res;
}

bool DriveHistory::Deserialize(std::string const & data)
{
  std::istringstream in(data);
  in.imbue(std::locale::classic());
  std::string word;
  if (!(in >> word) || word != kHeader)
    return false;

  std::vector<Trip> trips;
  std::unordered_map<Key, Times> times;
  while (in >> word)
  {
    int64_t calculated = 0;
    int64_t actual = 0;
    if (word == "trip")
    {
      Trip trip;
      int64_t promised = 0;
      if (!(in >> trip.m_startTime >> promised >> calculated >> actual))
        return false;
      trip.m_promisedS = promised / 10.0;
      trip.m_calculatedS = calculated / 10.0;
      trip.m_actualS = actual / 10.0;
      trips.push_back(trip);
    }
    else if (word == "road")
    {
      Key key = 0;
      if (!(in >> key >> calculated >> actual))
        return false;
      times[key] = {calculated / 10.0, actual / 10.0};
    }
    else
    {
      return false;
    }
  }

  std::lock_guard lock(m_mutex);
  m_trips = std::move(trips);
  m_times = std::move(times);
  return true;
}

namespace
{
double constexpr kStretchM = 500.0;
// Longer on one spot than at any red light: the car may have stopped for something else.
double constexpr kMaxLightsS = 100.0;
// Even longer: a break at a fuel station, a shop or a parking lot. The trip says nothing about the traffic.
double constexpr kBreakS = 240.0;
double constexpr kSamePlaceM = 30.0;
double constexpr kMinTripS = 120.0;
size_t constexpr kSaveEachStretches = 20;
// The usual traffic is calculated for the hour the route was built at. Driven at another hour, the
// difference between the hours would be learned as a feature of the road.
double constexpr kMaxPlanErrorS = 2700.0;
}  // namespace

DriveRecorder::DriveRecorder(DriveHistory & history, std::function<void()> && onLearned)
  : m_history(history)
  , m_onLearned(std::move(onLearned))
{}

void DriveRecorder::OnPosition(Route const * route, m2::PointD const & position, double unixTime)
{
  // Neither a position without a time nor the one sent again says anything.
  if (unixTime <= 0.0 || unixTime < m_lastMoveTime)
  {
    m_stretch.reset();
    m_lastMoveTime = 0.0;
    return;
  }

  if (m_lastMoveTime == 0.0)
  {
    m_lastPlace = position;
    m_lastMoveTime = unixTime;
  }
  double const standingS = unixTime - m_lastMoveTime;
  if (mercator::DistanceOnEarth(position, m_lastPlace) > kSamePlaceM)
  {
    m_lastPlace = position;
    m_lastMoveTime = unixTime;
    m_hasDeparted = true;
  }
  // The time before the departure says nothing about the road.
  if (!m_hasDeparted)
    return;

  if (standingS > kMaxLightsS)
    m_stretch.reset();
  if (standingS > kBreakS && m_trip)
    m_hadBreak = true;

  if (!route || !route->HasCalculatedTimes())
  {
    m_stretch.reset();
    return;
  }

  double const distanceM = route->GetCurrentDistanceFromBeginMeters();
  Start const now{position, unixTime, distanceM, route->GetCalculatedTimeSec(distanceM)};

  if (!m_trip)
  {
    double const calculatedS = route->GetCalculatedTimeSec(route->GetTotalDistanceMeters()) - now.m_calculatedS;
    m_trip = DriveHistory::Trip{static_cast<int64_t>(unixTime), route->GetCurrentTimeToEndSec(), calculatedS, 0.0};
    m_tripStart = unixTime;
  }

  if (!m_stretch || distanceM < m_stretch->m_distanceM)
  {
    m_stretch = now;
    return;
  }
  if (distanceM - m_stretch->m_distanceM < kStretchM)
    return;

  if (std::abs(m_stretch->m_time - route->GetPlannedTime(m_stretch->m_distanceM)) > kMaxPlanErrorS)
  {
    m_stretch = now;
    return;
  }

  m_history.Learn({m_stretch->m_position, position, ToLocalMoment(static_cast<int64_t>(m_stretch->m_time)),
                   now.m_calculatedS - m_stretch->m_calculatedS, unixTime - m_stretch->m_time});
  m_stretch = now;
  if (++m_unsavedCount >= kSaveEachStretches)
  {
    m_unsavedCount = 0;
    m_onLearned();
  }
}

void DriveRecorder::OnArrived(double unixTime)
{
  if (m_trip && !m_hadBreak && m_trip->m_promisedS >= kMinTripS)
  {
    m_trip->m_actualS = unixTime - m_tripStart;
    m_history.AddTrip(*m_trip);
    ++m_unsavedCount;
  }
  OnStopped();
}

void DriveRecorder::OnStopped()
{
  m_stretch.reset();
  m_trip.reset();
  m_hadBreak = false;
  m_hasDeparted = false;
  m_lastMoveTime = 0.0;
  if (m_unsavedCount == 0)
    return;
  m_unsavedCount = 0;
  m_onLearned();
}
}  // namespace routing
