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
// About 500 m in Spain, in mercator units. An area is 10 x 10 of them.
double constexpr kRoadCell = 0.006;
uint64_t constexpr kAreaCells = 10;

// How many seconds of driving it takes to trust a place or an hour as much as what is known around it.
double constexpr kEverywherePriorS = 3600.0;
double constexpr kAreaPriorS = 3600.0;
double constexpr kAreaHourPriorS = 1800.0;
double constexpr kRoadPriorS = 300.0;
double constexpr kRoadHourPriorS = 200.0;
double constexpr kMonthPriorS = 14400.0;

// The ratio of a road follows about so many of its latest seconds of driving.
double constexpr kRoadMemoryS = 400.0;
double constexpr kMonthMemoryS = 36000.0;
// More driving does not make a ratio more trusted.
double constexpr kMaxTrustS = 3600.0;

// The jams of one city say little about the roads elsewhere, the driver's own style says something.
double constexpr kElsewhereShare = 0.5;
double constexpr kMaxElsewhereChange = 0.15;
double constexpr kMaxMonthChange = 0.15;
double constexpr kMaxMonthRatio = 1.5;
double constexpr kMinFactor = 0.5;
double constexpr kMaxFactor = 4.0;

// A stretch out of these limits is a mistake of the GPS or not a drive.
double constexpr kMinRatio = 0.25;
double constexpr kMaxRatio = 10.0;

size_t constexpr kMaxRoads = 50000;
size_t constexpr kMaxTrips = 200;

std::string const kHeader = "drives1";

// The parts of a key, from the lowest bits.
uint64_t constexpr kHoursBits = 4;
uint64_t constexpr kDayBits = 3;
uint64_t constexpr kDirectionBits = 2;
uint64_t constexpr kCellBits = 17;

enum class Level : uint64_t
{
  Everywhere = 1,
  Area,
  AreaHour,  // workdays together, Saturdays, Sundays
  Road,
  RoadHour
};

uint64_t Pack(uint64_t level, uint64_t x, uint64_t y, uint64_t direction, uint64_t day, uint64_t hours)
{
  uint64_t res = level;
  res = res << kCellBits | x;
  res = res << kCellBits | y;
  res = res << kDirectionBits | direction;
  res = res << kDayBits | day;
  return res << kHoursBits | hours;
}

// The streets of many cities run along the diagonals or along the parallels and meridians. The limits
// between the 4 directions are as far as possible from both.
uint64_t GetDirection(m2::PointD const & from, m2::PointD const & to)
{
  double const quarters = (math::RadToDeg(std::atan2(to.y - from.y, to.x - from.x)) + 360.0 - 22.5) / 90.0;
  return static_cast<uint64_t>(quarters) % 4;
}

uint64_t GetCell(double coordinate)
{
  return static_cast<uint64_t>(std::clamp((coordinate + 180.0) / kRoadCell, 0.0, 131071.0));
}

double ClampChange(double factor, double maxChange)
{
  return std::clamp(factor, 1.0 - maxChange, 1.0 + maxChange);
}
}  // namespace

// Keys of the sums a road is a part of.
struct DriveHistory::Sums
{
  Key m_everywhere;
  Key m_area;
  Key m_areaHour;
  Key m_road;
  Key m_roadHour;
};

// static
DriveHistory::Key DriveHistory::MakeKey(m2::PointD const & from, m2::PointD const & to, LocalMoment const & moment)
{
  auto const middle = (from + to) / 2.0;
  return Pack(0, GetCell(middle.x), GetCell(middle.y), GetDirection(from, to), static_cast<uint64_t>(moment.m_weekday),
              static_cast<uint64_t>(moment.m_hour / 2.0));
}

// static
size_t DriveHistory::GetMonthPart(LocalMoment const & moment)
{
  // The beginning, the middle and the end of the month.
  return static_cast<size_t>(std::clamp((moment.m_monthday - 1) / 10, 0, 2));
}

