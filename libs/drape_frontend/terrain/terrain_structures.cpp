#include "drape_frontend/terrain/terrain_structures.hpp"

#include "drape_frontend/map_data_provider.hpp"

#include "indexer/classificator.hpp"
#include "indexer/feature.hpp"
#include "indexer/feature_data.hpp"
#include "indexer/feature_decl.hpp"
#include "indexer/scales.hpp"

#include "coding/point_coding.hpp"

#include "geometry/mercator.hpp"

#include "base/assert.hpp"
#include "base/math.hpp"
#include "base/stl_helpers.hpp"

#include <algorithm>
#include <cmath>
#include <map>
#include <optional>
#include <queue>
#include <unordered_map>
#include <unordered_set>
#include <utility>

namespace df
{
namespace
{
using NodeKey = std::pair<double, double>;
using Way = StructureLine::Way;

NodeKey ToKey(m2::PointD const & pt)
{
  return {pt.x, pt.y};
}

bool IsRoadTunnel(StructureLine const & line)
{
  return line.m_isTunnel && line.m_way == Way::Road;
}

double GetLength(std::vector<m2::PointD> const & points)
{
  double length = 0.0;
  for (size_t i = 0; i + 1 < points.size(); ++i)
    length += points[i].Length(points[i + 1]);
  return length;
}

struct Chain
{
  // The lines in the order of the chain, and whether a line goes against it.
  std::vector<std::pair<size_t, bool>> m_lines;
  bool m_isEndSeen = false;
};

/// The heights of tunnels and bridges by the ground at their ends.
class ChainsBuilder
{
public:
  ChainsBuilder(std::vector<StructureLine> const & lines, GroundHeightFn const & groundHeight)
    : m_lines(lines)
    , m_groundHeight(groundHeight)
    , m_isDone(lines.size(), false)
    , m_heights(lines.size())
    , m_chains(lines.size(), 0)
  {
    for (size_t i = 0; i < lines.size(); ++i)
    {
      if (lines[i].m_isOnGround || lines[i].m_points.size() < 2)
      {
        m_isDone[i] = true;
        continue;
      }
      // Tunnels and bridges don't go on into each other.
      m_ends[{lines[i].m_isTunnel, ToKey(lines[i].m_points.front())}].push_back(i);
      m_ends[{lines[i].m_isTunnel, ToKey(lines[i].m_points.back())}].push_back(i);
    }
  }

  void Build()
  {
    // First the chains from the ends that are seen, then what is left: from a fork, or closed.
    for (bool const fromSeenEnds : {true, false})
    {
      for (size_t i = 0; i < m_lines.size(); ++i)
      {
        if (m_isDone[i])
          continue;
        for (bool const isReversed : {false, true})
        {
          if (m_isDone[i])
            break;
          m2::PointD const & start = isReversed ? m_lines[i].m_points.back() : m_lines[i].m_points.front();
          if (fromSeenEnds && GetLinesCount(i, start) != 1)
            continue;
          AddChain(i, isReversed, fromSeenEnds);
        }
      }
    }
  }

  /// For every point of a line, empty for a line on the ground.
  std::vector<float> const & GetHeights(size_t line) const { return m_heights[line]; }
  /// The lines of one tunnel or bridge have the same number.
  size_t GetChain(size_t line) const { return m_chains[line]; }
  size_t GetChainsCount() const { return m_chainsCount; }

private:
  size_t GetLinesCount(size_t line, m2::PointD const & pt) const
  {
    auto const it = m_ends.find({m_lines[line].m_isTunnel, ToKey(pt)});
    ASSERT(it != m_ends.end(), ());
    return it->second.size();
  }

  void AddChain(size_t line, bool isReversed, bool isStartSeen)
  {
    Chain chain;
    double length = 0.0;
    m2::PointD const start = isReversed ? m_lines[line].m_points.back() : m_lines[line].m_points.front();
    m2::PointD end = start;
    while (true)
    {
      m_isDone[line] = true;
      chain.m_lines.emplace_back(line, isReversed);
      length += GetLength(m_lines[line].m_points);
      end = isReversed ? m_lines[line].m_points.front() : m_lines[line].m_points.back();

      auto const & next = m_ends.find({m_lines[line].m_isTunnel, ToKey(end)})->second;
      if (next.size() == 1)
      {
        chain.m_isEndSeen = true;
        break;
      }
      // A fork ends the chain.
      if (next.size() != 2)
        break;
      size_t const other = next[0] == line ? next[1] : next[0];
      if (m_isDone[other])
        break;
      line = other;
      isReversed = ToKey(m_lines[line].m_points.front()) != ToKey(end);
    }

    double startHeight = isStartSeen ? m_groundHeight(start) : 0.0;
    double endHeight = chain.m_isEndSeen ? m_groundHeight(end) : startHeight;
    if (!isStartSeen)
      startHeight = chain.m_isEndSeen ? endHeight : m_groundHeight(start);
    if (!isStartSeen && !chain.m_isEndSeen)
      endHeight = startHeight;

    double passed = 0.0;
    for (auto const & [index, isAgainst] : chain.m_lines)
    {
      auto const & points = m_lines[index].m_points;
      auto & heights = m_heights[index];
      heights.resize(points.size());
      m_chains[index] = m_chainsCount;
      size_t const count = points.size();
      for (size_t k = 0; k < count; ++k)
      {
        size_t const i = isAgainst ? count - 1 - k : k;
        if (k > 0)
          passed += points[i].Length(points[isAgainst ? i + 1 : i - 1]);
        double const share = length > 0.0 ? passed / length : 0.0;
        heights[i] = static_cast<float>(startHeight + (endHeight - startHeight) * share);
      }
    }
    ++m_chainsCount;
  }

