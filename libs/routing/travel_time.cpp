#include "routing/travel_time.hpp"

#include "routing/drive_history.hpp"

#include "indexer/ftypes_matcher.hpp"

#include "geometry/mercator.hpp"

#include "base/assert.hpp"

#include "std/target_os.hpp"

#include <algorithm>
#include <array>
#include <cmath>
#include <ctime>
#include <utility>

namespace routing
{
namespace
{
// Average loss at a crossing with traffic lights on empty roads: some are green, some are red.
double constexpr kLightsWaitS = 10.0;
// Closer lights are often green one after another: the wait shrinks with the distance between them.
double constexpr kLoneLightsM = 400.0;
// Lights closer than this to the last counted ones belong to the same crossing.
double constexpr kSameCrossingM = 50.0;
double constexpr kCityStepM = 500.0;
double constexpr kHistoryStepM = 100.0;
// Traffic is as in the city up to this share of its radius, then fades out towards the edge.
double constexpr kCoreShare = 0.4;

// Average congestion of Spanish cities by population, from their TomTom Traffic Index pages for 2025:
// Cadiz 24%, Cordoba 23%, Malaga 34%, Valencia 42%, Barcelona 41%, Madrid 38%.
std::array<std::pair<double, double>, 4> constexpr kDelayByPopulation = {
    {{100000.0, 0.22}, {300000.0, 0.24}, {600000.0, 0.34}, {800000.0, 0.40}}};

size_t constexpr kHoursStep = 2;
using DayLevels = std::array<double, 24 / kHoursStep>;
// The shape of the day in Barcelona and Madrid (same source), at 0, 2, 4, ... 22 h.
DayLevels constexpr kWorkday = {0.35, 0.30, 0.15, 0.25, 1.45, 1.35, 1.40, 1.25, 1.10, 1.55, 1.10, 0.50};
DayLevels constexpr kSaturday = {0.50, 0.40, 0.25, 0.10, 0.20, 0.50, 0.90, 0.90, 0.60, 0.95, 1.20, 0.75};
DayLevels constexpr kSunday = {0.50, 0.40, 0.25, 0.10, 0.20, 0.45, 0.75, 0.75, 0.55, 0.70, 0.70, 0.45};

DayLevels const & GetDayLevels(int weekday)
{
  switch (weekday)
  {
  case 0: return kSunday;
  case 6: return kSaturday;
  default: return kWorkday;
  }
}

double Interpolate(double from, double to, double share)
{
  return from + (to - from) * share;
}
}  // namespace

std::optional<CongestedCity> MakeCongestedCity(m2::PointD const & center, uint64_t population)
{
  auto const p = static_cast<double>(population);
  if (p < kDelayByPopulation.front().first)
    return {};

  double share = kDelayByPopulation.back().second;
  for (size_t i = 1; i < kDelayByPopulation.size(); ++i)
  {
    auto const & [p0, share0] = kDelayByPopulation[i - 1];
    auto const & [p1, share1] = kDelayByPopulation[i];
    if (p < p1)
    {
      share = Interpolate(share0, share1, (p - p0) / (p1 - p0));
      break;
    }
  }
  return CongestedCity{center, ftypes::GetRadiusByPopulation(population), share};
}

double GetTrafficLevel(int weekday, double hour)
{
  ASSERT(weekday >= 0 && weekday < 7, (weekday));
  ASSERT(hour >= 0.0 && hour < 24.0, (hour));

  auto const & day = GetDayLevels(weekday);
  double const pos = hour / kHoursStep;
  size_t const i = std::min(static_cast<size_t>(pos), day.size() - 1);
  double const next = i + 1 < day.size() ? day[i + 1] : GetDayLevels((weekday + 1) % 7).front();
  return Interpolate(day[i], next, pos - static_cast<double>(i));
}

LocalMoment ToLocalMoment(int64_t unixTime)
{
  auto const t = static_cast<std::time_t>(unixTime);
  std::tm local{};
#ifdef OMIM_OS_WINDOWS
  localtime_s(&local, &t);
#else
  localtime_r(&t, &local);
#endif
  return {local.tm_wday, local.tm_hour + local.tm_min / 60.0, local.tm_mday};
}

TravelTime::TravelTime(std::vector<CongestedCity> cities, LocalMoment const & departure,
                       std::shared_ptr<DriveHistory const> history)
  : m_cities(std::move(cities))
  , m_departure(departure)
  , m_history(std::move(history))
{}

double TravelTime::Add(Piece const & piece)
{
  if (!m_cities.empty() && m_distanceM >= m_nextCityLookupM)
  {
    m_delayShare = GetCityDelayShare(piece.m_end);
    m_nextCityLookupM = m_distanceM + kCityStepM;
  }

  m_distanceM += piece.m_lengthM;

  double pieceS = piece.m_drivingS;
  if (piece.m_hasLightsAtEnd && (!m_lastLightsM || m_distanceM - *m_lastLightsM > kSameCrossingM))
  {
    pieceS += kLightsWaitS * (m_lastLightsM ? std::min(1.0, (m_distanceM - *m_lastLightsM) / kLoneLightsM) : 1.0);
    m_lastLightsM = m_distanceM;
    ++m_lightsCount;
  }

  if (piece.m_isRoad && m_delayShare > 0.0)
  {
    auto const moment = GetMoment();
    pieceS *= 1.0 + m_delayShare * GetTrafficLevel(moment.m_weekday, moment.m_hour);
  }
  m_calculatedS += pieceS;

  if (m_history && !m_lastHistoryPoint)
  {
    m_lastHistoryPoint = piece.m_end;
  }
  else if (m_history && m_distanceM - m_lastHistoryLookupM >= kHistoryStepM)
  {
    m_learnedFactor = m_history->GetFactor(*m_lastHistoryPoint, piece.m_end, GetMoment());
    m_lastHistoryPoint = piece.m_end;
    m_lastHistoryLookupM = m_distanceM;
  }
  m_timeS += piece.m_isRoad ? pieceS * m_learnedFactor : pieceS;
  return m_timeS;
}

LocalMoment TravelTime::GetMoment() const
{
  double const hours = m_departure.m_hour + m_timeS / 3600.0;
  auto const days = static_cast<int>(hours / 24.0);
  return {(m_departure.m_weekday + days) % 7, hours - days * 24.0, m_departure.m_monthday};
}

double TravelTime::GetCityDelayShare(m2::PointD const & point) const
{
  double res = 0.0;
  for (auto const & city : m_cities)
  {
    double const coreM = kCoreShare * city.m_radiusM;
    double const distanceM = mercator::DistanceOnEarth(point, city.m_center);
    double const fade = std::clamp((city.m_radiusM - distanceM) / (city.m_radiusM - coreM), 0.0, 1.0);
    res = std::max(res, fade * city.m_delayShare);
  }
  return res;
}
}  // namespace routing
