#include "testing/testing.hpp"

#include "map/framework.hpp"
#include "map/hazard_mark.hpp"
#include "map/road_sign_country.hpp"
#include "map/routing_mark.hpp"

#include "drape_frontend/drape_frontend_tests/visual_params_fixture.hpp"

#include "platform/platform.hpp"

#include "geometry/mercator.hpp"

#include "base/file_name_utils.hpp"

#include <string>

namespace hazard_mark_tests
{
using Type = HazardMark::Type;
using df::test_support::VisualParamsFixture;

UNIT_TEST(HazardMark_ClosureHasItsOwnSymbol)
{
  std::string const closure = HazardMark::SymbolName(Type::Closure);
  TEST_NOT_EQUAL(closure, HazardMark::SymbolName(Type::TrafficJam), ());
  TEST_NOT_EQUAL(closure, HazardMark::SymbolName(Type::RedLightCamera), ());
}

// The map shows the same signs as the report sheet: no entry and roadworks.
UNIT_TEST(HazardMark_ClosureAndRoadworksMatchTheReportSheet)
{
  TEST_EQUAL(std::string(HazardMark::SymbolName(Type::Closure)), "scar-sign-closure", ());
  TEST_EQUAL(std::string(HazardMark::SymbolName(Type::Roadworks)), "scar-sign-roadworks", ());
}

UNIT_TEST(HazardMark_RoadworksIsNotAGenericHazard)
{
  std::string const roadworks = HazardMark::SymbolName(Type::Roadworks);
  TEST_NOT_EQUAL(roadworks, HazardMark::SymbolName(Type::Hazard), ());
  TEST_NOT_EQUAL(roadworks, HazardMark::SymbolName(Type::Obstacle), ());
  TEST_NOT_EQUAL(roadworks, HazardMark::SymbolName(Type::Closure), ());
}

UNIT_TEST(HazardMark_RadarBundleTypesHaveOwnGlyphs)
{
  using T = HazardMark::Type;
  std::string const zone = HazardMark::SymbolName(T::DangerZone);
  std::string const eye = HazardMark::SymbolName(T::Surveillance);
  for (auto const t : {T::FixedCamera, T::MobileCamera, T::Hazard, T::RedLightCamera})
  {
    TEST_NOT_EQUAL(zone, HazardMark::SymbolName(t), ());
    TEST_NOT_EQUAL(eye, HazardMark::SymbolName(t), ());
  }
  TEST_NOT_EQUAL(zone, eye, ());
  // Not a camera: never the radar sign.
  TEST(!HazardMark::IsCamera(T::Surveillance), ());
  TEST(!HazardMark::IsCamera(T::DangerZone), ());
}

// The app sends hazard types as numbers (HazardLayerController.ordinalFor): the order is a contract.
UNIT_TEST(HazardMark_PossibleRadarIsType13)
{
  TEST_EQUAL(static_cast<int>(Type::PossibleRadar), 13, ());
  TEST_EQUAL(static_cast<int>(Type::Surveillance), 12, ());
  TEST_EQUAL(static_cast<int>(Type::NoTrucks), 14, ());
  TEST_EQUAL(static_cast<int>(Type::BridgeWithoutHeight), 15, ());
  TEST_EQUAL(static_cast<int>(Type::MaxHeight), 16, ());
  TEST_EQUAL(static_cast<int>(Type::MaxWeight), 17, ());
  TEST_EQUAL(static_cast<int>(Type::MaxAxleWeight), 18, ());
  TEST_EQUAL(static_cast<int>(Type::MaxLength), 19, ());
  TEST_EQUAL(static_cast<int>(Type::MaxWidth), 20, ());
  TEST_EQUAL(static_cast<int>(Type::UnsuitableForTrucks), 21, ());
  TEST_EQUAL(static_cast<int>(Type::WatchedStretch), 22, ());
  TEST_EQUAL(static_cast<int>(Type::MotorwayCamera), 23, ());
  TEST_EQUAL(static_cast<int>(Type::Count), 24, ());
}

// An official radar zone is not a camera at a known place: own sign, never the radar sign.
UNIT_TEST(HazardMark_PossibleRadarHasItsOwnGlyphAndIsNotACamera)
{
  std::string const zone = HazardMark::SymbolName(Type::PossibleRadar);
  TEST_EQUAL(zone, "scar-sign-possible_radar_es", ());
  for (int t = 0; t < static_cast<int>(Type::Count); ++t)
    if (static_cast<Type>(t) != Type::PossibleRadar && static_cast<Type>(t) != Type::WatchedStretch)
      TEST_NOT_EQUAL(zone, HazardMark::SymbolName(static_cast<Type>(t)), (t));
  TEST(!HazardMark::IsCamera(Type::PossibleRadar), ());
}

// Blue on Spanish motorways only: a Moroccan camera keeps the Moroccan sign.
UNIT_TEST(HazardMark_MotorwayCameraIsACameraWithItsOwnSpanishSign)
{
  TEST(HazardMark::IsCamera(Type::MotorwayCamera), ());
  TEST_EQUAL(std::string(HazardMark::SymbolName(Type::MotorwayCamera, false)), "scar-sign-radar_es_motorway", ());
  TEST_EQUAL(std::string(HazardMark::SymbolName(Type::MotorwayCamera, true)),
             HazardMark::SymbolName(Type::FixedCamera, true), ());
}

// While driving, the map's own camera is drawn over the hazard mark of the same camera: it must not hide the blue sign.
UNIT_CLASS_TEST(VisualParamsFixture, HazardMark_CameraOnTheRouteTakesTheBlueSign)
{
  Framework framework({}, false /* loadMaps */);
  auto & bookmarks = framework.GetBookmarkManager();
  auto const at = [](double lat, double lon) { return mercator::FromLatLon(lat, lon); };
  auto session = bookmarks.GetEditSession();
  session.CreateUserMark<HazardMark>(at(41.0, 1.0))->SetHazardType(Type::MotorwayCamera);
  session.CreateUserMark<HazardMark>(at(41.1, 1.0))->SetHazardType(Type::FixedCamera);

  TEST(IsMotorwayCamera(bookmarks, at(41.0001, 1.0)), ());
  TEST(!IsMotorwayCamera(bookmarks, at(41.001, 1.0)), ());
  TEST(!IsMotorwayCamera(bookmarks, at(41.1, 1.0)), ());

  auto * camera = session.CreateUserMark<SpeedCameraMark>(at(41.0, 1.0));
  TEST_EQUAL(camera->GetSymbolNames()->begin()->second, "scar-sign-radar_es", ());
  UpdateSpeedCameraSigns(bookmarks);
  TEST_EQUAL(camera->GetSymbolNames()->size(), 1, ());
  TEST_EQUAL(camera->GetSymbolNames()->begin()->second, "scar-sign-radar_es_motorway", ());
}

UNIT_TEST(HazardMark_TruckMarksHaveTheirOwnGlyphsAndAreNoCameras)
{
  for (auto const type : {Type::NoTrucks, Type::BridgeWithoutHeight, Type::MaxHeight, Type::MaxWeight,
                          Type::MaxAxleWeight, Type::MaxLength, Type::MaxWidth})
  {
    std::string const symbol = HazardMark::SymbolName(type);
    for (int t = 0; t < static_cast<int>(Type::Count); ++t)
      if (static_cast<Type>(t) != type)
        TEST_NOT_EQUAL(symbol, HazardMark::SymbolName(static_cast<Type>(t)), (t));
    TEST(!HazardMark::IsCamera(type), ());
  }
}
// Every sign of the map must be in every atlas: a missing symbol is drawn as nothing at all.
UNIT_TEST(HazardMark_EverySignIsInEveryAtlas)
{
  for (auto const * density : {"mdpi", "hdpi", "xhdpi", "6plus", "xxhdpi", "xxxhdpi"})
    for (auto const * theme : {"light", "dark"})
    {
      auto const file = base::JoinPath("symbols", density, theme, "symbols.xml");
      std::string atlas;
      GetPlatform().GetReader(file)->ReadAsString(atlas);
      for (int t = 0; t < static_cast<int>(Type::Count); ++t)
        for (bool const isMoroccan : {false, true})
        {
          std::string const name = HazardMark::SymbolName(static_cast<Type>(t), isMoroccan);
          TEST(atlas.find("name=\"" + name + "\"") != std::string::npos, (file, name));
        }
    }
}

UNIT_TEST(RoadSignCountry_MoroccoWithoutTheSpanishTowns)
{
  auto const isMoroccan = [](double lat, double lon) { return IsMoroccanRoad(mercator::FromLatLon(lat, lon)); };
  // Rabat, Tangier, Fnideq beside Ceuta, Nador beside Melilla, Oujda, Tarfaya, Laayoune, Dakhla, Figuig.
  TEST(isMoroccan(34.02, -6.84), ());
  TEST(isMoroccan(35.77, -5.80), ());
  TEST(isMoroccan(35.85, -5.36), ());
  TEST(isMoroccan(35.17, -2.93), ());
  TEST(isMoroccan(34.68, -1.91), ());
  TEST(isMoroccan(27.94, -12.92), ());
  TEST(isMoroccan(27.15, -13.20), ());
  TEST(isMoroccan(23.70, -15.93), ());
  TEST(isMoroccan(32.11, -1.23), ());
  // Tarifa, Ceuta, Melilla, Fuerteventura, Las Palmas, Barcelona, Oran.
  TEST(!isMoroccan(36.01, -5.60), ());
  TEST(!isMoroccan(35.89, -5.31), ());
  TEST(!isMoroccan(35.29, -2.94), ());
  TEST(!isMoroccan(28.50, -13.86), ());
  TEST(!isMoroccan(28.12, -15.43), ());
  TEST(!isMoroccan(41.39, 2.17), ());
  TEST(!isMoroccan(35.70, -0.63), ());

  TEST_NOT_EQUAL(std::string(HazardMark::SymbolName(Type::FixedCamera, true)),
                 HazardMark::SymbolName(Type::FixedCamera, false), ());
}
}  // namespace hazard_mark_tests