  std::vector<StructureLine> const & m_lines;
  GroundHeightFn const & m_groundHeight;
  std::vector<bool> m_isDone;
  std::map<std::pair<bool, NodeKey>, std::vector<size_t>> m_ends;
  std::vector<std::vector<float>> m_heights;
  std::vector<size_t> m_chains;
  size_t m_chainsCount = 0;
};

// How steep the ramps are, at least and at most: metres by metre, before the ends are rounded, which makes the
// middle half as steep again.
double constexpr kMinGrade = 0.05;
double constexpr kMaxGrade = 0.1;
double constexpr kPathGrade = 0.3;
double constexpr kRailGrade = 0.025;
// Metres to both sides of a crossing at the full height: the road that is crossed has its width.
double constexpr kLevelHalfLength = 12.0;
// The points along a ramp are at most so far from each other, in metres.
double constexpr kRampStep = 12.0;
// A smaller move than this, in metres, is not seen.
double constexpr kMinMove = 0.5;
// Metres of a road without junctions that are enough for a ramp, and not enough.
double constexpr kEnoughRun = 100.0;
double constexpr kShortRun = 60.0;
// How far from a crossing, in metres, its ramps may go.
double constexpr kReach = 300.0;
// The bridges of the two directions of a road are moved together: crossings within so many metres.
double constexpr kSameCrossing = 60.0;
// Metres of a side of the squares that the lines are looked up by.
double constexpr kLinesSquare = 150.0;
// Lines on the ground so near, in metres, to a moved one keep their own height.
double constexpr kNeighbourDistance = 40.0;
// A branch that leaves a road by less than this angle is a lane of it, not a junction.
double const kMaxLaneAngleCos = std::cos(math::DegToRad(35.0));

struct Crossing
{
  size_t m_line[2] = {};
  // The segment, and the share of it.
  size_t m_segment[2] = {};
  double m_share[2] = {};
  m2::PointD m_point;
};

struct NodeKeyHash
{
  size_t operator()(NodeKey const & key) const
  {
    std::hash<double> const hash;
    return hash(key.first) * 31 + hash(key.second);
  }
};

/// Which squares of the plane something is in: a city has thousands of lines, and each has to do with a few.
class Squares
{
public:
  using Key = uint64_t;

  Squares() = default;
  explicit Squares(double side) : m_side(side) {}

  template <typename Fn>
  void ForEach(m2::RectD const & rect, Fn && fn) const
  {
    auto const toIndex = [this](double v) { return static_cast<int32_t>(std::floor(v / m_side)); };
    int32_t const maxX = toIndex(rect.maxX());
    int32_t const maxY = toIndex(rect.maxY());
    for (int32_t x = toIndex(rect.minX()); x <= maxX; ++x)
      for (int32_t y = toIndex(rect.minY()); y <= maxY; ++y)
        fn((static_cast<Key>(static_cast<uint32_t>(x)) << 32) | static_cast<uint32_t>(y));
  }

  void Add(m2::RectD const & rect)
  {
    ForEach(rect, [this](Key key) { m_taken.insert(key); });
  }

  bool IsTaken(m2::RectD const & rect) const
  {
    bool isTaken = false;
    ForEach(rect, [&](Key key) { isTaken = isTaken || m_taken.contains(key); });
    return isTaken;
  }

private:
  double m_side = 1.0;
  std::unordered_set<Key> m_taken;
};

/// Moves the lines that cross to different levels.
class LevelsBuilder
{
public:
  LevelsBuilder(std::vector<StructureLine> const & lines, ChainsBuilder const & chains,
                GroundHeightFn const & groundHeight)
    : m_lines(lines)
    , m_chains(chains)
    , m_groundHeight(groundHeight)
    , m_isActive(lines.size(), false)
  {
    m_rects.reserve(lines.size());
    for (auto const & line : lines)
    {
      m2::RectD rect;
      for (auto const & pt : line.m_points)
        rect.Add(pt);
      m_rects.push_back(rect);
    }
  }

