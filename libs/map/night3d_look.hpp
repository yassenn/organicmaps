#pragma once

#include "drape_frontend/drape_engine_params.hpp"

#include "indexer/map_style.hpp"

#include <optional>

// Opt-in "3D night driving look": navy map colours, 3D buildings and tilt, a car instead of the arrow and a clearer
// traffic light icon. It replaces the dark map style whenever that is active, so phone and Android Auto both follow
// their own night mode without knowing about it. Off by default; when off nothing here has any effect.
namespace night3d_look
{
bool IsEnabled();
void SetEnabled(bool enabled);

/// Style to draw with when the app asks for |style|: the night3d variant if the look is on and |style| is dark.
MapStyle ResolveStyle(MapStyle style);

/// Whether the look is on the map now.
bool IsShowing();

/// While the look is showing turns both on, for drawing only: the user's saved 3D settings are neither read nor
/// changed here, and the power manager is applied afterwards and can still turn them off.
void Override3dMode(bool & allow3d, bool & allow3dBuildings);

/// The position marker: the flat 2D arrow, in every look.
std::optional<df::Arrow3dCustomDecl> GetArrow3dDecl();

/// The car marker. Not shown at the moment, kept for a choice between arrow and car.
df::Arrow3dCustomDecl GetCarDecl();
}  // namespace night3d_look
