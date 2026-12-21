#pragma once

#include "geometry/point2d.hpp"

#include <cstddef>
#include <optional>
#include <vector>

// Picks the road a driver (or a reported closure) is on from nearby road polylines, so the free-drive
// speed limit can be read without an active route and a closure can block that road segment.
namespace road_speed_limit
{
struct Road
{
  std::vector<m2::PointD> m_points;  // Mercator, in the feature's point order.
};

struct Match
{
  size_t m_index = 0;       // Into the roads given to PickNearestRoad.
  size_t m_segmentIdx = 0;  // The road's segment from point m_segmentIdx to the next one.
  bool m_forward = true;    // The driver moves in the road's point order.
  double m_distanceM = 0.0;
};

/// \param bearingDeg travel course, clockwise from north; negative when unknown.
/// \returns the nearest road within |maxDistanceM|. A road crossing the travel direction counts as
/// a bit farther away, so a driver next to a junction keeps the road they are driving along.
std::optional<Match> PickNearestRoad(std::vector<Road> const & roads, m2::PointD const & pt, double bearingDeg,
                                     double maxDistanceM);
}  // namespace road_speed_limit