  std::vector<TerrainStructure> Build()
  {
    // Everything is within a few kilometres.
    for (auto const & line : m_lines)
    {
      if (!line.m_points.empty())
      {
        double const cosLat = std::cos(math::DegToRad(mercator::YToLat(line.m_points.front().y)));
        m_metres = std::max(cosLat, 0.05) / mercator::Bounds::kDegreesInMeter;
        break;
      }
    }

    FindCrossings();
    auto const depths = GetTunnelsDepths();
    std::vector<m2::RectD> areas;
    for (size_t i = 0; i < m_lines.size(); ++i)
      if (m_lines[i].m_isTunnel && IsStructure(i) && depths[m_chains.GetChain(i)] > 0.0)
        areas.push_back(m_rects[i]);
    for (auto const & c : m_crossings)
      areas.emplace_back(c.m_point, c.m_point);
    if (!areas.empty())
    {
      BuildGraph(areas);
      LowerTunnels(depths);
      MoveAtBridges();
    }
    return GetResult();
  }

private:
  struct Node
  {
    m2::PointD m_point;
    // The lines through it, and which point of the line it is.
    std::vector<std::pair<uint32_t, uint32_t>> m_places;
    // Metres up and down.
    double m_moves[2] = {};
  };

  struct Source
  {
    double m_move = 0.0;
    double m_grade = 0.0;
    size_t m_node = 0;
    bool operator<(Source const & rhs) const { return m_move < rhs.m_move; }
  };
  using Sources = std::priority_queue<Source>;

  bool IsStructure(size_t line) const { return !m_chains.GetHeights(line).empty(); }

  int GetLevel(size_t line) const
  {
    auto const & l = m_lines[line];
    if (l.m_isOnGround || l.m_layer != 0)
      return l.m_layer;
    return l.m_isTunnel ? -1 : 1;
  }

  double GetHeight(size_t line, size_t segment, double share) const
  {
    auto const & points = m_lines[line].m_points;
    auto const & heights = m_chains.GetHeights(line);
    if (heights.empty())
      return m_groundHeight(points[segment] + (points[segment + 1] - points[segment]) * share);
    return std::lerp(static_cast<double>(heights[segment]), static_cast<double>(heights[segment + 1]), share);
  }

  void FindCrossings()
  {
    // The squares of the parts of the structures, then what else is in them.
    Squares const squares(kLinesSquare / m_metres);
    std::unordered_map<Squares::Key, std::vector<uint32_t>> places;
    auto const forEachSquare = [&](size_t line, auto && fn)
    {
      auto const & points = m_lines[line].m_points;
      for (size_t k = 0; k + 1 < points.size(); ++k)
        squares.ForEach(m2::RectD(points[k], points[k + 1]), fn);
    };
    for (size_t i = 0; i < m_lines.size(); ++i)
      if (IsStructure(i))
        forEachSquare(i, [&](Squares::Key key) { places.try_emplace(key); });
    for (size_t j = 0; j < m_lines.size(); ++j)
    {
      forEachSquare(j, [&](Squares::Key key)
      {
        auto const it = places.find(key);
        if (it != places.end() && (it->second.empty() || it->second.back() != j))
          it->second.push_back(static_cast<uint32_t>(j));
      });
    }

    std::vector<uint32_t> others;
    for (size_t i = 0; i < m_lines.size(); ++i)
    {
      if (!IsStructure(i))
        continue;
      others.clear();
      forEachSquare(i, [&](Squares::Key key)
      {
        auto const & lines = places.at(key);
        others.insert(others.end(), lines.begin(), lines.end());
      });
      base::SortUnique(others);
      for (size_t const j : others)
      {
        // Two structures are met twice.
        if ((IsStructure(j) && j <= i) || !m_rects[i].IsIntersect(m_rects[j]) || GetLevel(i) == GetLevel(j))
          continue;
        // The first is the upper one.
        GetLevel(i) > GetLevel(j) ? FindCrossings(i, j) : FindCrossings(j, i);
      }
    }
  }

  void FindCrossings(size_t upper, size_t lower)
  {
    auto const & a = m_lines[upper].m_points;
    auto const & b = m_lines[lower].m_points;
    for (size_t i = 0; i + 1 < a.size(); ++i)
    {
      m2::RectD const rect(a[i], a[i + 1]);
      if (!rect.IsIntersect(m_rects[lower]))
        continue;
      m2::PointD const da = a[i + 1] - a[i];
      for (size_t j = 0; j + 1 < b.size(); ++j)
      {
        // What goes on into each other does not cross.
        if (a[i] == b[j] || a[i] == b[j + 1] || a[i + 1] == b[j] || a[i + 1] == b[j + 1])
          continue;
        m2::PointD const db = b[j + 1] - b[j];
        double const product = m2::CrossProduct(da, db);
        if (product == 0.0)
          continue;
        double const t = m2::CrossProduct(b[j] - a[i], db) / product;
        double const u = m2::CrossProduct(b[j] - a[i], da) / product;
        if (t < 0.0 || t >= 1.0 || u < 0.0 || u >= 1.0)
          continue;
        m_crossings.push_back({{upper, lower}, {i, j}, {t, u}, a[i] + da * t});
      }
    }
  }

