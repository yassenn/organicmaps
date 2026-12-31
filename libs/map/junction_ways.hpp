#pragma once

#include "indexer/mwm_set.hpp"
#include "indexer/road_shields_parser.hpp"

#include "geometry/point2d.hpp"

#include <cstdint>
#include <string>
#include <vector>

class DataSource;

/// The roads that leave the junction of the next turn, for the direction boards above it.
namespace junction_ways
{
/// Decides the colour of the board. Also in Java, see JunctionWay.
enum class RoadKind : uint8_t
{
  Motorway,
  Trunk,
  Primary,
  Secondary,
  Tertiary,
  Minor
};

struct Way
{
  /// Of the road signs to there if they are mapped, of the road itself otherwise.
  ftypes::RoadShieldsSetT m_shields;
  std::string m_name;
  /// Places on the signs to there, divided by ';'.
  std::string m_destination;
  std::string m_exitNumber;
  RoadKind m_kind = RoadKind::Minor;
  bool m_isLink = false;
  /// The route goes there.
  bool m_isTaken = false;
  /// From the direction before the junction, to the right, in (-180, 180].
  double m_angleDeg = 0.0;
};

struct Junction
{
  /// From left to right.
  std::vector<Way> m_ways;
  /// The road to the junction.
  RoadKind m_from = RoadKind::Minor;
  /// The name of the map, which begins with the country.
  std::string m_region;
};

/// \param before, |after| are the neighbours of |junction| on the route.
/// \returns the roads a car may take from |junction|, without the one it comes from and without going back. No ways if
/// the route doesn't go along the roads of the map there.
Junction Read(DataSource const & dataSource, MwmSet::MwmId const & mwmId, m2::PointD const & before,
              m2::PointD const & junction, m2::PointD const & after);

std::string DebugPrint(RoadKind kind);
}  // namespace junction_ways
