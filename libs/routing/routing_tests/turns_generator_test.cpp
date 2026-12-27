#include "testing/testing.hpp"

#include "routing/routing_tests/road_graph_builder.hpp"
#include "routing/routing_tests/tools.hpp"

#include "routing/car_directions.hpp"
#include "routing/data_source.hpp"
#include "routing/fake_feature_ids.hpp"
#include "routing/loaded_path_segment.hpp"
#include "routing/pedestrian_directions.hpp"
#include "routing/route.hpp"
#include "routing/routing_result_graph.hpp"
#include "routing/turns.hpp"
#include "routing/turns_generator.hpp"
#include "routing/turns_generator_utils.hpp"

#include "indexer/classificator_loader.hpp"
#include "indexer/data_source.hpp"
#include "indexer/ftypes_matcher.hpp"

#include "geometry/mercator.hpp"
#include "geometry/point2d.hpp"
#include "geometry/point_with_altitude.hpp"

#include "base/macros.hpp"

#include <algorithm>
#include <memory>
#include <string>
#include <vector>

namespace turn_generator_test
{
using namespace routing;
using namespace std;
using namespace turns;

// It's a dummy class to wrap |segments| for tests.
class RoutingResultTest : public IRoutingResult
{
public:
  explicit RoutingResultTest(TUnpackedPathSegments const & segments) : m_segments(segments) {}

  TUnpackedPathSegments const & GetSegments() const override { return m_segments; }

  void GetPossibleTurns(SegmentRange const & segmentRange, m2::PointD const & junctionPoint, size_t & ingoingCount,
                        TurnCandidates & outgoingTurns) const override
  {
    outgoingTurns.candidates.emplace_back(0.0, Segment(), ftypes::HighwayClass::Tertiary, false);
    outgoingTurns.isCandidatesAngleValid = false;
  }

  double GetPathLength() const override
  {
    NOTIMPLEMENTED();
    return 0.0;
  }

  geometry::PointWithAltitude GetStartPoint() const override
  {
    NOTIMPLEMENTED();
    return geometry::PointWithAltitude();
  }

