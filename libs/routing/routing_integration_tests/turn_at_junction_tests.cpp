#include "testing/testing.hpp"

#include "routing/routing_integration_tests/routing_test_tools.hpp"

#include "routing/checkpoints.hpp"
#include "routing/route.hpp"
#include "routing/routing_callbacks.hpp"
#include "routing/turns.hpp"

#include "geometry/mercator.hpp"

#include <cmath>
#include <memory>
#include <utility>
#include <vector>

// The nearest road point to a start, a stop or a finish may be exactly a junction. The route has a part of a road
// without length there, which must not produce a turn instruction.
namespace turn_at_junction_tests
{
using namespace routing;
using namespace routing::turns;

// Public places in Rabat and Sale.
ms::LatLon constexpr kSaleMedina{34.0389, -6.8166};
ms::LatLon constexpr kRabatVilleStation{34.0166, -6.8357};
ms::LatLon constexpr kChellah{34.0068, -6.8203};
ms::LatLon constexpr kUdayas{34.0316, -6.8362};
// The point of Hassan Tower on the map. The nearest road point is a junction.
ms::LatLon constexpr kHassanTower{34.0241309, -6.82278206};
// Junctions near Hassan Tower, where a road part of about 1e-9 meters was made because of rounding.
ms::LatLon constexpr kJunction1{34.022430239520546, -6.8238013001069646};
ms::LatLon constexpr kJunction2{34.021823340680854, -6.8229242177525578};
ms::LatLon constexpr kJunction3{34.025133443175228, -6.8217064948507016};

std::vector<ms::LatLon> const kStarts = {kSaleMedina, kRabatVilleStation, kChellah, kUdayas};
std::vector<ms::LatLon> const kPlaces = {kHassanTower, kJunction1, kJunction2, kJunction3};

void TestRoute(VehicleType type, std::vector<ms::LatLon> const & places)
{
  std::vector<m2::PointD> points;
  for (auto const & p : places)
    points.push_back(mercator::FromLatLon(p));

  auto const [route, code] =
      integration::CalculateRoute(integration::GetVehicleComponents(type), Checkpoints(std::move(points)), {});
  TEST_EQUAL(code, RouterResultCode::NoError, (type, places));

  auto const & segments = route->GetRouteSegments();
  TEST(!segments.empty(), (type, places));

  // The arrival is always announced.
  auto const & last = segments.back().GetTurn();
  if (type == VehicleType::Pedestrian)
    TEST_EQUAL(last.m_pedestrianTurn, PedestrianDirection::ReachedYourDestination, (places));
  else
    TEST_EQUAL(last.m_turn, CarDirection::ReachedYourDestination, (type, places));

  // Distances along the route of its ends and stops.
  std::vector<double> stops = {0.0};
  for (size_t i = 0; i < route->GetSubrouteCount(); ++i)
  {
    auto const end = route->GetSubrouteAttrs(i).GetEndSegmentIdx();
    TEST_GREATER(end, 0, (type, places));
    // Two last segments of each subroute are a jump from the road to the stop and a loop at the stop.
    TEST_GREATER(end, 3, (type, places));
    stops.push_back(segments[end - 3].GetDistFromBeginningMeters());
  }

  size_t turnsCount = 0;
  for (size_t i = 0; i + 1 < segments.size(); ++i)
  {
    auto const & turn = segments[i].GetTurn();
    if (turn.IsTurnNone())
      continue;

    ++turnsCount;
    if (turn.m_turn == CarDirection::ReachedYourDestination ||
        turn.m_pedestrianTurn == PedestrianDirection::ReachedYourDestination)
    {
      continue;
    }

    for (double const stop : stops)
    {
      TEST_GREATER(std::fabs(segments[i].GetDistFromBeginningMeters() - stop), 0.01,
                   (type, places, turn, segments[i].GetJunction().ToLatLon()));
    }
  }

  // Turns along the way are still here.
  TEST_GREATER(turnsCount, 2, (type, places));
}

void TestPlaces(VehicleType type)
{
  for (auto const & place : kPlaces)
  {
    for (auto const & start : kStarts)
      TestRoute(type, {start, place});

    TestRoute(type, {place, kChellah});
    TestRoute(type, {kSaleMedina, place, kChellah});
  }
}

UNIT_TEST(Morocco_HassanTower_Bicycle)
{
  TestPlaces(VehicleType::Bicycle);
}

UNIT_TEST(Morocco_HassanTower_Pedestrian)
{
  TestPlaces(VehicleType::Pedestrian);
}

UNIT_TEST(Morocco_HassanTower_Car)
{
  TestPlaces(VehicleType::Car);
}

using Turns = std::vector<std::pair<CarDirection, uint32_t>>;

std::shared_ptr<Route> GetRoute(VehicleType type, std::vector<m2::PointD> points)
{
  auto const [route, code] =
      integration::CalculateRoute(integration::GetVehicleComponents(type), Checkpoints(std::move(points)), {});
  TEST_EQUAL(code, RouterResultCode::NoError, (type));
  return route;
}

Turns GetTurns(Route const & route)
{
  Turns turns;
  for (auto const & s : route.GetRouteSegments())
    if (!s.GetTurn().IsTurnNone())
      turns.emplace_back(s.GetTurn().m_turn, s.GetTurn().m_exitNum);
  return turns;
}

// Makes a stop at every junction of the last roundabout. |expectedWithLap| is for the entry and the exit, if the way
// through these stops has one more lap.
void TestStopsAtRoundabout(VehicleType type, ms::LatLon const & start, ms::LatLon const & finish,
                           Turns const & expected, Turns const & expectedWithLap = {})
{
  auto const from = mercator::FromLatLon(start);
  auto const to = mercator::FromLatLon(finish);
  auto const route = GetRoute(type, {from, to});
  TEST_EQUAL(GetTurns(*route), expected, (type, start));

  auto const & segments = route->GetRouteSegments();
  size_t enterIdx = 0;
  for (size_t i = 0; i < segments.size(); ++i)
    if (segments[i].GetTurn().m_turn == CarDirection::EnterRoundAbout)
      enterIdx = i;

  size_t stopsCount = 0;
  for (size_t i = enterIdx; i < segments.size(); ++i)
  {
    auto const & s = segments[i];
    auto const turn = s.GetTurn().m_turn;
    bool const isEnter = turn == CarDirection::EnterRoundAbout;
    bool const isLeave = turn == CarDirection::LeaveRoundAbout;

    auto const stop = s.GetJunction().GetPoint();
    auto const withStop = GetRoute(type, {from, stop, to});
    ++stopsCount;

    bool const hasLap = withStop->GetTotalDistanceMeters() > route->GetTotalDistanceMeters() + 15.0;
    TEST(!hasLap || ((isEnter || isLeave) && !expectedWithLap.empty()), (type, mercator::ToLatLon(stop)));
    TEST_EQUAL(GetTurns(*withStop), hasLap ? expectedWithLap : expected, (type, mercator::ToLatLon(stop)));

    if (isLeave)
      break;
  }
  TEST_GREATER(stopsCount, 3, (type, start));
}

Turns const kSecondExit = {{CarDirection::EnterRoundAbout, 2},
                           {CarDirection::LeaveRoundAbout, 2},
                           {CarDirection::ReachedYourDestination, 0}};

UNIT_TEST(Spain_RoundaboutStops_Car)
{
  TestStopsAtRoundabout(VehicleType::Car, {41.2385879, 1.80691169}, {41.2436906, 1.80535601},
                        {{CarDirection::EnterRoundAbout, 2},
                         {CarDirection::LeaveRoundAbout, 2},
                         {CarDirection::TurnSlightLeft, 0},
                         {CarDirection::ReachedYourDestination, 0}});
}

// The way through the stops at the entry and at the exit makes one more lap with 3 exits.
UNIT_TEST(Spain_RoundaboutStops_CarWithLap)
{
  TestStopsAtRoundabout(VehicleType::Car, {41.2476111, 1.80568056}, {41.2527393, 1.7959951},
                        {{CarDirection::EnterRoundAbout, 2},
                         {CarDirection::LeaveRoundAbout, 2},
                         {CarDirection::EnterRoundAbout, 2},
                         {CarDirection::LeaveRoundAbout, 2},
                         {CarDirection::ReachedYourDestination, 0}},
                        {{CarDirection::EnterRoundAbout, 2},
                         {CarDirection::LeaveRoundAbout, 2},
                         {CarDirection::EnterRoundAbout, 5},
                         {CarDirection::LeaveRoundAbout, 5},
                         {CarDirection::ReachedYourDestination, 0}});
}

UNIT_TEST(Spain_RoundaboutStops_Bicycle)
{
  TestStopsAtRoundabout(VehicleType::Bicycle, {41.2324541, 1.78875314}, {41.2340618, 1.7810552}, kSecondExit);
}
}  // namespace turn_at_junction_tests