  /// @return By the chains: how many metres the tunnels have to go down, the ones of the upper levels first.
  std::vector<double> GetTunnelsDepths() const
  {
    std::vector<double> depths(m_chains.GetChainsCount(), 0.0);

    // A tunnel that has nothing over it in the map, as a building or a square, is under the ground all the same.
    std::vector<double> natural(depths.size(), 0.0);
    std::vector<bool> isUnder(depths.size(), false);
    std::map<int, std::vector<size_t>, std::greater<>> tunnels;
    for (size_t i = 0; i < m_lines.size(); ++i)
    {
      if (!IsStructure(i) || !m_lines[i].m_isTunnel)
        continue;
      tunnels[GetLevel(i)].push_back(i);
      size_t const chain = m_chains.GetChain(i);
      if (m_lines[i].m_layer < 0)
        isUnder[chain] = true;
      auto const & points = m_lines[i].m_points;
      for (size_t k = 0; k + 1 < points.size(); ++k)
      {
        for (double const share : {0.0, 0.5})
        {
          m2::PointD const pt = points[k] + (points[k + 1] - points[k]) * share;
          natural[chain] = std::max(natural[chain], m_groundHeight(pt) - GetHeight(i, k, share));
        }
      }
    }
    for (size_t i = 0; i < depths.size(); ++i)
      if (isUnder[i])
        depths[i] = std::max(0.0, kLevelHeight - natural[i]);

    // Under what crosses it.
    std::map<size_t, std::vector<size_t>> crossings;
    for (size_t i = 0; i < m_crossings.size(); ++i)
      crossings[m_crossings[i].m_line[1]].push_back(i);
    for (auto const & [level, lines] : tunnels)
    {
      for (size_t const line : lines)
      {
        auto const it = crossings.find(line);
        if (it == crossings.end())
          continue;
        auto & depth = depths[m_chains.GetChain(line)];
        for (size_t const index : it->second)
        {
          auto const & c = m_crossings[index];
          size_t const upper = c.m_line[0];
          // A bridge over a tunnel says nothing of the ground between them.
          if (IsStructure(upper) && !m_lines[upper].m_isTunnel)
            continue;
          double const upperDepth = IsStructure(upper) ? depths[m_chains.GetChain(upper)] : 0.0;
          depth = std::max(depth, kLevelHeight - (GetHeight(upper, c.m_segment[0], c.m_share[0]) - upperDepth -
                                                  GetHeight(line, c.m_segment[1], c.m_share[1])));
        }
      }
    }
    for (double & depth : depths)
      if (depth < kMinMove)
        depth = 0.0;
    return depths;
  }

  /// Of the lines around the areas, with enough points for the ramps.
  void BuildGraph(std::vector<m2::RectD> & areas)
  {
    double const reach = kReach / m_metres;
    Squares squares(kLinesSquare / m_metres);
    for (auto & area : areas)
    {
      area.Inflate(reach, reach);
      squares.Add(area);
    }
    auto const isNear = [&squares](std::vector<m2::PointD> const & points)
    {
      for (size_t k = 0; k + 1 < points.size(); ++k)
        if (squares.IsTaken(m2::RectD(points[k], points[k + 1])))
          return true;
      return false;
    };
    m_nodesOfLines.resize(m_lines.size());
    m_firstPoints.resize(m_lines.size());
    std::unordered_map<NodeKey, uint32_t, NodeKeyHash> nodes;
    for (size_t i = 0; i < m_lines.size(); ++i)
    {
      auto const & points = m_lines[i].m_points;
      if (!isNear(points))
        continue;
      m_isActive[i] = true;
      auto & own = m_nodesOfLines[i];
      auto const add = [&](m2::PointD const & pt, bool isShared)
      {
        auto id = static_cast<uint32_t>(m_nodes.size());
        if (isShared)
          id = nodes.emplace(ToKey(pt), id).first->second;
        if (id == m_nodes.size())
          m_nodes.push_back({pt, {}, {}});
        m_nodes[id].m_places.emplace_back(static_cast<uint32_t>(i), static_cast<uint32_t>(own.size()));
        own.push_back(id);
      };
      for (size_t k = 0; k < points.size(); ++k)
      {
        add(points[k], true /* isShared */);
        if (k + 1 == points.size())
          break;
        m2::PointD const d = points[k + 1] - points[k];
        auto const parts = static_cast<int>(std::ceil(d.Length() * m_metres / kRampStep));
        m_firstPoints[i].push_back(static_cast<uint32_t>(own.size() - 1));
        for (int part = 1; part < parts; ++part)
          add(points[k] + d * (static_cast<double>(part) / parts), false /* isShared */);
      }
    }
  }

