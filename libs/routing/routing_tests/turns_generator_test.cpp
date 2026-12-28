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

#include "base/stl_helpers.hpp"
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
  using Engine::FixupTurns;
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

// A route through a roundabout with a stop at one of its junctions.
//
//  entry road -> (A) ring 1 -> (B) ring 2 -> (C) exit road -> (D) last road
//
// The entry road is two-way. There is an exit at B which is not taken, so the exit at C is the second one.
// Pieces around the stop are the same as IndexRouter makes for real roads.
class RouteViaRoundabout : public IRoutingResult
{
public:
  enum Road : uint32_t
  {
    Entry,
    Ring1,
    Ring2,
    Exit,
    Last,
    Other
  };

  enum class StopKind
  {
    None,
    OutgoingPart,  // The previous subroute ends with a part without length of the outgoing road.
    IngoingPart    // The next subroute starts with a part without length of the ingoing road.
  };

  // The stop is |stopOffsetM| meters away from the end of |stopRoad|.
  RouteViaRoundabout(StopKind kind, Road stopRoad, double stopOffsetM, m2::PointD const & error)
    : m_stopNode(kind == StopKind::None ? kNoStop : stopRoad)
  {
    m2::PointD const start = Node(Entry, false /* end */);
    AddFake(start, start);
    AddFake(start, start);
    for (uint32_t road = Entry; road <= Last; ++road)
    {
      bool const isStopHere = kind != StopKind::None && road == stopRoad;
      bool const isWhole = !(isStopHere && kind == StopKind::IngoingPart);
      AddRoad(road, Node(road, false /* end */), Node(road, true /* end */), isWhole);
      if (!isStopHere)
        continue;

      m2::PointD const node = Node(road, true /* end */);
      m2::PointD const projection = node + error;
      if (kind == StopKind::OutgoingPart)
        AddRoad(road + 1, node, projection, false /* isWhole */);
      m2::PointD const stop =
          stopOffsetM == 0.0 ? projection : mercator::GetSmPoint(node, stopOffsetM, stopOffsetM);
      AddFake(projection, stop);
      AddFake(stop, stop);
      AddFake(stop, stop);
      AddFake(stop, projection);
      if (kind == StopKind::IngoingPart)
        AddRoad(road, projection, node, false /* isWhole */);
    }
    m2::PointD const finish = Node(Last, true /* end */);
    AddFake(finish, finish);
    AddFake(finish, finish);
  }

  TUnpackedPathSegments const & GetSegments() const override { return m_segments; }

  // Real roads which start at the end of |range|. They are listed twice at a stop, because both subroutes have them.
  void GetPossibleTurns(SegmentRange const & range, m2::PointD const &, size_t & ingoingCount,
                        TurnCandidates & turns) const override
  {
    auto const it = find_if(m_segments.begin(), m_segments.end(),
                            [&](LoadedPathSegment const & s) { return s.m_segmentRange == range; });
    TEST(it != m_segments.end(), ());

    ingoingCount = 1;
    turns.candidates.clear();
    turns.isCandidatesAngleValid = true;

    m2::PointD const from = it->m_path.front().GetPoint();
    m2::PointD const to = it->m_path.back().GetPoint();
    for (uint32_t road = Entry; road < Last; ++road)
    {
      m2::PointD const node = Node(road, true /* end */);
      if (mercator::DistanceOnEarth(node, to) > 0.001)
        continue;

      auto const add = [&](uint32_t feature, bool forward, m2::PointD const & point)
      {
        TurnCandidate const candidate(math::RadToDeg(PiMinusTwoVectorsAngle(to, from, point)),
                                      Segment(0 /* mwmId */, feature, 0 /* segmentIdx */, forward),
                                      ftypes::HighwayClass::Tertiary, false /* isLink */);
        turns.candidates.insert(turns.candidates.end(), road == m_stopNode ? 2 : 1, candidate);
      };
      add(road + 1, true /* forward */, Node(road + 1, true /* end */));
      if (road == Entry)
        add(Entry, false /* forward */, Node(Entry, false /* end */));
      else if (road == Ring1)
        add(Other, true /* forward */, mercator::GetSmPoint(node, 100.0, 10.0));
      else if (road == Ring2)
        add(Other, true /* forward */, mercator::GetSmPoint(node, -20.0, 5.0));
      else
        add(Other, true /* forward */, mercator::GetSmPoint(node, 0.0, 100.0));
    }
    sort(turns.candidates.begin(), turns.candidates.end(), base::LessBy(&TurnCandidate::m_angle));
  }

