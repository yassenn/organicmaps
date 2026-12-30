#include "map/extrapolation/motion_predictor.hpp"

#include "geometry/mercator.hpp"

#include "base/math.hpp"

#include <algorithm>
#include <cmath>

namespace extrapolation
{
namespace
{
double constexpr kMaxSpeedMPS = 75.0;
// A car does not brake or accelerate harder than this, more is an error of the reported speed.
double constexpr kMaxAccelerationMPS2 = 8.0;
double constexpr kMaxTurnRateDegPerS = 40.0;
// Fixes closer in time than this say nothing about acceleration: they may come from two different providers.
double constexpr kMinTimeForAccelerationS = 0.4;
double constexpr kMaxTimeForAccelerationS = 2.1;
// Nobody accelerates or turns evenly for long; braking is followed until the car stands.
double constexpr kMaxAccelerationTimeS = 1.0;
double constexpr kMaxTurnTimeS = 1.0;
// Slower than this it stands: the way between two fixes is their error, and carrying it on makes it larger.
double constexpr kStandingSpeedMPS = 0.5;
// The bearing of a slower car is noise.
double constexpr kMinSpeedForTurnMPS = 2.5;
// An older fix is not brought up to date, its time may be wrong.
double constexpr kMaxFixAgeS = 1.5;

// How fast the estimate gets uncertain without a fix, m^2 per second.
double constexpr kVarianceGrowth = 4.0;
// The reported accuracy is a cautious one.
double constexpr kAccuracyToDeviation = 1.0 / 3.0;
double constexpr kMinDeviationM = 1.0;
// Part of the difference between the speed on the map and the reported one that is taken over with every fix.
double constexpr kSpeedLearningRate = 0.1;
double constexpr kMaxSpeedCorrection = 0.1;  // Part of the speed.

// In this time the marker makes up for two thirds of a difference.
double constexpr kCatchUpTimeS = 0.8;
double constexpr kCatchUpTimeAcrossS = 0.5;
// It goes at most this much faster or slower than the car.
double constexpr kCatchUpSpeed = 0.4;
double constexpr kMinCatchUpSpeedMPS = 1.5;
double constexpr kMaxReturnSpeedMPS = 0.5;
// Farther than this and than |kLostTimeS| of driving it is moved at once: the way there would take too long.
double constexpr kLostDistanceM = 25.0;
double constexpr kLostTimeS = 2.5;
double constexpr kLostDistanceInTunnelM = 5.0;
double constexpr kMinDrivingSpeedMPS = 2.5;
// The driver has left the road, or the receiver is wrong.
double constexpr kFarFromRoadM = 50.0;

double GetMetersInMercator(m2::PointD const & pt)
{
  return mercator::DistanceOnEarth(pt, pt + m2::PointD(1.0E-3, 0.0)) * 1.0E3;
}

m2::PointD GetDirection(double bearing)
{
  double const a = math::DegToRad(bearing);
  return {std::sin(a), std::cos(a)};
}

double NormalizeBearing(double bearing)
{
  bearing = std::fmod(bearing, 360.0);
  return bearing < 0.0 ? bearing + 360.0 : bearing;
}

double GetFixAge(location::GpsInfo const & info)
{
  return info.m_ageS > 0.0 && info.m_ageS < kMaxFixAgeS ? info.m_ageS : 0.0;
}
}  // namespace

MotionPredictor::State MotionPredictor::Advance(State const & from, double timeS, Road const * road) const
{
  if (timeS <= 0.0 || from.m_speed < kStandingSpeedMPS || !(from.m_isBearingKnown || from.m_roadM))
    return from;

  // The speed changes for |changeS| and then stays.
  double const changeS =
      std::min(timeS, m_acceleration < 0.0 ? from.m_speed / -m_acceleration : kMaxAccelerationTimeS);
  State res = from;
  res.m_speed = std::max(0.0, from.m_speed + m_acceleration * changeS);
  double const distM = (from.m_speed + res.m_speed) * 0.5 * changeS + res.m_speed * (timeS - changeS);

  if (from.m_roadM && road)
  {
    if (auto const point = road->At(*from.m_roadM + distM))
    {
      res.m_roadM = *from.m_roadM + distM;
      res.m_pt = point->m_pt;
      res.m_bearing = point->m_bearing;
      res.m_isBearingKnown = true;
      return res;
    }
  }

  // The road ends here and nobody knows where the car goes.
  if (!from.m_isBearingKnown)
    return from;

  res.m_roadM.reset();
  double const scale = 1.0 / GetMetersInMercator(from.m_pt);
  double const turnS = std::min(timeS, kMaxTurnTimeS);
  double const turn = m_turnRate * turnS;
  // The chord of the arc, then straight on.
  double const arcM = distM * turnS / timeS;
  double const half = math::DegToRad(turn) * 0.5;
  double const chordM = std::fabs(half) < 1.0E-3 ? arcM : arcM * std::sin(half) / half;
  res.m_bearing = NormalizeBearing(from.m_bearing + turn);
  res.m_pt += GetDirection(from.m_bearing + turn * 0.5) * (chordM * scale) +
              GetDirection(res.m_bearing) * ((distM - arcM) * scale);
  return res;
}

void MotionPredictor::MatchToRoad(Road const * road)
{
  uint64_t const id = road ? road->GetId() : 0;
  if (id == m_roadId)
    return;

  // Another route: its distances are others.
  m_roadId = id;
  auto const match = [&](State & state)
  {
    state.m_roadM.reset();
    if (id == 0)
      return;
    auto info = m_lastFix;
    info.m_latitude = mercator::YToLat(state.m_pt.y);
    info.m_longitude = mercator::XToLon(state.m_pt.x);
    info.m_bearing = state.m_isBearingKnown ? state.m_bearing : -1.0;
    state.m_roadM = road->Find(info);
  };
  match(m_state);
  if (m_drawn)
    match(*m_drawn);
}

void MotionPredictor::OnFix(location::GpsInfo const & info, double now, Road const * road)
{
  if (!info.IsValid())
    return;

  bool const isFirst = !m_lastFix.IsValid();
  // The app may tell the last one again.
  if (!isFirst && info.m_timestamp == m_lastFix.m_timestamp && info.m_latitude == m_lastFix.m_latitude &&
      info.m_longitude == m_lastFix.m_longitude)
  {
    return;
  }

  MatchToRoad(road);
  if (m_roadId == 0)
    road = nullptr;

  double const sinceLast = now - m_stateTime;
  State const expected = isFirst ? State{} : Advance(m_state, sinceLast, road);

  State fix;
  fix.m_pt = mercator::FromLatLon(info.m_latitude, info.m_longitude);
  double const metersInMercator = GetMetersInMercator(fix.m_pt);
  double const between = m_reference.IsValid() ? info.m_timestamp - m_reference.m_timestamp : -1.0;
  bool const isComparable = between >= kMinTimeForAccelerationS && between <= kMaxTimeForAccelerationS;

  bool const hasSpeed = info.HasSpeed() && info.m_speed <= kMaxSpeedMPS;
  fix.m_bearing = info.HasBearing() ? info.m_bearing : expected.m_bearing;
  fix.m_isBearingKnown = info.HasBearing() || expected.m_isBearingKnown;
  if (hasSpeed)
    fix.m_speed = info.m_speed;
  else  // The correction is added below.
    fix.m_speed = std::max(0.0, expected.m_speed - (m_state.m_speed > kMinSpeedForTurnMPS ? m_speedCorrection : 0.0));

  if (isComparable && !(hasSpeed && info.HasBearing()))
  {
    // The way from the fix before has to do.
    auto const way = fix.m_pt - mercator::FromLatLon(m_reference.m_latitude, m_reference.m_longitude);
    double const speed = way.Length() * metersInMercator / between;
    if (!hasSpeed && speed <= kMaxSpeedMPS)
      fix.m_speed = speed;
    if (!info.HasBearing() && speed > kMinSpeedForTurnMPS && speed <= kMaxSpeedMPS)
    {
      fix.m_bearing = NormalizeBearing(math::RadToDeg(std::atan2(way.x, way.y)));
      fix.m_isBearingKnown = true;
    }
  }

  double const deviation = std::max(kMinDeviationM, info.m_horizontalAccuracy * kAccuracyToDeviation);
  double const fixVariance = deviation * deviation;
  m_variance += kVarianceGrowth * std::max(0.0, sinceLast);
  // In a tunnel the place is estimated elsewhere, and after it the first measured one is right, however far away.
  m_isTold = info.m_source == location::EPredictor || m_lastFix.m_source == location::EPredictor;
  if (road)
    fix.m_roadM = road->Find(info);
  m_lastFix = info;
  m_lastFixTime = now;

  // One fix far away is an error, two of them are not.
  double awayM = isFirst ? 0.0 : (fix.m_pt - expected.m_pt).Length() * metersInMercator;
  // Beside the road the fix may be for long.
  if (fix.m_roadM && expected.m_roadM)
    awayM = std::fabs(*fix.m_roadM - *expected.m_roadM);
  else if (expected.m_roadM)
    awayM -= kFarFromRoadM;
  bool const isFar = !isFirst && awayM > 10.0 + 3.0 * std::sqrt(m_variance + fixVariance);
  if (isFar && !m_isTold && !m_wasOutlier && sinceLast < kMaxTimeForAccelerationS)
  {
    m_wasOutlier = true;
    m_state = expected;
    m_stateTime = now;
    return;
  }
  m_wasOutlier = false;
  // A speed counted from two fixes may be nothing but their errors.
  if (hasSpeed && info.m_speed >= kMinDrivingSpeedMPS)
    m_drivingTime = now;

  if (isComparable && hasSpeed && m_reference.HasSpeed())
  {
    m_acceleration =
        math::Clamp((info.m_speed - m_reference.m_speed) / between, -kMaxAccelerationMPS2, kMaxAccelerationMPS2);
    bool const isTurnKnown = info.HasBearing() && m_reference.HasBearing() && info.m_speed > kMinSpeedForTurnMPS &&
                             m_reference.m_speed > kMinSpeedForTurnMPS;
    m_turnRate = isTurnKnown ? math::Clamp(std::remainder(info.m_bearing - m_reference.m_bearing, 360.0) / between,
                                           -kMaxTurnRateDegPerS, kMaxTurnRateDegPerS)
                             : 0.0;
  }
  else if (between > kMaxTimeForAccelerationS || between < 0.0)
  {
    m_acceleration = m_turnRate = 0.0;
  }
  if (between >= kMinTimeForAccelerationS || between < 0.0)
    m_reference = info;

  // It was there when it was measured, not now.
  fix = Advance(fix, GetFixAge(info), road);

  if (isFirst || isFar)
  {
    m_state = fix;
    m_stateTime = now;
    m_variance = fixVariance;
    m_speedCorrection = 0.0;
    return;
  }

  double const gain = m_isTold ? 1.0 : m_variance / (m_variance + fixVariance);
  m_variance = gain * fixVariance;

  double alongM;
  if (fix.m_roadM && expected.m_roadM)
  {
    alongM = *fix.m_roadM - *expected.m_roadM;
    m_state = fix;
    m_state.m_roadM = *expected.m_roadM + alongM * gain;
    if (auto const point = road->At(*m_state.m_roadM))
    {
      m_state.m_pt = point->m_pt;
      m_state.m_bearing = point->m_bearing;
    }
    else
    {
      m_state.m_roadM = fix.m_roadM;
    }
  }
  else
  {
    auto const way = (fix.m_pt - expected.m_pt) * metersInMercator;
    alongM = m2::DotProduct(way, GetDirection(fix.m_bearing));
    m_state = fix;
    // On the road the place is the one of the fix there, it is not between the road and somewhere else.
    if (!fix.m_roadM)
      m_state.m_pt = expected.m_pt + (fix.m_pt - expected.m_pt) * gain;
  }
  m_stateTime = now;

  if (!m_isTold && hasSpeed && (expected.m_roadM || expected.m_isBearingKnown) &&
      sinceLast >= kMinTimeForAccelerationS && sinceLast <= kMaxTimeForAccelerationS)
  {
    m_speedCorrection += kSpeedLearningRate * gain * alongM / sinceLast;
  }
  double const maxCorrection = kMaxSpeedCorrection * m_state.m_speed;
  m_speedCorrection = math::Clamp(m_speedCorrection, -maxCorrection, maxCorrection);
  if (m_state.m_speed > kMinSpeedForTurnMPS)
    m_state.m_speed += m_speedCorrection;
}

double MotionPredictor::KeepTimeGoing(double timestamp)
{
  // Later fixes may come from a clock that is set anew.
  double constexpr kMaxStepBackS = 5.0;
  if (timestamp < m_lastTimestamp && timestamp > m_lastTimestamp - kMaxStepBackS)
    timestamp = m_lastTimestamp;
  m_lastTimestamp = timestamp;
  return timestamp;
}

location::GpsInfo MotionPredictor::Move(double now, Road const * road, bool isPredicted)
{
  if (!m_lastFix.IsValid())
    return {};

  MatchToRoad(road);
  if (m_roadId == 0)
    road = nullptr;

  if (!isPredicted)
  {
    m_drawn.reset();
    auto info = m_lastFix;
    info.m_timestamp = KeepTimeGoing(info.m_timestamp);
    return info;
  }

  State const target = Advance(m_state, now - m_stateTime, road);
  double const timeS = now - m_drawnTime;
  double const metersInMercator = GetMetersInMercator(target.m_pt);
  double const carM = target.m_roadM || target.m_isBearingKnown ? target.m_speed * timeS : 0.0;
  double const lostM = m_isTold ? kLostDistanceInTunnelM : std::max(kLostDistanceM, target.m_speed * kLostTimeS);

  auto const catchUp = [&](double differenceM)
  {
    double const fasterM = std::max(target.m_speed * kCatchUpSpeed, kMinCatchUpSpeedMPS) * timeS;
    double const slowerM = std::max(target.m_speed * kCatchUpSpeed, kMaxReturnSpeedMPS) * timeS;
    return math::Clamp(differenceM * (1.0 - std::exp(-timeS / kCatchUpTimeS)), -slowerM, fasterM);
  };

  if (m_drawn && target.m_roadM && !m_drawn->m_roadM)
  {
    // Onto the road where it is next to the marker.
    auto info = m_lastFix;
    info.m_latitude = mercator::YToLat(m_drawn->m_pt.y);
    info.m_longitude = mercator::XToLon(m_drawn->m_pt.x);
    info.m_bearing = m_drawn->m_isBearingKnown ? m_drawn->m_bearing : -1.0;
    m_drawn->m_roadM = road->Find(info);
  }

  State drawn = target;
  if (m_drawn && timeS > 0.0 && timeS < kMaxTimeForAccelerationS)
  {
    if (target.m_roadM && m_drawn->m_roadM)
    {
      double const differenceM = *target.m_roadM - *m_drawn->m_roadM - carM;
      double const roadM = *m_drawn->m_roadM + carM + catchUp(differenceM);
      auto const point = std::fabs(differenceM) < lostM ? road->At(roadM) : std::nullopt;
      if (point)
      {
        drawn.m_roadM = roadM;
        drawn.m_pt = point->m_pt;
        drawn.m_bearing = point->m_bearing;
      }
    }
    else if (!target.m_roadM)
    {
      auto const ahead = GetDirection(target.m_bearing);
      auto const difference = (target.m_pt - m_drawn->m_pt) * metersInMercator - ahead * carM;
      double const alongM = m2::DotProduct(difference, ahead);
      auto const across = difference - ahead * alongM;
      if (std::fabs(alongM) < lostM && across.Length() < kLostDistanceM)
      {
        auto const wayM = ahead * (carM + catchUp(alongM)) + across * (1.0 - std::exp(-timeS / kCatchUpTimeAcrossS));
        drawn.m_pt = m_drawn->m_pt + wayM / metersInMercator;
      }
    }
  }
  m_drawn = drawn;
  m_drawnTime = now;

  auto info = m_lastFix;
  info.m_ageS = 0.0;
  info.m_timestamp =
      KeepTimeGoing(info.m_timestamp + GetFixAge(m_lastFix) + std::max(0.0, now - m_lastFixTime));
  info.m_latitude = mercator::YToLat(drawn.m_pt.y);
  info.m_longitude = mercator::XToLon(drawn.m_pt.x);
  if (info.HasSpeed())
    info.m_speed = target.m_speed;
  if (drawn.m_isBearingKnown)
    info.m_bearing = drawn.m_bearing;
  return info;
}
}  // namespace extrapolation
