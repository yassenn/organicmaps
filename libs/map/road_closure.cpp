#include "map/road_closure.hpp"

#include "routing_common/car_model.hpp"

#include "indexer/data_source.hpp"
#include "indexer/feature.hpp"
#include "indexer/feature_data.hpp"
#include "indexer/ftypes_matcher.hpp"
#include "indexer/scales.hpp"

#include "geometry/mercator.hpp"
#include "geometry/parametrized_segment.hpp"

#include "base/exception.hpp"
#include "base/logging.hpp"

#include <algorithm>
#include <cmath>
#include <limits>
#include <map>
#include <queue>
#include <set>
#include <tuple>

namespace road_closure
{
namespace
{
// Positions of closures are a few metres off the road.
double constexpr kSnapRadiusM = 40.0;
// Roads that meet share a point, but for the rounding of coordinates in each map.
double constexpr kSamePointM = 1.0;
// The two carriageways of a road are not farther apart, where it matters.
double constexpr kCarriagewaysM = 60.0;
// No road between two places is longer than this, or it is not the closed one.
double constexpr kMaxDetour = 3.0;
double constexpr kDetourSlackM = 1000.0;
// Against broken data: a long closed motorway has a few hundred joints.
size_t constexpr kMaxJoints = 3000;

struct Place
{
  size_t m_segmentIdx = 0;
  double m_distanceM = std::numeric_limits<double>::max();
  m2::PointD m_point;
};

Place Project(Road const & road, m2::PointD const & pt)
{
  Place best;
  for (size_t i = 1; i < road.m_points.size(); ++i)
  {
    m2::ParametrizedSegment<m2::PointD> const segment(road.m_points[i - 1], road.m_points[i]);
    auto const closest = segment.ClosestPointTo(pt);
    double const distanceM = mercator::DistanceOnEarth(pt, closest);
    if (distanceM < best.m_distanceM)
      best = {i - 1, distanceM, closest};
  }
  return best;
}

class Tracer
{
public:
  Tracer(std::string const & number, RoadsAround const & roadsAround) : m_number(number), m_roadsAround(roadsAround) {}