  /// The point of the line in the graph that begins the part with the place in it, and metres from it.
  std::pair<size_t, double> GetPlace(size_t line, size_t segment, double share) const
  {
    auto const & points = m_lines[line].m_points;
    size_t index = m_firstPoints[line][segment];
    double rest = (points[segment + 1] - points[segment]).Length() * share * m_metres;
    while (index + 2 < m_nodesOfLines[line].size())
    {
      double const length = GetPartLength(line, index);
      if (rest < length)
        break;
      rest -= length;
      ++index;
    }
    return {index, rest};
  }

  double GetPartLength(size_t line, size_t index) const
  {
    auto const & own = m_nodesOfLines[line];
    return m_nodes[own[index]].m_point.Length(m_nodes[own[index + 1]].m_point) * m_metres;
  }

  /// Metres that the line goes on, both ways the least, to a junction. Ways that merge and leave don't count.
  double GetRun(size_t line, size_t segment, double share) const
  {
    auto const [index, rest] = GetPlace(line, segment, share);
    return std::min(GetRun(line, index + 1, 1, GetPartLength(line, index) - rest), GetRun(line, index, -1, rest));
  }

  double GetRun(size_t line, size_t index, int step, double run) const
  {
    // The parts are rarely shorter than some metres, but nothing says that they are.
    int constexpr kMaxParts = 1000;
    for (int part = 0; run < kReach && part < kMaxParts; ++part)
    {
      auto const & own = m_nodesOfLines[line];
      auto const & node = m_nodes[own[index]];
      m2::PointD const axis = (node.m_point - m_nodes[own[index - step]].m_point).Normalize();
      std::optional<std::pair<uint32_t, uint32_t>> next;
      int nextStep = 0;
      double nextCos = kMaxLaneAngleCos;
      for (auto const & place : node.m_places)
      {
        auto const & points = m_nodesOfLines[place.first];
        for (int const s : {-1, 1})
        {
          if ((s < 0 && place.second == 0) || (s > 0 && place.second + 1 == points.size()) ||
              (place.first == line && place.second == index && s == -step))
          {
            continue;
          }
          m2::PointD const d = m_nodes[points[place.second + s]].m_point - node.m_point;
          double const cosine = m2::DotProduct(axis, d.Normalize());
          if (std::fabs(cosine) < kMaxLaneAngleCos && m_lines[place.first].m_way == m_lines[line].m_way &&
              node.m_places.size() > 1)
          {
            // Only two lines: a bend.
            if (GetBranches(node) > 2)
              return run;
          }
          if (cosine >= nextCos || (!next && GetBranches(node) == 2))
          {
            next = place;
            nextStep = s;
            nextCos = cosine;
          }
        }
      }
      if (!next)
        return run;
      line = next->first;
      step = nextStep;
      index = next->second + step;
      run += GetPartLength(line, step > 0 ? index - 1 : index);
    }
    return run;
  }

  size_t GetBranches(Node const & node) const
  {
    size_t count = 0;
    for (auto const & [line, index] : node.m_places)
      count += (index > 0 ? 1 : 0) + (index + 1 < m_nodesOfLines[line].size() ? 1 : 0);
    return count;
  }

  double GetGrade(size_t line, double move, double run) const
  {
    switch (m_lines[line].m_way)
    {
    case Way::Path: return kPathGrade;
    case Way::Rail: return kRailGrade;
    case Way::Road: break;
    }
    return math::Clamp(move / std::max(run, 1.0), kMinGrade, kMaxGrade);
  }

  // Down is what the tunnels are for, and what goes under the bridges.
  enum Move
  {
    Up,
    Down
  };

  void Spread(Sources & sources, Move move)
  {
    while (!sources.empty())
    {
      auto const s = sources.top();
      sources.pop();
      if (s.m_move <= m_nodes[s.m_node].m_moves[move])
        continue;
      m_nodes[s.m_node].m_moves[move] = s.m_move;
      for (auto const & [line, index] : m_nodes[s.m_node].m_places)
      {
        auto const & own = m_nodesOfLines[line];
        // Trains don't go up the ramps of the roads.
        if ((m_lines[line].m_way == Way::Rail) != (s.m_grade == kRailGrade) ||
            (IsStructure(line) && m_lines[line].m_isTunnel != (move == Down)))
        {
          continue;
        }
        if (index > 0)
          AddSource(sources, move, own[index - 1], s, GetPartLength(line, index - 1));
        if (index + 1 < own.size())
          AddSource(sources, move, own[index + 1], s, GetPartLength(line, index));
      }
    }
  }

