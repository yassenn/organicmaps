#include "testing/testing.hpp"

#include "routing/routing_tests/tools.hpp"

#include "routing/checkpoints.hpp"
#include "routing/index_router.hpp"
#include "routing/route.hpp"
#include "routing/route_style.hpp"
#include "routing/router_delegate.hpp"
#include "routing/routing_callbacks.hpp"
#include "routing/routing_helpers.hpp"

#include "routing_common/num_mwm_id.hpp"

#include "traffic/traffic_cache.hpp"

#include "indexer/classificator_loader.hpp"
#include "indexer/data_source.hpp"

#include "platform/country_file.hpp"

#include "geometry/point_with_altitude.hpp"
#include "geometry/tree4d.hpp"

#include <functional>
#include <map>
#include <memory>
#include <string>
#include <utility>
#include <vector>

// Which routes IndexRouter looks for and offers. The search itself is replaced, no maps are needed.
namespace index_router_style_tests
{
using namespace routing;
using Styles = std::vector<RouteStyle>;

class SearchlessRouter : public IndexRouter
{
public:
  SearchlessRouter(DataSource & dataSource, traffic::TrafficCache const & trafficCache,
                   std::shared_ptr<NumMwmIds> numMwmIds)
    : IndexRouter(VehicleType::Car, false /* loadAltitudes */, [](std::string const &) { return std::string(); },
                  [](m2::PointD const &) { return std::string(); }, [](std::string const &) { return m2::RectD(); },
                  std::move(numMwmIds), std::make_shared<m4::Tree<NumMwmId>>(), trafficCache, dataSource)
  {}

  // Codes of the styles which have no route.
  std::map<RouteStyle, RouterResultCode> m_codes;
  // Roads of the styles, every style has its own one by default.
  std::map<RouteStyle, uint32_t> m_roads;
  std::function<void()> m_onSearch = [] {};
  Styles m_searched;

protected:
  RouterResultCode DoCalculateRoute(Checkpoints const & checkpoints, m2::PointD const &, RouterDelegate const &,
                                    Route & route) override
  {
    auto const style = GetSearchStyle();
    m_searched.push_back(style);
    m_onSearch();
    if (auto const it = m_codes.find(style); it != m_codes.end())
      return it->second;

    auto const roadIt = m_roads.find(style);
    uint32_t const road = roadIt == m_roads.end() ? static_cast<uint32_t>(style) : roadIt->second;
    std::vector<m2::PointD> const path = {checkpoints.GetStart(), checkpoints.GetStart(),
                                          (checkpoints.GetStart() + checkpoints.GetFinish()) / 2.0,
                                          checkpoints.GetFinish()};
    std::vector<RouteSegment> segments;
    RouteSegmentsFrom({{0, road, 0, true}, {0, road, 1, true}, {0, road, 2, true}}, path, {}, {}, segments);
    FillSegmentInfo({5.0, 10.0, 15.0}, segments);
    route.SetGeometry(path.begin(), path.end());
    route.SetRouteSegments(std::move(segments));
    route.SetSubroutes(std::vector<Route::SubrouteAttrs>(
        {Route::SubrouteAttrs(geometry::PointWithAltitude(path.front(), geometry::kDefaultAltitudeMeters),
                              geometry::PointWithAltitude(path.back(), geometry::kDefaultAltitudeMeters), 0, 3)}));
    return RouterResultCode::NoError;
  }
};

class IndexRouterStyleTest
{
public:
  IndexRouterStyleTest()
  {
    classificator::Load();
    auto numMwmIds = std::make_shared<NumMwmIds>();
    numMwmIds->RegisterFile(platform::CountryFile("Test"));
    m_router = std::make_unique<SearchlessRouter>(m_dataSource, m_trafficCache, std::move(numMwmIds));
  }

  RouterResultCode Calculate(RouteStyle style, bool needAlternatives)
  {
    m_router->m_searched.clear();
    m_router->SetRouteStyle(style);
    RoutesResult result;
    auto const code = m_router->CalculateRoute(Checkpoints({0.0, 0.0}, {1.0, 0.0}), {} /* startDirection */,
                                               false /* adjustToPrevRoute */, needAlternatives, m_delegate, result);
    m_offered.clear();
    for (auto const & route : result.m_routes)
      m_offered.push_back(route.GetStyle());
    return code;
  }