  void Trace(m2::PointD const & from, m2::PointD const & to, std::set<ClosedSegment> & closed)
  {
    m_nodes.clear();
    m_queue = {};
    m_to = to;
    m_maxLengthM = kMaxDetour * mercator::DistanceOnEarth(from, to) + kDetourSlackM;

    std::map<size_t, Place> goals;
    for (size_t const r : Load(to, kSnapRadiusM))
      if (auto const place = Project(m_roads[r], to); !m_roads[r].m_isRoundabout && place.m_distanceM <= kSnapRadiusM)
        goals.emplace(r, place);
    if (goals.empty())
      return;

    // The road is entered inside a segment: that segment is closed as a whole.
    double bestM = m_maxLengthM;
    std::vector<ClosedSegment> best;
    for (size_t const r : Load(from, kSnapRadiusM))
    {
      auto const & road = m_roads[r];
      auto const place = Project(road, from);
      if (road.m_isRoundabout || place.m_distanceM > kSnapRadiusM)
        continue;
      auto const s = place.m_segmentIdx;
      if (auto const goal = goals.find(r); goal != goals.end() && goal->second.m_segmentIdx == s)
      {
        // Both ends within one segment.
        double const start = mercator::DistanceOnEarth(road.m_points[s], place.m_point);
        double const finish = mercator::DistanceOnEarth(road.m_points[s], goal->second.m_point);
        double const lengthM = place.m_distanceM + goal->second.m_distanceM + std::abs(finish - start);
        if ((finish >= start || !road.m_isOneWay) && lengthM < bestM)
        {
          bestM = lengthM;
          best = {{road.m_id, static_cast<uint16_t>(s)}};
        }
      }
      Push({r, s + 1}, place.m_distanceM + mercator::DistanceOnEarth(place.m_point, road.m_points[s + 1]), kNoNode, s);
      if (!road.m_isOneWay)
        Push({r, s}, place.m_distanceM + mercator::DistanceOnEarth(place.m_point, road.m_points[s]), kNoNode, s);
    }

    Node last = kNoNode;
    bool found = false;
    while (!m_queue.empty())
    {
      auto const [estimateM, lengthM, node] = m_queue.top();
      m_queue.pop();
      if (estimateM >= bestM)
        break;
      auto & info = m_nodes[node];
      if (info.m_isDone)
        continue;
      info.m_isDone = true;

      // Only on, never back over the segment he came by.
      auto const [r, v] = node;
      if (auto const goal = goals.find(r); goal != goals.end())
      {
        auto const & place = goal->second;
        auto const & road = m_roads[r];
        bool const isForward = v == place.m_segmentIdx;
        if (isForward || (v == place.m_segmentIdx + 1 && !road.m_isOneWay))
        {
          double const m = lengthM + place.m_distanceM + mercator::DistanceOnEarth(road.m_points[v], place.m_point);
          if (m < bestM)
          {
            bestM = m;
            last = node;
            found = true;
          }
        }
      }
      if (!Expand(node, lengthM))
        return;
    }

    if (found)
    {
      best.clear();
      best.emplace_back(m_roads[last.first].m_id, static_cast<uint16_t>(goals.at(last.first).m_segmentIdx));
      for (Node node = last;;)
      {
        auto const & info = m_nodes.at(node);
        if (info.m_segmentIdx != kNoSegment && !m_roads[node.first].m_isRoundabout)
          best.emplace_back(m_roads[node.first].m_id, static_cast<uint16_t>(info.m_segmentIdx));
        if (info.m_from == kNoNode)
          break;
        node = info.m_from;
      }
    }
    if (TurnsRound(best))
      return;
    for (auto const & segment : best)
      Close(segment, closed);
  }

private:
  using Node = std::pair<size_t, size_t>;  // A road and one of its points.
  static size_t constexpr kNoSegment = std::numeric_limits<size_t>::max();
  static Node constexpr kNoNode{kNoSegment, kNoSegment};

  struct NodeInfo
  {
    double m_lengthM = std::numeric_limits<double>::max();
    Node m_from = kNoNode;             // None where the closure begins.
    size_t m_segmentIdx = kNoSegment;  // The segment of the node's road that leads here, if one does.
    bool m_isDone = false;
  };

  // The roads around |pt| that can be the closed one or belong to its way.
  std::vector<size_t> Load(m2::PointD const & pt, double radiusM)
  {
    std::vector<size_t> res;
    for (auto & road : m_roadsAround(pt, radiusM))
    {
      if (road.m_points.size() < 2 ||
          (!road.m_isRoundabout && !road_speed_limit::HaveCommonNumber(road.m_ref, m_number)))
      {
        continue;
      }
      auto const [it, isNew] = m_indices.emplace(road.m_id, m_roads.size());
      if (isNew)
        m_roads.push_back(std::move(road));
      res.push_back(it->second);
    }
    return res;
  }

  void Push(Node const & node, double lengthM, Node const & from, size_t segmentIdx)
  {
    auto & info = m_nodes[node];
    if (info.m_isDone || lengthM >= info.m_lengthM)
      return;
    double const estimateM = lengthM + mercator::DistanceOnEarth(m_roads[node.first].m_points[node.second], m_to);
    if (estimateM > m_maxLengthM)
      return;
    info.m_lengthM = lengthM;
    info.m_from = from;
    info.m_segmentIdx = segmentIdx;
    m_queue.emplace(estimateM, lengthM, node);
  }

