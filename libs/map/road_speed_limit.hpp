#pragma once

#include "geometry/point2d.hpp"

#include <cstddef>
#include <optional>
#include <string>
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

struct NumberedRoad : Road
{
  std::string m_ref;  // As in the map: "N-340", "A-7;E-15"; empty when the road has no number.
  // A slip road, a roundabout, a bridge or a tunnel: being on it does not tell which road the driver follows.
  bool m_isUnsure = false;
};

/// Farthest from the driver that a road is looked at by SureRoadNumber.
double constexpr kRoadNumberRadiusM = 30.0;

/// \returns the number(s) of the road the driver is on, or an empty string unless it is beyond doubt: the
/// nearest road lies along the travel direction |bearingDeg|, is no unsure one, has a number, and within
/// kRoadNumberRadiusM there is no other road with another number, nor one alongside without a number.
std::string SureRoadNumber(std::vector<NumberedRoad> const & roads, m2::PointD const & pt, double bearingDeg);

/// \returns true when two refs, as in the map or in a report ("A7"), have a number in common; European ones do not count.
bool HaveCommonNumber(std::string const & ref1, std::string const & ref2);

/// \returns |ref| without the networks the map writes before a number: "ES:A-road/A-62;e-road/E 80" is "A-62;E 80".
std::string PlainNumbers(std::string const & ref);

/// \returns the refs of the roads within |radiusM| of |pt|, each once, separated by ';'.
std::string NumbersWithin(std::vector<NumberedRoad> const & roads, m2::PointD const & pt, double radiusM);
}  // namespace road_speed_limit
