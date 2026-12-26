#include "testing/testing.hpp"

#include "map/framework.hpp"
#include "map/night3d_look.hpp"

#include "drape_frontend/color_constants.hpp"

#include "indexer/classificator_loader.hpp"
#include "indexer/drawing_rules.hpp"
#include "indexer/map_style_reader.hpp"

#include "platform/platform.hpp"
#include "platform/settings.hpp"

#include "base/file_name_utils.hpp"
#include "base/scope_guard.hpp"

#include <algorithm>
#include <cmath>
#include <memory>
#include <optional>
#include <string>
#include <utility>

// The implementation is compiled in drape_frontend/arrow3d.cpp.
#include "3party/fast_obj/fast_obj.h"

namespace night3d_look_tests
{
std::string_view constexpr kLookKey = "Night3dLook";

void ResetSettings()
{
  for (auto const key : {kLookKey, std::string_view("Allow3d"), std::string_view("Buildings3d")})
    settings::Delete(key);
  GetStyleReader().SetCurrentStyle(kDefaultMapStyle);
}

UNIT_TEST(Night3dLook_OffByDefaultKeepsOriginals)
{
  ResetSettings();
  SCOPE_GUARD(reset, &ResetSettings);

  TEST(!night3d_look::IsEnabled(), ());

  Framework framework({}, false /* loadMaps */);
  for (auto const style : {MapStyleDefaultLight, MapStyleDefaultDark, MapStyleVehicleLight, MapStyleVehicleDark,
                           MapStyleOutdoorsLight, MapStyleOutdoorsDark})
  {
    framework.SetMapStyle(style);
    TEST_EQUAL(GetStyleReader().GetCurrentStyle(), style, ());
    TEST_EQUAL(framework.GetMapStyle(), style, ());
    TEST(!night3d_look::IsShowing(), (style));
    // The flat arrow, not the car.
    TEST_EQUAL(night3d_look::GetArrow3dDecl()->m_arrowMeshPath, "arrow2d.obj", (style));
    TEST(night3d_look::GetArrow3dDecl()->m_arrowMeshTexturePath.empty(), (style));

    bool allow3d = false, buildings = false;
    night3d_look::Override3dMode(allow3d, buildings);
    TEST(!allow3d && !buildings, (style));

    drule::GetCurrentRules().ForEachRule([&](drule::BaseRule const * rule)
    {
      if (auto const * symbol = rule->GetSymbol())
        TEST(!symbol->name.starts_with("night3d"), (style, symbol->name));
    });
  }
}

UNIT_TEST(Night3dLook_ShowsOnlyOverDarkStylesAndSwitchesLive)
{
  ResetSettings();
  SCOPE_GUARD(reset, &ResetSettings);

  Framework framework({}, false /* loadMaps */);
  framework.SetMapStyle(MapStyleDefaultLight);
  framework.SetNight3dLook(true);
  TEST(night3d_look::IsEnabled(), ());
  TEST(!night3d_look::IsShowing(), ("Day mode keeps the usual look"));

  for (auto const & [dark, night3d] :
       {std::pair{MapStyleDefaultDark, MapStyleDefaultNight3d}, std::pair{MapStyleVehicleDark, MapStyleVehicleNight3d},
        std::pair{MapStyleOutdoorsDark, MapStyleOutdoorsNight3d}})
  {
    framework.SetMapStyle(dark);
    TEST_EQUAL(GetStyleReader().GetCurrentStyle(), night3d, ());
    TEST_EQUAL(framework.GetMapStyle(), dark, ("The UI must keep seeing the plain dark style"));
    TEST(MapStyleIsDark(night3d), ());
    TEST(classificator::IsStyleLoaded(night3d), ());
    TEST_EQUAL(night3d_look::GetArrow3dDecl()->m_arrowMeshPath, "arrow2d.obj", ("No car in the night look either"));

    // Off and on again without a restart.
    framework.SetNight3dLook(false);
    TEST_EQUAL(GetStyleReader().GetCurrentStyle(), dark, ());
    framework.SetNight3dLook(true);
    TEST_EQUAL(GetStyleReader().GetCurrentStyle(), night3d, ());
  }

  {
    // Restored after a restart.
    Framework restarted({}, false /* loadMaps */);
    TEST_EQUAL(GetStyleReader().GetCurrentStyle(), MapStyleOutdoorsNight3d, ());
  }

  framework.SetMapStyle(MapStyleVehicleLight);
  TEST(!night3d_look::IsShowing(), ());
}

UNIT_TEST(Night3dLook_KeepsSaved3dSettings)
{
  ResetSettings();
  SCOPE_GUARD(reset, &ResetSettings);

  Framework::Save3dMode(false /* allow3d */, false /* allow3dBuildings */);

  Framework framework({}, false /* loadMaps */);
  framework.SetMapStyle(MapStyleVehicleDark);
  framework.SetNight3dLook(true);

  bool allow3d = false, buildings = false;
  night3d_look::Override3dMode(allow3d, buildings);
  TEST(allow3d && buildings, ("Both are drawn while the look shows"));

  Framework::Load3dMode(allow3d, buildings);
  TEST(!allow3d && !buildings, ("The saved choice must not change"));

  framework.SetNight3dLook(false);
  Framework::Load3dMode(allow3d, buildings);
  TEST(!allow3d && !buildings, ());
  night3d_look::Override3dMode(allow3d, buildings);
  TEST(!allow3d && !buildings, ());
}

UNIT_TEST(Night3dLook_RoadworksOrange)
{
  ResetSettings();
  SCOPE_GUARD(reset, &ResetSettings);

  Framework framework({}, false /* loadMaps */);
  // Roadworks and possible radar zones along the route are raw colours (see map/route_highlights.cpp),
  // so the look must leave them exactly as they are.
  framework.SetMapStyle(MapStyleVehicleDark);
  auto const usualOrange = df::GetColorConstant("transit_line_#FF7A00");
  auto const usualPurple = df::GetColorConstant("transit_line_#AB47FF");
  framework.SetNight3dLook(true);
  TEST(night3d_look::IsShowing(), ());
  auto const orange = df::GetColorConstant("transit_line_#FF7A00");
  auto const purple = df::GetColorConstant("transit_line_#AB47FF");
  TEST(orange == usualOrange, ());
  TEST(purple == usualPurple, ());
  TEST(orange == dp::Color(255, 122, 0, 255), ());
  TEST(!(orange == df::GetColorConstant("RouteTrafficG1")), ());
  TEST(!(purple == df::GetColorConstant("Route")), ());
}

using MeshPtr = std::unique_ptr<fastObjMesh, decltype(&fast_obj_destroy)>;

MeshPtr LoadBundledMesh(std::string const & name)
{
  auto const path = base::JoinPath(GetPlatform().ResourcesDir(), "symbols", "default", name);
  return {fast_obj_read(path.c_str()), &fast_obj_destroy};
}

UNIT_TEST(Night3dLook_CarMeshIsValid)
{
  ResetSettings();
  SCOPE_GUARD(reset, &ResetSettings);

  settings::Set(kLookKey, true);
  GetStyleReader().SetCurrentStyle(MapStyleVehicleNight3d);
  std::optional<df::Arrow3dCustomDecl> const decl = night3d_look::GetCarDecl();
  TEST(decl->m_loadFromDefaultResourceFolder, ());
  TEST_GREATER(GetStyleReader().GetDefaultResourceReader(decl->m_arrowMeshTexturePath).Size(), 0, ());

  for (auto const & name : {decl->m_arrowMeshPath, decl->m_shadowMeshPath})
  {
    auto const mesh = LoadBundledMesh(name);
    TEST(mesh != nullptr, (name));
    TEST_GREATER(mesh->face_count, 0, (name));
    TEST_EQUAL(mesh->index_count, mesh->face_count * 3, (name, "Only triangles are drawn"));
    // Index 0 is a dummy; without texture coordinates the shadow is dropped and the car is not textured.
    TEST_GREATER(mesh->position_count, 1, (name));
    TEST_GREATER(mesh->normal_count, 1, (name));
    TEST_GREATER(mesh->texcoord_count, 1, (name));

    float minX = 100, maxX = -100, minY = 100, maxY = -100, minZ = 100, maxZ = -100;
    for (uint32_t i = 0; i < mesh->index_count; ++i)
    {
      auto const & index = mesh->indices[i];
      TEST(index.p > 0 && index.p < mesh->position_count, (name, i));
      TEST(index.n > 0 && index.n < mesh->normal_count, (name, i));
      TEST(index.t > 0 && index.t < mesh->texcoord_count, (name, i));
      float const * p = mesh->positions + index.p * 3;
      TEST(std::isfinite(p[0]) && std::isfinite(p[1]) && std::isfinite(p[2]), (name, i));
      minX = std::min(minX, p[0]);
      maxX = std::max(maxX, p[0]);
      minY = std::min(minY, p[1]);
      maxY = std::max(maxY, p[1]);
      minZ = std::min(minZ, p[2]);
      maxZ = std::max(maxZ, p[2]);
    }

    // Symmetric, longer than wide, more of it ahead of the position (y is the heading), standing on the ground
    // (-z is up) and about as big as the default 2.4 x 3 arrow.
    TEST_ALMOST_EQUAL_ABS(minX, -maxX, 1e-3f, (name));
    TEST_GREATER(maxY - minY, 1.5f * (maxX - minX), (name));
    TEST_GREATER(maxY, -minY, (name));
    TEST_LESS(maxY - minY, 4.0f, (name));
    TEST_LESS_OR_EQUAL(maxZ, 1e-3f, (name));
    TEST_GREATER(minZ, -1.5f, (name));
  }
}

UNIT_TEST(Night3dLook_FlatArrowMeshIsValid)
{
  ResetSettings();
  SCOPE_GUARD(reset, &ResetSettings);

  GetStyleReader().SetCurrentStyle(MapStyleDefaultLight);
  auto const decl = night3d_look::GetArrow3dDecl();
  TEST(decl.has_value(), ());
  TEST(!decl->m_enableShadow && decl->m_enableOutline, ());
  auto const mesh = LoadBundledMesh(decl->m_arrowMeshPath);
  TEST(mesh != nullptr, ());
  TEST_EQUAL(mesh->face_count, 4, ());
  TEST_GREATER(mesh->normal_count, 1, ("The engine refuses a mesh without normals"));
  // Flat: every point lies on the map plane.
  for (uint32_t i = 1; i < mesh->position_count; ++i)
    TEST_EQUAL(mesh->positions[i * 3 + 2], 0.0f, (i));
  TEST(LoadBundledMesh(decl->m_shadowMeshPath) != nullptr, ());
}
}  // namespace night3d_look_tests
