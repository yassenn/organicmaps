#pragma once

#include "routing/drive_style/drive_style.hpp"

#include "geometry/latlon.hpp"

#include <cstdint>
#include <vector>

namespace routing
{
namespace drivestyle
{
/// A "random drive": the user stays at their start and the app proposes a loop back to it. This
/// planner only produces the via-points; the caller routes start -> via... -> start through the
/// normal router with the chosen |style|, so preferences (tolls/highways/eco/vehicle) still apply.
struct RoundTripParams
{
  ms::LatLon start;
  DriveStyle style = DriveStyle::Normal;
  /// Approximate total loop length in metres. The planner aims for the polygon perimeter to be close
  /// to this; the real drive length differs once the route snaps to roads.
  double targetDistanceM = 20000.0;
  /// Number of intermediate via-points (excluding the start/finish). 2-3 gives a rounded loop.
  uint32_t viaCount = 3;
  /// Any value works; the same seed + params always yields the same loop (reproducible/testable).
  uint64_t seed = 0;
};

struct RoundTripPlan
{
  /// Ordered via-points. Empty if the request was invalid (non-positive distance or zero viaCount).
  std::vector<ms::LatLon> waypoints;
  /// Estimated straight-line perimeter of start -> via... -> start, in metres.
  double approxLoopLengthM = 0.0;
};

RoundTripPlan BuildRoundTrip(RoundTripParams const & params);

}  // namespace drivestyle
}  // namespace routing
