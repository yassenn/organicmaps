#pragma once

#include "routing/segment.hpp"

#include "indexer/mwm_set.hpp"

#include "geometry/point2d.hpp"
#include "geometry/point_with_altitude.hpp"

#include <chrono>
#include <functional>
#include <map>
#include <memory>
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

/// Reads the heights of the roads of a route from the maps, part by part.
class RouteHeightsReader
{
public:
  /// \param mwmIds of the maps of the route. The heights of a map that is not here are not known.
  RouteHeightsReader(DataSource const & dataSource, RouteRoads && roads, std::map<NumMwmId, MwmSet::MwmId> && mwmIds);

  /// Goes on for about |duration|. No map stays open after it.
  /// \returns true at the end of the route.
  bool Read(std::chrono::steady_clock::duration duration);
  /// After the end of the reading.
  RouteHeights GetHeights();

private:
  DataSource const & m_dataSource;
  RouteRoads const m_roads;
  std::map<NumMwmId, MwmSet::MwmId> const m_mwmIds;
  std::vector<RouteHeights::Height> m_heights;
  std::vector<bool> m_isAboveGround;
  size_t m_next = 0;
};

/// Reads on the background thread. It is also the thread of the position updates, so they get their turn after every
/// |partDuration|.
/// \param isCancelled is checked before every part.
/// \param onReady is called on the background thread, if not cancelled.
void ReadRouteHeightsInBackground(std::shared_ptr<RouteHeightsReader> reader, std::function<bool()> isCancelled,
                                  std::function<void(RouteHeights &&)> onReady,
                                  std::chrono::steady_clock::duration partDuration = std::chrono::milliseconds(10));
}  // namespace routing