  geometry::PointWithAltitude GetEndPoint() const override
  {
    NOTIMPLEMENTED();
    return geometry::PointWithAltitude();
  }

private:
  TUnpackedPathSegments m_segments;
};

UNIT_TEST(TestFixupTurns)
{
  double const kHalfSquareSideMeters = 10.;
  m2::PointD const kSquareCenterLonLat = {0., 0.};
  m2::RectD const kSquareNearZero =
      mercator::MetersToXY(kSquareCenterLonLat.x, kSquareCenterLonLat.y, kHalfSquareSideMeters);
  {
    // Removing a turn in case staying on a roundabout.
    vector<m2::PointD> const pointsMerc1 = {{kSquareNearZero.minX(), kSquareNearZero.minY()},
                                            {kSquareNearZero.minX(), kSquareNearZero.minY()},
                                            {kSquareNearZero.maxX(), kSquareNearZero.maxY()},
                                            {kSquareNearZero.maxX(), kSquareNearZero.minY()}};
    // The constructor TurnItem(uint32_t idx, CarDirection t, uint32_t exitNum = 0)
    // is used for initialization of vector<TurnItem> below.
    vector<turns::TurnItem> turnsDir1 = {
        {1, CarDirection::EnterRoundAbout}, {2, CarDirection::StayOnRoundAbout}, {3, CarDirection::LeaveRoundAbout}};
    vector<RouteSegment> routeSegments;
    RouteSegmentsFrom({}, pointsMerc1, turnsDir1, {}, routeSegments);
    FixupCarTurns(routeSegments);
    vector<turns::TurnItem> const expectedTurnDir1 = {
        {1, CarDirection::EnterRoundAbout, 2}, {2, CarDirection::None, 0}, {3, CarDirection::LeaveRoundAbout, 2}};
    TEST_EQUAL(routeSegments[0].GetTurn(), expectedTurnDir1[0], ());
    TEST_EQUAL(routeSegments[1].GetTurn(), expectedTurnDir1[1], ());
    TEST_EQUAL(routeSegments[2].GetTurn(), expectedTurnDir1[2], ());
  }
  {
    // Merging turns which are close to each other.
    vector<m2::PointD> const pointsMerc2 = {{kSquareNearZero.minX(), kSquareNearZero.minY()},
                                            {kSquareNearZero.minX(), kSquareNearZero.minY()},
                                            {kSquareCenterLonLat.x, kSquareCenterLonLat.y},
                                            {kSquareNearZero.maxX(), kSquareNearZero.maxY()}};
    vector<turns::TurnItem> turnsDir2 = {
        {1, CarDirection::None}, {2, CarDirection::GoStraight}, {3, CarDirection::TurnLeft}};
    vector<RouteSegment> routeSegments2;
    RouteSegmentsFrom({}, pointsMerc2, turnsDir2, {}, routeSegments2);
    FixupCarTurns(routeSegments2);
    vector<turns::TurnItem> const expectedTurnDir2 = {
        {1, CarDirection::None}, {2, CarDirection::None}, {3, CarDirection::TurnLeft}};
    TEST_EQUAL(routeSegments2[0].GetTurn(), expectedTurnDir2[0], ());
    TEST_EQUAL(routeSegments2[1].GetTurn(), expectedTurnDir2[1], ());
    TEST_EQUAL(routeSegments2[2].GetTurn(), expectedTurnDir2[2], ());
  }
  {
    // No turn is removed.
    vector<m2::PointD> const pointsMerc3 = {
        {kSquareNearZero.minX(), kSquareNearZero.minY()},
        {kSquareNearZero.minX(), kSquareNearZero.maxY()},
        {kSquareNearZero.maxX(), kSquareNearZero.maxY()},
    };
    vector<turns::TurnItem> turnsDir3 = {{1, CarDirection::None}, {2, CarDirection::TurnRight}};

    vector<RouteSegment> routeSegments3;
    RouteSegmentsFrom({}, {}, turnsDir3, {}, routeSegments3);
    FixupCarTurns(routeSegments3);
    vector<turns::TurnItem> const expectedTurnDir3 = {{1, CarDirection::None}, {2, CarDirection::TurnRight}};

    TEST_EQUAL(routeSegments3[0].GetTurn(), expectedTurnDir3[0], ());
    TEST_EQUAL(routeSegments3[1].GetTurn(), expectedTurnDir3[1], ());
  }
}

UNIT_TEST(TestGetRoundaboutDirection)
{
  // The signature of GetRoundaboutDirection function is
  // GetRoundaboutDirection(bool isIngoingEdgeRoundabout, bool isOutgoingEdgeRoundabout,
  //     bool isMultiTurnJunction, bool keepTurnByHighwayClass)
  TEST_EQUAL(GetRoundaboutDirectionBasic(true, true, true, true), CarDirection::StayOnRoundAbout, ());
  TEST_EQUAL(GetRoundaboutDirectionBasic(true, true, true, false), CarDirection::None, ());
  TEST_EQUAL(GetRoundaboutDirectionBasic(true, true, false, true), CarDirection::None, ());
  TEST_EQUAL(GetRoundaboutDirectionBasic(true, true, false, false), CarDirection::None, ());
  TEST_EQUAL(GetRoundaboutDirectionBasic(false, true, false, true), CarDirection::EnterRoundAbout, ());
  TEST_EQUAL(GetRoundaboutDirectionBasic(true, false, false, false), CarDirection::LeaveRoundAbout, ());
}

UNIT_TEST(TestInvertDirection)
{
  TEST_EQUAL(InvertDirection(CarDirection::TurnSlightRight), CarDirection::TurnSlightLeft, ());
  TEST_EQUAL(InvertDirection(CarDirection::TurnRight), CarDirection::TurnLeft, ());
  TEST_EQUAL(InvertDirection(CarDirection::TurnSharpRight), CarDirection::TurnSharpLeft, ());
  TEST_EQUAL(InvertDirection(CarDirection::TurnSlightLeft), CarDirection::TurnSlightRight, ());
  TEST_EQUAL(InvertDirection(CarDirection::TurnSlightRight), CarDirection::TurnSlightLeft, ());
  TEST_EQUAL(InvertDirection(CarDirection::TurnLeft), CarDirection::TurnRight, ());
  TEST_EQUAL(InvertDirection(CarDirection::TurnSharpLeft), CarDirection::TurnSharpRight, ());
}

UNIT_TEST(TestRightmostDirection)
{
  TEST_EQUAL(RightmostDirection(180.), CarDirection::TurnSharpRight, ());
  TEST_EQUAL(RightmostDirection(170.), CarDirection::TurnSharpRight, ());
  TEST_EQUAL(RightmostDirection(90.), CarDirection::TurnRight, ());
  TEST_EQUAL(RightmostDirection(45.), CarDirection::TurnSlightRight, ());
  TEST_EQUAL(RightmostDirection(0.), CarDirection::GoStraight, ());
  TEST_EQUAL(RightmostDirection(-20.), CarDirection::GoStraight, ());
  TEST_EQUAL(RightmostDirection(-90.), CarDirection::GoStraight, ());
  TEST_EQUAL(RightmostDirection(-170.), CarDirection::GoStraight, ());
}

UNIT_TEST(TestLeftmostDirection)
{
  TEST_EQUAL(LeftmostDirection(180.), CarDirection::GoStraight, ());
  TEST_EQUAL(LeftmostDirection(170.), CarDirection::GoStraight, ());
  TEST_EQUAL(LeftmostDirection(90.), CarDirection::GoStraight, ());
  TEST_EQUAL(LeftmostDirection(45.), CarDirection::GoStraight, ());
  TEST_EQUAL(LeftmostDirection(0.), CarDirection::GoStraight, ());
  TEST_EQUAL(LeftmostDirection(-20.), CarDirection::TurnSlightLeft, ());
  TEST_EQUAL(LeftmostDirection(-90.), CarDirection::TurnLeft, ());
  TEST_EQUAL(LeftmostDirection(-170.), CarDirection::TurnSharpLeft, ());
}

UNIT_TEST(TestIntermediateDirection)
{
  TEST_EQUAL(IntermediateDirection(180.), CarDirection::TurnSharpRight, ());
  TEST_EQUAL(IntermediateDirection(170.), CarDirection::TurnSharpRight, ());
  TEST_EQUAL(IntermediateDirection(90.), CarDirection::TurnRight, ());
  TEST_EQUAL(IntermediateDirection(45.), CarDirection::TurnSlightRight, ());
  TEST_EQUAL(IntermediateDirection(0.), CarDirection::GoStraight, ());
  TEST_EQUAL(IntermediateDirection(-20.), CarDirection::TurnSlightLeft, ());
  TEST_EQUAL(IntermediateDirection(-90.), CarDirection::TurnLeft, ());
  TEST_EQUAL(IntermediateDirection(-170.), CarDirection::TurnSharpLeft, ());
}

UNIT_TEST(TestCheckUTurnOnRoute)
{
  TUnpackedPathSegments pathSegments(4, LoadedPathSegment());
  pathSegments[0].m_roadNameInfo = {"A road"};
  pathSegments[0].m_highwayClass = ftypes::HighwayClass::Trunk;
  pathSegments[0].m_onRoundabout = false;
  pathSegments[0].m_isLink = false;
  pathSegments[0].m_path = {{{0, 0}, 0}, {{0, 1}, 0}};
  pathSegments[0].m_segmentRange =
      SegmentRange(FeatureID(), 0 /* start seg id */, 1 /* end seg id */, true /* forward */,
                   pathSegments[0].m_path.front().GetPoint(), pathSegments[0].m_path.back().GetPoint());

  pathSegments[1] = pathSegments[0];
  pathSegments[1].m_segmentRange =
      SegmentRange(FeatureID(), 1 /* start seg id */, 2 /* end seg id */, true /* forward */,
                   pathSegments[1].m_path.front().GetPoint(), pathSegments[1].m_path.back().GetPoint());
  pathSegments[1].m_path = {{{0, 1}, 0}, {{0, 0}, 0}};

  pathSegments[2] = pathSegments[0];
  pathSegments[2].m_segmentRange =
      SegmentRange(FeatureID(), 2 /* start seg id */, 3 /* end seg id */, true /* forward */,
                   pathSegments[2].m_path.front().GetPoint(), pathSegments[2].m_path.back().GetPoint());
  pathSegments[2].m_path = {{{0, 0}, 0}, {{0, 1}, 0}};

  pathSegments[3] = pathSegments[0];
  pathSegments[3].m_segmentRange =
      SegmentRange(FeatureID(), 3 /* start seg id */, 4 /* end seg id */, true /* forward */,
                   pathSegments[3].m_path.front().GetPoint(), pathSegments[3].m_path.back().GetPoint());
  pathSegments[3].m_path.clear();

  RoutingResultTest resultTest(pathSegments);
  RoutingSettings const vehicleSettings = GetRoutingSettings(VehicleType::Car);
  // Zigzag test.
  TurnItem turn1;
  TEST_EQUAL(CheckUTurnOnRoute(resultTest, 1 /* outgoingSegmentIndex */, NumMwmIds(), vehicleSettings, turn1), 1, ());
  TEST_EQUAL(turn1.m_turn, CarDirection::UTurnLeft, ());
  TurnItem turn2;
  TEST_EQUAL(CheckUTurnOnRoute(resultTest, 2 /* outgoingSegmentIndex */, NumMwmIds(), vehicleSettings, turn2), 1, ());
  TEST_EQUAL(turn2.m_turn, CarDirection::UTurnLeft, ());

  // Empty path test.
  TurnItem turn3;
  TEST_EQUAL(CheckUTurnOnRoute(resultTest, 3 /* outgoingSegmentIndex */, NumMwmIds(), vehicleSettings, turn3), 0, ());
}

// GetPointForTurn() must not overshoot its limits on sparse geometry: when one long geometry
// edge crosses the time limit, a point on this edge at the limit is expected instead of its
// far end. Otherwise the turn angle gets the road curvature accumulated far from the junction.
// See https://github.com/organicmaps/organicmaps/issues/13152
UNIT_TEST(GetPointForTurnOnSparseGeometry)
{
  // For HighwayClass::LivingStreet (20 km/h) the 3 seconds limit of GetPointForTurn()
  // is reached in 20 / 3.6 * 3 ~= 16.67 meters.
  double constexpr kExpectedDistM = 20.0 / 3.6 * 3.0;
  double constexpr kEpsM = 0.2;

  m2::PointD const junction = mercator::FromLatLon(0.0, 0.0);

  TUnpackedPathSegments pathSegments(2, LoadedPathSegment());
  pathSegments[0].m_highwayClass = ftypes::HighwayClass::LivingStreet;
  pathSegments[0].m_path = {
      {mercator::GetSmPoint(junction, -105.0, 0.0), 0}, {mercator::GetSmPoint(junction, -5.0, 0.0), 0}, {junction, 0}};
  pathSegments[1].m_highwayClass = ftypes::HighwayClass::LivingStreet;
  pathSegments[1].m_path = {
      {junction, 0}, {mercator::GetSmPoint(junction, 5.0, 0.0), 0}, {mercator::GetSmPoint(junction, 105.0, 0.0), 0}};

  RoutingResultTest resultTest(pathSegments);
  RoutingSettings const vehicleSettings = GetRoutingSettings(VehicleType::Car);

  // Forward: a 5 m edge, then a 100 m edge which overshoots the limit.
  m2::PointD const outgoingPoint =
      GetPointForTurn(resultTest, 1 /* outgoingSegmentIndex */, NumMwmIds(), vehicleSettings.m_maxOutgoingPointsCount,
                      vehicleSettings.m_minOutgoingDistMeters, true /* forward */);
  TEST_ALMOST_EQUAL_ABS(mercator::DistanceOnEarth(junction, outgoingPoint), kExpectedDistM, kEpsM, ());

  // Backward: the same, in the ingoing direction.
  m2::PointD const ingoingPoint =
      GetPointForTurn(resultTest, 1 /* outgoingSegmentIndex */, NumMwmIds(), vehicleSettings.m_maxIngoingPointsCount,
                      vehicleSettings.m_minIngoingDistMeters, false /* forward */);
  TEST_ALMOST_EQUAL_ABS(mercator::DistanceOnEarth(junction, ingoingPoint), kExpectedDistM, kEpsM, ());
}

UNIT_TEST(GetNextRoutePointIndex)
{
  TUnpackedPathSegments pathSegments(2, LoadedPathSegment());
  pathSegments[0].m_path = {{{0, 0}, 0}, {{0, 1}, 0}, {{0, 2}, 0}};
  pathSegments[1].m_path = {{{0, 2}, 0}, {{1, 2}, 0}};

  RoutingResultTest resultTest(pathSegments);
  RoutePointIndex nextIndex;

  // Forward direction.
  TEST(GetNextRoutePointIndex(resultTest, RoutePointIndex({0 /* m_segmentIndex */, 0 /* m_pathIndex */}), NumMwmIds(),
                              true /* forward */, nextIndex),
       ());
  TEST_EQUAL(nextIndex, RoutePointIndex({0 /* m_segmentIndex */, 1 /* m_pathIndex */}), ());

  TEST(GetNextRoutePointIndex(resultTest, RoutePointIndex({0 /* m_segmentIndex */, 1 /* m_pathIndex */}), NumMwmIds(),
                              true /* forward */, nextIndex),
       ());
  TEST_EQUAL(nextIndex, RoutePointIndex({0 /* m_segmentIndex */, 2 /* m_pathIndex */}), ());

  // Trying to get next item after the last item of the first segment.
  // False because of too sharp turn angle.
  TEST(!GetNextRoutePointIndex(resultTest, RoutePointIndex({0 /* m_segmentIndex */, 2 /* m_pathIndex */}), NumMwmIds(),
                               true /* forward */, nextIndex),
       ());

  // Trying to get point about the end of the route.
  TEST(!GetNextRoutePointIndex(resultTest, RoutePointIndex({1 /* m_segmentIndex */, 1 /* m_pathIndex */}), NumMwmIds(),
                               true /* forward */, nextIndex),
       ());

  // Backward direction.
  // Moving in backward direction it's possible to get index of the first item of a segment.
  TEST(GetNextRoutePointIndex(resultTest, RoutePointIndex({1 /* m_segmentIndex */, 1 /* m_pathIndex */}), NumMwmIds(),
                              false /* forward */, nextIndex),
       ());
  TEST_EQUAL(nextIndex, RoutePointIndex({1 /* m_segmentIndex */, 0 /* m_pathIndex */}), ());

  TEST(GetNextRoutePointIndex(resultTest, RoutePointIndex({0 /* m_segmentIndex */, 2 /* m_pathIndex */}), NumMwmIds(),
                              false /* forward */, nextIndex),
       ());
  TEST_EQUAL(nextIndex, RoutePointIndex({0 /* m_segmentIndex */, 1 /* m_pathIndex */}), ());

  TEST(GetNextRoutePointIndex(resultTest, RoutePointIndex({0 /* m_segmentIndex */, 1 /* m_pathIndex */}), NumMwmIds(),
                              false /* forward */, nextIndex),
       ());
  TEST_EQUAL(nextIndex, RoutePointIndex({0 /* m_segmentIndex */, 0 /* m_pathIndex */}), ());

  // Trying to get point before the beginning.
  TEST(!GetNextRoutePointIndex(resultTest, RoutePointIndex({0 /* m_segmentIndex */, 0 /* m_pathIndex */}), NumMwmIds(),
                               false /* forward */, nextIndex),
       ());
}

// A junction of a main road, which goes to the east, and a side road, which goes to the north.
// The route comes from the west and takes the side road.
//
//            * side road
//            |
//   *--------*--------*
//  west   junction   east
class RouteToSideRoad : public IRoutingResult
{
public:
  static uint32_t constexpr kMainRoad = 0;
  static uint32_t constexpr kSideRoad = 1;
  static double constexpr kEdgeLengthM = 100.0;

