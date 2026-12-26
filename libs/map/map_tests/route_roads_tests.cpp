#include "testing/testing.hpp"

#include "map/route_roads.hpp"

#include <string>
#include <vector>

namespace route_roads_tests
{
std::string Encode(std::vector<std::string> const & refs)
{
  return route_roads::EncodeRefs(refs.size(), [&refs](size_t i) -> std::string const & { return refs[i]; });
}

UNIT_TEST(RouteRoads_RunsOfEqualNeighbours)
{
  TEST_EQUAL(Encode({}), "", ());
  TEST_EQUAL(Encode({"", "N-340", "N-340", "", "A-7;E-15", "N-340"}), "1\t\n2\tN-340\n1\t\n1\tA-7;E-15\n1\tN-340\n", ());
  // A separator inside a ref cannot break the rows.
  TEST_EQUAL(Encode({"N\t1\n", "N\t1\n"}), "2\tN 1 \n", ());
}
}  // namespace route_roads_tests
