#include "map/extrapolation/extrapolator.hpp"

#include "geometry/distance_on_sphere.hpp"

#include "platform/platform.hpp"

#include "base/assert.hpp"
#include "base/math.hpp"

#include <algorithm>
#include <chrono>
#include <utility>

namespace
{
// If the difference of values between two instances of GpsInfo is greater
// than the appropriate constant below the extrapolator will be switched off for
// these two instances of GpsInfo.
double constexpr kMaxExtrapolationSpeedMPS = 75.0;
double constexpr kMaxExtrapolationDistMeters = 100.0;
double constexpr kMaxExtrapolationTimeSeconds = 2.1;

double constexpr kMinDrivingSpeedMPS = 2.5;

double ToSeconds(std::chrono::steady_clock::time_point const & time)
{
  return std::chrono::duration<double>(time.time_since_epoch()).count();
}

class LinearExtrapolator
{
public:
  LinearExtrapolator(uint64_t timeBetweenMs, uint64_t timeAfterMs)
    : m_timeBetweenMs(timeBetweenMs)
    , m_timeAfterMs(timeAfterMs)
  {
    CHECK_NOT_EQUAL(m_timeBetweenMs, 0, ());
  }

  double Extrapolate(double x1, double x2) const { return x2 + ((x2 - x1) / m_timeBetweenMs) * m_timeAfterMs; }

private:
  uint64_t m_timeBetweenMs;
  uint64_t m_timeAfterMs;
};
}  // namespace

