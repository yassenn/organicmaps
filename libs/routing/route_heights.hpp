#pragma once

#include "routing/segment.hpp"

#include "indexer/mwm_set.hpp"

#include "geometry/point2d.hpp"
#include "geometry/point_with_altitude.hpp"

#include <functional>
#include <map>
#include <optional>
#include <vector>

class DataSource;

namespace routing
{
class Route;

/// Heights along a route and the grade of its road.
class RouteHeights
{
public:
  using Height = std::optional<double>;

  /// Steeper roads for cars do not exist, only errors of the heights.
  static double constexpr kMaxGrade = 0.3;

  RouteHeights() = default;
  /// \param distancesM from the beginning of the route to each of its points, the first one is 0.
  /// \param heights of these points, in meters.
  /// \param isAboveGround for each segment: it is a bridge or a tunnel, and the heights between its ends are those of
  /// the ground below or above the road.
  RouteHeights(std::vector<double> const & distancesM, std::vector<Height> heights,
               std::vector<bool> const & isAboveGround);

  /// \returns one height for each point of the route, or nothing if a part of the route has no heights.
  geometry::Altitudes const & GetAltitudes() const { return m_altitudes; }

  /// \returns the smoothed grade there in the direction of the route: 0.1 climbs 10 m in 100 m. Nothing if it is not
  /// known.
  std::optional<double> GetGrade(double distanceM) const;

private:
  geometry::Altitudes m_altitudes;
  /// At equal steps along the route.
  std::vector<std::optional<float>> m_grades;
  double m_stepM = 0.0;
};

/// A copy of what is needed of a route to read its heights on another thread.
struct RouteRoads
{
  RouteRoads() = default;
  explicit RouteRoads(Route const & route);

  std::vector<m2::PointD> m_points;
  std::vector<double> m_distancesM;
  /// From each point to the next one.
  std::vector<Segment> m_segments;
};

/// Reads the heights of the roads of a route from the maps. It takes a while, so not for the main thread.
/// \param mwmIds of the maps of the route. The heights of a map that is not here are not known.
/// \param isCancelled is checked from time to time.
/// \returns nothing if cancelled.
std::optional<RouteHeights> ReadRouteHeights(DataSource const & dataSource, RouteRoads const & roads,
                                             std::map<NumMwmId, MwmSet::MwmId> const & mwmIds,
                                             std::function<bool()> const & isCancelled);
}  // namespace routing
