#pragma once

#include "drape_frontend/terrain/terrain_patch.hpp"

#include "geometry/point2d.hpp"
#include "geometry/rect2d.hpp"

#include <functional>
#include <vector>

namespace df
{
class MapDataProvider;

/// The line of a road in a tunnel or on a bridge, as the map has it: a tunnel may be of several of them.
struct StructureLine
{
  std::vector<m2::PointD> m_points;  // Mercator.
  bool m_isTunnel = false;
};

using GroundHeightFn = std::function<double(m2::PointD const &)>;

/// Gives the lines their heights: the ground at the two ends of a tunnel or a bridge, however many lines it is of,
/// and a straight slope between them. An end that is not seen (the line goes on out of what was read) is taken as
/// level with the other one.
std::vector<TerrainStructure> BuildTerrainStructures(std::vector<StructureLine> const & lines,
                                                     GroundHeightFn const & groundHeight);

/// The tunnels and the bridges of the roads that touch the rect.
std::vector<StructureLine> ReadStructureLines(MapDataProvider const & model, m2::RectD const & rect);
}  // namespace df