  // Only |firstLengthM| and |lastLengthM| of the road edges before and after the junction belong to the route.
  // Shorter than the whole edge means a fake part of the edge, like at a start, at a finish or at a stop.
  // |lastOffset| replaces the end of the route if it is set: it is used to set a rounding error in mercator.
  RouteToSideRoad(double firstLengthM, double lastLengthM, m2::PointD const & lastOffset = m2::PointD::Zero())
  {
    m2::PointD const west = mercator::GetSmPoint(m_junction, -kEdgeLengthM, 0.0);
    m2::PointD const north = mercator::GetSmPoint(m_junction, 0.0, kEdgeLengthM);

    m2::PointD const start = m_junction + (west - m_junction) * (firstLengthM / kEdgeLengthM);
    m2::PointD finish = m_junction + (north - m_junction) * (lastLengthM / kEdgeLengthM);
    if (lastOffset != m2::PointD::Zero())
      finish = m_junction + lastOffset;

    // GetTurnDirection() doesn't make turns at the first two junctions of a route.
    m_segments.resize(4);
    AddPart(m_segments[2], kMainRoad, start, m_junction, firstLengthM < kEdgeLengthM);
    AddPart(m_segments[3], kSideRoad, m_junction, finish, lastLengthM < kEdgeLengthM);
    m_segments[0] = m_segments[1] = m_segments[2];
  }

