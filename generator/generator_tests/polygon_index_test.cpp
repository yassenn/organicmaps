#include "testing/testing.hpp"

#include "generator/polygon_index.hpp"

#include "geometry/region2d.hpp"

#include <cmath>
#include <random>
#include <vector>

namespace polygon_index_test
{
void TestSameAsRegion(std::vector<m2::PointD> const & polygon)
{
  m2::RegionD const region(polygon.begin(), polygon.end());
  generator::PolygonIndex const index(polygon);

  size_t inside = 0;
  auto const check = [&](m2::PointD const & pt)
  {
    bool const expected = region.Contains(pt);
    TEST_EQUAL(index.Contains(pt), expected, (pt, polygon.size()));
    inside += expected;
  };

  auto const rect = region.GetRect();
  std::mt19937 rnd(42);
  std::uniform_real_distribution<double> x(rect.minX(), rect.maxX()), y(rect.minY(), rect.maxY());
  std::uniform_int_distribution<size_t> vertex(0, polygon.size() - 1);
  for (size_t i = 0; i < 5000; ++i)
  {
    m2::PointD const pt(x(rnd), y(rnd));
    m2::PointD const & v = polygon[vertex(rnd)];
    m2::PointD const & w = polygon[vertex(rnd)];
    check(pt);
    // Vertices, points nearby, on the same latitude and in the middle.
    check(v);
    check(v + m2::PointD(5.0E-10, -5.0E-10));
    check(v + m2::PointD(0, 2.0E-9));
    check({pt.x, v.y});
    check((v + w) / 2.0);
  }
  for (size_t i = 1; i < polygon.size(); ++i)
    check((polygon[i - 1] + polygon[i]) / 2.0);

  TEST_GREATER(inside, 0, ());
}

UNIT_TEST(PolygonIndex_SameAsRegion)
{
  TestSameAsRegion({{0, 0}, {0, 1}, {1, 1}, {1, 0}, {0, 0}});
  TestSameAsRegion({{0, 0}, {1, 2}, {2, 0}});
  // Many horizontal edges.
  TestSameAsRegion({{0, 0}, {0, 3}, {1, 3}, {1, 1}, {2, 1}, {2, 3}, {3, 3}, {3, 0}, {0, 0}});

  // A coast with bays, and a comb where all edges are as high as the polygon.
  std::vector<m2::PointD> coast, comb;
  int constexpr kCount = 3000;
  for (int i = 0; i < kCount; ++i)
  {
    double const angle = 2 * math::pi * i / kCount;
    double const radius = 1.0 + 0.6 * std::sin(17 * angle) + 0.05 * std::sin(501 * angle);
    coast.emplace_back(radius * std::cos(angle), radius * std::sin(angle));
    comb.emplace_back(0.001 * i, i % 2);
  }
  coast.push_back(coast.front());
  comb.emplace_back(0.001 * kCount, -1);
  comb.emplace_back(0, -1);
  comb.push_back(comb.front());
  TestSameAsRegion(coast);
  TestSameAsRegion(comb);
}
}  // namespace polygon_index_test
