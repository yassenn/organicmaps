#include "map/night3d_look.hpp"

#include "indexer/map_style_reader.hpp"

#include "platform/settings.hpp"

#include <string_view>

namespace night3d_look
{
namespace
{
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
  return IsEnabled() ? GetNight3dMapStyleVariant(base) : base;
}

bool IsShowing()
{
  return MapStyleIsNight3d(GetStyleReader().GetCurrentStyle());
}

void Override3dMode(bool & allow3d, bool & allow3dBuildings)
{
  if (!IsShowing())
    return;
  allow3d = true;
  allow3dBuildings = true;
}

std::optional<df::Arrow3dCustomDecl> GetArrow3dDecl()
{
  if (!IsShowing())
  {
    // The flat arrow, in every other look: the stock mesh is a low pyramid, this is its outline on the map plane.
    df::Arrow3dCustomDecl flat;
    flat.m_arrowMeshPath = "arrow2d.obj";
    flat.m_shadowMeshPath = "arrow_shadow.obj";
    flat.m_loadFromDefaultResourceFolder = true;
    flat.m_enableShadow = false;
    flat.m_enableOutline = true;
    return flat;
  }

  // Made by tools/python/night3d/generate_car.py.
  df::Arrow3dCustomDecl decl;
  decl.m_arrowMeshPath = "night3d-car.obj";
  decl.m_arrowMeshTexturePath = "night3d-car.png";
  decl.m_shadowMeshPath = "night3d-car-shadow.obj";
  decl.m_loadFromDefaultResourceFolder = true;
  decl.m_enableShadow = true;
  decl.m_enableOutline = true;
  return decl;
}
}  // namespace night3d_look
