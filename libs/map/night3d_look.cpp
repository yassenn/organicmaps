#include "map/night3d_look.hpp"

#include "indexer/map_style_reader.hpp"

#include "platform/settings.hpp"

#include <string_view>

namespace night3d_look
{
namespace
{
// The look was only for the night at first, and so its key: people who turned it on keep it.
std::string_view constexpr kEnabledKey = "Night3dLook";
}  // namespace

bool IsEnabled()
{
  return settings::IsEnabled(kEnabledKey);
}

void SetEnabled(bool enabled)
{
  settings::Set(kEnabledKey, enabled);
}

MapStyle ResolveStyle(MapStyle style)
{
  auto const base = GetBaseMapStyle(style);
  return IsEnabled() ? Get3dLookMapStyleVariant(base) : base;
}

bool IsNightShowing()
{
  return MapStyleIsNight3d(GetStyleReader().GetCurrentStyle());
}

void Override3dMode(bool & allow3d, bool & allow3dBuildings)
{
  if (!IsEnabled())
    return;
  allow3d = true;
  allow3dBuildings = true;
}
}  // namespace night3d_look