  double GetPathLength() const override { return 0.0; }
  geometry::PointWithAltitude GetStartPoint() const override { return m_segments.front().m_path.front(); }
  geometry::PointWithAltitude GetEndPoint() const override { return m_segments.back().m_path.back(); }

private:
  static uint32_t constexpr kNoStop = numeric_limits<uint32_t>::max();

  static m2::PointD Node(uint32_t road, bool end)
  {
    // Meters from the center of the roundabout, the traffic is counterclockwise.
    static vector<m2::PointD> const nodes = {{0, -300}, {0, -100}, {100, 0},
                                               {0, 100},  {0, 300},  {200, 300}};
    auto const & n = nodes[road + (end ? 1 : 0)];
    return mercator::GetSmPoint(mercator::FromLatLon(34.0, -6.8), n.x, n.y);
  }

  void AddFake(m2::PointD const & from, m2::PointD const & to)
  {
    LoadedPathSegment segment;
    segment.m_path = {{from, 0}, {to, 0}};
    segment.m_segmentRange = SegmentRange(FeatureID(), 0 /* startSegId */, 0 /* endSegId */, true, from, to);
    segment.m_segments = {Segment(kFakeNumMwmId, FakeFeatureIds::kIndexGraphStarterId, 0, true /* forward */)};
    m_segments.push_back(segment);
  }

  void AddRoad(uint32_t road, m2::PointD const & from, m2::PointD const & to, bool isWhole)
  {
    LoadedPathSegment segment;
    segment.m_highwayClass = ftypes::HighwayClass::Tertiary;
    segment.m_onRoundabout = road == Ring1 || road == Ring2;
    segment.m_isOneWay = true;
    segment.m_path = {{from, 0}, {to, 0}};
    segment.m_segmentRange =
        SegmentRange(routing_test::MakeTestFeatureID(road), 0 /* startSegId */, 0 /* endSegId */, true, from, to);
    segment.m_segments = {isWhole ? Segment(0 /* mwmId */, road, 0 /* segmentIdx */, true /* forward */)
                                  : Segment(kFakeNumMwmId, FakeFeatureIds::kIndexGraphStarterId, 0, true)};
    m_segments.push_back(segment);
  }

  uint32_t m_stopNode;
  TUnpackedPathSegments m_segments;
};

// The same as DirectionsEngine::MakeTurnAnnotation() does.
vector<pair<CarDirection, uint32_t>> GetCarTurns(IRoutingResult const & result, VehicleType vehicleType)
{
  auto numMwmIds = make_shared<NumMwmIds>();
  numMwmIds->RegisterFile(platform::CountryFile("0"));
  FrozenDataSource dataSource;
  MwmDataSource routingSource(dataSource, numMwmIds);
  TestEngine<CarDirectionsEngine> engine(routingSource, numMwmIds);

  vector<RouteSegment> routeSegments;
  size_t skip = 0;
  auto const & segments = result.GetSegments();
  for (size_t i = 0; i < segments.size(); ++i)
  {
    TurnItem turn;
    if (skip == 0)
    {
      turn.m_index = static_cast<uint32_t>(i + 1);
      skip = engine.GetTurnDirection(result, i + 1, *numMwmIds, GetRoutingSettings(vehicleType), turn);
    }
    else
      --skip;
    routeSegments.emplace_back(segments[i].m_segments.back(), turn, segments[i].m_path.back(),
                               RouteSegment::RoadNameInfo());
  }
  engine.FixupTurns(routeSegments);

  vector<pair<CarDirection, uint32_t>> turns;
  for (auto const & s : routeSegments)
    if (!s.GetTurn().IsTurnNone())
      turns.emplace_back(s.GetTurn().m_turn, s.GetTurn().m_exitNum);
  return turns;
}

