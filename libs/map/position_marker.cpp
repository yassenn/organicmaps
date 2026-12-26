#include "map/position_marker.hpp"

#include "platform/settings.hpp"

#include <algorithm>

namespace position_marker
{
namespace
{
std::string_view constexpr kKindKey = "PositionMarker";
std::string_view constexpr kPickedCarKey = "PositionMarkerCar";
std::string_view constexpr kConnectedCarKey = "PositionMarkerConnectedCar";
std::string_view constexpr kUseConnectedCarKey = "PositionMarkerUseConnectedCar";

std::string_view constexpr kKindCar = "Car";

dp::Color const kDarkOutline(0x1B, 0x2B, 0x40, 0xFF);
dp::Color const kLightOutline(0xEE, 0xF4, 0xFB, 0xFF);

Car const * FindCar(std::string_view id)
{
  auto const it = std::ranges::find(kCars, id, &Car::m_id);
  return it == kCars.end() ? nullptr : &*it;
}

// Empty for a missing value and for a car that is no longer there.
std::string LoadCarId(std::string_view key)
{
  std::string id;
  return settings::Get(key, id) && FindCar(id) ? id : std::string();
}
}  // namespace

std::array<Car, 3> const kCars = {{
    {"car-peugeot-208-ii", kDarkOutline},
    {"car-renault-megane-iv", kDarkOutline},
    {"car-ford-kuga-iii", kLightOutline},
}};

Kind GetKind()
{
  std::string value;
  return settings::Get(kKindKey, value) && value == kKindCar ? Kind::Car : Kind::Arrow;
}

void SetKind(Kind kind)
{
  settings::Set(kKindKey, std::string(kind == Kind::Car ? kKindCar : "Arrow"));
}

Car const & GetCar()
{
  if (IsConnectedCarUsed())
    if (auto const * car = FindCar(GetConnectedCarId()))
      return *car;
  auto const * picked = FindCar(GetPickedCarId());
  return picked ? *picked : kCars.front();
}

std::string GetPickedCarId()
{
  return LoadCarId(kPickedCarKey);
}

bool SetPickedCarId(std::string const & id)
{
  if (!FindCar(id))
    return false;
  settings::Set(kPickedCarKey, id);
  UseConnectedCar(false);
  return true;
}

bool IsConnectedCarUsed()
{
  bool use = true;
  return !settings::Get(kUseConnectedCarKey, use) || use;
}

void UseConnectedCar(bool use)
{
  settings::Set(kUseConnectedCarKey, use);
}

std::string GetConnectedCarId()
{
  return LoadCarId(kConnectedCarKey);
}

bool SetConnectedCarId(std::string const & id)
{
  if (!id.empty() && !FindCar(id))
    return false;
  if (id.empty())
    settings::Delete(kConnectedCarKey);
  else
    settings::Set(kConnectedCarKey, id);
  return true;
}

df::Arrow3dCustomDecl GetArrowDecl()
{
  // The stock mesh is a low pyramid, this is its outline on the map plane.
  df::Arrow3dCustomDecl decl;
  decl.m_arrowMeshPath = "arrow2d.obj";
  decl.m_shadowMeshPath = "arrow_shadow.obj";
  decl.m_loadFromDefaultResourceFolder = true;
  decl.m_enableShadow = false;
  decl.m_enableOutline = true;
  return decl;
}

df::Arrow3dCustomDecl GetCarDecl(Car const & car)
{
  std::string const id(car.m_id);
  df::Arrow3dCustomDecl decl;
  decl.m_arrowMeshPath = id + ".obj";
  decl.m_arrowMeshTexturePath = id + ".png";
  decl.m_shadowMeshPath = id + "-shadow.obj";
  decl.m_loadFromDefaultResourceFolder = true;
  decl.m_enableShadow = true;
  decl.m_enableOutline = true;
  decl.m_outlineColor = car.m_outline;
  return decl;
}

df::Arrow3dCustomDecl GetDecl()
{
  return GetKind() == Kind::Car ? GetCarDecl(GetCar()) : GetArrowDecl();
}
}  // namespace position_marker
