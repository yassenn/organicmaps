#include "testing/testing.hpp"

#include "routing/drive_style/drive_style.hpp"
#include "routing/drive_style/extra_routes.hpp"
#include "routing/drive_style/round_trip_planner.hpp"

#include "geometry/distance_on_sphere.hpp"

#include <cmath>

namespace routing
{
namespace drivestyle
{
namespace
{
SegmentTraits MakeTraits(HighwayType highwayType, double curviness = 0.0, double climbPerKmM = 0.0,
                         ScenicMask scenic = kScenicNone, bool inCity = false)
{
  SegmentTraits t;
  t.distanceM = 1000.0;
  t.hasHighwayType = true;
  t.highwayType = highwayType;
  t.curviness = curviness;
  t.climbPerKmM = climbPerKmM;
  t.scenic = scenic;
  t.isInCity = inCity;
  return t;
}
}  // namespace

UNIT_TEST(ExtraRoutes_OnlyWithinTimeBudget)
{
  // A short trip keeps its extra routes.
  TEST(HasTimeForExtraRoute(0.8 /* elapsedSec */, 0.5 /* mainSearchSec */), ());
  TEST(HasTimeForExtraRoute(kExtraRoutesBudgetSec - 1.0, 1.0), ());
  // One more search would run over the budget.
  TEST(!HasTimeForExtraRoute(kExtraRoutesBudgetSec - 1.0, 1.1), ());
  // A long search leaves no time for extras, whatever the alternative cost.
  TEST(!HasTimeForExtraRoute(8.0, 8.0), ());
}

// Normal never changes the weight; the scorer is a no-op baseline.
UNIT_TEST(DriveStyle_NormalIsNoOp)
{
  for (double const curviness : {0.0, 0.5, 1.0})
    for (HighwayType const hw : {HighwayType::HighwayResidential, HighwayType::HighwayMotorway})
      TEST_EQUAL(CalcWeightFactor(DriveStyle::Normal, MakeTraits(hw, curviness)), 1.0, ());
}

// Fun: motorways (and other fast arterial roads) cost more, while curvature and climbing cost less.
UNIT_TEST(DriveStyle_FunAvoidsHighwaysAndRewardsCurves)
{
  auto const highway = MakeTraits(HighwayType::HighwayMotorway);
  auto const residential = MakeTraits(HighwayType::HighwayResidential);
  TEST_GREATER(CalcWeightFactor(DriveStyle::Fun, highway), CalcWeightFactor(DriveStyle::Fun, residential), ());

  auto const straight = MakeTraits(HighwayType::HighwaySecondary, 0.0 /* curviness */);
  auto const curvy = MakeTraits(HighwayType::HighwaySecondary, 1.0 /* curviness */);
  TEST_GREATER(CalcWeightFactor(DriveStyle::Fun, straight), CalcWeightFactor(DriveStyle::Fun, curvy), ());

  auto const flat = MakeTraits(HighwayType::HighwaySecondary, 0.0, 0.0 /* climbPerKmM */);
  auto const steep = MakeTraits(HighwayType::HighwaySecondary, 0.0, 120.0 /* climbPerKmM */);
  TEST_GREATER(CalcWeightFactor(DriveStyle::Fun, flat), CalcWeightFactor(DriveStyle::Fun, steep), ());
}

// Relaxing: scenic roads cost less, while twisty roads (many turns) cost more.
UNIT_TEST(DriveStyle_RelaxingRewardsScenicAndPenalizesTurns)
{
  auto const plain = MakeTraits(HighwayType::HighwaySecondary);
  auto const scenic = MakeTraits(HighwayType::HighwaySecondary, 0.0, 0.0, kScenicWater | kScenicPark);
  TEST_GREATER(CalcWeightFactor(DriveStyle::Relaxing, plain), CalcWeightFactor(DriveStyle::Relaxing, scenic), ());

  auto const straight = MakeTraits(HighwayType::HighwaySecondary, 0.0, 0.0, kScenicWater);
  auto const curvy = MakeTraits(HighwayType::HighwaySecondary, 1.0, 0.0, kScenicWater);
  TEST_GREATER(CalcWeightFactor(DriveStyle::Relaxing, curvy), CalcWeightFactor(DriveStyle::Relaxing, straight), ());

  // A more scenic road is favoured even more than a less scenic one.
  auto const oneFlag = MakeTraits(HighwayType::HighwaySecondary, 0.0, 0.0, kScenicForest);
  auto const twoFlags = MakeTraits(HighwayType::HighwaySecondary, 0.0, 0.0, kScenicForest | kScenicViewpoint);
  TEST_GREATER(CalcWeightFactor(DriveStyle::Relaxing, oneFlag), CalcWeightFactor(DriveStyle::Relaxing, twoFlags), ());
}

// The planner is a pure function of its seed: same params -> same loop.
UNIT_TEST(RoundTripPlanner_IsDeterministic)
{
  RoundTripParams const params{{55.75, 37.62}, DriveStyle::Fun, 30000.0, 3, 42};
  auto const a = BuildRoundTrip(params);
  auto const b = BuildRoundTrip(params);

  TEST_EQUAL(a.waypoints.size(), 3, ());
  TEST_EQUAL(a.waypoints.size(), b.waypoints.size(), ());
  for (size_t i = 0; i < a.waypoints.size(); ++i)
  {
    TEST_ALMOST_EQUAL_ABS(a.waypoints[i].m_lat, b.waypoints[i].m_lat, 1e-12, ());
    TEST_ALMOST_EQUAL_ABS(a.waypoints[i].m_lon, b.waypoints[i].m_lon, 1e-12, ());
  }
  TEST_ALMOST_EQUAL_ABS(a.approxLoopLengthM, b.approxLoopLengthM, 1e-6, ());
}

// The loop length stays in the ballpark of the requested distance, and every via-point is roughly a
// loop-radius away from the start (i.e. it really is a loop around the start, not a one-way trip).
UNIT_TEST(RoundTripPlanner_ApproximatesRequestedDistance)
{
  double const targetM = 20000.0;
  RoundTripParams const params{{48.85, 2.35}, DriveStyle::Relaxing, targetM, 3, 7};
  auto const plan = BuildRoundTrip(params);

  TEST_EQUAL(plan.waypoints.size(), 3, ());
  TEST_GREATER(plan.approxLoopLengthM, 0.4 * targetM, (plan.approxLoopLengthM));
  TEST_LESS(plan.approxLoopLengthM, 1.4 * targetM, (plan.approxLoopLengthM));

  double const radiusM = targetM / (2.0 * 3.14159265358979323846);
  for (auto const & waypoint : plan.waypoints)
  {
    double const d = ms::DistanceOnEarth(params.start, waypoint);
    TEST_GREATER(d, 0.6 * radiusM, (d));
    TEST_LESS(d, 1.4 * radiusM, (d));
  }
}

// A non-positive distance or zero via count yields no waypoints rather than a degenerate loop.
UNIT_TEST(RoundTripPlanner_RejectsInvalidRequests)
{
  TEST(BuildRoundTrip({{0.0, 0.0}, DriveStyle::Normal, 0.0, 3, 1}).waypoints.empty(), ());
  TEST(BuildRoundTrip({{0.0, 0.0}, DriveStyle::Normal, 5000.0, 0, 1}).waypoints.empty(), ());
}

}  // namespace drivestyle
}  // namespace routing
