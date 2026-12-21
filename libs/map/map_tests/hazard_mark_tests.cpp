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
}  // namespace hazard_mark_tests