  bool Expand(Node const & node, double lengthM)
  {
    auto const [r, v] = node;
    auto const lengthTo = [&](size_t next)
    { return lengthM + mercator::DistanceOnEarth(m_roads[r].m_points[v], m_roads[r].m_points[next]); };
    if (v + 1 < m_roads[r].m_points.size())
      Push({r, v + 1}, lengthTo(v + 1), node, v);
    if (v > 0 && !m_roads[r].m_isOneWay)
      Push({r, v - 1}, lengthTo(v - 1), node, v - 1);

    // A road goes on where it ends; a roundabout is left anywhere.
    if (!m_roads[r].m_isRoundabout && v != 0 && v + 1 != m_roads[r].m_points.size())
      return true;
    if (++m_joints > kMaxJoints)
      return false;
    auto const pt = m_roads[r].m_points[v];
    for (size_t const other : Load(pt, kSamePointM))
      for (size_t i = 0; i < m_roads[other].m_points.size(); ++i)
        if (Node{other, i} != node && IsSamePoint(m_roads[other].m_points[i], pt))
          Push({other, i}, lengthM, node, kNoSegment);
    return true;
  }

  // The way comes back on the other carriageway: the end was found beside that one only, so part of it is open.
  bool TurnsRound(std::vector<ClosedSegment> const & way) const
  {
    struct Part
    {
      m2::PointD m_a, m_b;
    };
    std::vector<Part> parts;
    for (auto const & [id, s] : way)
      if (auto const & road = m_roads[m_indices.at(id)]; road.m_isOneWay)
        parts.push_back({road.m_points[s], road.m_points[s + 1]});

    for (size_t i = 0; i < parts.size(); ++i)
    {
      auto const middle = (parts[i].m_a + parts[i].m_b) / 2.0;
      auto const course = parts[i].m_b - parts[i].m_a;
      for (size_t j = 0; j < parts.size(); ++j)
      {
        auto const other = parts[j].m_b - parts[j].m_a;
        // More than 150 degrees apart, and side by side.
        if (m2::DotProduct(course, other) >= -0.866 * course.Length() * other.Length())
          continue;
        m2::ParametrizedSegment<m2::PointD> const segment(parts[j].m_a, parts[j].m_b);
        if (mercator::DistanceOnEarth(middle, segment.ClosestPointTo(middle)) < kCarriagewaysM)
          return true;
      }
    }
    return false;
  }

  static bool IsSamePoint(m2::PointD const & a, m2::PointD const & b)
  {
    return a.EqualDxDy(b, 1e-4) && mercator::DistanceOnEarth(a, b) <= kSamePointM;
  }

  // A road on the border of two maps is in both of them: the router must find neither copy open.
  void Close(ClosedSegment const & segment, std::set<ClosedSegment> & closed) const
  {
    auto const & [id, s] = segment;
    auto const & points = m_roads[m_indices.at(id)].m_points;
    for (auto const & road : m_roads)
    {
      if (road.m_isRoundabout)
        continue;
      for (size_t i = 1; i < road.m_points.size(); ++i)
      {
        auto const & a = road.m_points[i - 1];
        auto const & b = road.m_points[i];
        if ((IsSamePoint(a, points[s]) && IsSamePoint(b, points[s + 1])) ||
            (!road.m_isOneWay && IsSamePoint(a, points[s + 1]) && IsSamePoint(b, points[s])))
        {
          closed.emplace(road.m_id, static_cast<uint16_t>(i - 1));
        }
      }
    }
  }

  std::string const & m_number;
  RoadsAround const & m_roadsAround;
  std::vector<Road> m_roads;
  std::map<FeatureID, size_t> m_indices;
  size_t m_joints = 0;

