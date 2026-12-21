#include "map/road_speed_limit.hpp"

#include "geometry/mercator.hpp"
#include "geometry/parametrized_segment.hpp"

#include <cmath>
#include <numbers>

namespace road_speed_limit
{
namespace
{
// Extra distance for a road whose axis is more than 45 degrees off the travel direction.
double constexpr kCrossingPenaltyM = 15.0;

// Course of a mercator segment, clockwise from north, in [0, 360).
double SegmentCourseDeg(m2::PointD const & a, m2::PointD const & b)
{
  double const deg = std::atan2(b.x - a.x, b.y - a.y) * 180.0 / std::numbers::pi;
  return deg < 0 ? deg + 360.0 : deg;
}

// Smallest angle between two courses, in [0, 180].
double CourseDiffDeg(double a, double b)
{
  double const d = std::fmod(std::fabs(a - b), 360.0);
  return d > 180.0 ? 360.0 - d : d;
}
}  // namespace

std::optional<Match> PickNearestRoad(std::vector<Road> const & roads, m2::PointD const & pt, double bearingDeg,
                                     double maxDistanceM)
{
  bool const knownBearing = bearingDeg >= 0.0;
  std::optional<Match> best;
  double bestScore = 0.0;
  for (size_t i = 0; i < roads.size(); ++i)
  {
    auto const & points = roads[i].m_points;
    for (size_t j = 1; j < points.size(); ++j)
    {
      m2::ParametrizedSegment<m2::PointD> const segment(points[j - 1], points[j]);
      double const distanceM = mercator::DistanceOnEarth(pt, segment.ClosestPointTo(pt));
      if (distanceM > maxDistanceM)
        continue;

      bool forward = true;
      double score = distanceM;
      if (knownBearing && !points[j - 1].EqualDxDy(points[j], 1e-12))
      {
        double const diff = CourseDiffDeg(SegmentCourseDeg(points[j - 1], points[j]), bearingDeg);
        forward = diff <= 90.0;
        if (diff > 45.0 && diff < 135.0)
          score += kCrossingPenaltyM;
      }
      if (!best || score < bestScore)
      {
        best = Match{i, j - 1, forward, distanceM};
        bestScore = score;
      }
    }
  }
  return best;
}
}  // namespace road_speed_limit
