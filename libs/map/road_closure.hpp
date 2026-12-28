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
#include <optional>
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
  /// \param retryAfter a closure whose maps could not be read is not tried again before that.
  explicit Finder(RoadsAround && roadsAround, std::chrono::milliseconds retryAfter = std::chrono::seconds(50))
    : m_roadsAround(std::move(roadsAround))
    , m_retryAfter(retryAfter)
  {}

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
    std::optional<std::chrono::steady_clock::time_point> m_failedAt;
  };

  RoadsAround const m_roadsAround;
  std::chrono::milliseconds const m_retryAfter;
  mutable std::mutex m_mutex;  // Not held while the maps are read: the UI thread must not wait for that.
  std::map<Closure, Found> m_found;
  uint64_t m_asked = 0;
};

/// Remembers which |Blocks| the current route was built with. Only a road that was closed since then is a reason to
/// build it again: a route that cannot avoid a closure would else be built again whenever another road is closed.
template <typename Blocks>
class RouteBlocks
{
public:
  /// The blocks change from |before| while a route is being built.
  void OnChangeWhileBuilding(Blocks const & before)
  {
    if (!m_beforeChange)
      m_beforeChange = before;
  }

  /// The building of a route has ended. When that failed the route from before stays.
  /// \returns true when the blocks changed in the meantime: the route has to be looked at.
  bool OnRouteReady(Blocks const & now, bool isBuilt)
  {
    bool const isChanged = m_beforeChange.has_value();
    if (isBuilt)
      m_builtWith = isChanged ? *m_beforeChange : now;
    m_beforeChange.reset();
    return isChanged;
  }

  Blocks const & BuiltWith() const { return m_builtWith; }

private:
  Blocks m_builtWith;
  std::optional<Blocks> m_beforeChange;
};
}  // namespace road_closure
