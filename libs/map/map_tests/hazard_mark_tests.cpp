#include "testing/testing.hpp"

#include "map/hazard_mark.hpp"

#include <string>

namespace hazard_mark_tests
{
using Type = HazardMark::Type;

UNIT_TEST(HazardMark_ClosureHasItsOwnSymbol)
{
  std::string const closure = HazardMark::SymbolName(Type::Closure);
  TEST_NOT_EQUAL(closure, HazardMark::SymbolName(Type::TrafficJam), ());
  TEST_NOT_EQUAL(closure, HazardMark::SymbolName(Type::RedLightCamera), ());
}

// The map shows the same pictures as the report sheet: a no-entry disc and a cone.
UNIT_TEST(HazardMark_ClosureAndRoadworksMatchTheReportSheet)
{
  TEST_EQUAL(std::string(HazardMark::SymbolName(Type::Closure)), "scar-hazard-closure", ());
  TEST_EQUAL(std::string(HazardMark::SymbolName(Type::Roadworks)), "scar-hazard-roadworks", ());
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
  // Not a camera: drawn on a plate, never as the red speed-camera tile.
  TEST(!HazardMark::IsCamera(T::Surveillance), ());
  TEST(!HazardMark::IsCamera(T::DangerZone), ());
}

// The app sends hazard types as numbers (HazardLayerController.ordinalFor): the order is a contract.
UNIT_TEST(HazardMark_PossibleRadarIsType13)
{
  TEST_EQUAL(static_cast<int>(Type::PossibleRadar), 13, ());
  TEST_EQUAL(static_cast<int>(Type::Surveillance), 12, ());
  TEST_EQUAL(static_cast<int>(Type::Count), 14, ());
}

// An official radar zone is not a camera at a known place: own glyph, never the red camera tile.
UNIT_TEST(HazardMark_PossibleRadarHasItsOwnGlyphAndIsNotACamera)
{
  std::string const zone = HazardMark::SymbolName(Type::PossibleRadar);
  TEST_EQUAL(zone, "scar-hazard-possible_radar", ());
  for (int t = 0; t < static_cast<int>(Type::Count); ++t)
    if (static_cast<Type>(t) != Type::PossibleRadar)
      TEST_NOT_EQUAL(zone, HazardMark::SymbolName(static_cast<Type>(t)), (t));
  TEST(!HazardMark::IsCamera(Type::PossibleRadar), ());
}
}  // namespace hazard_mark_tests