  FrozenDataSource m_dataSource;
  traffic::TrafficCache m_trafficCache;
  std::unique_ptr<SearchlessRouter> m_router;
  RouterDelegate m_delegate;
  Styles m_offered;
};

UNIT_CLASS_TEST(IndexRouterStyleTest, IndexRouterStyle_OneSearchForRebuild)
{
  for (uint8_t i = 0; i < static_cast<uint8_t>(RouteStyle::Count); ++i)
  {
    auto const style = static_cast<RouteStyle>(i);
    TEST_EQUAL(Calculate(style, false /* needAlternatives */), RouterResultCode::NoError, ());
    TEST_EQUAL(m_router->m_searched, Styles({style}), ());
    TEST_EQUAL(m_offered, Styles({style}), ());
  }
}

UNIT_CLASS_TEST(IndexRouterStyleTest, IndexRouterStyle_FallBackToMain)
{
  for (auto const code : {RouterResultCode::RouteNotFound, RouterResultCode::RouteNotFoundRedressRouteError})
  {
    m_router->m_codes = {{RouteStyle::Fun, code}};
    TEST_EQUAL(Calculate(RouteStyle::Fun, false /* needAlternatives */), RouterResultCode::NoError, ());
    TEST_EQUAL(m_router->m_searched, Styles({RouteStyle::Fun, RouteStyle::Main}), ());
    TEST_EQUAL(m_offered, Styles({RouteStyle::Main}), ());

    // There is no main route too.
    m_router->m_codes[RouteStyle::Main] = code;
    TEST_EQUAL(Calculate(RouteStyle::Fun, false /* needAlternatives */), code, ());
    TEST_EQUAL(m_router->m_searched, Styles({RouteStyle::Fun, RouteStyle::Main}), ());
    TEST_EQUAL(Calculate(RouteStyle::Main, false /* needAlternatives */), code, ());
    TEST_EQUAL(m_router->m_searched, Styles({RouteStyle::Main}), ());
  }

  // Another style can't help.
  m_router->m_codes = {{RouteStyle::Fun, RouterResultCode::StartPointNotFound}};
  TEST_EQUAL(Calculate(RouteStyle::Fun, false /* needAlternatives */), RouterResultCode::StartPointNotFound, ());
  TEST_EQUAL(m_router->m_searched, Styles({RouteStyle::Fun}), ());
}

UNIT_CLASS_TEST(IndexRouterStyleTest, IndexRouterStyle_NoFallBackIfCancelled)
{
  m_router->m_codes = {{RouteStyle::Fun, RouterResultCode::RouteNotFound}};
  m_router->m_onSearch = [this] { m_delegate.Cancel(); };
  Calculate(RouteStyle::Fun, true /* needAlternatives */);
  TEST_EQUAL(m_router->m_searched, Styles({RouteStyle::Fun}), ());
  TEST(m_offered.empty(), ());
}

UNIT_CLASS_TEST(IndexRouterStyleTest, IndexRouterStyle_FailedStyleIsSearchedOnce)
{
  m_router->m_codes = {{RouteStyle::Fun, RouterResultCode::RouteNotFound}};
  TEST_EQUAL(Calculate(RouteStyle::Fun, true /* needAlternatives */), RouterResultCode::NoError, ());
  TEST_EQUAL(m_router->m_searched,
             Styles({RouteStyle::Fun, RouteStyle::Main, RouteStyle::Alternative, RouteStyle::FuelEfficient,
                     RouteStyle::Relaxing}),
             ());
  TEST_EQUAL(m_offered,
             Styles({RouteStyle::Main, RouteStyle::Alternative, RouteStyle::FuelEfficient, RouteStyle::Relaxing}), ());
}

UNIT_CLASS_TEST(IndexRouterStyleTest, IndexRouterStyle_AlternativeDiffersFromMain)
{
  TEST_EQUAL(Calculate(RouteStyle::Fun, true /* needAlternatives */), RouterResultCode::NoError, ());
  TEST_EQUAL(m_offered,
             Styles({RouteStyle::Fun, RouteStyle::Main, RouteStyle::Alternative, RouteStyle::FuelEfficient,
                     RouteStyle::Relaxing}),
             ());

  m_router->m_roads = {{RouteStyle::Main, 10}, {RouteStyle::Alternative, 10}};
  Calculate(RouteStyle::Fun, true /* needAlternatives */);
  TEST_EQUAL(m_offered, Styles({RouteStyle::Fun, RouteStyle::Main, RouteStyle::FuelEfficient, RouteStyle::Relaxing}),
             ());
  Calculate(RouteStyle::Main, true /* needAlternatives */);
  TEST_EQUAL(m_offered, Styles({RouteStyle::Main, RouteStyle::FuelEfficient, RouteStyle::Fun, RouteStyle::Relaxing}),
             ());
}
}  // namespace index_router_style_tests