  void AddSource(Sources & sources, Move move, size_t node, Source const & from, double distance) const
  {
    double const value = from.m_move - distance * from.m_grade;
    if (value > m_nodes[node].m_moves[move])
      sources.push({value, from.m_grade, node});
  }

  void LowerTunnels(std::vector<double> const & depths)
  {
    Sources sources;
    for (size_t i = 0; i < m_lines.size(); ++i)
    {
      if (!IsStructure(i) || !m_lines[i].m_isTunnel || !m_isActive[i])
        continue;
      double const depth = depths[m_chains.GetChain(i)];
      if (depth == 0.0)
        continue;
      // The ramps are outside, each as steep as the room to the first junction wants it.
      auto const & own = m_nodesOfLines[i];
      size_t const last = own.size() - 1;
      double const grades[] = {GetGrade(i, depth, GetRun(i, 0, -1, 0.0)), GetGrade(i, depth, GetRun(i, last, 1, 0.0))};
      for (size_t k = 0; k < own.size(); ++k)
        sources.push({depth, grades[2 * k > last ? 1 : 0], own[k]});
    }
    Spread(sources, Down);
  }

  double GetMove(size_t line, size_t segment, double share) const
  {
    auto const [index, rest] = GetPlace(line, segment, share);
    auto const & own = m_nodesOfLines[line];
    double const t = rest / std::max(GetPartLength(line, index), 1e-3);
    return std::lerp(GetOffset(m_nodes[own[index]]), GetOffset(m_nodes[own[index + 1]]), t);
  }

  void MoveAtBridges()
  {
    struct Bridge
    {
      size_t m_crossing;
      double m_runs[2];
    };
    // From the lower levels on: a bridge over a bridge is over a moved one.
    std::map<int, std::vector<Bridge>> bridges;
    for (size_t i = 0; i < m_crossings.size(); ++i)
    {
      auto const & c = m_crossings[i];
      if (!IsStructure(c.m_line[0]) || m_lines[c.m_line[0]].m_isTunnel)
        continue;
      Bridge bridge{i, {}};
      for (size_t const k : {0, 1})
        bridge.m_runs[k] = GetRun(c.m_line[k], c.m_segment[k], c.m_share[k]);
      bridges[GetLevel(c.m_line[0])].push_back(bridge);
    }

    for (auto const & [level, all] : bridges)
    {
      Sources sources[2];
      for (auto const & bridge : all)
      {
        auto const & c = m_crossings[bridge.m_crossing];
        double const gap =
            GetHeight(c.m_line[0], c.m_segment[0], c.m_share[0]) + GetMove(c.m_line[0], c.m_segment[0], c.m_share[0]) -
            GetHeight(c.m_line[1], c.m_segment[1], c.m_share[1]) - GetMove(c.m_line[1], c.m_segment[1], c.m_share[1]);
        double const move = kLevelHeight - gap;
        if (move < kMinMove)
          continue;

        double runs[] = {bridge.m_runs[0], bridge.m_runs[1]};
        for (auto const & other : all)
        {
          if (m_crossings[other.m_crossing].m_point.Length(c.m_point) * m_metres > kSameCrossing)
            continue;
          for (size_t const k : {0, 1})
            runs[k] = std::min(runs[k], other.m_runs[k]);
        }
        bool const isUpperRail = m_lines[c.m_line[0]].m_way == Way::Rail;
        bool const isLowerFree = !IsStructure(c.m_line[1]) && m_lines[c.m_line[1]].m_way == Way::Road;
        bool const isLowerMoved = isLowerFree && runs[1] >= kEnoughRun && (isUpperRail || runs[0] < kShortRun);

        size_t const k = isLowerMoved ? 1 : 0;
        size_t const line = c.m_line[k];
        auto const [index, rest] = GetPlace(line, c.m_segment[k], c.m_share[k]);
        auto const & own = m_nodesOfLines[line];
        double const grade = GetGrade(line, move, runs[k] - kLevelHalfLength);
        // What it has already is not lost: the move is on top of it.
        Move const direction = isLowerMoved ? Down : Up;
        double const flat = move + kLevelHalfLength * grade;
        auto const add = [&](size_t node, double distance)
        {
          double const has = m_nodes[node].m_moves[direction];
          sources[direction].push({std::min(has + move, has + flat - distance * grade), grade, node});
        };
        // The flat part goes over the ends of a short bridge.
        double distance = rest;
        for (size_t p = index + 1; p-- > 0 && distance <= kLevelHalfLength + kRampStep;)
        {
          add(own[p], distance);
          if (p > 0)
            distance += GetPartLength(line, p - 1);
        }
        distance = GetPartLength(line, index) - rest;
        for (size_t p = index + 1; p < own.size() && distance <= kLevelHalfLength + kRampStep; ++p)
        {
          add(own[p], distance);
          if (p + 1 < own.size())
            distance += GetPartLength(line, p);
        }
      }
      Spread(sources[Up], Up);
      Spread(sources[Down], Down);
    }
  }