void TestStopAtRoundabout(RouteViaRoundabout::Road stopRoad, vector<double> const & stopOffsetsM,
                          vector<pair<CarDirection, uint32_t>> const & expected)
{
  using Route = RouteViaRoundabout;
  classificator::Load();

  auto const isNotRoundabout = [](pair<CarDirection, uint32_t> const & turn)
  { return turn.first != CarDirection::EnterRoundAbout && turn.first != CarDirection::LeaveRoundAbout; };
  auto expectedRoundabout = expected;
  base::EraseIf(expectedRoundabout, isNotRoundabout);

  double constexpr kError = 7.1e-15;
  for (auto const type : {VehicleType::Car, VehicleType::Bicycle})
  {
    for (auto const kind : {Route::StopKind::OutgoingPart, Route::StopKind::IngoingPart})
    {
      for (double const offsetM : stopOffsetsM)
      {
        for (auto const & error : {m2::PointD(0.0, 0.0), m2::PointD(kError, 0.0), m2::PointD(-kError, 0.0),
                                   m2::PointD(0.0, kError), m2::PointD(0.0, -kError)})
        {
          auto turns = GetCarTurns(Route(kind, stopRoad, offsetM, error), type);
          // A stop beside the road can have its own direction to the road, so check only the roundabout there.
          if (offsetM != 0.0)
            base::EraseIf(turns, isNotRoundabout);
          TEST_EQUAL(turns, offsetM == 0.0 ? expected : expectedRoundabout,
                     (type, kind == Route::StopKind::OutgoingPart ? "outgoing" : "ingoing", offsetM, error));
        }
      }
    }
  }
}

// Far stops are needed, because GetTurnInfo() depends on lengths: at least 10 m for bicycle and 100 m for car.
vector<double> const kStopOffsetsM = {0.0, 3.0, -3.0, 15.0, -15.0, 150.0, -150.0};

vector<pair<CarDirection, uint32_t>> const kSecondExitThenRight = {{CarDirection::EnterRoundAbout, 2},
                                                                   {CarDirection::LeaveRoundAbout, 2},
                                                                   {CarDirection::TurnRight, 0},
                                                                   {CarDirection::ReachedYourDestination, 0}};

UNIT_TEST(Roundabout_WithoutStop)
{
  classificator::Load();
  RouteViaRoundabout const route(RouteViaRoundabout::StopKind::None, RouteViaRoundabout::Entry, 0.0 /* stopOffsetM */,
                                 m2::PointD::Zero());
  TEST_EQUAL(GetCarTurns(route, VehicleType::Car), kSecondExitThenRight, ());
  TEST_EQUAL(GetCarTurns(route, VehicleType::Bicycle), kSecondExitThenRight, ());
}

UNIT_TEST(Roundabout_StopAtEntry)
{
  TestStopAtRoundabout(RouteViaRoundabout::Entry, kStopOffsetsM, kSecondExitThenRight);
}

UNIT_TEST(Roundabout_StopAtSkippedExit)
{
  TestStopAtRoundabout(RouteViaRoundabout::Ring1, kStopOffsetsM, kSecondExitThenRight);
}

UNIT_TEST(Roundabout_StopAtExit)
{
  TestStopAtRoundabout(RouteViaRoundabout::Ring2, kStopOffsetsM, kSecondExitThenRight);
}

// There is no turn instruction when setting off exactly from a junction, the same as at the start of any route.
UNIT_TEST(Roundabout_StopAtNextJunction)
{
  TestStopAtRoundabout(RouteViaRoundabout::Exit, {0.0},
                       {{CarDirection::EnterRoundAbout, 2},
                        {CarDirection::LeaveRoundAbout, 2},
                        {CarDirection::ReachedYourDestination, 0}});
}

template <typename Engine>
void TestNoTurnFromStopToRoad(VehicleType vehicleType)
{
  using Route = RouteViaRoundabout;

  auto numMwmIds = make_shared<NumMwmIds>();
  numMwmIds->RegisterFile(platform::CountryFile("0"));
  FrozenDataSource dataSource;
  MwmDataSource routingSource(dataSource, numMwmIds);
  TestEngine<Engine> engine(routingSource, numMwmIds);

  for (double const offsetM : kStopOffsetsM)
  {
    Route const route(Route::StopKind::IngoingPart, Route::Exit, offsetM, m2::PointD::Zero());
    auto const & segments = route.GetSegments();
    // The last road is after the part without length.
    size_t const last = segments.size() - 3;
    TEST(IsFakePartWithoutDirection(segments[last - 1]), ());

    TurnItem turn;
    turn.m_index = static_cast<uint32_t>(last);
    engine.GetTurnDirection(route, last, *numMwmIds, GetRoutingSettings(vehicleType), turn);
    TEST(turn.IsTurnNone(), (vehicleType, offsetM, turn));
  }
}

// The way from a far stop to a junction isn't a road to turn from.
UNIT_TEST(Turn_FromFarStopAtJunction)
{
  classificator::Load();
  TestNoTurnFromStopToRoad<CarDirectionsEngine>(VehicleType::Car);
  TestNoTurnFromStopToRoad<CarDirectionsEngine>(VehicleType::Bicycle);
  TestNoTurnFromStopToRoad<PedestrianDirectionsEngine>(VehicleType::Pedestrian);
}
}  // namespace turn_generator_test
