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
// The closed carriageway can be the farther one of a wide road.
double constexpr kWideSnapRadiusM = 80.0;
// A segment that is closed for less than this, the precision of positions, is left open: a side road can begin where
// the closure does.
double constexpr kMinClosedM = 15.0;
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

  // Returns the closed segments from |from| to |to|, none when there is no way.
  ClosedSegments Trace(m2::PointD const & from, m2::PointD const & to, double snapRadiusM)
  {
    m_joints = 0;
    m_nodes.clear();
    m_queue = {};
    m_to = to;
    m_maxLengthM = kMaxDetour * mercator::DistanceOnEarth(from, to) + kDetourSlackM;

    std::map<size_t, Place> goals;
    for (size_t const r : Load(to, snapRadiusM))
      if (auto const place = Project(m_roads[r], to); !m_roads[r].m_isRoundabout && place.m_distanceM <= snapRadiusM)
        goals.emplace(r, place);
    if (goals.empty())
      return {};

    double bestM = m_maxLengthM;
    std::vector<Part> best;
    for (size_t const r : Load(from, snapRadiusM))
    {
      auto const & road = m_roads[r];
      auto const place = Project(road, from);
      if (road.m_isRoundabout || place.m_distanceM > snapRadiusM)
        continue;
      auto const s = place.m_segmentIdx;
      if (auto const goal = goals.find(r); goal != goals.end() && goal->second.m_segmentIdx == s)
      {
        // Both ends within one segment.
        double const start = mercator::DistanceOnEarth(road.m_points[s], place.m_point);
        double const finish = mercator::DistanceOnEarth(road.m_points[s], goal->second.m_point);
        double const closedM = std::fabs(finish - start);
        double const lengthM = place.m_distanceM + goal->second.m_distanceM + closedM;
        if ((finish >= start || !road.m_isOneWay) && lengthM < bestM)
        {
          bestM = lengthM;
          best = {{r, s, finish >= start, closedM}};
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
        return {};
    }

    if (found)
    {
      best.clear();
      auto const & goal = goals.at(last.first);
      auto const & lastPoint = m_roads[last.first].m_points[last.second];
      best.push_back({last.first, goal.m_segmentIdx, last.second == goal.m_segmentIdx,
                      mercator::DistanceOnEarth(lastPoint, goal.m_point)});
      for (Node node = last; node != kNoNode;)
      {
        auto const [r, v] = node;
        auto const & info = m_nodes.at(node);
        if (info.m_segmentIdx != kNoSegment && !m_roads[r].m_isRoundabout)
        {
          // The closure begins inside its first segment.
          auto const & points = m_roads[r].m_points;
          auto const s = info.m_segmentIdx;
          double const closedM = info.m_from == kNoNode
                                   ? mercator::DistanceOnEarth(Project(m_roads[r], from).m_point, points[v])
                                   : mercator::DistanceOnEarth(points[s], points[s + 1]);
          best.push_back({r, s, v == s + 1, closedM});
        }
        node = info.m_from;
      }
      // From the end to the beginning now.
      if (best.size() > 1 && best.front().m_closedM < kMinClosedM)
        best.erase(best.begin());
      if (best.size() > 1 && best.back().m_closedM < kMinClosedM)
        best.pop_back();
    }

    ClosedSegments closed;
    if (!TurnsRound(best))
      for (auto const & part : best)
        Close(part, closed);
    return closed;
  }

private:
  using Node = std::pair<size_t, size_t>;  // A road and one of its points.
  static size_t constexpr kNoSegment = std::numeric_limits<size_t>::max();
  static Node constexpr kNoNode{kNoSegment, kNoSegment};

  // A segment of the way.
  struct Part
  {
    size_t m_road;
    size_t m_segmentIdx;
    bool m_isForward;
    double m_closedM;
  };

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
  bool TurnsRound(std::vector<Part> const & way) const
  {
    std::vector<std::pair<m2::PointD, m2::PointD>> parts;
    for (auto const & part : way)
      if (auto const & road = m_roads[part.m_road]; road.m_isOneWay)
        parts.emplace_back(road.m_points[part.m_segmentIdx], road.m_points[part.m_segmentIdx + 1]);

    for (size_t i = 0; i < parts.size(); ++i)
    {
      auto const middle = (parts[i].first + parts[i].second) / 2.0;
      auto const course = parts[i].second - parts[i].first;
      for (size_t j = 0; j < parts.size(); ++j)
      {
        auto const other = parts[j].second - parts[j].first;
        // More than 150 degrees apart, and side by side.
        if (m2::DotProduct(course, other) >= -0.866 * course.Length() * other.Length())
          continue;
        m2::ParametrizedSegment<m2::PointD> const segment(parts[j].first, parts[j].second);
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
  void Close(Part const & part, ClosedSegments & closed) const
  {
    auto const & points = m_roads[part.m_road].m_points;
    auto const & from = points[part.m_segmentIdx];
    auto const & to = points[part.m_segmentIdx + 1];
    closed.insert({m_roads[part.m_road].m_id, static_cast<uint16_t>(part.m_segmentIdx), part.m_isForward});
    for (auto const & road : m_roads)
    {
      if (road.m_isRoundabout)
        continue;
      for (size_t i = 1; i < road.m_points.size(); ++i)
      {
        auto const & a = road.m_points[i - 1];
        auto const & b = road.m_points[i];
        bool const isSame = IsSamePoint(a, from) && IsSamePoint(b, to);
        if (isSame || (IsSamePoint(a, to) && IsSamePoint(b, from)))
          closed.insert({road.m_id, static_cast<uint16_t>(i - 1), part.m_isForward == isSame});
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
  { return std::tie(c.m_from.m_lat, c.m_from.m_lon, c.m_to.m_lat, c.m_to.m_lon, c.m_road, c.m_direction); };
  return tie(*this) < tie(rhs);
}

namespace
{
// Closes the road at |pt|: the one with the number if it is there, else the nearest. |course| is the direction that
// is closed, zero when that is unknown or both are.
void CloseAt(m2::PointD const & pt, m2::PointD const & course, Closure const & closure, RoadsAround const & roadsAround,
             ClosedSegments & closed)
{
  std::vector<Road> roads;
  std::vector<Road> numbered;
  for (auto & road : roadsAround(pt, kSnapRadiusM))
  {
    if (road.m_points.size() < 2 || Project(road, pt).m_distanceM > kSnapRadiusM)
      continue;
    if (!road.m_isRoundabout && road_speed_limit::HaveCommonNumber(road.m_ref, closure.m_road))
      numbered.push_back(road);
    roads.push_back(std::move(road));
  }
  if (!numbered.empty())
    roads = std::move(numbered);
  else if (!closure.m_road.empty())
  {
    // The number may be missing in the map, but it is no road with another one.
    std::erase_if(roads, [](Road const & road)
    { return road.m_isRoundabout || road_speed_limit::HaveCommonNumber(road.m_ref, road.m_ref); });
  }

  auto const courseOf = [](Road const & road, size_t s) { return road.m_points[s + 1] - road.m_points[s]; };
  // 1: along |course|, -1: against it, 0: hard to tell, as |course| is the straight line between the ends.
  auto const compare = [](m2::PointD const & course, m2::PointD const & roadCourse)
  {
    double const along = m2::DotProduct(course, roadCourse);
    double const clearly = 0.5 * course.Length() * roadCourse.Length();  // within 60 degrees
    return along > clearly ? 1 : along < -clearly ? -1 : 0;
  };
  // The nearest road, but no one-way road that may go another way than |course|.
  auto const closeNearest = [&](m2::PointD const & course)
  {
    bool const isAnyCourse = course.IsAlmostZero();
    Road const * best = nullptr;
    Place bestPlace;
    for (auto const & road : roads)
    {
      auto const place = Project(road, pt);
      if (road.m_isOneWay && !isAnyCourse && compare(course, courseOf(road, place.m_segmentIdx)) <= 0)
        continue;
      if (place.m_distanceM < bestPlace.m_distanceM)
      {
        best = &road;
        bestPlace = place;
      }
    }
    if (!best)
      return best;
    auto const s = bestPlace.m_segmentIdx;
    int const along = isAnyCourse ? 0 : compare(course, courseOf(*best, s));
    for (bool const isForward : {true, false})
      if (along == 0 || isForward == (along > 0))
        closed.insert({best->m_id, static_cast<uint16_t>(s), isForward});
    return best;
  };

  auto const * road = closeNearest(course);
  // A closed place of a dual carriageway.
  if (road && road->m_isOneWay && course.IsAlmostZero() && closure.m_direction == Direction::BothWays)
    closeNearest(courseOf(*road, Project(*road, pt).m_segmentIdx) * -1.0);
}

ClosedSegments TraceWide(m2::PointD const & from, m2::PointD const & to, Closure const & closure,
                         RoadsAround const & roadsAround)
{
  Tracer tracer(closure.m_road, roadsAround);
  auto closed = tracer.Trace(from, to, kSnapRadiusM);
  return closed.empty() ? tracer.Trace(from, to, kWideSnapRadiusM) : closed;
}

// The same road, whichever way it is driven.
bool IsUndivided(ClosedSegments const & there, ClosedSegments const & back)
{
  return there.size() == back.size() && std::all_of(there.begin(), there.end(), [&back](ClosedSegment s)
  {
    s.m_isForward = !s.m_isForward;
    return back.count(s) != 0;
  });
}
}  // namespace

ClosedSegments FindClosedSegments(Closure const & closure, RoadsAround const & roadsAround)
{
  auto const from = mercator::FromLatLon(closure.m_from);
  auto const to = mercator::FromLatLon(closure.m_to);
  m2::PointD const anyCourse(0.0, 0.0);

  ClosedSegments closed;
  if (!closure.IsStretch())
  {
    CloseAt(from, anyCourse, closure, roadsAround, closed);
    return closed;
  }

  if (closure.m_direction == Direction::Unknown)
  {
    closed = TraceWide(from, to, closure, roadsAround);
    auto const back = closed.empty() ? closed : TraceWide(to, from, closure, roadsAround);
    if (!closed.empty() && IsUndivided(closed, back))
    {
      closed.insert(back.begin(), back.end());
      return closed;
    }
    closed.clear();
    CloseAt(from, anyCourse, closure, roadsAround, closed);
    CloseAt(to, anyCourse, closure, roadsAround, closed);
    return closed;
  }

  auto const closeWay = [&](m2::PointD const & a, m2::PointD const & b)
  {
    auto const way = TraceWide(a, b, closure, roadsAround);
    closed.insert(way.begin(), way.end());
    if (!way.empty())
      return;
    auto const course = closure.m_direction == Direction::BothWays ? anyCourse : b - a;
    CloseAt(a, course, closure, roadsAround, closed);
    CloseAt(b, course, closure, roadsAround, closed);
  };
  closeWay(from, to);
  if (closure.m_direction == Direction::BothWays)
    closeWay(to, from);
  return closed;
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

bool Finder::Read(std::vector<Closure> const & closures, uint64_t mapsGeneration, std::chrono::milliseconds budget)
{
  auto const start = std::chrono::steady_clock::now();
  uint64_t asked;
  {
    std::lock_guard lock(m_mutex);
    asked = ++m_asked;
    for (auto const & closure : closures)
      if (auto const it = m_found.find(closure); it != m_found.end())
        it->second.m_lastAsked = asked;
    // Closures that are over are forgotten, but not at once: another caller may still ask for its own.
    std::erase_if(m_found, [asked](auto const & found) { return found.second.m_lastAsked + 10 < asked; });
  }

  bool isFirst = true;
  for (auto const & closure : closures)
  {
    {
      std::lock_guard lock(m_mutex);
      if (auto const it = m_found.find(closure); it != m_found.end())
      {
        auto const & found = it->second;
        if (found.m_failedAt ? std::chrono::steady_clock::now() - *found.m_failedAt < m_retryAfter
                             : found.m_mapsGeneration >= mapsGeneration)
          continue;
      }
    }
    if (!isFirst && std::chrono::steady_clock::now() - start >= budget)
      return false;
    isFirst = false;
    try
    {
      auto segments = FindClosedSegments(closure, m_roadsAround);
      std::lock_guard lock(m_mutex);
      if (auto & found = m_found[closure]; found.m_mapsGeneration <= mapsGeneration)
        found = {std::move(segments), mapsGeneration, asked, {}};
    }
    catch (RootException const & e)
    {
      LOG(LWARNING, ("Can't read the roads of a closure:", e.Msg()));
      // The others have their turn first.
      std::lock_guard lock(m_mutex);
      auto & found = m_found[closure];
      found.m_failedAt = std::chrono::steady_clock::now();
      found.m_lastAsked = asked;
    }
  }
  return true;
}

ClosedSegments Finder::Get(std::vector<Closure> const & closures) const
{
  ClosedSegments res;
  std::lock_guard lock(m_mutex);
  for (auto const & closure : closures)
    if (auto const it = m_found.find(closure); it != m_found.end())
      res.insert(it->second.m_segments.begin(), it->second.m_segments.end());
  return res;
}
}  // namespace road_closure