  /// With the ends of the ramps rounded.
  static double Round(double move)
  {
    double const levels = std::floor(move / kLevelHeight);
    double const t = move / kLevelHeight - levels;
    return (levels + t * t * (3.0 - 2.0 * t)) * kLevelHeight;
  }

  static double GetOffset(Node const & node) { return Round(node.m_moves[Up]) - Round(node.m_moves[Down]); }

  std::vector<TerrainStructure> GetResult() const
  {
    std::vector<TerrainStructure> result;
    result.reserve(m_lines.size());
    Squares moved(kNeighbourDistance / m_metres);
    double constexpr kNotSeen = 0.05;

    for (size_t i = 0; i < m_lines.size(); ++i)
    {
      auto const & line = m_lines[i];
      auto const & heights = m_chains.GetHeights(i);
      if (!m_isActive[i])
      {
        if (!heights.empty())
          result.push_back({line.m_points, heights, false /* m_isGround */, IsRoadTunnel(line)});
        continue;
      }

      auto const & own = m_nodesOfLines[i];
      TerrainStructure structure;
      auto const flush = [&]
      {
        structure.m_isTunnel = IsRoadTunnel(line);
        if (structure.m_points.size() >= 2)
          result.push_back(std::move(structure));
        structure = {};
      };
      size_t segment = 0;
      for (size_t k = 0; k < own.size(); ++k)
      {
        auto const & node = m_nodes[own[k]];
        double const offset = GetOffset(node);
        // A bridge or a tunnel is off the ground without that too.
        if (!heights.empty() || std::fabs(offset) > kNotSeen)
        {
          m2::RectD rect(node.m_point, node.m_point);
          rect.Inflate(kNeighbourDistance / m_metres, kNeighbourDistance / m_metres);
          moved.Add(rect);
        }
        if (heights.empty())
        {
          bool const isMoved = std::fabs(offset) > kNotSeen ||
                               (k > 0 && std::fabs(GetOffset(m_nodes[own[k - 1]])) > kNotSeen) ||
                               (k + 1 < own.size() && std::fabs(GetOffset(m_nodes[own[k + 1]])) > kNotSeen);
          if (!isMoved)
          {
            flush();
            continue;
          }
          structure.m_points.push_back(node.m_point);
          structure.m_heights.push_back(static_cast<float>(m_groundHeight(node.m_point) + kLevelScale * offset));
        }
        else
        {
          while (segment + 2 < line.m_points.size() && m_firstPoints[i][segment + 1] <= k)
            ++segment;
          double const length = line.m_points[segment].Length(line.m_points[segment + 1]);
          double const share = length > 0.0 ? line.m_points[segment].Length(node.m_point) / length : 0.0;
          structure.m_points.push_back(node.m_point);
          structure.m_heights.push_back(
              static_cast<float>(GetHeight(i, segment, std::min(share, 1.0)) + kLevelScale * offset));
        }
      }
      flush();
    }

    AddNeighbours(moved, result);
    return result;
  }

  void AddNeighbours(Squares const & moved, std::vector<TerrainStructure> & result) const
  {
    for (size_t i = 0; i < m_lines.size(); ++i)
    {
      if (!m_isActive[i] || IsStructure(i))
        continue;
      auto const & own = m_nodesOfLines[i];
      TerrainStructure ground;
      ground.m_isGround = true;
      auto const flush = [&]
      {
        if (ground.m_points.size() >= 2)
          result.push_back(ground);
        ground.m_points.clear();
      };
      for (size_t k = 0; k + 1 < own.size(); ++k)
      {
        auto const & a = m_nodes[own[k]];
        auto const & b = m_nodes[own[k + 1]];
        m2::RectD const rect(a.m_point, b.m_point);
        if (GetOffset(a) != 0.0 || GetOffset(b) != 0.0 || !moved.IsTaken(rect))
        {
          flush();
          continue;
        }
        if (ground.m_points.empty())
          ground.m_points.push_back(a.m_point);
        ground.m_points.push_back(b.m_point);
      }
      flush();
    }
  }

  std::vector<StructureLine> const & m_lines;
  ChainsBuilder const & m_chains;
  GroundHeightFn const & m_groundHeight;
  double m_metres = 1.0;  // In a unit of mercator.
  std::vector<m2::RectD> m_rects;
  std::vector<Crossing> m_crossings;

