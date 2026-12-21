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
}  // namespace hazard_mark_tests
