#include "app/organicmaps/sdk/routing/DriveStyleJni.hpp"

#include "routing/drive_style/round_trip_planner.hpp"

#include <vector>

namespace drivestyle_jni
{
namespace
{
routing::drivestyle::DriveStyle ToDriveStyle(jint style)
{
  switch (style)
  {
  case 1: return routing::drivestyle::DriveStyle::Fun;
  case 2: return routing::drivestyle::DriveStyle::Relaxing;
  default: return routing::drivestyle::DriveStyle::Normal;
  }
}
}  // namespace

jdoubleArray BuildRoundTrip(JNIEnv * env, jdouble startLat, jdouble startLon, jint style,
                            jdouble targetDistanceM, jint viaCount, jlong seed)
{
  routing::drivestyle::RoundTripParams params;
  params.start = ms::LatLon(startLat, startLon);
  params.style = ToDriveStyle(style);
  params.targetDistanceM = targetDistanceM;
  params.viaCount = viaCount > 0 ? static_cast<uint32_t>(viaCount) : 0u;
  params.seed = seed > 0 ? static_cast<uint64_t>(seed) : 0u;

  auto const plan = routing::drivestyle::BuildRoundTrip(params);

  // Flattened result: [approxLoopLengthM, lat0, lon0, lat1, lon1, ...].
  auto const count = static_cast<jsize>(1 + plan.waypoints.size() * 2);
  jdoubleArray result = env->NewDoubleArray(count);
  if (result == nullptr)
    return nullptr;

  std::vector<double> values;
  values.reserve(static_cast<size_t>(count));
  values.push_back(plan.approxLoopLengthM);
  for (auto const & waypoint : plan.waypoints)
  {
    values.push_back(waypoint.m_lat);
    values.push_back(waypoint.m_lon);
  }
  env->SetDoubleArrayRegion(result, 0, count, values.data());
  return result;
}
}  // namespace drivestyle_jni
