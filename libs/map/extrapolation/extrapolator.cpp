#include "map/extrapolation/extrapolator.hpp"

#include "geometry/distance_on_sphere.hpp"
#include "geometry/mercator.hpp"

#include "platform/platform.hpp"

#include "base/logging.hpp"
#include "base/math.hpp"

#include <algorithm>
#include <chrono>
#include <cmath>
#include <memory>

namespace
{
// If the difference of values between two instances of GpsInfo is greater
// than the appropriate constant below the extrapolator will be switched off for
// these two instances of GpsInfo.
double constexpr kMaxExtrapolationSpeedMPS = 75.0;
double constexpr kMaxExtrapolationDistMeters = 100.0;
double constexpr kMaxExtrapolationTimeSeconds = 2.1;

// A car does not brake or accelerate harder than this, more is an error of the reported speed.
double constexpr kMaxAccelerationMPS2 = 8.0;
// Fixes closer in time than this say nothing about acceleration: they may come from two different providers.
double constexpr kMinTimeForAccelerationSeconds = 0.4;
// Nobody accelerates evenly for long; braking is followed until the car stands.
double constexpr kMaxAccelerationTimeSeconds = 1.0;
double constexpr kMinDrivingSpeedMPS = 2.5;
// Slower than this it stands: the way between two fixes is their error, and carrying it on makes it larger.
double constexpr kStandingSpeedMPS = 0.5;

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

location::GpsInfo PredictMotion(location::GpsInfo const & gpsInfo1, location::GpsInfo const & gpsInfo2,
                                uint64_t timeAfterPoint2Ms)
{
  if (gpsInfo2.HasSpeed() && gpsInfo2.m_speed < kStandingSpeedMPS)
    return gpsInfo2;

  if (!gpsInfo2.HasSpeed() || !gpsInfo2.HasBearing() || gpsInfo2.m_speed > kMaxExtrapolationSpeedMPS)
  {
    return AreCoordsGoodForExtrapolation(gpsInfo1, gpsInfo2)
             ? LinearExtrapolation(gpsInfo1, gpsInfo2, timeAfterPoint2Ms)
             : gpsInfo2;
  }

  double const timeS = static_cast<double>(timeAfterPoint2Ms) / 1000.0;
  double const speed = gpsInfo2.m_speed;

  double acceleration = 0.0;
  double const betweenS = gpsInfo2.m_timestamp - gpsInfo1.m_timestamp;
  if (gpsInfo1.IsValid() && gpsInfo1.HasSpeed() && betweenS >= kMinTimeForAccelerationSeconds &&
      betweenS <= kMaxExtrapolationTimeSeconds)
  {
    acceleration = math::Clamp((speed - gpsInfo1.m_speed) / betweenS, -kMaxAccelerationMPS2, kMaxAccelerationMPS2);
  }

  // The speed changes for |changeS| and then stays.
  double const changeS =
      std::min(timeS, acceleration < 0.0 ? speed / -acceleration : kMaxAccelerationTimeSeconds);
  double const newSpeed = std::max(0.0, speed + acceleration * changeS);
  double const distM = (speed + newSpeed) * 0.5 * changeS + newSpeed * (timeS - changeS);

  double const bearing = math::DegToRad(gpsInfo2.m_bearing);
  auto const pt = mercator::GetSmPoint(mercator::FromLatLon(gpsInfo2.m_latitude, gpsInfo2.m_longitude),
                                       distM * std::sin(bearing), distM * std::cos(bearing));

  location::GpsInfo result = gpsInfo2;
  result.m_timestamp += timeS;
  result.m_latitude = mercator::YToLat(pt.y);
  result.m_longitude = mercator::XToLon(pt.x);
  result.m_speed = newSpeed;
  return result;
}

// Extrapolator ------------------------------------------------------------------------------------
Extrapolator::Extrapolator(ExtrapolatedLocationUpdateFn const & update)
  : m_extrapolatedLocationUpdate(update)
{
  RunTaskOnBackgroundThread(false /* delayed */);
}

void Extrapolator::OnLocationUpdate(location::GpsInfo const & gpsInfo)
{
  {
    std::lock_guard<std::mutex> guard(m_mutex);
    m_beforeLastGpsInfo = m_lastGpsInfo;
    m_lastGpsInfo = gpsInfo;
    m_lastGpsInfoTime = std::chrono::steady_clock::now();
    // Canceling all background tasks which are put to the queue before the task run in this method.
    ++m_locationUpdateCounter;
    m_locationUpdateMinValid = m_locationUpdateCounter;
  }
  RunTaskOnBackgroundThread(false /* delayed */);
}

void Extrapolator::SetMode(Mode mode)
{
  std::lock_guard<std::mutex> guard(m_mutex);
  m_mode = mode;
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

void Extrapolator::ExtrapolatedLocationUpdate(uint64_t locationUpdateCounter)
{
  location::GpsInfo gpsInfo;
  {
    std::lock_guard<std::mutex> guard(m_mutex);
    // Canceling all calls of the method which were activated before |m_locationUpdateMinValid|.
    if (locationUpdateCounter < m_locationUpdateMinValid)
      return;

    // The time that has really passed: the tasks come later than every |kExtrapolationPeriodMs|, and counted in periods
    // the position would fall behind and catch up with every fix.
    auto const passed = std::chrono::steady_clock::now() - m_lastGpsInfoTime;
    auto const passedMs =
        static_cast<uint64_t>(std::chrono::duration_cast<std::chrono::milliseconds>(passed).count());
    if (passedMs < kMaxExtrapolationTimeMs && m_lastGpsInfo.IsValid())
    {
      gpsInfo = IsPredicted(m_mode, m_lastGpsInfo) ? PredictMotion(m_beforeLastGpsInfo, m_lastGpsInfo, passedMs)
                                                  : m_lastGpsInfo;
    }
  }

  if (gpsInfo.IsValid())
    GetPlatform().RunTask(Platform::Thread::Gui, [this, gpsInfo]() { m_extrapolatedLocationUpdate(gpsInfo); });

  // Calling ExtrapolatedLocationUpdate() in |kExtrapolationPeriodMs| milliseconds.
  RunTaskOnBackgroundThread(true /* delayed */);
}

void Extrapolator::RunTaskOnBackgroundThread(bool delayed)
{
  uint64_t locationUpdateCounter = 0;
  {
    std::lock_guard<std::mutex> guard(m_mutex);
    locationUpdateCounter = m_locationUpdateCounter;
  }

  if (delayed)
  {
    auto constexpr period = std::chrono::milliseconds(kExtrapolationPeriodMs);
    GetPlatform().RunDelayedTask(Platform::Thread::Background, period,
                                 [this, locationUpdateCounter] { ExtrapolatedLocationUpdate(locationUpdateCounter); });
  }
  else
  {
    GetPlatform().RunTask(Platform::Thread::Background,
                          [this, locationUpdateCounter] { ExtrapolatedLocationUpdate(locationUpdateCounter); });
  }
}

}  // namespace extrapolation
