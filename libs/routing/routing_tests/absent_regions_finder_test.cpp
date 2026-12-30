#include "testing/testing.hpp"

#include "routing/absent_regions_finder.hpp"
#include "routing/checkpoints.hpp"
#include "routing/router_delegate.hpp"

#include "routing_common/num_mwm_id.hpp"

#include "indexer/data_source.hpp"

#include "geometry/point2d.hpp"

#include <memory>
#include <set>
#include <string>
#include <vector>

namespace absent_regions_finder_test
{
using namespace routing;

// One region: everything to the right of zero. The rest is the open sea.
RouterResultCode GetCode(std::vector<m2::PointD> points)
{
  FrozenDataSource dataSource;
  AbsentRegionsFinder finder([](m2::PointD const & pt) { return std::string(pt.x > 0.0 ? "Region" : ""); },
                             [](std::string const &) { return true; }, std::make_shared<NumMwmIds>(), dataSource);
  RouterDelegate const delegate;
  return finder.GenerateAbsentRegions(Checkpoints(std::move(points)), delegate);
}

UNIT_TEST(AbsentRegions_PointInTheSeaIsNoSystemError)
{
  m2::PointD const land(1.0, 1.0);
  m2::PointD const sea(-1.0, 1.0);
  TEST_EQUAL(GetCode({land, {2.0, 1.0}}), RouterResultCode::NoError, ());
  TEST_EQUAL(GetCode({sea, land}), RouterResultCode::StartPointNotFound, ());
  TEST_EQUAL(GetCode({land, sea}), RouterResultCode::EndPointNotFound, ());
  TEST_EQUAL(GetCode({land, sea, land}), RouterResultCode::IntermediatePointNotFound, ());
}

UNIT_TEST(AbsentRegions_NoMapIsOfferedForAPointInTheSea)
{
  FrozenDataSource dataSource;
  AbsentRegionsFinder finder([](m2::PointD const & pt) { return std::string(pt.x > 0.0 ? "Region" : ""); },
                             [](std::string const &) { return false; }, std::make_shared<NumMwmIds>(), dataSource);
  RouterDelegate const delegate;
  Checkpoints const toSea(std::vector<m2::PointD>{{1.0, 1.0}, {-1.0, 1.0}});
  TEST_EQUAL(finder.GenerateAbsentRegions(toSea, delegate), RouterResultCode::EndPointNotFound, ());
  TEST(finder.GetAbsentRegions().empty(), ());

  Checkpoints const onLand(std::vector<m2::PointD>{{1.0, 1.0}, {2.0, 1.0}});
  TEST_EQUAL(finder.GenerateAbsentRegions(onLand, delegate), RouterResultCode::NeedMoreMaps, ());
  TEST_EQUAL(finder.GetAbsentRegions(), std::set<std::string>{"Region"}, ());
}

UNIT_TEST(AbsentRegions_WayRoundTheSeaIsNoBetterRoute)
{
  // Algeciras to Ceuta: a ferry of some 40 km, or thousands of km of roads round the Mediterranean.
  TEST(!AbsentRegionsFinder::IsBetterRoutePossible(40'000.0, 9'000'000.0), ());
  // The missing map of a neighbour may well give a faster road.
  TEST(AbsentRegionsFinder::IsBetterRoutePossible(300'000.0, 280'000.0), ());
  TEST(AbsentRegionsFinder::IsBetterRoutePossible(300'000.0, 500'000.0), ());
  // Nothing is found yet: every map may help.
  TEST(AbsentRegionsFinder::IsBetterRoutePossible(0.0, 9'000'000.0), ());
}
}  // namespace absent_regions_finder_test
