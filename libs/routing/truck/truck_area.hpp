#pragma once

#include "routing/truck/truck_limit.hpp"

#include "geometry/latlon.hpp"

#include <cstdint>
#include <functional>
#include <optional>
#include <string>
#include <vector>

namespace routing::truck
{
/// A stretch of road with limits.
struct Stretch
{
  std::vector<Limit> m_limits;
  std::string m_roadNumbers;
  /// 0..255 along the line, or -1 for all of it.
  int m_spot = -1;
  std::vector<ms::LatLon> m_points;
};

/// "N40W004": the south-west corner of the 1 x 1 degree area with |point|.
std::string GetAreaName(ms::LatLon const & point);

/// Reads a file written by hazard-service's truck/pack.py (the format is described there) and keeps the stretches
/// with limits for which |isWanted| is true; only those limits are kept.
/// \returns nullopt when the file is damaged.
std::optional<std::vector<Stretch>> ReadArea(std::string const & data,
                                             std::function<bool(Limit const &)> const & isWanted);
}  // namespace routing::truck