namespace extrapolation
{
location::GpsInfo LinearExtrapolation(location::GpsInfo const & gpsInfo1, location::GpsInfo const & gpsInfo2,
                                      uint64_t timeAfterPoint2Ms)
{
  if (gpsInfo2.m_timestamp <= gpsInfo1.m_timestamp)
  {
    ASSERT(false, ("Incorrect gps data"));
    return gpsInfo2;
  }

  auto const timeBetweenPointsMs = static_cast<uint64_t>((gpsInfo2.m_timestamp - gpsInfo1.m_timestamp) * 1000);
  if (timeBetweenPointsMs == 0)
    return gpsInfo2;

  location::GpsInfo result = gpsInfo2;
  LinearExtrapolator const e(timeBetweenPointsMs, timeAfterPoint2Ms);

  result.m_timestamp += static_cast<double>(timeAfterPoint2Ms) / 1000.0;
  result.m_longitude = math::Clamp(e.Extrapolate(gpsInfo1.m_longitude, gpsInfo2.m_longitude), -180.0, 180.0);
  result.m_latitude = math::Clamp(e.Extrapolate(gpsInfo1.m_latitude, gpsInfo2.m_latitude), -90.0, 90.0);
  result.m_altitude = e.Extrapolate(gpsInfo1.m_altitude, gpsInfo2.m_altitude);

  // @TODO(bykoianko) Now |result.m_bearing| == |gpsInfo2.m_bearing|.
  // In case of |gpsInfo1.HasBearing() && gpsInfo2.HasBearing() == true|
  // consider finding an average value between |gpsInfo1.m_bearing| and |gpsInfo2.m_bearing|
  // taking into account that they are periodic. It's important to implement it
  // because current implementation leads to changing course by steps. It doesn't
  // look nice when the road changes its direction.

  if (gpsInfo1.HasSpeed() && gpsInfo2.HasSpeed())
    result.m_speed = e.Extrapolate(gpsInfo1.m_speed, gpsInfo2.m_speed);

  return result;
}

bool AreCoordsGoodForExtrapolation(location::GpsInfo const & info1, location::GpsInfo const & info2)
{
  if (!info1.IsValid() || !info2.IsValid())
    return false;

  double const distM = ms::DistanceOnEarth(info1.m_latitude, info1.m_longitude, info2.m_latitude, info2.m_longitude);

  double const timeS = info2.m_timestamp - info1.m_timestamp;
  if (timeS <= 0.0)
    return false;

  // |maxDistAfterExtrapolationM| is maximum possible distance from |info2| to
  // the furthest extrapolated point.
  double const maxDistAfterExtrapolationM = distM * (Extrapolator::kMaxExtrapolationTimeMs / 1000.0) / timeS;
  // |maxDistForAllExtrapolationsM| is maximum possible distance from |info2| to
  // all extrapolated points in any cases.
  double const maxDistForAllExtrapolationsM = kMaxExtrapolationSpeedMPS * kMaxExtrapolationTimeSeconds;
  double const distLastGpsInfoToMeridian180 =
      ms::DistanceOnEarth(info2.m_latitude, info2.m_longitude, info2.m_latitude, 180.0 /* lon2Deg */);
  // Switching off extrapolation if |info2| are so close to meridian 180 that extrapolated
  // points may cross meridian 180 or if |info1| and |info2| are located on
  // different sides of meridian 180.
  if (distLastGpsInfoToMeridian180 < maxDistAfterExtrapolationM ||
      (distLastGpsInfoToMeridian180 < maxDistForAllExtrapolationsM && info2.m_longitude * info1.m_longitude < 0.0) ||
      ms::DistanceOnEarth(info2.m_latitude, info2.m_longitude, 90.0 /* lat2Deg */, info2.m_longitude) <
          maxDistAfterExtrapolationM ||
      ms::DistanceOnEarth(info2.m_latitude, info2.m_longitude, -90.0 /* lat2Deg */, info2.m_longitude) <
          maxDistAfterExtrapolationM)
  {
    return false;
  }

  // Note. |timeS| may be less than zero. (info1.m_timestampS >=
  // info2.m_timestampS) It may happen in rare cases because GpsInfo::m_timestampS is not
  // monotonic generally. Please see comment in declaration of class GpsInfo for details.

  // @TODO(bykoianko) Switching off extrapolation based on acceleration should be implemented.
  // Switching off extrapolation based on speed, distance and time.
  return distM / timeS <= kMaxExtrapolationSpeedMPS && distM <= kMaxExtrapolationDistMeters &&
         timeS <= kMaxExtrapolationTimeSeconds;
}

// Extrapolator ------------------------------------------------------------------------------------
Extrapolator::Extrapolator(ExtrapolatedLocationUpdateFn const & update, std::unique_ptr<Road> road)
  : m_extrapolatedLocationUpdate(update)
  , m_road(std::move(road))
{}

void Extrapolator::OnLocationUpdate(location::GpsInfo const & gpsInfo)
{
  if (!gpsInfo.IsValid())
    return;

  m_lastGpsInfo = gpsInfo;
  m_lastGpsInfoTime = Clock::now();
  m_predictor.OnFix(gpsInfo, ToSeconds(m_lastGpsInfoTime), m_road.get());

  if (!m_isRunning)
  {
    m_isRunning = true;
    m_nextUpdateTime = m_lastGpsInfoTime;
    GetPlatform().RunTask(Platform::Thread::Gui, [this] { Update(); });
  }
}

// static
bool Extrapolator::IsPredicted(Mode mode, location::GpsInfo const & info)
{
  switch (mode)
  {
  case Mode::Off: return false;
  case Mode::Driving: return info.HasSpeed() && info.m_speed >= kMinDrivingSpeedMPS;
  case Mode::Always: return true;
  }
  UNREACHABLE();
}

void Extrapolator::Update()
{
  auto const now = Clock::now();
  if (now - m_lastGpsInfoTime >= std::chrono::milliseconds(kMaxExtrapolationTimeMs))
  {
    m_isRunning = false;
    return;
  }

  if (m_mode == Mode::Off)
  {
    m_extrapolatedLocationUpdate(m_lastGpsInfo);
  }
  else
  {
    auto const time = ToSeconds(now + std::chrono::milliseconds(kLookAheadMs));
    m_extrapolatedLocationUpdate(m_predictor.Move(time, m_road.get(), IsPredicted(m_mode, m_lastGpsInfo)));
  }
  ScheduleUpdate();
}

void Extrapolator::ScheduleUpdate()
{
  // Counted from when this one was due, not from when it came. After a longer delay there is nothing to make up for.
  auto const now = Clock::now();
  m_nextUpdateTime = std::max(m_nextUpdateTime + std::chrono::milliseconds(kExtrapolationPeriodMs), now);
  auto const delay = std::chrono::duration_cast<std::chrono::milliseconds>(m_nextUpdateTime - now);
  GetPlatform().RunDelayedTask(Platform::Thread::Background, delay, [this]
  { GetPlatform().RunTask(Platform::Thread::Gui, [this] { Update(); }); });
}
}  // namespace extrapolation
