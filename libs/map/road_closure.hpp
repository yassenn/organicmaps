#pragma once

#include "map/road_speed_limit.hpp"

#include "indexer/feature_decl.hpp"

#include "geometry/latlon.hpp"
#include "geometry/point2d.hpp"

#include <cstdint>
#include <functional>
#include <map>
#include <mutex>
#include <string>
#include <utility>
#include <vector>

class DataSource;

// Finds the segments of a closed stretch of road from its two ends and the number of the road.
namespace road_closure
{
struct Closure
{
  ms::LatLon m_from;
  ms::LatLon m_to;  // Same as |m_from| for a closed place.
  std::string m_road;
  // Closed for both directions; otherwise only for who drives from |m_from| to |m_to|.
  bool m_isBothWays = false;

  bool IsStretch() const { return m_from.m_lat != m_to.m_lat || m_from.m_lon != m_to.m_lon; }
  bool operator<(Closure const & rhs) const;
};

struct Road : road_speed_limit::Road
{
  FeatureID m_id;
  std::string m_ref;
  bool m_isOneWay = false;
  bool m_isRoundabout = false;
};

/// \returns the car roads within a distance in metres of a point, at least.
using RoadsAround = std::function<std::vector<Road>(m2::PointD const & pt, double radiusM)>;

using ClosedSegment = std::pair<FeatureID, uint16_t /* segment */>;

/// Follows the road numbered |closure.m_road| in the map from one end to the other, the way traffic goes: on a dual
/// carriageway that is the closed one only. Roundabouts on the way are passed but not closed, for the roads that
/// cross there, and so are no roads with another number or none.
/// \returns the segments to close, sorted; none when the road cannot be followed all the way.
std::vector<ClosedSegment> FindClosedSegments(Closure const & closure, RoadsAround const & roadsAround);

/// Reads roads from the maps of |dataSource|. Any thread. Throws when a map cannot be read.
RoadsAround MakeReader(DataSource const & dataSource);

/// The segments to close for all closures. The same closures come back every minute while a route is planned or
/// followed: each is read from the maps once, until the set of maps changes. Any thread.
class Finder
{
public:
  explicit Finder(RoadsAround && roadsAround) : m_roadsAround(std::move(roadsAround)) {}

  /// A stretch that cannot be followed on the map is closed at its two ends, and a place where it is: at the
  /// nearest road.
  /// \param mapsGeneration another number whenever a map was added or removed.
  std::vector<ClosedSegment> Find(std::vector<Closure> const & closures, uint64_t mapsGeneration);

private:
  std::vector<ClosedSegment> Read(Closure const & closure) const;

  RoadsAround const m_roadsAround;
  std::mutex m_mutex;  // Not held while the maps are read: the UI thread must not wait for that.
  std::map<Closure, std::vector<ClosedSegment>> m_found;
  uint64_t m_mapsGeneration = 0;
};
}  // namespace road_closure