// static
DriveHistory::Sums DriveHistory::MakeSums(Key key)
{
  auto const take = [&key](uint64_t bits)
  {
    uint64_t const part = key & ((uint64_t{1} << bits) - 1);
    key >>= bits;
    return part;
  };
  uint64_t const hours = take(kHoursBits);
  uint64_t const weekday = take(kDayBits);
  uint64_t const direction = take(kDirectionBits);
  uint64_t const y = take(kCellBits);
  uint64_t const x = take(kCellBits);
  uint64_t const areaX = x / kAreaCells;
  uint64_t const areaY = y / kAreaCells;
  uint64_t const dayKind = weekday == 0 ? 0 : (weekday == 6 ? 2 : 1);

  auto const pack = [](Level level, auto... parts) { return Pack(static_cast<uint64_t>(level), parts...); };
  uint64_t constexpr kAny = 0;
  return {pack(Level::Everywhere, kAny, kAny, kAny, kAny, kAny), pack(Level::Area, areaX, areaY, kAny, kAny, kAny),
          pack(Level::AreaHour, areaX, areaY, kAny, dayKind, hours), pack(Level::Road, x, y, direction, kAny, kAny),
          pack(Level::RoadHour, x, y, direction, dayKind, hours)};
}

// static
DriveHistory::Times DriveHistory::Update(Times & times, double calculatedS, double actualS, double memoryS)
{
  Times const before = times;
  double const drivenS = before.m_calculatedS + calculatedS;
  double const oldRatio = before.m_calculatedS > 0.0 ? before.m_actualS / before.m_calculatedS : 0.0;
  double const weight = std::min(1.0, calculatedS / std::min(drivenS, memoryS));
  double const ratio = oldRatio + (actualS / calculatedS - oldRatio) * weight;
  times.m_calculatedS = std::min(drivenS, std::max(kMaxTrustS, memoryS));
  times.m_actualS = times.m_calculatedS * ratio;
  return {times.m_calculatedS - before.m_calculatedS, times.m_actualS - before.m_actualS};
}

void DriveHistory::AddToSums(Key key, Times const & change)
{
  auto const sums = MakeSums(key);
  for (Key const sum : {sums.m_everywhere, sums.m_area, sums.m_areaHour, sums.m_road, sums.m_roadHour})
  {
    auto & times = m_sums[sum];
    times.m_calculatedS += change.m_calculatedS;
    times.m_actualS += change.m_actualS;
  }
}

void DriveHistory::RebuildSums()
{
  m_sums.clear();
  for (auto const & [key, times] : m_roads)
    AddToSums(key, times);
}

DriveHistory::Times DriveHistory::GetSum(Key key) const
{
  auto const it = m_sums.find(key);
  return it == m_sums.end() ? Times() : it->second;
}

double DriveHistory::GetPlaceFactor(Key key) const
{
  // \returns learned factor, which starts from |prior| and moves away from it as data comes.
  auto const blend = [](double calculatedS, double actualS, double prior, double priorS)
  {
    // The rounding of the differences leaves something of nothing.
    if (calculatedS < 1.0)
      return prior;
    return (actualS + prior * priorS) / (calculatedS + priorS);
  };
  auto const blendRest = [&blend](Times const & all, Times const & part, double prior, double priorS)
  { return blend(all.m_calculatedS - part.m_calculatedS, all.m_actualS - part.m_actualS, prior, priorS); };

  auto const sums = MakeSums(key);
  auto const area = GetSum(sums.m_area);
  auto const areaHour = GetSum(sums.m_areaHour);
  auto const road = GetSum(sums.m_road);
  auto const roadHour = GetSum(sums.m_roadHour);
  auto const it = m_roads.find(key);
  auto const today = it == m_roads.end() ? Times() : it->second;

  // From far to near. Every drive is a part of one step only, otherwise a few drives would count
  // several times and turn everything over.
  double const otherAreas = blendRest(GetSum(sums.m_everywhere), area, 1.0, kEverywherePriorS);
  double const elsewhere = ClampChange(1.0 + kElsewhereShare * (otherAreas - 1.0), kMaxElsewhereChange);
  double const otherRoads =
      blend(area.m_calculatedS - areaHour.m_calculatedS - road.m_calculatedS + roadHour.m_calculatedS,
            area.m_actualS - areaHour.m_actualS - road.m_actualS + roadHour.m_actualS, elsewhere, kAreaPriorS);
  double const otherRoadsNow = blendRest(areaHour, roadHour, otherRoads, kAreaHourPriorS);
  double const otherHours = blendRest(road, roadHour, otherRoads, kRoadPriorS);
  // The hour adds to this road as much as to the others. A road that is always slow is not slowed down
  // by the rush hour in the same proportion.
  double const now = std::clamp(otherHours + otherRoadsNow - otherRoads, kMinFactor, kMaxFactor);
  double const otherDays = blendRest(roadHour, today, now, kRoadHourPriorS);
  return blend(today.m_calculatedS, today.m_actualS, otherDays, kRoadHourPriorS);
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

  auto const key = MakeKey(stretch.m_from, stretch.m_to, stretch.m_moment);
  // The part of the month explains only what the place and the hour do not.
  // An accident is no feature of it either.
  double const expectedS = calculatedS * GetPlaceFactor(key);
  Update(m_monthParts[GetMonthPart(stretch.m_moment)], expectedS,
         std::clamp(actualS, expectedS / kMaxMonthRatio, expectedS * kMaxMonthRatio), kMonthMemoryS);
  AddToSums(key, Update(m_roads[key], calculatedS, actualS, kRoadMemoryS));

  if (m_roads.size() <= kMaxRoads)
    return;
  // The half with the least driving goes.
  std::vector<std::pair<double, Key>> roads;
  roads.reserve(m_roads.size());
  for (auto const & [k, times] : m_roads)
    roads.emplace_back(times.m_calculatedS, k);
  auto const middle = roads.begin() + roads.size() / 2;
  std::nth_element(roads.begin(), middle, roads.end());
  for (auto it = roads.begin(); it != middle; ++it)
    m_roads.erase(it->second);
  RebuildSums();
}

