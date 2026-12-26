#pragma once

#include "indexer/map_style.hpp"

// Opt-in "3D driving look": 3D buildings and the tilted map while navigating, by day and by night. It replaces the
// light map style by one with stronger buildings and the dark one by a navy theme with a clearer traffic light icon,
// so phone and Android Auto both follow their own night mode without knowing about it. Off by default; when off
// nothing here has any effect. The position marker does not depend on it, see map/position_marker.hpp.
namespace night3d_look
{
bool IsEnabled();
void SetEnabled(bool enabled);

/// Style to draw with when the app asks for |style|: its night3d or day3d variant if the look is on.
MapStyle ResolveStyle(MapStyle style);

/// Whether the navy night theme is on the map now.
bool IsNightShowing();

/// While the look is on turns both on, for drawing only: the user's saved 3D settings are neither read nor
/// changed here, and the power manager is applied afterwards and can still turn them off.
void Override3dMode(bool & allow3d, bool & allow3dBuildings);
}  // namespace night3d_look
