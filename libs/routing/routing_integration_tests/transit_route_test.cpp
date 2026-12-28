#include "testing/testing.hpp"

#include "routing/routing_integration_tests/routing_test_tools.hpp"

#include "routing/timetable_router.hpp"

#include "geometry/mercator.hpp"

#include "base/logging.hpp"
#include "base/timer.hpp"

#include <cstdlib>

namespace transit_route_test
{
using namespace routing;

namespace
{
bool HasTransitStep(TransitRouteInfo const & info, TransitType type)
{
  for (auto const & step : info.m_steps)
    if (step.m_type == type)
      return true;
  return false;
}
}  // namespace

UNIT_TEST(Transit_Moscow_CenterToKotelniki_CrossMwm)
{
  TRouteResult routeResult = integration::CalculateRoute(integration::GetVehicleComponents(VehicleType::Transit),
                                                         mercator::FromLatLon(55.75018, 37.60971), {0.0, 0.0},
                                                         mercator::FromLatLon(55.67245, 37.86130));
  TEST_EQUAL(routeResult.second, RouterResultCode::NoError, ());

  integration::TestRouteLength(*routeResult.first, 22968.6);

  CHECK(routeResult.first, ());
  integration::CheckSubwayExistence(*routeResult.first);
}

UNIT_TEST(Transit_Moscow_DubrovkaToTrtykovskya)
{
  TRouteResult routeResult = integration::CalculateRoute(integration::GetVehicleComponents(VehicleType::Transit),
                                                         mercator::FromLatLon(55.71813, 37.67756), {0.0, 0.0},
                                                         mercator::FromLatLon(55.74089, 37.62831));
  TEST_EQUAL(routeResult.second, RouterResultCode::NoError, ());

  integration::TestRouteLength(*routeResult.first, 7622.19);

  CHECK(routeResult.first, ());
  integration::CheckSubwayExistence(*routeResult.first);
}

UNIT_TEST(Transit_Moscow_NoSubwayTest)
{
  TRouteResult routeResult = integration::CalculateRoute(integration::GetVehicleComponents(VehicleType::Transit),
                                                         mercator::FromLatLon(55.73893, 37.62438), {0.0, 0.0},
                                                         mercator::FromLatLon(55.73470, 37.62617));
  TEST_EQUAL(routeResult.second, RouterResultCode::NoError, ());

  integration::TestRouteLength(*routeResult.first, 604.86);

  CHECK(routeResult.first, ());
  integration::CheckSubwayAbsent(*routeResult.first);
}

// With the bus data, bus 65 beats the subway here: it walks 700 m less and has a lower ETA.
UNIT_TEST(Transit_Piter_FrunzenskyaToPlochadVosstaniya)
{
  auto & components = integration::GetVehicleComponents(VehicleType::Transit);
  TRouteResult routeResult = integration::CalculateRoute(components, mercator::FromLatLon(59.90511, 30.31425),
                                                         {0.0, 0.0}, mercator::FromLatLon(59.93096, 30.35872));
  TEST_EQUAL(routeResult.second, RouterResultCode::NoError, ());
  TEST(routeResult.first, ());

  /// @todo Check https://github.com/organicmaps/organicmaps/issues/1669 for details.
  integration::TestRouteLength(*routeResult.first, 4813.37);
  TEST(HasTransitStep(integration::GetTransitRouteInfo(components, *routeResult.first), TransitType::Bus), ());
}

/// @todo The last pedestrian segment should use a dedicated footway instead of a primary road.
/// Now it happens because:
/// - transit graph snaps on stop_position which is on primary (V2 PT scheme).
/// - there is no footway connection mapped from stop_position -> regular footway.
/// 2 possible solutions:
/// - Generator side: snap transit graph on a real stop instead of stop_position
/// - Client side: Treat a real stop as Gate in routing (they are calculated in ReadTransitTask::Do)
///   and find projection on the nearby footways from this stop.
UNIT_TEST(Transit_Piter_StrangeLastWalk)
{
  TRouteResult const routeResult = integration::CalculateRoute(integration::GetVehicleComponents(VehicleType::Transit),
                                                               mercator::FromLatLon(59.90511, 30.31425), {0.0, 0.0},
                                                               mercator::FromLatLon(59.78014, 30.50036));
  TEST_EQUAL(routeResult.second, RouterResultCode::NoError, ());

  TEST(routeResult.first, ());
  auto const & route = *routeResult.first;

  integration::CheckSubwayExistence(route);
  integration::TestRouteLength(route, 20721.2);
  TEST_LESS(route.GetTotalTimeSec(), 5000, ());
}

// Interesting test after adding buses.
// Main route: walk->bus->walk (long walking segments)
// Alt route: bus->subway->bus->walk (minimal walk distances).
/// @todo Maybe, expect bus->bus->bus->walk shorter and minimal walk distances.
UNIT_TEST(Transit_Vatikan_InterestingAltRoutes)
{
  TRouteResult const routeResult = integration::CalculateRoute(integration::GetVehicleComponents(VehicleType::Transit),
                                                               mercator::FromLatLon(41.89543, 12.41481), {0.0, 0.0},
                                                               mercator::FromLatLon(41.89203, 12.46263));
  TEST_EQUAL(routeResult.second, RouterResultCode::NoError, ());

  TEST(routeResult.first, ());
  auto const & route = *routeResult.first;

  integration::TestRouteLength(route, 6217.61);
  TEST_LESS(route.GetTotalTimeSec(), 3000, ());
}

UNIT_TEST(Transit_Vatikan_CorneliaToOttaviano)
{
  TRouteResult routeResult = integration::CalculateRoute(integration::GetVehicleComponents(VehicleType::Transit),
                                                         mercator::FromLatLon(41.90052, 12.42642), {0.0, 0.0},
                                                         mercator::FromLatLon(41.90414, 12.45640));

  TEST_EQUAL(routeResult.second, RouterResultCode::NoError, ());

  // Use Ottaviano -> Cornelia metro.
  integration::TestRouteLength(*routeResult.first, 4267.9);

  CHECK(routeResult.first, ());
  integration::CheckSubwayExistence(*routeResult.first);
}

UNIT_TEST(Transit_London_PoplarToOval)
{
  TRouteResult routeResult = integration::CalculateRoute(integration::GetVehicleComponents(VehicleType::Transit),
                                                         mercator::FromLatLon(51.50818, -0.01634), {0.0, 0.0},
                                                         mercator::FromLatLon(51.48041, -0.10843));

  TEST_EQUAL(routeResult.second, RouterResultCode::NoError, ());

  integration::TestRouteLength(*routeResult.first, 9421.72);

  CHECK(routeResult.first, ());
  integration::CheckSubwayExistence(*routeResult.first);
}

UNIT_TEST(Transit_London_DeptfordBridgeToCyprus)
{
  TRouteResult routeResult = integration::CalculateRoute(integration::GetVehicleComponents(VehicleType::Transit),
                                                         mercator::FromLatLon(51.47149, -0.030558), {0.0, 0.0},
                                                         mercator::FromLatLon(51.51242, 0.07101));

  TEST_EQUAL(routeResult.second, RouterResultCode::NoError, ());

  // I don't see any bad routing sections here. Make actual value.
  integration::TestRouteLength(*routeResult.first, 12882.2);

  CHECK(routeResult.first, ());
  integration::CheckSubwayExistence(*routeResult.first);
}

UNIT_TEST(Transit_Washington_FoggyToShaw)
{
  TRouteResult routeResult = integration::CalculateRoute(integration::GetVehicleComponents(VehicleType::Transit),
                                                         mercator::FromLatLon(38.89582, -77.04934), {0.0, 0.0},
                                                         mercator::FromLatLon(38.91516, -77.01513));

  TEST_EQUAL(routeResult.second, RouterResultCode::NoError, ());

  // I don't see any bad routing sections here. Make actual value.
  integration::TestRouteLength(*routeResult.first, 5685.82);

  CHECK(routeResult.first, ());
  integration::CheckSubwayExistence(*routeResult.first);
}

UNIT_TEST(Transit_NewYork_GrassmereToPleasantPlains)
{
  TRouteResult routeResult = integration::CalculateRoute(integration::GetVehicleComponents(VehicleType::Transit),
                                                         mercator::FromLatLon(40.60536, -74.07736), {0.0, 0.0},
                                                         mercator::FromLatLon(40.53015, -74.21559));

  TEST_EQUAL(routeResult.second, RouterResultCode::NoError, ());

  // I don't see any bad routing sections here. Make actual value.
  integration::TestRouteLength(*routeResult.first, 17223.2);

  CHECK(routeResult.first, ());
  integration::CheckSubwayExistence(*routeResult.first);
}

// Buenos Aires: transit routing returns a primary route plus a "less-walking / fewer-transfers"
// alternative produced by IndexRouter::CalculateRoute (the alt is computed with a 2x walking +
// 2x transfer penalty). The alternative walks noticeably less than the primary, trading the saved
// walking for more in-transit time.
UNIT_TEST(Transit_BuenosAires_SubwayVsBusAlternative)
{
  TRoutesResult const routesResult = integration::CalculateRoutes(
      integration::GetVehicleComponents(VehicleType::Transit),
      {mercator::FromLatLon(-34.5934571, -58.4051285), mercator::FromLatLon(-34.5592725, -58.4483561)});

  TEST_EQUAL(routesResult.second, RouterResultCode::NoError, ());

  auto const & routes = routesResult.first;
  // A primary route plus exactly one alternative.
  TEST_EQUAL(routes.size(), 2, ());

  auto const & primary = *routes[0];
  auto const & alt = *routes[1];

  for (size_t i = 0; i < routes.size(); ++i)
    LOG(LINFO, ("Transit route", i, "- length:", routes[i]->GetTotalDistanceMeters(), "m, ETA:",
                routes[i]->GetTotalTimeSec(), "s, pedestrian:", integration::GetWalkDistanceMeters(*routes[i]), "m"));

  integration::CheckSubwayExistence(primary);

  // The alternative is the less-walking variant — it walks noticeably less than the primary.
  TEST_LESS(integration::GetWalkDistanceMeters(alt), integration::GetWalkDistanceMeters(primary), ());

  // Reference lengths from a Buenos Aires run; loose tolerance — exact geometry is data-dependent.
  integration::TestRouteLength(primary, 7435.59, 0.1);
  integration::TestRouteLength(alt, 6076.72, 0.1);
}

// Buenos Aires: a short hop served by two buses (41 and 118BA) sharing the same stops. The default
// route just walks (faster for such a short distance), so we raise the transit walking penalty to
// force the bus, then build the Place Page breakdown with the real TransitRouteDisplay and verify the
// bus step lists BOTH parallel line numbers ("41, 118BA", see GetSharedLineNumbers).
UNIT_TEST(Transit_BuenosAires_ParallelBusNumbers)
{
  auto & components = integration::GetVehicleComponents(VehicleType::Transit);
  auto const res = integration::CalculateRoutes(
      components, {mercator::FromLatLon(-34.5817871, -58.4157548), mercator::FromLatLon(-34.5872421, -58.3976276)});

  TEST_EQUAL(res.second, RouterResultCode::NoError, ());
  TEST(!res.first.empty(), ());

  TransitRouteInfo const info = integration::GetTransitRouteInfo(components, *res.first[0]);

  // The whole bus leg is a single step (same board/alight for both lines, even if intermediate stops
  // differ) listing both parallel lines.
  size_t busSteps = 0;
  for (auto const & step : info.m_steps)
  {
    if (step.m_type != TransitType::Bus)
      continue;
    ++busSteps;
    TEST_EQUAL(step.m_number, "41, 118BA", ());
  }
  TEST_EQUAL(busSteps, 1, ("The direct leg must be one merged step listing both parallel buses."));
}

// Belarus, Minsk: checks the pedestrian (walking) lengths of a transit route, and documents how the
// boarding gate's road attachment shapes the first walking leg.
//
// The transit and pedestrian routers use the SAME pedestrian model and estimator, so footway
// preference is identical. The walk must reach the bus through the gate's road attachment (its
// |bestPedestrianSegment|), which the generator's CalculateBestPedestrianSegments picks as the gate's
// geometrically NEAREST routable segment by distance, ignoring highway class. Here that is a
// highway=secondary whose end junction coincides with the stop, so the first leg reaches that
// junction along the parallel footways (~118 m) rather than walking the secondary itself, the same
// path a standalone pedestrian search to the stop point takes.
UNIT_TEST(Transit_Minsk_PedestrianLegToGate)
{
  TRoutesResult const routesResult = integration::CalculateRoutes(
      integration::GetVehicleComponents(VehicleType::Transit),
      {mercator::FromLatLon(53.8880136, 27.4282779), mercator::FromLatLon(53.906727, 27.4542114)});

  TEST_EQUAL(routesResult.second, RouterResultCode::NoError, ());
  TEST(!routesResult.first.empty(), ());

  auto const & route = *routesResult.first[0];
  integration::CheckSubwayExistence(route);
  integration::TestRouteLength(route, 3514.87, 0.1);

  // First subroute: the walk from the start to the first boarding along the footways (see above).
  auto const & segs = route.GetRouteSegments();
  size_t firstTransit = segs.size();
  for (size_t i = 0; i < segs.size(); ++i)
  {
    if (segs[i].HasTransitInfo())
    {
      firstTransit = i;
      break;
    }
  }
  TEST_LESS(firstTransit, segs.size(), ("Route doesn't use transit."));
  double const startWalk = segs[firstTransit - 1].GetDistFromBeginningMeters();
  TEST_ALMOST_EQUAL_ABS(startWalk, 118.4, 10.0, ());

  // Total walking length of the transit route (first leg + the short hop off the bus at the end).
  TEST_ALMOST_EQUAL_ABS(integration::GetWalkDistanceMeters(route), 247.1, 20.0, ());
}

namespace
{
// Checks the walking legs at the very start and end of a transit route. The pedestrian leg to the
// first boarding stop (and from the last alighting stop) should stay close to the straight-line
// distance — it must not detour to a far feature junction and back. See the SPb snapping bug.
void TestTransitStartEndWalk(Route const & route, m2::PointD const & start, m2::PointD const & finish, double maxFactor)
{
  auto const & segs = route.GetRouteSegments();
  size_t firstTransit = segs.size(), lastTransit = segs.size();
  for (size_t i = 0; i < segs.size(); ++i)
  {
    if (segs[i].HasTransitInfo())
    {
      if (firstTransit == segs.size())
        firstTransit = i;
      lastTransit = i;
    }
  }
  TEST_LESS(firstTransit, segs.size(), ("Route doesn't use transit at all."));
  TEST_GREATER(firstTransit, 0, ());

  // Boarding point = start junction of the first transit segment = end junction of the previous one.
  auto const boardPt = segs[firstTransit - 1].GetJunction().GetPoint();
  double const walkToBoard = segs[firstTransit - 1].GetDistFromBeginningMeters();
  double const directToBoard = mercator::DistanceOnEarth(start, boardPt);

  // Alighting point = end junction of the last transit segment.
  auto const alightPt = segs[lastTransit].GetJunction().GetPoint();
  double const walkFromAlight = route.GetTotalDistanceMeters() - segs[lastTransit].GetDistFromBeginningMeters();
  double const directFromAlight = mercator::DistanceOnEarth(alightPt, finish);

  LOG(LINFO, ("Transit start walk:", walkToBoard, "m (direct", directToBoard, "m), end walk:", walkFromAlight,
              "m (direct", directFromAlight, "m)"));

  TEST_LESS(walkToBoard, maxFactor * directToBoard, ());
  TEST_LESS(walkFromAlight, maxFactor * directFromAlight, ());
}
}  // namespace

// St. Petersburg: a bus route whose start/finish stops are right next to the checkpoints. The
// pedestrian legs onto/off the bus must not detour to a far highway junction and back.
UNIT_TEST(Transit_SPb_StartEndSnapping)
{
  Checkpoints const cp(mercator::FromLatLon(59.933578, 30.437052), mercator::FromLatLon(59.935438, 30.498636));

  auto const res = integration::CalculateRoutes(integration::GetVehicleComponents(VehicleType::Transit), cp);
  TEST_EQUAL(res.second, RouterResultCode::NoError, ());
  TEST(!res.first.empty(), ());

  TestTransitStartEndWalk(*res.first[0], cp.GetStart(), cp.GetFinish(), 2.0 /* maxFactor */);
}

// Singapore: the start is ~60 m from a bus 82 stop, 650 m from the NEL subway. The primary route is
// subway + bus 22; the alternative (less-walking / fewer-transfers) route rides bus 82 and transfers
// to bus 22, walking a quarter of what the primary walks. Verifies the alternative is generated and
// that its bus legs are, in order, bus 82 then bus 22; the second leg also lists the parallel 853
// and 853M on the shared segment, see GetSharedLineNumbers.
UNIT_TEST(Transit_Singapore_Bus82To22Alternative)
{
  auto & components = integration::GetVehicleComponents(VehicleType::Transit);
  auto const res = integration::CalculateRoutes(
      components, {mercator::FromLatLon(1.38110, 103.89722), mercator::FromLatLon(1.361733, 103.851884)});

  TEST_EQUAL(res.second, RouterResultCode::NoError, ());
  auto const & routes = res.first;
  // A primary route plus exactly one alternative.
  TEST_EQUAL(routes.size(), 2, ());

  TEST_LESS(integration::GetWalkDistanceMeters(*routes[1]), integration::GetWalkDistanceMeters(*routes[0]), ());

  TransitRouteInfo const info = integration::GetTransitRouteInfo(components, *routes[1]);

  std::vector<std::string> busNumbers;
  for (auto const & step : info.m_steps)
    if (step.m_type == TransitType::Bus)
      busNumbers.push_back(step.m_number);

  TEST_EQUAL(busNumbers, std::vector<std::string>({"82", "22, 853, 853M"}), ());
}

// Warsaw: a short trip across the centre where trams 4, 16 and 18 run directly between the
// checkpoints, while the M1 subway needs a ~600 m walk at the end. Bus and tram gates are stop
// positions on the carriageway, so the hop from the sidewalk and the piece of sidewalk up to the next
// junction must be priced as regular walking (not offroad) -> prefer tram.
UNIT_TEST(Transit_Warsaw_TramVsSubway)
{
  auto & components = integration::GetVehicleComponents(VehicleType::Transit);
  auto const res = integration::CalculateRoutes(
      components, {mercator::FromLatLon(52.230526, 21.0112323), mercator::FromLatLon(52.2177522, 21.0209975)});
  TEST_EQUAL(res.second, RouterResultCode::NoError, ());
  TEST(!res.first.empty(), ());

  auto const & route = *res.first[0];
  integration::TestRouteLength(route, 1816.39, 0.05);
  TEST_LESS(integration::GetWalkDistanceMeters(route), 350.0, ());
  TEST(HasTransitStep(integration::GetTransitRouteInfo(components, route), TransitType::Tram), ());
}

// Spain and Morocco: public transport is more than the subway. Granada's map has bus lines only.
UNIT_TEST(Transit_Granada_BusOnly)
{
  auto & components = integration::GetVehicleComponents(VehicleType::Transit);
  auto const res =
      integration::CalculateRoutes(components, {mercator::FromLatLon(37.1773, -3.5986),
                                                mercator::FromLatLon(37.1480, -3.6090)});
  TEST_EQUAL(res.second, RouterResultCode::NoError, ());
  TEST(!res.first.empty(), ());

  auto const info = integration::GetTransitRouteInfo(components, *res.first[0]);
  TEST(HasTransitStep(info, TransitType::Bus), (info.m_steps));
  TEST(!HasTransitStep(info, TransitType::Subway), (info.m_steps));
}

UNIT_TEST(Transit_Zaragoza_Tram)
{
  auto & components = integration::GetVehicleComponents(VehicleType::Transit);
  // Next to the stops Plaza Espana and Mago de Oz of line 1.
  auto const res =
      integration::CalculateRoutes(components, {mercator::FromLatLon(41.6525, -0.8806),
                                                mercator::FromLatLon(41.6172, -0.9336)});
  TEST_EQUAL(res.second, RouterResultCode::NoError, ());
  TEST(!res.first.empty(), ());

  auto const info = integration::GetTransitRouteInfo(components, *res.first[0]);
  TEST(HasTransitStep(info, TransitType::Tram), (info.m_steps));
}

UNIT_TEST(Transit_Casablanca_Tram)
{
  auto & components = integration::GetVehicleComponents(VehicleType::Transit);
  auto const res =
      integration::CalculateRoutes(components, {mercator::FromLatLon(33.5895, -7.5910),
                                                mercator::FromLatLon(33.5530, -7.6550)});
  TEST_EQUAL(res.second, RouterResultCode::NoError, ());
  TEST(!res.first.empty(), ());

  auto const info = integration::GetTransitRouteInfo(components, *res.first[0]);
  TEST(HasTransitStep(info, TransitType::Tram), (info.m_steps));
}

/// The tests own their routers, TimetableRouter wants its own.
class SharedRouter : public IRouter
{
public:
  explicit SharedRouter(IRouter & router) : m_router(router) {}
  std::string GetName() const override { return m_router.GetName(); }
  void ClearState() override { m_router.ClearState(); }
  void SetGuides(GuidesTracks && guides) override { m_router.SetGuides(std::move(guides)); }
  void KeepGraph(bool isKept) override { m_router.KeepGraph(isKept); }
  RouterResultCode CalculateRoute(Checkpoints const & checkpoints, m2::PointD const & direction, bool adjust,
                                  bool needAlternatives, RouterDelegate const & delegate,
                                  RoutesResult & result) override
  {
    return m_router.CalculateRoute(checkpoints, direction, adjust, needAlternatives, delegate, result);
  }
  bool FindClosestProjectionToRoad(m2::PointD const & point, m2::PointD const & direction, double radius,
                                   EdgeProj & proj) override
  {
    return m_router.FindClosestProjectionToRoad(point, direction, radius, proj);
  }

private:
  IRouter & m_router;
};

/// Needs real timetables: a folder in SCAR_TIMETABLES and a time in SCAR_TIMETABLES_DATE (seconds, UTC).
UNIT_TEST(Transit_Timetable_Sevilla)
{
  char const * const folder = std::getenv("SCAR_TIMETABLES");
  char const * const date = std::getenv("SCAR_TIMETABLES_DATE");
  if (!folder || !date)
  {
    LOG(LINFO, ("Skipped, there are no timetables."));
    return;
  }
  auto const store = std::make_shared<TimetableStore>(folder);
  store->SetTime({false, false, std::atoll(date)});
  auto const share = [](VehicleType type)
  { return std::make_unique<SharedRouter>(integration::GetVehicleComponents(type).GetRouter()); };
  TimetableRouter router(store, share(VehicleType::Transit), [&share] { return share(VehicleType::Pedestrian); });

  // From the Alameda de Hercules to the hospital Virgen del Rocio.
  Checkpoints const points(mercator::FromLatLon(37.3990, -5.9940), mercator::FromLatLon(37.3610, -5.9810));
  RouterDelegate delegate;
  RoutesResult result;
  base::Timer timer;
  TEST_EQUAL(router.CalculateRoute(points, {}, false, true, delegate, result), RouterResultCode::NoError, ());
  LOG(LINFO, ("Found in", timer.ElapsedMilliseconds(), "ms,", result.m_routes.size(), "routes"));
  TEST(result.m_timetableStatus == TimetableStatus::Trips, ());
  for (auto const & route : result.m_routes)
  {
    auto const & trip = route.GetTimetableTrip();
    if (!trip)
    {
      LOG(LINFO, ("From the map:", route.GetTotalTimeSec() / 60, "min"));
      continue;
    }
    TEST_GREATER_OR_EQUAL(trip->m_start, std::atoll(date), ());
    int64_t last = trip->m_start;
    for (auto const & leg : trip->m_legs)
    {
      LOG(LINFO, (leg.m_isWalk ? "walk" : leg.m_line, (leg.m_start - trip->m_start) / 60, "-",
                  (leg.m_end - trip->m_start) / 60, "min,", leg.m_meters, "m"));
      TEST_GREATER_OR_EQUAL(leg.m_start, last, ());
      TEST_GREATER_OR_EQUAL(leg.m_end, leg.m_start, ());
      // Each walk is measured on the map, and nobody has to run.
      TEST(!leg.m_isEstimate, ());
      if (leg.m_isWalk && leg.m_end > leg.m_start)
        TEST_LESS(leg.m_meters / (leg.m_end - leg.m_start), 2.0, ());
      last = leg.m_end;
    }
    TEST(route.GetRouteSegments().back().GetJunction().GetPoint().EqualDxDy(points.GetFinish(), 1e-5), ());
  }
}
}  // namespace transit_route_test