double DriveHistory::GetFactor(m2::PointD const & from, m2::PointD const & to, LocalMoment const & moment) const
{
  std::lock_guard lock(m_mutex);
  if (!m_isEnabled || m_roads.empty())
    return 1.0;

  auto const & month = m_monthParts[GetMonthPart(moment)];
  double const monthFactor = (month.m_actualS + kMonthPriorS) / (month.m_calculatedS + kMonthPriorS);
  return std::clamp(GetPlaceFactor(MakeKey(from, to, moment)) * ClampChange(monthFactor, kMaxMonthChange), kMinFactor,
                    kMaxFactor);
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
  m_roads.clear();
  m_sums.clear();
  m_monthParts = {};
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
  for (size_t i = 0; i < m_monthParts.size(); ++i)
  {
    auto const & t = m_monthParts[i];
    res += "month " + std::to_string(i) + " " + tenths(t.m_calculatedS) + " " + tenths(t.m_actualS) + "\n";
  }
  for (auto const & [key, t] : m_roads)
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
  std::unordered_map<Key, Times> roads;
  std::array<Times, 3> monthParts;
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
      roads[key] = {calculated / 10.0, actual / 10.0};
    }
    else if (word == "month")
    {
      size_t part = 0;
      if (!(in >> part >> calculated >> actual) || part >= monthParts.size())
        return false;
      monthParts[part] = {calculated / 10.0, actual / 10.0};
    }
    else
    {
      return false;
    }
  }

  std::lock_guard lock(m_mutex);
  m_trips = std::move(trips);
  m_roads = std::move(roads);
  m_monthParts = monthParts;
  RebuildSums();
  return true;
}

namespace
{
double constexpr kStretchM = 500.0;
// Longer on one spot than at any red light: the car may have stopped for something else.
double constexpr kMaxLightsS = 100.0;
// Even longer: a break at a fuel station, a shop or a parking lot. The trip says nothing about the traffic.
double constexpr kBreakS = 240.0;
// Longer than extrapolation::Extrapolator predicts.
double constexpr kMaxPredictionS = 3.0;
double constexpr kSamePlaceM = 30.0;
double constexpr kDepartureM = 300.0;
double constexpr kDepartureS = 60.0;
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
  // Without a time, or the clock was set back.
  if (unixTime <= 0.0 || unixTime < m_lastMoveTime - kMaxPredictionS)
  {
    m_stretch.reset();
    m_lastMoveTime = 0.0;
    return;
  }
  // Positions are also predicted between the measured ones, and the last of them may be ahead of the next measured one.
  if (unixTime < m_lastMoveTime)
    return;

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
  {
    m_stretch.reset();
    // Still at the start, e.g. in front of the garage.
    if (m_trip && unixTime - standingS - m_tripStart < kDepartureS &&
        mercator::DistanceOnEarth(position, m_tripPlace) < kDepartureM)
      m_trip.reset();
  }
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
    m_tripPlace = position;
    m_hadBreak = false;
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
