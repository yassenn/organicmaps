#include "drape_frontend/terrain/terrain_structures.hpp"

#include "drape_frontend/map_data_provider.hpp"

#include "indexer/feature.hpp"
#include "indexer/feature_data.hpp"
#include "indexer/feature_decl.hpp"
#include "indexer/ftypes_matcher.hpp"
#include "indexer/scales.hpp"

#include "base/assert.hpp"
#include "base/stl_helpers.hpp"

#include <map>
#include <utility>

namespace df
{
namespace
{
using NodeKey = std::pair<double, double>;

NodeKey ToKey(m2::PointD const & pt)
{
  return {pt.x, pt.y};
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

class Builder
{
public:
  Builder(std::vector<StructureLine> const & lines, GroundHeightFn const & groundHeight)
    : m_lines(lines)
    , m_groundHeight(groundHeight)
    , m_isDone(lines.size(), false)
  {
    for (size_t i = 0; i < lines.size(); ++i)
    {
      if (lines[i].m_points.size() < 2)
      {
        m_isDone[i] = true;
        continue;
      }
      // Tunnels and bridges don't go on into each other.
      m_ends[{lines[i].m_isTunnel, ToKey(lines[i].m_points.front())}].push_back(i);
      m_ends[{lines[i].m_isTunnel, ToKey(lines[i].m_points.back())}].push_back(i);
    }
  }

  std::vector<TerrainStructure> Build()
  {
    std::vector<TerrainStructure> result;
    result.reserve(m_lines.size());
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
          AddChain(i, isReversed, fromSeenEnds, result);
        }
      }
    }
    return result;
  }

private:
  size_t GetLinesCount(size_t line, m2::PointD const & pt) const
  {
    auto const it = m_ends.find({m_lines[line].m_isTunnel, ToKey(pt)});
    ASSERT(it != m_ends.end(), ());
    return it->second.size();
  }

  void AddChain(size_t line, bool isReversed, bool isStartSeen, std::vector<TerrainStructure> & result)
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
      TerrainStructure structure;
      structure.m_points = points;
      structure.m_heights.resize(points.size());
      size_t const count = points.size();
      for (size_t k = 0; k < count; ++k)
      {
        size_t const i = isAgainst ? count - 1 - k : k;
        if (k > 0)
          passed += points[i].Length(points[isAgainst ? i + 1 : i - 1]);
        double const share = length > 0.0 ? passed / length : 0.0;
        structure.m_heights[i] = static_cast<float>(startHeight + (endHeight - startHeight) * share);
      }
      result.push_back(std::move(structure));
    }
  }

  std::vector<StructureLine> const & m_lines;
  GroundHeightFn const & m_groundHeight;
  std::vector<bool> m_isDone;
  std::map<std::pair<bool, NodeKey>, std::vector<size_t>> m_ends;
};
}  // namespace

std::vector<TerrainStructure> BuildTerrainStructures(std::vector<StructureLine> const & lines,
                                                     GroundHeightFn const & groundHeight)
{
  return Builder(lines, groundHeight).Build();
}

// Every kind of road, with its tunnels and bridges, is drawn from this scale or a lower one (the last are the
// busways), and what only comes at the scales above it does not have to be looked through.
int constexpr kStructuresScale = 15;

std::vector<StructureLine> ReadStructureLines(MapDataProvider const & model, m2::RectD const & rect)
{
  std::vector<FeatureID> ids;
  model.ReadFeaturesID([&ids](FeatureID const & id) { ids.push_back(id); }, rect, kStructuresScale);
  // ReadFeatures() wants them so.
  base::SortUnique(ids);

  std::vector<StructureLine> lines;
  ftypes::IsBridgeOrTunnelChecker const isBridgeOrTunnel;
  ftypes::IsTunnelChecker const isTunnel;
  model.ReadFeatures([&](FeatureType & ft)
  {
    if (ft.GetGeomType() != feature::GeomType::Line)
      return;
    feature::TypesHolder const types(ft);
    if (!isBridgeOrTunnel(types))
      return;

    StructureLine line;
    line.m_isTunnel = isTunnel(types);
    ft.ForEachPoint([&line](m2::PointD const & pt) { line.m_points.push_back(pt); }, FeatureType::BEST_GEOMETRY);
    if (line.m_points.size() >= 2)
      lines.push_back(std::move(line));
  }, ids);
  return lines;
}
}  // namespace df
