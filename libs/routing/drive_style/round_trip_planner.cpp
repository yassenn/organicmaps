#include "routing/drive_style/round_trip_planner.hpp"

#include "geometry/distance_on_sphere.hpp"

#include "base/math.hpp"

#include <algorithm>
#include <cmath>

namespace routing
{
namespace drivestyle
{
namespace
{
// Jitter bounds as a fraction of the nominal radius / of a full turn, so successive "random" drives
// from the same start look different while staying close to the requested length.
double constexpr kRadiusJitter = 0.25;
double constexpr kAngleJitterRad = 0.35;
double constexpr kMetersPerDegLat = 111320.0;

/// splitmix64: tiny, deterministic PRNG — keeps BuildRoundTrip reproducible from the seed alone.
uint64_t SplitMix64(uint64_t & state)
{
  uint64_t z = (state += 0x9E3779B97F4A7C15ULL);
  z = (z ^ (z >> 30)) * 0xBF58476D1CE4E5B9ULL;
  z = (z ^ (z >> 27)) * 0x94D049BB133111EBULL;
  return z ^ (z >> 31);
}

double UnitDouble(uint64_t & state)
{
  return static_cast<double>(SplitMix64(state) >> 11) * (1.0 / 9007199254740992.0);  // 2^53
}

double Offset(DriveStyle style)
{
  switch (style)
  {
  case DriveStyle::Normal: return 0.0;
  case DriveStyle::Fun: return 0.6;      // rotate the loop so fun drives don't all head the same way
  case DriveStyle::Relaxing: return -0.6;
  }
  return 0.0;
}
}  // namespace

RoundTripPlan BuildRoundTrip(RoundTripParams const & params)
{
  RoundTripPlan plan;
  if (params.targetDistanceM <= 0.0 || params.viaCount == 0)
    return plan;

  // A circle whose circumference matches the target; the start sits on it and is also the finish.
  double const radiusM = params.targetDistanceM / (2.0 * math::pi);
  double const latRad = params.start.m_lat * math::pi / 180.0;
  double const metersPerDegLon = std::max(kMetersPerDegLat * std::cos(latRad), 1.0);

  uint64_t state = params.seed != 0 ? params.seed : 0x2545F4914F6CDD1DULL;
  double const baseOffset = Offset(params.style);

  plan.waypoints.reserve(params.viaCount);
  for (uint32_t i = 0; i < params.viaCount; ++i)
  {
    double const frac = (i + 1.0) / (params.viaCount + 1.0);
    double const angle = 2.0 * math::pi * frac + baseOffset + (UnitDouble(state) - 0.5) * kAngleJitterRad;
    double const r = radiusM * (1.0 + (UnitDouble(state) - 0.5) * 2.0 * kRadiusJitter);

    // Offset in metres, converted to lat/lon (flat-earth approximation, fine for a loop of a few km).
    plan.waypoints.emplace_back(params.start.m_lat + r * std::cos(angle) / kMetersPerDegLat,
                                params.start.m_lon + r * std::sin(angle) / metersPerDegLon);
  }

  // Straight-line perimeter of the closed polyline start -> vias -> start.
  ms::LatLon prev = params.start;
  double lengthM = 0.0;
  for (auto const & waypoint : plan.waypoints)
  {
    lengthM += ms::DistanceOnEarth(prev, waypoint);
    prev = waypoint;
  }
  lengthM += ms::DistanceOnEarth(prev, params.start);
  plan.approxLoopLengthM = lengthM;

  return plan;
}

}  // namespace drivestyle
}  // namespace routing