  TUnpackedPathSegments const & GetSegments() const override { return m_segments; }

  // The same as DirectionsEngine does: candidates are whole road edges.
  void GetPossibleTurns(SegmentRange const &, m2::PointD const &, size_t & ingoingCount,
                        TurnCandidates & outgoingTurns) const override
  {
    auto const & path = m_segments[2].m_path;
    m2::PointD const ingoing = path[path.size() - 2].GetPoint();
    auto const addCandidate = [&](uint32_t road, uint32_t segId, double dx, double dy)
    {
      m2::PointD const to = mercator::GetSmPoint(m_junction, dx, dy);
      outgoingTurns.candidates.emplace_back(math::RadToDeg(PiMinusTwoVectorsAngle(m_junction, ingoing, to)),
                                            Segment(0 /* mwmId */, road, segId, true /* forward */),
                                            ftypes::HighwayClass::Tertiary, false /* isLink */);
    };

    ingoingCount = 1;
    outgoingTurns.candidates.clear();
    addCandidate(kSideRoad, 0 /* segId */, 0.0, kEdgeLengthM);
    addCandidate(kMainRoad, 1 /* segId */, kEdgeLengthM, 0.0);
    sort(outgoingTurns.candidates.begin(), outgoingTurns.candidates.end(), base::LessBy(&TurnCandidate::m_angle));
    outgoingTurns.isCandidatesAngleValid = true;
  }

