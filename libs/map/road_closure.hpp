#pragma once

#include "map/road_speed_limit.hpp"

#include "indexer/feature_decl.hpp"

#include "geometry/latlon.hpp"
#include "geometry/point2d.hpp"

#include <chrono>
#include <cstdint>
#include <functional>
#include <map>
#include <mutex>
#include <set>
#include <string>
#include <tuple>
#include <utility>
#include <vector>

class DataSource;

// Finds the segments of a closed stretch of road from its two ends and the number of the road.
namespace road_closure
{
enum class Direction : uint8_t
{
  Unknown,  // One of the two or both.
  OneWay,   // From the first end to the second.
  BothWays,
};

struct Closure
{
  ms::LatLon m_from;
  ms::LatLon m_to;  // Same as |m_from| for a closed place.
  std::string m_road;
  Direction m_direction = Direction::Unknown;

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

struct ClosedSegment
{
  FeatureID m_id;
  uint16_t m_segmentIdx = 0;
  bool m_isForward = true;  // Closed for who drives in the road's point order; else for who drives against it.

  bool operator<(ClosedSegment const & rhs) const
  {
    return std::tie(m_id, m_segmentIdx, m_isForward) < std::tie(rhs.m_id, rhs.m_segmentIdx, rhs.m_isForward);
  }
};
using ClosedSegments = std::set<ClosedSegment>;

/// Follows the road numbered |closure.m_road| in the map from one end to the other, the way traffic goes: on a dual
/// carriageway that is the closed one only. Roundabouts on the way are passed but not closed, for the roads that
/// cross there, and so are no roads with another number or none. Where the road cannot be followed all the way, or it
/// is not known which carriageway is closed, the road is closed at its two ends, and a place where it is.
ClosedSegments FindClosedSegments(Closure const & closure, RoadsAround const & roadsAround);

/// Reads roads from the maps of |dataSource|. Any thread. Throws when a map cannot be read.
RoadsAround MakeReader(DataSource const & dataSource);

/// The segments to close for all closures. The same closures come back every minute while a route is planned or
/// followed: each is read from the maps once, until the set of maps changes. Any thread.
class Finder
{
public:
  explicit Finder(RoadsAround && roadsAround) : m_roadsAround(std::move(roadsAround)) {}

  /// Reads the closures that are not known yet from the maps, in their order, for |budget| and at least one.
  /// \param mapsGeneration a higher number whenever a map was added or removed.
  /// \returns false when there are more to read.
  bool Read(std::vector<Closure> const & closures, uint64_t mapsGeneration, std::chrono::milliseconds budget);

  /// \returns what is known of |closures|. Reads no maps.
  ClosedSegments Get(std::vector<Closure> const & closures) const;

private:
  struct Found
  {
    ClosedSegments m_segments;
    uint64_t m_mapsGeneration = 0;
    uint64_t m_lastAsked = 0;
  };

  RoadsAround const m_roadsAround;
  mutable std::mutex m_mutex;  // Not held while the maps are read: the UI thread must not wait for that.
  std::map<Closure, Found> m_found;
  uint64_t m_asked = 0;
};
}  // namespace road_closure