  m2::PointD m_to;
  double m_maxLengthM = 0.0;
  std::map<Node, NodeInfo> m_nodes;
  using Step = std::tuple<double /* estimateM */, double /* lengthM */, Node>;
  std::priority_queue<Step, std::vector<Step>, std::greater<>> m_queue;
};
}  // namespace

bool Closure::operator<(Closure const & rhs) const
{
  auto const tie = [](Closure const & c)
  { return std::tie(c.m_from.m_lat, c.m_from.m_lon, c.m_to.m_lat, c.m_to.m_lon, c.m_road, c.m_isBothWays); };
  return tie(*this) < tie(rhs);
}

std::vector<ClosedSegment> FindClosedSegments(Closure const & closure, RoadsAround const & roadsAround)
{
  if (!closure.IsStretch() || closure.m_road.empty())
    return {};
  auto const from = mercator::FromLatLon(closure.m_from);
  auto const to = mercator::FromLatLon(closure.m_to);

  Tracer tracer(closure.m_road, roadsAround);
  std::set<ClosedSegment> closed;
  tracer.Trace(from, to, closed);
  if (closure.m_isBothWays)
    tracer.Trace(to, from, closed);
  return {closed.begin(), closed.end()};
}

RoadsAround MakeReader(DataSource const & dataSource)
{
  return [&dataSource](m2::PointD const & pt, double radiusM)
  {
    auto const & carModel = routing::CarModel::AllLimitsInstance();
    auto const & isRoundabout = ftypes::IsRoundAboutChecker::Instance();
    std::vector<Road> roads;
    dataSource.ForEachInRect([&](FeatureType & ft)
    {
      if (ft.GetGeomType() != feature::GeomType::Line)
        return;
      feature::TypesHolder const types(ft);
      if (!carModel.IsRoad(types))
        return;
      Road road;
      road.m_id = ft.GetID();
      road.m_ref = road_speed_limit::PlainNumbers(ft.GetRef());
      road.m_isRoundabout = isRoundabout(types);
      road.m_isOneWay = road.m_isRoundabout || carModel.IsOneWay(types);
      ft.ParseGeometry(FeatureType::BEST_GEOMETRY);
      road.m_points.reserve(ft.GetPointsCount());
      for (size_t i = 0; i < ft.GetPointsCount(); ++i)
        road.m_points.push_back(ft.GetPoint(i));
      roads.push_back(std::move(road));
    }, mercator::RectByCenterXYAndSizeInMeters(pt, radiusM), scales::GetUpperScale());
    return roads;
  };
}

std::vector<ClosedSegment> Finder::Read(Closure const & closure) const
{
  auto segments = FindClosedSegments(closure, m_roadsAround);
  if (!segments.empty())
    return segments;

  auto const closeAt = [&](ms::LatLon const & ll)
  {
    auto const pt = mercator::FromLatLon(ll);
    auto const around = m_roadsAround(pt, kSnapRadiusM);
    std::vector<road_speed_limit::Road> const roads(around.begin(), around.end());
    if (auto const match = road_speed_limit::PickNearestRoad(roads, pt, -1.0 /* bearingDeg */, kSnapRadiusM))
      segments.emplace_back(around[match->m_index].m_id, static_cast<uint16_t>(match->m_segmentIdx));
  };
  closeAt(closure.m_from);
  if (closure.IsStretch())
    closeAt(closure.m_to);
  return segments;
}

std::vector<ClosedSegment> Finder::Find(std::vector<Closure> const & closures, uint64_t mapsGeneration)
{
  std::map<Closure, std::vector<ClosedSegment>> known;
  {
    std::lock_guard lock(m_mutex);
    if (m_mapsGeneration == mapsGeneration)
      known = m_found;
  }

  // Closures that are over are forgotten.
  std::map<Closure, std::vector<ClosedSegment>> found;
  std::vector<ClosedSegment> res;
  for (auto const & closure : closures)
  {
    auto it = known.find(closure);
    if (it == known.end())
    {
      try
      {
        it = known.emplace(closure, Read(closure)).first;
      }
      catch (RootException const & e)
      {
        LOG(LWARNING, ("Can't read the roads of a closure:", e.Msg()));
        continue;  // Not remembered: the next call tries again.
      }
    }
    found.insert(*it);
    res.insert(res.end(), it->second.begin(), it->second.end());
  }

  std::lock_guard lock(m_mutex);
  m_found = std::move(found);
  m_mapsGeneration = mapsGeneration;
  return res;
}
}  // namespace road_closure
