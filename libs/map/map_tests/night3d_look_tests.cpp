#include "testing/testing.hpp"

#include "map/framework.hpp"
#include "map/night3d_look.hpp"

#include "drape_frontend/apply_feature_functors.hpp"
#include "drape_frontend/color_constants.hpp"

#include "indexer/classificator_loader.hpp"
#include "indexer/drawing_rules.hpp"
#include "indexer/feature_data.hpp"
#include "indexer/feature_visibility.hpp"
#include "indexer/map_style_reader.hpp"

#include "platform/settings.hpp"

#include "base/scope_guard.hpp"

#include <string>
#include <utility>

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
    TEST(!night3d_look::IsNightShowing(), (style));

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

UNIT_TEST(Night3dLook_ByDayAndByNightAndSwitchesLive)
{
  ResetSettings();
  SCOPE_GUARD(reset, &ResetSettings);

  Framework framework({}, false /* loadMaps */);
  framework.SetMapStyle(MapStyleDefaultLight);
  framework.SetNight3dLook(true);
  TEST(night3d_look::IsEnabled(), ());

  for (auto const & [plain, look] :
       {std::pair{MapStyleDefaultDark, MapStyleDefaultNight3d}, std::pair{MapStyleVehicleDark, MapStyleVehicleNight3d},
        std::pair{MapStyleOutdoorsDark, MapStyleOutdoorsNight3d}, std::pair{MapStyleDefaultLight, MapStyleDefaultDay3d},
        std::pair{MapStyleVehicleLight, MapStyleVehicleDay3d}, std::pair{MapStyleOutdoorsLight, MapStyleOutdoorsDay3d}})
  {
    framework.SetMapStyle(plain);
    TEST_EQUAL(GetStyleReader().GetCurrentStyle(), look, ());
    TEST_EQUAL(framework.GetMapStyle(), plain, ("The UI must keep seeing the plain style"));
    TEST_EQUAL(MapStyleIsDark(look), MapStyleIsDark(plain), ());
    TEST_EQUAL(GetDarkMapStyleVariant(look), MapStyleIsDark(look) ? look : GetDarkMapStyleVariant(plain), ());
    TEST_EQUAL(night3d_look::IsNightShowing(), MapStyleIsDark(plain), ("Navy only at night"));
    TEST(classificator::IsStyleLoaded(look), ());
    bool allow3d = false, buildings = false;
    night3d_look::Override3dMode(allow3d, buildings);
    TEST(allow3d && buildings, (plain));

    // Off and on again without a restart.
    framework.SetNight3dLook(false);
    TEST_EQUAL(GetStyleReader().GetCurrentStyle(), plain, ());
    framework.SetNight3dLook(true);
    TEST_EQUAL(GetStyleReader().GetCurrentStyle(), look, ());

    // Restored after a restart.
    Framework restarted({}, false /* loadMaps */);
    TEST_EQUAL(GetStyleReader().GetCurrentStyle(), look, ());
  }
}

UNIT_TEST(Night3dLook_DayIsTheLightMapWithStrongerBuildings)
{
  ResetSettings();
  SCOPE_GUARD(reset, &ResetSettings);

  for (auto const & [light, day3d] :
       {std::pair{MapStyleDefaultLight, MapStyleDefaultDay3d}, std::pair{MapStyleVehicleLight, MapStyleVehicleDay3d},
        std::pair{MapStyleOutdoorsLight, MapStyleOutdoorsDay3d}})
  {
    for (auto const style : {light, day3d})
      classificator::EnsureStyleLoaded(style);
    auto const & lightRules = drule::GetRules(light);
    auto const & dayRules = drule::GetRules(day3d);
    for (int zoom = 5; zoom <= 19; ++zoom)
      TEST_EQUAL(lightRules.GetBgColor(zoom), dayRules.GetBgColor(zoom), (day3d, zoom));
    for (auto const name : {"Route", "GuiText", "Arrow3D", "ScarHazardCritical"})
    {
      GetStyleReader().SetCurrentStyle(light);
      auto const usual = df::GetColorConstant(name);
      GetStyleReader().SetCurrentStyle(day3d);
      TEST(df::GetColorConstant(name) == usual, (day3d, name));
    }

    auto const brightness = [](MapStyle style, int zoom)
    {
      GetStyleReader().SetCurrentStyle(style);
      feature::TypesHolder building(feature::GeomType::Area);
      building.Add(classif().GetTypeByPath({"building"}));
      drule::KeysT keys;
      feature::GetDrawRule(building, zoom, keys);
      for (auto const & key : keys)
      {
        if (key.m_type != drule::area)
          continue;
        auto const color = df::ToDrapeColor(drule::GetCurrentRules().Find(key)->GetArea()->color);
        return color.GetRed() + color.GetGreen() + color.GetBlue();
      }
      TEST(false, ("Buildings are not drawn", style, zoom));
      return 0;
    };
    for (int const zoom : {16, 17, 18, 19})
      TEST_LESS(brightness(day3d, zoom) + 45, brightness(light, zoom), (day3d, zoom));
  }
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
  TEST(night3d_look::IsNightShowing(), ());
  auto const orange = df::GetColorConstant("transit_line_#FF7A00");
  auto const purple = df::GetColorConstant("transit_line_#AB47FF");
  TEST(orange == usualOrange, ());
  TEST(purple == usualPurple, ());
  TEST(orange == dp::Color(255, 122, 0, 255), ());
  TEST(!(orange == df::GetColorConstant("RouteTrafficG1")), ());
  TEST(!(purple == df::GetColorConstant("Route")), ());
}
}  // namespace night3d_look_tests
