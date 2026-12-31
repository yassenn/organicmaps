#pragma once

#include "drape_frontend/terrain/terrain_patch.hpp"

#include "geometry/point2d.hpp"
#include "geometry/rect2d.hpp"

#include <cstdint>
#include <functional>
#include <vector>

namespace df
{
class MapDataProvider;

/// The line of a road, a path or a railway, as the map has it: a tunnel may be of several of them.
struct StructureLine
{
  enum class Way : uint8_t
  {
    Road,
    Path,
    Rail
  };

  std::vector<m2::PointD> m_points;  // Mercator.
  bool m_isTunnel = false;
  /// Neither a tunnel nor a bridge.
  bool m_isOnGround = false;
  int8_t m_layer = 0;
  Way m_way = Way::Road;
};

using GroundHeightFn = std::function<double(m2::PointD const &)>;

/// Gives the lines their heights: the ground at the two ends of a tunnel or a bridge, however many lines it is of,
/// and a straight slope between them. An end that is not seen (the line goes on out of what was read) is taken as
/// level with the other one.
///
/// Where lines cross at different levels and these heights do not tell them apart, one of them is moved to
/// kLevelHeight from the other, and what it goes on into gets a ramp back to the ground. The map has only the order
/// of the levels, so the height is a guess: a tunnel goes under what is on the ground, a bridge over it, unless
/// the bridge has junctions right at its ends: then the road under it is in a cutting.
///
/// Lines on the ground come back only where they are moved, and where they are next to a moved one
/// (TerrainStructure::m_isGround).
std::vector<TerrainStructure> BuildTerrainStructures(std::vector<StructureLine> const & lines,
                                                     GroundHeightFn const & groundHeight);

/// Metres between the surfaces of two roads that cross: 5 to drive under, and the bridge itself.
double constexpr kLevelHeight = 6.0;
/// The moves are drawn so many times higher: close up the roads are drawn several times wider than they are, and
/// next to that the real heights look flat.
double constexpr kLevelScale = 2.0;

/// An end of a line of a tunnel, and the next point of the line.
struct TunnelEnd
{
  m2::PointD m_point;
  m2::PointD m_next;
};

/// Which of the ends are mouths. A tunnel is often several lines, one after another: there it goes on. And it may join
/// another one at one of the |innerPoints| of the lines.
std::vector<bool> FindTunnelMouths(std::vector<TunnelEnd> const & ends, std::vector<m2::PointD> const & innerPoints);

/// The tunnels and the bridges that touch the rect, and with |withGround| the roads, the paths and the railways on
/// the ground too: without them nothing is moved to its level.
std::vector<StructureLine> ReadStructureLines(MapDataProvider const & model, m2::RectD const & rect, bool withGround);
}  // namespace df
