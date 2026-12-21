#include "testing/testing.hpp"

#include "map/hazard_mark.hpp"

#include <string>

namespace hazard_mark_tests
{
UNIT_TEST(HazardMark_ClosureHasItsOwnSymbol)
{
  std::string const closure = HazardMark::SymbolName(HazardMark::Type::Closure);
  TEST_NOT_EQUAL(closure, HazardMark::SymbolName(HazardMark::Type::TrafficJam), ());
  TEST_NOT_EQUAL(closure, HazardMark::SymbolName(HazardMark::Type::RedLightCamera), ());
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
}  // namespace hazard_mark_tests
