#pragma once

#include "indexer/mwm_set.hpp"

#include "geometry/point2d.hpp"

#include <cstddef>
#include <cstdint>
#include <optional>
#include <string>
#include <vector>

class DataSource;

/// What road signs announce along the route, as far as the map has it.
namespace signs_ahead
{
/// Also in Java, see SignAhead.
enum class Kind : uint8_t
{
  TrafficLights,
  LevelCrossing,
  Roundabout,
  TollBooth,
  Tunnel
};

struct Sign
{
  Kind m_kind = Kind::TrafficLights;
  /// From the beginning of the route.
  double m_distanceM = 0.0;

  bool operator==(Sign const & rhs) const { return m_kind == rhs.m_kind && m_distanceM == rhs.m_distanceM; }
};

/// \param points and |distancesM| are a stretch of the route, distances from its beginning.
/// \param mwmIds are the maps the stretch goes through.
/// \returns the signs in the order of the route. Only the first of several signs of a kind close together.
std::vector<Sign> Read(DataSource const & dataSource, std::vector<MwmSet::MwmId> const & mwmIds,
                       std::vector<m2::PointD> const & points, std::vector<double> const & distancesM);

/// \returns the first of |signs| that is at most |aheadM| ahead of |currentM|.
std::optional<Sign> FindNext(std::vector<Sign> const & signs, double currentM, double aheadM);

std::string DebugPrint(Kind kind);
std::string DebugPrint(Sign const & sign);
}  // namespace signs_ahead
