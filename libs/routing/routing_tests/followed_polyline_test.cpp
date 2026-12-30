#include "testing/testing.hpp"

#include "routing/base/followed_polyline.hpp"

#include "geometry/mercator.hpp"
#include "geometry/polyline2d.hpp"

#include <vector>

namespace followed_polyline_test
{
using namespace routing;

namespace
{
static m2::PolylineD const kTestDirectedPolyline1(std::vector<m2::PointD>{{0.0, 0.0}, {3.0, 0.0}, {5.0, 0.0}});
static m2::PolylineD const kTestDirectedPolyline2(std::vector<m2::PointD>{{6.0, 0.0}, {7.0, 0.0}});
}  // namespace

UNIT_TEST(FollowedPolylineAppend)
{
  FollowedPolyline followedPolyline1(kTestDirectedPolyline1.Begin(), kTestDirectedPolyline1.End());
  FollowedPolyline const followedPolyline2(kTestDirectedPolyline2.Begin(), kTestDirectedPolyline2.End());

  TEST_EQUAL(followedPolyline1.GetPolyline(), kTestDirectedPolyline1, ());
  followedPolyline1.Append(followedPolyline2);
  TEST_EQUAL(followedPolyline1.GetPolyline().GetSize(), 5, ());

  m2::PolylineD polyline1 = kTestDirectedPolyline1;
  polyline1.Append(kTestDirectedPolyline2);
  TEST_EQUAL(followedPolyline1.GetPolyline(), polyline1, ());
}

UNIT_TEST(FollowedPolylinePop)
{
  FollowedPolyline followedPolyline(kTestDirectedPolyline1.Begin(), kTestDirectedPolyline1.End());

  TEST_EQUAL(followedPolyline.GetPolyline(), kTestDirectedPolyline1, ());
  TEST_EQUAL(followedPolyline.GetPolyline().GetSize(), 3, ());
  followedPolyline.PopBack();
  TEST_EQUAL(followedPolyline.GetPolyline().GetSize(), 2, ());
}

UNIT_TEST(FollowedPolylineInitializationFogTest)
{
  FollowedPolyline polyline(kTestDirectedPolyline1.Begin(), kTestDirectedPolyline1.End());
  TEST(polyline.IsValid(), ());
  TEST_EQUAL(polyline.GetCurrentIter().m_ind, 0, ());
  TEST_EQUAL(polyline.GetPolyline().GetSize(), 3, ());
}

UNIT_TEST(FollowedPolylineFollowingTestByProjection)
{
  FollowedPolyline polyline(kTestDirectedPolyline1.Begin(), kTestDirectedPolyline1.End());
  TEST_EQUAL(polyline.GetCurrentIter().m_ind, 0, ());
  polyline.UpdateProjection(mercator::RectByCenterXYAndSizeInMeters({0, 0}, 2));
  TEST_EQUAL(polyline.GetCurrentIter().m_ind, 0, ());
  TEST_EQUAL(polyline.GetCurrentIter().m_pt, m2::PointD(0, 0), ());
  polyline.UpdateProjection(mercator::RectByCenterXYAndSizeInMeters({1, 0}, 2));
  TEST_EQUAL(polyline.GetCurrentIter().m_ind, 0, ());
  TEST_EQUAL(polyline.GetCurrentIter().m_pt, m2::PointD(1, 0), ());
  polyline.UpdateProjection(mercator::RectByCenterXYAndSizeInMeters({4, 0}, 2));
  TEST_EQUAL(polyline.GetCurrentIter().m_ind, 1, ());
  TEST_EQUAL(polyline.GetCurrentIter().m_pt, m2::PointD(4, 0), ());
  auto iter = polyline.UpdateProjection(mercator::RectByCenterXYAndSizeInMeters({5.0001, 0}, 1));
  TEST(!iter.IsValid(), ());
  TEST_EQUAL(polyline.GetCurrentIter().m_ind, 1, ());
  TEST_EQUAL(polyline.GetCurrentIter().m_pt, m2::PointD(4, 0), ());
  polyline.UpdateProjection(mercator::RectByCenterXYAndSizeInMeters({5.0001, 0}, 2000));
  TEST_EQUAL(polyline.GetCurrentIter().m_ind, 1, ());
  TEST_EQUAL(polyline.GetCurrentIter().m_pt, m2::PointD(5, 0), ());
}

UNIT_TEST(FollowedPolylineDistanceCalculationTest)
{
  // Test full length case.
  FollowedPolyline polyline(kTestDirectedPolyline1.Begin(), kTestDirectedPolyline1.End());
  double distance = polyline.GetDistanceM(polyline.Begin(), polyline.End());
  double masterDistance = mercator::DistanceOnEarth(kTestDirectedPolyline1.Front(), kTestDirectedPolyline1.Back());
  TEST_ALMOST_EQUAL_ULPS(distance, masterDistance, ());
  distance = polyline.GetTotalDistanceMeters();
  TEST_ALMOST_EQUAL_ULPS(distance, masterDistance, ());

  // Test partial length case.
  polyline.UpdateProjection(mercator::RectByCenterXYAndSizeInMeters({3, 0}, 2));
  distance = polyline.GetDistanceM(polyline.GetCurrentIter(), polyline.End());
  masterDistance = mercator::DistanceOnEarth(kTestDirectedPolyline1.GetPoint(1), kTestDirectedPolyline1.Back());
  TEST_ALMOST_EQUAL_ULPS(distance, masterDistance, ());
  distance = polyline.GetDistanceToEndMeters();
  TEST_ALMOST_EQUAL_ULPS(distance, masterDistance, ());

  // Test point in the middle case.
  polyline.UpdateProjection(mercator::RectByCenterXYAndSizeInMeters({4, 0}, 2));
  distance = polyline.GetDistanceM(polyline.GetCurrentIter(), polyline.End());
  masterDistance = mercator::DistanceOnEarth(m2::PointD(4, 0), kTestDirectedPolyline1.Back());
  TEST_ALMOST_EQUAL_ULPS(distance, masterDistance, ());
  distance = polyline.GetDistanceToEndMeters();
  TEST_ALMOST_EQUAL_ULPS(distance, masterDistance, ());
}

UNIT_TEST(FollowedPolylineDirectionTest)
{
  m2::PolylineD testPolyline(std::vector<m2::PointD>{{0, 0}, {1.00003, 0}, {1.00003, 1}});
  FollowedPolyline polyline(testPolyline.Begin(), testPolyline.End());
  TEST_EQUAL(polyline.GetCurrentIter().m_ind, 0, ());
  m2::PointD directionPoint;
  polyline.GetCurrentDirectionPoint(directionPoint, 20);
  TEST_EQUAL(directionPoint, testPolyline.GetPoint(1), ());
  polyline.UpdateProjection(mercator::RectByCenterXYAndSizeInMeters({1.0, 0}, 2));
  polyline.GetCurrentDirectionPoint(directionPoint, 0.0001);
  TEST_EQUAL(directionPoint, testPolyline.GetPoint(1), ());
  polyline.GetCurrentDirectionPoint(directionPoint, 20);
  TEST_EQUAL(directionPoint, testPolyline.GetPoint(2), ());
}

UNIT_TEST(FollowedPolylineGetDistanceFromBeginM)
{
  m2::PolylineD testPolyline(std::vector<m2::PointD>{{0, 0}, {1, 0}, {2, 0}, {3, 0}, {5, 0}, {6, 0}});
  FollowedPolyline polyline(testPolyline.Begin(), testPolyline.End());
  m2::PointD point(4, 0);
  polyline.UpdateProjection(mercator::RectByCenterXYAndSizeInMeters(point, 2));

  double const distance = polyline.GetDistanceFromStartMeters();
  double const masterDistance = mercator::DistanceOnEarth(kTestDirectedPolyline1.Front(), point);
  TEST_ALMOST_EQUAL_ULPS(distance, masterDistance, ());
}
UNIT_TEST(FollowedPolylineStepBack)
{
  // About 111 m each.
  std::vector<m2::PointD> const points = {{0.0, 0.0}, {0.001, 0.0}, {0.002, 0.0}, {0.003, 0.0}, {0.004, 0.0}};
  FollowedPolyline polyline(points.begin(), points.end());
  auto const rect = [](double x) { return mercator::RectByCenterXYAndSizeInMeters({x, 0.0}, 20.0); };

  TEST(polyline.UpdateMatchingProjection(rect(0.0035)), ());
  TEST_EQUAL(polyline.GetCurrentIter().m_ind, 3, ());
  // The usual update never goes back.
  TEST(!polyline.UpdateMatchingProjection(rect(0.0015)), ());

  // Not so far, not before the first segment allowed, not off the route.
  TEST(!polyline.StepBack(rect(0.0015), {} /* direction */, 0 /* startIdx */, 50.0 /* maxBackM */), ());
  TEST(!polyline.StepBack(rect(0.0015), {} /* direction */, 2 /* startIdx */, 1000.0 /* maxBackM */), ());
  TEST(!polyline.StepBack(mercator::RectByCenterXYAndSizeInMeters({0.0015, 0.01}, 20.0), {}, 0, 1000.0), ());
  TEST_EQUAL(polyline.GetCurrentIter().m_ind, 3, ());

  TEST(polyline.StepBack(rect(0.0015), {} /* direction */, 0 /* startIdx */, 1000.0 /* maxBackM */), ());
  TEST_EQUAL(polyline.GetCurrentIter().m_ind, 1, ());
  TEST(polyline.UpdateMatchingProjection(rect(0.0016)), ());

  // Ahead there is nothing to go back for.
  TEST(!polyline.StepBack(rect(0.0025), {} /* direction */, 0 /* startIdx */, 1000.0 /* maxBackM */), ());
}
UNIT_TEST(FollowedPolylineStepBackOnTheSameRoad)
{
  // There and back again.
  std::vector<m2::PointD> const points = {{0.0, 0.0}, {0.002, 0.0}, {0.004, 0.0}, {0.002, 0.0}, {0.0, 0.0}};
  auto const rect = [](double x) { return mercator::RectByCenterXYAndSizeInMeters({x, 0.0}, 20.0); };
  FollowedPolyline polyline(points.begin(), points.end());
  TEST(polyline.UpdateMatchingProjection(rect(0.0035)), ());
  polyline.SetNextCheckpointIndex(4);
  TEST(polyline.UpdateMatchingProjection(rect(0.001)), ());
  size_t const ahead = polyline.GetCurrentIter().m_ind;
  TEST_EQUAL(ahead, 3, ());

  // The nearest place on the way back, not the first time the route was here.
  TEST(polyline.StepBack(rect(0.0025), {-1.0, 0.0}, 0 /* startIdx */, 2000.0 /* maxBackM */), ());
  TEST_EQUAL(polyline.GetCurrentIter().m_ind, 2, ());
  // Going the other way it was the first time.
  TEST(polyline.StepBack(rect(0.0025), {1.0, 0.0}, 0 /* startIdx */, 2000.0 /* maxBackM */), ());
  TEST_EQUAL(polyline.GetCurrentIter().m_ind, 1, ());
}

UNIT_TEST(FollowedPolylinePlaceAtDistance)
{
  // With a segment of no length, as after a checkpoint.
  std::vector<m2::PointD> const points = {{0.0, 0.0}, {0.002, 0.0}, {0.002, 0.0}, {0.002, 0.003}};
  FollowedPolyline const polyline(points.begin(), points.end());
  double const total = polyline.GetTotalDistanceMeters();
  for (double distM = 0.0; distM < total; distM += 7.0)
  {
    auto const it = polyline.GetIterAtDistance(distM);
    TEST_ALMOST_EQUAL_ABS(polyline.GetDistanceFromStartMeters(it), distM, 0.01, ());
  }
  TEST(AlmostEqualAbs(polyline.GetIterAtDistance(-5.0).m_pt, points.front(), 1e-9), ());
  TEST(AlmostEqualAbs(polyline.GetIterAtDistance(total + 5.0).m_pt, points.back(), 1e-9), ());
}

UNIT_TEST(FollowedPolylineFindNearCurrent)
{
  auto const rect = [](double x, double y) { return mercator::RectByCenterXYAndSizeInMeters({x, y}, 40.0); };
  // There and back again, 445 m each way.
  std::vector<m2::PointD> const points = {{0.0, 0.0}, {0.002, 0.0}, {0.004, 0.0}, {0.002, 0.0}, {0.0, 0.0}};
  FollowedPolyline polyline(points.begin(), points.end());
  TEST(polyline.UpdateMatchingProjection(rect(0.0035, 0.0)), ());

  // A bit off the road and behind the current place.
  auto it = polyline.FindNearCurrent(rect(0.003, 0.0001), {1.0, 0.0}, 100.0, 300.0);
  TEST(it.IsValid(), ());
  TEST_EQUAL(it.m_ind, 1, ());
  TEST(AlmostEqualAbs(it.m_pt, m2::PointD(0.003, 0.0), 1e-9), ());
  // The same place on the way back.
  it = polyline.FindNearCurrent(rect(0.003, 0.0001), {-1.0, 0.1}, 100.0, 300.0);
  TEST(it.IsValid(), ());
  TEST_EQUAL(it.m_ind, 2, ());
  // Another road, too far beside, too far behind.
  TEST(!polyline.FindNearCurrent(rect(0.003, 0.0), {0.0, 1.0}, 100.0, 300.0).IsValid(), ());
  TEST(!polyline.FindNearCurrent(rect(0.003, 0.001), {}, 100.0, 300.0).IsValid(), ());
  TEST(!polyline.FindNearCurrent(rect(0.0005, 0.0), {1.0, 0.0}, 100.0, 300.0).IsValid(), ());
  // Without a direction the nearest one along the route, also behind the current place.
  it = polyline.FindNearCurrent(rect(0.003, 0.0001), {}, 100.0, 300.0);
  TEST(it.IsValid(), ());
  TEST_EQUAL(it.m_ind, 1, ());
  // Not past the next checkpoint.
  polyline.SetNextCheckpointIndex(2);
  TEST(!polyline.FindNearCurrent(rect(0.003, 0.0), {-1.0, 0.0}, 100.0, 300.0).IsValid(), ());
  TEST(AlmostEqualAbs(polyline.GetIterAtDistance(600.0).m_pt, points[2], 1e-9), ());
  // Looking changes nothing.
  TEST_EQUAL(polyline.GetCurrentIter().m_ind, 1, ());
}
}  // namespace followed_polyline_test