  // The graph: only the active lines are in it.
  std::vector<bool> m_isActive;
  std::vector<Node> m_nodes;
  std::vector<std::vector<uint32_t>> m_nodesOfLines;
  // By the line and its segment: which point of the line in the graph begins it.
  std::vector<std::vector<uint32_t>> m_firstPoints;
};

/// What a type means for the levels: read from the classificator once.
class LineTypes
{
public:
  /// @return false for what is no road, path or railway.
  bool Read(feature::TypesHolder const & types, StructureLine & line)
  {
    for (uint32_t const type : types)
    {
      auto const [it, isNew] = m_kinds.try_emplace(type);
      if (isNew)
        it->second = GetKind(type);
      if (!it->second)
        continue;
      line.m_way = it->second->m_way;
      line.m_isTunnel = it->second->m_isTunnel;
      line.m_isOnGround = !it->second->m_isTunnel && !it->second->m_isBridge;
      return true;
    }
    return false;
  }

private:
  struct Kind
  {
    Way m_way = Way::Road;
    bool m_isTunnel = false;
    bool m_isBridge = false;
  };

  static std::optional<Kind> GetKind(uint32_t type)
  {
    auto const path = classif().GetFullObjectNamePath(type);
    if (path.size() < 2)
      return {};
    Kind kind;
    auto const & name = path[1];
    if (path[0] == "railway")
    {
      // The ones that are in use, and not the stations and the crossings. An underground railway is drawn as it was.
      if (name != "rail" && name != "light_rail" && name != "narrow_gauge" && name != "tram")
        return {};
      kind.m_way = Way::Rail;
    }
    else if (path[0] == "highway")
    {
      if (name == "platform" || name == "elevator" || name == "construction" || name == "raceway")
        return {};
      if (name == "footway" || name == "path" || name == "steps" || name == "cycleway" || name == "bridleway" ||
          name == "pedestrian")
      {
        kind.m_way = Way::Path;
      }
    }
    else
    {
      return {};
    }
    kind.m_isTunnel = path.back() == "tunnel";
    kind.m_isBridge = path.back() == "bridge";
    return kind;
  }

  std::unordered_map<uint32_t, std::optional<Kind>> m_kinds;
};
}  // namespace

std::vector<bool> FindTunnelMouths(std::vector<TunnelEnd> const & ends, std::vector<m2::PointD> const & innerPoints)
{
  std::vector<bool> isMouth(ends.size(), true);
  for (size_t i = 0; i < ends.size(); ++i)
  {
    for (size_t j = i + 1; j < ends.size(); ++j)
    {
      // Two lines to the same side are two tunnels side by side, or a line that two maps have.
      if (ends[i].m_point.EqualDxDy(ends[j].m_point, kMwmPointAccuracy) &&
          m2::DotProduct(ends[i].m_next - ends[i].m_point, ends[j].m_next - ends[j].m_point) < 0.0)
      {
        isMouth[i] = isMouth[j] = false;
      }
    }
    if (base::AnyOf(innerPoints, [&](auto const & pt) { return pt.EqualDxDy(ends[i].m_point, kMwmPointAccuracy); }))
      isMouth[i] = false;
  }
  return isMouth;
}

std::vector<TerrainStructure> BuildTerrainStructures(std::vector<StructureLine> const & lines,
                                                     GroundHeightFn const & groundHeight)
{
  ChainsBuilder chains(lines, groundHeight);
  chains.Build();
  return LevelsBuilder(lines, chains, groundHeight).Build();
}

// Every kind of road, with its tunnels and bridges, is drawn from this scale or a lower one (the last are the
// busways), and what only comes at the scales above it does not have to be looked through.
int constexpr kStructuresScale = 15;

std::vector<StructureLine> ReadStructureLines(MapDataProvider const & model, m2::RectD const & rect, bool withGround)
{
  std::vector<FeatureID> ids;
  model.ReadFeaturesID([&ids](FeatureID const & id) { ids.push_back(id); }, rect, kStructuresScale);
  // ReadFeatures() wants them so.
  base::SortUnique(ids);

  std::vector<StructureLine> lines;
  LineTypes lineTypes;
  model.ReadFeatures([&](FeatureType & ft)
  {
    if (ft.GetGeomType() != feature::GeomType::Line)
      return;
    StructureLine line;
    if (!lineTypes.Read(feature::TypesHolder(ft), line) || (line.m_isOnGround && !withGround))
      return;

    line.m_layer = ft.GetLayer();
    ft.ForEachPoint([&line](m2::PointD const & pt) { line.m_points.push_back(pt); }, FeatureType::BEST_GEOMETRY);
    if (line.m_points.size() >= 2)
      lines.push_back(std::move(line));
  }, ids);
  return lines;
}
}  // namespace df
