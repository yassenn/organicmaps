#pragma once

#include "routing/segment.hpp"

#include "indexer/ftypes_matcher.hpp"
#include "indexer/mwm_set.hpp"

#include "geometry/latlon.hpp"
#include "geometry/point2d.hpp"

#include "routing_common/num_mwm_id.hpp"

#include <cstddef>
#include <functional>
#include <memory>
#include <utility>
#include <vector>

class DataSource;
class FeaturesLoaderGuard;

/// The part of the route the car is on, to estimate its position while there is no GPS.
namespace route_ahead
{
struct Point
{
  ms::LatLon m_point;
  /// The road from here to the next point is in a tunnel.
  bool m_isTunnel = false;
};

/// \param segDistancesM from the beginning of the route to the end of each of its segments.
/// \param current is the segment the car is on, \param currentM is its distance from the beginning.
/// \param end is the segment after the last one to return.
/// \returns the route from |behindM| behind the car to the end of the segment |aheadM| ahead of it, less at the ends of
/// the route.
std::vector<Point> Collect(std::vector<m2::PointD> const & points, std::vector<double> const & segDistancesM,
                           size_t end, size_t current, double currentM, double behindM, double aheadM,
                           std::function<bool(size_t)> const & isTunnel);

/// \param segDistancesM, |end| and |currentM| are as in Collect().
/// \returns the segments [first, second) of the next |lengthM| of the route for the router to avoid. They begin |gapM|
/// ahead of the car, which needs room to turn off. Empty at the end of the route.
std::pair<size_t, size_t> SegmentsToAvoid(std::vector<double> const & segDistancesM, size_t end, double currentM,
                                          double gapM, double lengthM);

/// Tells the tunnels of a route by the types of its roads. For segments in the order of the route.
class TunnelReader
{
public:
  using MwmIdGetter = std::function<MwmSet::MwmId(routing::NumMwmId)>;

  TunnelReader(DataSource const & dataSource, MwmIdGetter mwmIdGetter);
  ~TunnelReader();

  bool IsTunnel(routing::Segment const & segment);

private:
  DataSource const & m_dataSource;
  MwmIdGetter const m_mwmIdGetter;
  ftypes::IsTunnelChecker const m_isTunnel;

  std::unique_ptr<FeaturesLoaderGuard> m_features;
  routing::NumMwmId m_numMwmId = routing::kFakeNumMwmId;
  uint32_t m_roadId = 0;
  bool m_isRoadRead = false;
  bool m_isRoadInTunnel = false;
};
}  // namespace route_ahead
