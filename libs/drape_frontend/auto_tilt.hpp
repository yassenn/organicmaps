#pragma once

#include <cstdint>

namespace df
{
/// How the map is tilted on its own. A tilt made by the user wins over any of them.
enum class AutoTilt : uint8_t
{
  Flat,
  /// Flat when zoomed out, see ScreenBase::GetStartPerspectiveScale().
  Overview,
  /// Tilted at every scale of driving: the zoom depends on the speed, the look ahead must not.
  Driving,
  /// The chase view of the third person: from low behind the position, see ScreenBase::GetChaseTilt().
  Chase
};
}  // namespace df