  double GetPathLength() const override { return 0.0; }
  geometry::PointWithAltitude GetStartPoint() const override { return m_segments.front().m_path.front(); }
  geometry::PointWithAltitude GetEndPoint() const override { return m_segments.back().m_path.back(); }

private:
  static void AddPart(LoadedPathSegment & segment, uint32_t road, m2::PointD const & from, m2::PointD const & to,
                      bool isFake)
  {
    segment.m_highwayClass = ftypes::HighwayClass::Tertiary;
    segment.m_path = {{from, 0}, {to, 0}};
    segment.m_segmentRange = SegmentRange(routing_test::MakeTestFeatureID(road), 0 /* startSegId */, 0 /* endSegId */,
                                          true /* forward */, from, to);
    if (isFake)
      segment.m_segments = {Segment(kFakeNumMwmId, FakeFeatureIds::kIndexGraphStarterId, 0, true /* forward */)};
    else
      segment.m_segments = {Segment(0 /* mwmId */, road, 0 /* segId */, true /* forward */)};
  }

  m2::PointD const m_junction = mercator::FromLatLon(34.0, -6.8);
  TUnpackedPathSegments m_segments;
};

template <class Engine>
class TestEngine : public Engine
{
public:
  using Engine::Engine;
  using Engine::GetTurnDirection;
};

template <class Engine>
TurnItem GetTurnAtJunction(RouteToSideRoad const & route, VehicleType vehicleType)
{
  auto numMwmIds = make_shared<NumMwmIds>();
  numMwmIds->RegisterFile(platform::CountryFile("0"));

  FrozenDataSource dataSource;
  MwmDataSource routingSource(dataSource, numMwmIds);
  TestEngine<Engine> engine(routingSource, numMwmIds);

  TurnItem turn;
  engine.GetTurnDirection(route, 3 /* outgoingSegmentIndex */, *numMwmIds, GetRoutingSettings(vehicleType), turn);
  return turn;
}

void TestTurnAtJunction(RouteToSideRoad const & route, bool hasTurn, string const & name)
{
  for (auto const type : {VehicleType::Bicycle, VehicleType::Car})
  {
    auto const turn = GetTurnAtJunction<CarDirectionsEngine>(route, type);
    TEST_EQUAL(turn.m_turn, hasTurn ? CarDirection::TurnLeft : CarDirection::None, (name, type));
    TEST_EQUAL(turn.m_exitNum, 0, (name, type));
  }

  auto const turn = GetTurnAtJunction<PedestrianDirectionsEngine>(route, VehicleType::Pedestrian);
  TEST_EQUAL(turn.m_pedestrianTurn, hasTurn ? PedestrianDirection::TurnLeft : PedestrianDirection::None, (name));
}

// The nearest road point to a finish, a start or a stop may be exactly a junction. Then the part of the road between
// the junction and this point has no direction, and an angle calculated from it is random.
UNIT_TEST(Turn_RouteEndsAtJunction)
{
  classificator::Load();

  double constexpr kWhole = RouteToSideRoad::kEdgeLengthM;

  TestTurnAtJunction(RouteToSideRoad(kWhole, kWhole), true /* hasTurn */, "Whole edges");

  // Rounding errors of any direction, the same as on real routes.
  double constexpr kError = 7.1e-15;
  for (auto const & offset : {m2::PointD(kError, 0.0), m2::PointD(-kError, 0.0), m2::PointD(0.0, kError),
                              m2::PointD(0.0, -kError), m2::PointD(kError, -kError), m2::PointD(-kError, kError)})
  {
    TestTurnAtJunction(RouteToSideRoad(kWhole, 0.0, offset), false /* hasTurn */,
                       "Finish with a rounding error " + DebugPrint(offset));
  }

  for (double const lengthM : {0.0, 1.0E-9, 1.0E-6, 0.001, 0.009})
  {
    TestTurnAtJunction(RouteToSideRoad(kWhole, lengthM), false /* hasTurn */, "Finish " + to_string(lengthM));
    TestTurnAtJunction(RouteToSideRoad(lengthM, kWhole), false /* hasTurn */, "Start " + to_string(lengthM));
    TestTurnAtJunction(RouteToSideRoad(lengthM, lengthM), false /* hasTurn */, "Both " + to_string(lengthM));
  }

  // Short parts with a real direction keep the turn.
  for (double const lengthM : {0.02, 0.1, 1.0, 10.0})
  {
    TestTurnAtJunction(RouteToSideRoad(kWhole, lengthM), true /* hasTurn */, "Finish " + to_string(lengthM));
    TestTurnAtJunction(RouteToSideRoad(lengthM, kWhole), true /* hasTurn */, "Start " + to_string(lengthM));
  }
}

UNIT_TEST(IsFakePartWithoutDirection_KeepsWholeEdges)
{
  auto const fake = Segment(kFakeNumMwmId, FakeFeatureIds::kIndexGraphStarterId, 0, true /* forward */);
  auto const real = Segment(0 /* mwmId */, 1 /* featureId */, 0 /* segmentIdx */, true /* forward */);
  m2::PointD const p = mercator::FromLatLon(34.0, -6.8);

  LoadedPathSegment segment;
  TEST(!IsFakePartWithoutDirection(segment), ("Empty"));

  segment.m_path = {{p, 0}, {p, 0}};
  segment.m_segments = {fake};
  TEST(IsFakePartWithoutDirection(segment), ());

  // A whole road edge is never skipped, whatever its length is.
  segment.m_segments = {real};
  TEST(!IsFakePartWithoutDirection(segment), ());

  // A route part with a whole edge and a fake one has a direction.
  segment.m_path = {{mercator::GetSmPoint(p, -10.0, 0.0), 0}, {p, 0}, {p, 0}};
  segment.m_segments = {real, fake};
  TEST(!IsFakePartWithoutDirection(segment), ());
}

// The same random direction must not look like a U-turn on a street with segregated ways.
UNIT_TEST(TestCheckUTurnOnRoute_RouteEndsAtJunction)
{
  m2::PointD const start = mercator::FromLatLon(34.0, -6.8);
  m2::PointD const link = mercator::GetSmPoint(start, 0.0, 100.0);
  m2::PointD const back = mercator::GetSmPoint(link, -20.0, 0.0);
  auto const fake = Segment(kFakeNumMwmId, FakeFeatureIds::kIndexGraphStarterId, 0, true /* forward */);
  auto const real = Segment(0 /* mwmId */, 1 /* featureId */, 0 /* segmentIdx */, true /* forward */);

  auto const getTurn = [&](m2::PointD const & finish, Segment const & last)
  {
    TUnpackedPathSegments pathSegments(3, LoadedPathSegment());
    for (auto & s : pathSegments)
    {
      s.m_highwayClass = ftypes::HighwayClass::Secondary;
      s.m_roadNameInfo = {"A road"};
      s.m_segments = {real};
    }
    pathSegments[1].m_roadNameInfo = {"A link"};
    pathSegments[0].m_path = {{start, 0}, {link, 0}};
    pathSegments[1].m_path = {{link, 0}, {back, 0}};
    pathSegments[2].m_path = {{back, 0}, {finish, 0}};
    pathSegments[2].m_segments = {last};

    TurnItem turn;
    CheckUTurnOnRoute(RoutingResultTest(pathSegments), 1 /* outgoingSegmentIndex */, NumMwmIds(),
                      GetRoutingSettings(VehicleType::Car), turn);
    return turn.m_turn;
  };

  TEST_EQUAL(getTurn(mercator::GetSmPoint(back, 0.0, -100.0), real), CarDirection::UTurnLeft, ());
  TEST_EQUAL(getTurn(mercator::GetSmPoint(back, 0.0, -1.0), fake), CarDirection::UTurnLeft, ());
  TEST_EQUAL(getTurn(back - m2::PointD(0.0, 7.1e-15), fake), CarDirection::None, ());
}
}  // namespace turn_generator_test
