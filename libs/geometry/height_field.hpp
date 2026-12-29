#pragma once

#include "geometry/point2d.hpp"

namespace m2
{
/// Heights above the sea, in metres, of the ground and of the tunnels and bridges through and over it.
class HeightField
{
public:
  /// A direction for the ground itself.
  static double constexpr kGround = -1.0;

  virtual ~HeightField() = default;

  /// @param pt Mercator point.
  /// @param direction Where the thing at |pt| goes, in radians in the mercator axes: what goes along a tunnel or a
  /// bridge gets the height of it, what crosses it stays on the ground. kGround for the ground.
  virtual double GetHeight(PointD const & pt, double direction) const = 0;
};
}  // namespace m2
