#include "testing/testing.hpp"

#include "routing/routing_tests/index_graph_tools.hpp"

#include "routing/checkpoints.hpp"
#include "routing/edge_estimator.hpp"
#include "routing/fake_feature_ids.hpp"
#include "routing/geometry.hpp"
#include "routing/index_graph_starter.hpp"
#include "routing/leaps_graph.hpp"
#include "routing/legs_cache.hpp"
#include "routing/traffic_stash.hpp"
#include "routing/truck/road_limits.hpp"
#include "routing/truck/truck_area.hpp"
#include "routing/truck/truck_limit.hpp"

#include "routing_common/maxspeed_conversion.hpp"

#include "traffic/traffic_cache.hpp"
#include "traffic/traffic_info.hpp"

#include "indexer/classificator_loader.hpp"

#include "platform/platform.hpp"

#include "geometry/mercator.hpp"

#include "base/file_name_utils.hpp"
#include "base/math.hpp"
#include "base/string_utils.hpp"

#include <algorithm>
#include <cmath>
#include <fstream>
#include <map>
#include <memory>
#include <optional>
#include <set>
#include <sstream>
#include <string>
#include <utility>
#include <vector>

namespace truck_limits_tests
{
using namespace routing;
using namespace routing_test;
using truck::Limit;
using truck::LimitKind;
using truck::Profile;
using truck::RoadLimits;

// Metres east and north of a point inside the area N40W004.
using Points = std::vector<m2::PointD>;

ms::LatLon At(m2::PointD const & p)
{
  double constexpr kLat = 40.2;
  double constexpr kLon = -3.8;
  double constexpr kMetersPerDegree = 111'320.0;
  return {kLat + p.y / kMetersPerDegree, kLon + p.x / (kMetersPerDegree * std::cos(math::DegToRad(kLat)))};
}

struct LimitedRoad
{
  std::vector<Limit> m_limits;
  Points m_points;
  std::string m_numbers = {};
  int m_spot = -1;
};

// The same as hazard-service's truck/pack.py writes.
std::string MakeFile(std::vector<LimitedRoad> const & roads)
{
  std::string out = "TRK1";
  auto const byte = [&out](int b) { out.push_back(static_cast<char>(b)); };
  auto const number = [&byte](uint32_t n)
  {
    for (; n >= 128; n >>= 7)
      byte((n & 127) | 128);
    byte(n);
  };
  auto const zigzag = [&number](int64_t n) { number(static_cast<uint32_t>(n >= 0 ? n * 2 : -n * 2 - 1)); };

  number(roads.size());
  for (auto const & road : roads)
  {
    number(road.m_limits.size());
    for (auto const & limit : road.m_limits)
    {
      byte(static_cast<int>(limit.m_kind));
      byte(limit.m_direction | (limit.m_atCertainTimes ? 4 : 0) | (limit.m_exceptDestination ? 8 : 0));
      number(limit.m_value);
    }
  }
  number(roads.size());
  for (auto const & road : roads)
  {
    number(road.m_numbers.size());
    out += road.m_numbers;
  }
  number(roads.size());
  int64_t firstLat = 0, firstLon = 0;
  for (size_t i = 0; i < roads.size(); ++i)
  {
    number(i);
    byte(1 | 16 | (roads[i].m_spot >= 0 ? 32 : 0));
    number(i);
    if (roads[i].m_spot >= 0)
      byte(roads[i].m_spot);
    number(roads[i].m_points.size());
    int64_t lat = firstLat, lon = firstLon;
    for (size_t k = 0; k < roads[i].m_points.size(); ++k)
    {
      auto const ll = At(roads[i].m_points[k]);
      int64_t const nextLat = std::llround(ll.m_lat * 1e5);
      int64_t const nextLon = std::llround(ll.m_lon * 1e5);
      zigzag(nextLat - lat);
      zigzag(nextLon - lon);
      lat = nextLat;
      lon = nextLon;
      if (k == 0)
      {
        firstLat = lat;
        firstLon = lon;
      }
    }
  }
  return out;
}

Profile const kTruck{400 /* height */, 4000 /* weight */, 1650 /* length */, 255 /* width */, 1150 /* axle */};
Limit const kLowBridge{LimitKind::Height, 350};

std::unique_ptr<RoadLimits> MakeLimits(std::vector<LimitedRoad> const & roads, Profile const & truck = kTruck,
                                       std::map<uint32_t, std::string> const & numbers = {})
{
  return std::make_unique<RoadLimits>(truck, [file = MakeFile(roads)](std::string const & area)
  { return area == "N40W004" ? std::optional(file) : std::nullopt; }, [numbers](Segment const & segment)
  {
    auto const it = numbers.find(segment.GetFeatureId());
    return it == numbers.end() ? std::string() : it->second;
  });
}

RoadGeometry MakeRoad(Points const & points)
{
  RoadGeometry::Points mercatorPoints;
  for (auto const & p : points)
    mercatorPoints.push_back(mercator::FromLatLon(At(p)));
  return RoadGeometry(false /* oneWay */, Maxspeed(measurement_utils::Units::Metric, 50, 50), mercatorPoints);
}

// Stopped segments of the road: "0+ 1-" is the segment 0 driven forward and the segment 1 driven backward.
std::string GetStopped(RoadLimits & limits, Points const & points, uint32_t featureId = 0)
{
  auto const road = MakeRoad(points);
  std::string res;
  for (uint32_t i = 0; i + 1 < points.size(); ++i)
    for (bool const forward : {true, false})
      if (limits.GetStops(Segment(kTestNumMwmId, featureId, i, forward),
                          [&road]() -> RoadGeometry const & { return road; }) != 0)
        res += (res.empty() ? "" : " ") + std::to_string(i) + (forward ? "+" : "-");
  return res;
}

std::string GetStopped(std::vector<LimitedRoad> const & roads, Points const & points)
{
  return GetStopped(*MakeLimits(roads), points);
}

UNIT_TEST(Truck_StoppedByTheSameLimitsAsTheWarnings)
{
  std::map<std::string, LimitKind> const kinds = {{"HEIGHT", LimitKind::Height},
                                                  {"WEIGHT", LimitKind::Weight},
                                                  {"AXLE", LimitKind::Axle},
                                                  {"LENGTH", LimitKind::Length},
                                                  {"WIDTH", LimitKind::Width},
                                                  {"BAN", LimitKind::Ban},
                                                  {"UNSUITABLE", LimitKind::Unsuitable},
                                                  {"UNKNOWN_HEIGHT", LimitKind::UnknownHeight},
                                                  {"UNSIGNED_HEIGHT", LimitKind::UnsignedHeight}};
  std::ifstream file(base::JoinPath(GetPlatform().ResourcesDir(), "test_data/trucks/stopped_by.txt"));
  TEST(file.good(), ());
  size_t count = 0;
  for (std::string line; std::getline(file, line);)
  {
    if (line.empty() || line[0] == '#')
      continue;
    std::istringstream in(line);
    std::vector<std::optional<uint32_t>> own(5);
    for (auto & value : own)
    {
      std::string s;
      in >> s;
      uint32_t n = 0;
      if (strings::to_uint(s, n))
        value = n;
    }
    std::string bar, kind, stopped;
    uint32_t value = 0;
    in >> bar >> kind >> value >> bar >> stopped;
    TEST_EQUAL(kinds.count(kind), 1, (line));
    TEST(stopped == "yes" || stopped == "no", (line));
    Profile const truck{own[0], own[1], own[2], own[3], own[4]};
    TEST_EQUAL(truck.IsStoppedBy({kinds.at(kind), value}), stopped == "yes", (line));
    ++count;
  }
  TEST_GREATER(count, 20, ());
}

UNIT_TEST(Truck_OnlyWarnedAbout)
{
  TEST(kTruck.IsAvoiding(kLowBridge), ());
  TEST(kTruck.IsAvoiding({LimitKind::Ban, 0, 0, false, true /* exceptDestination */}), ());
  TEST(!kTruck.IsAvoiding({LimitKind::Ban, 0, 0, true /* atCertainTimes */}), ());
  TEST(!kTruck.IsAvoiding({LimitKind::Unsuitable, 0}), ());
  TEST(!kTruck.IsAvoiding({LimitKind::UnknownHeight, 0}), ());
}

UNIT_TEST(Truck_ProfileAsText)
{
  Profile const partial{400, {}, {}, 255, {}};
  for (auto const & profile : {kTruck, partial, Profile()})
    TEST_EQUAL(Profile::FromString(profile.ToString()), std::optional(profile), ());
  for (auto const * text : {"", "400", "400;4000;1650;255", "400;x;0;0;0;", "1;2;3;4;5;6;"})
    TEST(!Profile::FromString(text), (text));
}

UNIT_TEST(Truck_AreaFile)
{
  TEST_EQUAL(truck::GetAreaName({40.2, -3.8}), "N40W004", ());
  TEST_EQUAL(truck::GetAreaName({-0.5, 7.1}), "S01E007", ());

  auto const all = [](Limit const &) { return true; };
  auto const file = MakeFile({{{kLowBridge}, {{0, 0}, {100, 0}, {100, 50}}, "M-30", 128},
                              {{{LimitKind::Ban, 750, 2, true, true}}, {{500, 500}, {600, 500}}}});
  auto const stretches = truck::ReadArea(file, all);
  TEST(stretches, ());
  TEST_EQUAL(stretches->size(), 2, ());
  auto const & bridge = stretches->front();
  TEST_EQUAL(bridge.m_points.size(), 3, ());
  TEST_EQUAL(bridge.m_roadNumbers, "M-30", ());
  TEST_EQUAL(bridge.m_spot, 128, ());
  TEST_EQUAL(bridge.m_limits.size(), 1, ());
  TEST_EQUAL(bridge.m_limits[0].m_value, 350, ());
  TEST_ALMOST_EQUAL_ABS(bridge.m_points[2].m_lat, At({100, 50}).m_lat, 1e-5, ());
  auto const & ban = stretches->back().m_limits[0];
  TEST(ban.m_kind == LimitKind::Ban && ban.m_value == 750 && ban.m_direction == 2, (ban));
  TEST(ban.m_atCertainTimes && ban.m_exceptDestination, (ban));
  TEST_ALMOST_EQUAL_ABS(stretches->back().m_points[1].m_lon, At({600, 500}).m_lon, 1e-5, ());

  // Damaged files.
  TEST(!truck::ReadArea("", all), ());
  TEST(!truck::ReadArea("TRK2" + file.substr(4), all), ());
  for (size_t size = 4; size < file.size(); ++size)
    TEST(!truck::ReadArea(file.substr(0, size), all), (size));
}

UNIT_TEST(Truck_LimitOnRoad)
{
  std::vector<LimitedRoad> const limited = {{{{LimitKind::Weight, 750}}, {{0, 0}, {300, 0}}}};
  TEST_EQUAL(GetStopped(limited, {{0, 0}, {300, 0}}), "0+ 0-", ());
  // The road goes on without the limit.
  TEST_EQUAL(GetStopped(limited, {{-200, 0}, {0, 0}, {150, 0}, {300, 0}, {500, 0}}), "1+ 1- 2+ 2-", ());
  // A short piece of the limited road, as roads are cut at every change of their tags.
  TEST_EQUAL(GetStopped(limited, {{100, 0}, {108, 0}}), "0+ 0-", ());
  // Crossing over or under, beside, a turn off.
  TEST_EQUAL(GetStopped(limited, {{150, -100}, {150, 100}}), "", ());
  TEST_EQUAL(GetStopped(limited, {{0, 8}, {300, 8}}), "", ());
  TEST_EQUAL(GetStopped(limited, {{300, 0}, {320, 40}}), "", ());
  TEST_EQUAL(GetStopped(limited, {{150, 0}, {200, 12}, {250, 60}}), "", ());
}

UNIT_TEST(Truck_LimitOneWay)
{
  Points const line = {{0, 0}, {300, 0}};
  Points const reversed = {{300, 0}, {0, 0}};
  std::vector<LimitedRoad> const along = {{{{LimitKind::Weight, 750, 1 /* direction */}}, line}};
  std::vector<LimitedRoad> const against = {{{{LimitKind::Weight, 750, 2 /* direction */}}, line}};
  TEST_EQUAL(GetStopped(along, line), "0+", ());
  TEST_EQUAL(GetStopped(along, reversed), "0-", ());
  TEST_EQUAL(GetStopped(against, line), "0-", ());
  TEST_EQUAL(GetStopped(against, reversed), "0+", ());
}

UNIT_TEST(Truck_LowBridgeAtSpot)
{
  // At 100 m.
  std::vector<LimitedRoad> const bridge = {{{kLowBridge}, {{0, 0}, {200, 0}}, "", 128}};
  TEST_EQUAL(GetStopped(bridge, {{0, 0}, {50, 0}, {150, 0}, {200, 0}}), "1+ 1-", ());
  TEST_EQUAL(GetStopped(bridge, {{0, 0}, {60, 0}}), "", ());
  // The road on the bridge.
  TEST_EQUAL(GetStopped(bridge, {{100, -50}, {100, 50}}), "", ());
}

UNIT_TEST(Truck_RoadsAboveEachOther)
{
  Points const line = {{0, 0}, {300, 0}};
  std::vector<LimitedRoad> const roads = {{{{LimitKind::Weight, 750}}, line, "M-30;E-901"}};
  auto const limits = MakeLimits(roads, kTruck, {{1, "A-5"}, {2, "ES:M/30"}, {3, "A-5;E 901"}});
  TEST_EQUAL(GetStopped(*limits, line, 0), "0+ 0-", ("The road's number is unknown"));
  TEST_EQUAL(GetStopped(*limits, line, 1), "", ());
  TEST_EQUAL(GetStopped(*limits, line, 2), "0+ 0-", ());
  TEST_EQUAL(GetStopped(*limits, line, 3), "0+ 0-", ());
}

UNIT_TEST(Truck_NoData)
{
  RoadLimits missing(kTruck, [](std::string const &) { return std::nullopt; }, [](Segment const &) { return ""; });
  TEST_EQUAL(GetStopped(missing, {{0, 0}, {300, 0}}), "", ());
  RoadLimits damaged(kTruck, [](std::string const &) { return "TRK1\xff"; }, [](Segment const &) { return ""; });
  TEST_EQUAL(GetStopped(damaged, {{0, 0}, {300, 0}}), "", ());
}

//      *-------4-------*        2500 m to the north, only if asked for
//      *-------1-------*        1500 m to the north
//      |               |
// *-2--*-------0-------*--3--*
class TruckRouteTest
{
public:
  static Points GetPoints(uint32_t featureId)
  {
    switch (featureId)
    {
    case 0: return {{0, 0}, {900, 0}, {1100, 0}, {2000, 0}};
    case 1: return {{0, 0}, {0, 1500}, {2000, 1500}, {2000, 0}};
    case 2: return {{-500, 0}, {0, 0}};
    case 4: return {{0, 0}, {-10, 2500}, {2010, 2500}, {2000, 0}};
    default: return {{2000, 0}, {2500, 0}};
    }
  }

  TruckRouteTest() { classificator::Load(); }

  // Closes road 0 in both directions, as RoutingManager::SetRoadBlocks does.
  void CloseDirectRoad()
  {
    traffic::TrafficInfo::Coloring coloring;
    for (uint16_t i = 0; i < 3; ++i)
      for (uint8_t const dir : {traffic::TrafficInfo::RoadSegmentId::kForwardDirection,
                                traffic::TrafficInfo::RoadSegmentId::kReverseDirection})
        coloring[{0 /* fid */, i, dir}] = traffic::SpeedGroup::TempBlock;
    auto numMwmIds = std::make_shared<NumMwmIds>();
    m_closures = std::make_shared<TrafficStash>(m_trafficCache, numMwmIds);
    m_closures->SetColoring(kTestNumMwmId, std::make_shared<traffic::TrafficInfo::Coloring const>(coloring));
  }

  struct Result
  {
    std::set<uint32_t> m_roads;
    double m_etaS = 0.0;
  };

  Result Calc(std::unique_ptr<RoadLimits> limits, bool isForward = true, bool hasWayAround = true,
              m2::PointD const & start = {-400, 0}, uint32_t startRoad = 2, uint32_t startSegment = 0,
              m2::PointD const & finish = {2400, 0}, uint32_t finishRoad = 3, uint32_t finishSegment = 0)
  {
    auto loader = std::make_unique<TestGeometryLoader>();
    for (uint32_t id = 0; id < (m_hasThirdWay ? 5 : 4); ++id)
    {
      RoadGeometry::Points points;
      for (auto const & p : GetPoints(hasWayAround || id != 1 ? id : 0))
        points.push_back(mercator::FromLatLon(At(p)));
      if (id == 1 && !hasWayAround)
        points = {mercator::FromLatLon(At({0, 0})), mercator::FromLatLon(At({0, 100}))};
      loader->AddRoad(id, false /* oneWay */, 50.0 /* speed */, points);
    }
    std::vector<Joint> joints = {MakeJoint({{0, 0}, {1, 0}, {2, 1}}), MakeJoint({{0, 3}, {3, 0}}), MakeJoint({{2, 0}}),
                                 MakeJoint({{3, 1}})};
    if (hasWayAround)
      joints[1] = MakeJoint({{0, 3}, {1, 3}, {3, 0}});
    if (m_hasThirdWay)
    {
      joints[0] = MakeJoint({{0, 0}, {1, 0}, {2, 1}, {4, 0}});
      joints[1] = MakeJoint({{0, 3}, {1, 3}, {3, 0}, {4, 3}});
    }

    auto const estimator = CreateEstimatorForCar(m_closures);
    estimator->SetTruckLimits(std::move(limits));
    auto graph = BuildWorldGraph(std::move(loader), estimator, joints);

    auto from = MakeFakeEnding(startRoad, startSegment, mercator::FromLatLon(At(start)), *graph);
    auto to = MakeFakeEnding(finishRoad, finishSegment, mercator::FromLatLon(At(finish)), *graph);
    if (!isForward)
      std::swap(from, to);
    auto starter = MakeStarter(from, to, *graph);

    std::vector<Segment> path;
    double weight = 0.0;
    auto const code = CalculateRoute(*starter, path, weight);
    TEST(code == decltype(code)::OK, ());

    Result res;
    for (auto segment : path)
    {
      res.m_etaS += starter->CalcSegmentWeight(segment, EdgeEstimator::Purpose::ETA).GetWeight();
      if (starter->ConvertToReal(segment))
        res.m_roads.insert(segment.GetFeatureId());
    }
    return res;
  }

  static std::vector<LimitedRoad> OnBothRoads(Limit const & direct, Limit const & around)
  {
    return {{{direct}, {{900, 0}, {1100, 0}}}, {{around}, {{0, 1500}, {2000, 1500}}}};
  }

  static std::vector<LimitedRoad> OnDirectRoad(Limit const & limit) { return {{{limit}, {{900, 0}, {1100, 0}}}}; }

  static std::vector<LimitedRoad> OnSecondRoad(Limit const & limit) { return {{{limit}, {{0, 1500}, {2000, 1500}}}}; }

protected:
  bool m_hasThirdWay = false;

private:
  traffic::TrafficCache m_trafficCache;
  std::shared_ptr<TrafficStash> m_closures;
};

using Roads = std::set<uint32_t>;

UNIT_CLASS_TEST(TruckRouteTest, Truck_GoesRoundLowBridge)
{
  auto const bridge = OnDirectRoad(kLowBridge);
  TEST_EQUAL(Calc(nullptr).m_roads, Roads({0, 2, 3}), ());
  TEST_EQUAL(Calc(MakeLimits(bridge)).m_roads, Roads({1, 2, 3}), ());
  // Passes under it.
  auto low = kTruck;
  low.m_height = 340;
  TEST_EQUAL(Calc(MakeLimits(bridge, low)).m_roads, Roads({0, 2, 3}), ());
  // Only warned about.
  TEST_EQUAL(Calc(MakeLimits(OnDirectRoad({LimitKind::UnknownHeight, 0}))).m_roads, Roads({0, 2, 3}), ());
  TEST_EQUAL(Calc(MakeLimits(OnDirectRoad({LimitKind::Unsuitable, 0}))).m_roads, Roads({0, 2, 3}), ());
  TEST_EQUAL(Calc(MakeLimits(OnDirectRoad({LimitKind::Ban, 0, 0, true}))).m_roads, Roads({0, 2, 3}), ());
}

UNIT_CLASS_TEST(TruckRouteTest, Truck_OnlyLimitedDirection)
{
  auto const ban = OnDirectRoad({LimitKind::Ban, 0, 1 /* direction */});
  TEST_EQUAL(Calc(MakeLimits(ban)).m_roads, Roads({1, 2, 3}), ());
  TEST_EQUAL(Calc(MakeLimits(ban), false /* isForward */).m_roads, Roads({0, 2, 3}), ());
}

// If both ways are limited, the truck at least fits.
UNIT_CLASS_TEST(TruckRouteTest, Truck_BanRatherThanLowBridge)
{
  Limit const ban{LimitKind::Ban, 0};
  TEST_EQUAL(Calc(MakeLimits(OnBothRoads(kLowBridge, ban))).m_roads, Roads({1, 2, 3}), ());
  TEST_EQUAL(Calc(MakeLimits(OnBothRoads(kLowBridge, ban)), false /* isForward */).m_roads, Roads({1, 2, 3}), ());
  TEST_EQUAL(Calc(MakeLimits(OnBothRoads(ban, kLowBridge))).m_roads, Roads({0, 2, 3}), ());
}

// One road is closed and another has a low bridge, on the same trip.
UNIT_CLASS_TEST(TruckRouteTest, Truck_ClosedRoadAndLowBridge)
{
  auto const bridge = OnSecondRoad(kLowBridge);
  m_hasThirdWay = true;
  TEST_EQUAL(Calc(MakeLimits(bridge)).m_roads, Roads({0, 2, 3}), ("Nothing is closed"));
  CloseDirectRoad();
  TEST_EQUAL(Calc(nullptr).m_roads, Roads({1, 2, 3}), ("Not a truck"));
  for (bool const isForward : {true, false})
    TEST_EQUAL(Calc(MakeLimits(bridge), isForward).m_roads, Roads({2, 3, 4}), (isForward));

  // Without a third way there is still a route, and not through the closure.
  m_hasThirdWay = false;
  TEST_EQUAL(Calc(MakeLimits(bridge)).m_roads, Roads({1, 2, 3}), ());
}

UNIT_CLASS_TEST(TruckRouteTest, Truck_NoWayAround)
{
  auto const free = Calc(nullptr, true /* isForward */, false /* hasWayAround */);
  auto const limited = Calc(MakeLimits(OnDirectRoad(kLowBridge)), true /* isForward */, false /* hasWayAround */);
  TEST_EQUAL(limited.m_roads, Roads({0, 2, 3}), ());
  // The limit is no reason to arrive later.
  TEST_ALMOST_EQUAL_ABS(limited.m_etaS, free.m_etaS, 1e-6, ());
}

UNIT_CLASS_TEST(TruckRouteTest, Truck_StartsOnLimitedRoad)
{
  // And ends there on the way back.
  for (bool const isForward : {true, false})
  {
    auto const res = Calc(MakeLimits(OnDirectRoad(kLowBridge)), isForward, true /* hasWayAround */,
                          {1000, 0} /* start */, 0 /* startRoad */, 1 /* startSegment */);
    TEST_EQUAL(res.m_roads, Roads({0, 3}), (isForward));
  }
}

// "Except for deliveries": not a way through, but a trip that starts or ends there has a route.
UNIT_CLASS_TEST(TruckRouteTest, Truck_DestinationOnly)
{
  auto const bans = OnDirectRoad({LimitKind::Ban, 0, 0, false, true /* exceptDestination */});
  for (bool const isForward : {true, false})
  {
    TEST_EQUAL(Calc(MakeLimits(bans), isForward).m_roads, Roads({1, 2, 3}), (isForward));
    auto const res = Calc(MakeLimits(bans), isForward, true /* hasWayAround */, {1000, 0} /* start */,
                          0 /* startRoad */, 1 /* startSegment */);
    TEST_EQUAL(res.m_roads, Roads({0, 3}), (isForward));
  }
}

// The start and the finish are on neighbouring segments, and only the way from one to the other is limited.
UNIT_CLASS_TEST(TruckRouteTest, Truck_NeighbouringEnds)
{
  Limit const ban{LimitKind::Ban, 0, 1 /* direction */};
  auto const calc = [&](std::unique_ptr<RoadLimits> limits, bool isForward)
  {
    return Calc(std::move(limits), isForward, true /* hasWayAround */, {800, 0}, 0, 0 /* startSegment */, {1000, 0},
                0 /* finishRoad */, 1 /* finishSegment */)
        .m_roads;
  };
  TEST_EQUAL(calc(nullptr, true), Roads({0}), ());
  TEST_EQUAL(calc(MakeLimits(OnDirectRoad(ban)), true), Roads({0, 1}), ());
  TEST_EQUAL(calc(MakeLimits(OnDirectRoad(ban)), false), Roads({0}), ());
}

// A limit costs once, however many points its road has and wherever the road is split.
UNIT_TEST(Truck_EveryLimitCostsOnce)
{
  Points line;
  for (int i = 0; i <= 10; ++i)
    line.push_back({i * 100.0, 0});
  auto const road = MakeRoad(line);
  auto const estimator = CreateEstimatorForCar(nullptr);
  // From 200 m to 900 m, with a low bridge over it at 500..600 m.
  estimator->SetTruckLimits(
      MakeLimits({{{{LimitKind::Weight, 750}}, {{200, 0}, {900, 0}}}, {{kLowBridge}, {{500, 0}, {600, 0}}}}));
  std::vector<double> hours;
  for (uint32_t i = 1; i < 10; ++i)
  {
    Segment const from(kTestNumMwmId, 0, i - 1, true);
    hours.push_back(estimator->GetTruckEntryPenalty(&from, Segment(kTestNumMwmId, 0, i, true),
                                                    [&road](Segment const &) -> RoadGeometry const & { return road; }) /
                    3600.0);
  }
  TEST_EQUAL(hours, std::vector<double>({0, 3, 0, 0, 10, 0, 0, 0, 0}), ());
}

UNIT_TEST(Truck_OtherKindOfLimitCostsAgain)
{
  auto const road = MakeRoad({{0, 0}, {300, 0}, {600, 0}, {900, 0}});
  auto const getHours = [&road](Limit const & whole, Limit const & end)
  {
    auto const estimator = CreateEstimatorForCar(nullptr);
    estimator->SetTruckLimits(MakeLimits({{{whole}, {{0, 0}, {900, 0}}}, {{end}, {{600, 0}, {900, 0}}}}));
    Segment const from(kTestNumMwmId, 0, 1, true);
    return estimator->GetTruckEntryPenalty(&from, Segment(kTestNumMwmId, 0, 2, true),
                                           [&road](Segment const &) -> RoadGeometry const & { return road; }) /
           3600.0;
  };
  TEST_EQUAL(getHours({LimitKind::Width, 200}, kLowBridge), 10.0, ());
  TEST_EQUAL(getHours({LimitKind::Weight, 750}, {LimitKind::Ban, 0}), 3.0, ());
  TEST_EQUAL(getHours({LimitKind::Weight, 750}, {LimitKind::Weight, 750}), 0.0, ());
}

UNIT_TEST(Truck_DestinationZone)
{
  Points const line = {{0, 0}, {300, 0}, {1500, 0}, {1800, 0}};
  std::vector<LimitedRoad> const deliveries = {{{{LimitKind::Ban, 0, 0, false, true /* exceptDestination */}}, line}};
  auto const get = [&line](std::vector<LimitedRoad> const & roads, m2::PointD const & end)
  {
    auto const limits = MakeLimits(roads);
    limits->SetDestinations({At(end)});
    return GetStopped(*limits, line);
  };
  TEST_EQUAL(get(deliveries, {100, 0}), "2+ 2-", ("The far end is a way through"));
  TEST_EQUAL(get(deliveries, {100, 10}), "0+ 0- 1+ 1- 2+ 2-", ("Not on that road"));
  TEST_EQUAL(get({{{kLowBridge}, line}}, {100, 0}), "0+ 0- 1+ 1- 2+ 2-", ("Deliveries do not fit either"));
}

// Behind the start and the passed stops a road for deliveries only is a way through.
UNIT_TEST(Truck_DestinationsAreAhead)
{
  Checkpoints checkpoints({m2::PointD(0, 0), m2::PointD(1, 0), m2::PointD(2, 0), m2::PointD(3, 0)});
  TEST_EQUAL(checkpoints.GetPointsAhead(), CheckpointsGeometry({{1, 0}, {2, 0}, {3, 0}}), ());
  checkpoints.PassNextPoint();
  TEST_EQUAL(checkpoints.GetPointsAhead(), CheckpointsGeometry({{2, 0}, {3, 0}}), ());
  checkpoints.PassNextPoint();
  checkpoints.PassNextPoint();
  TEST(checkpoints.GetPointsAhead().empty(), ());
}

UNIT_TEST(Truck_LegFoundInAnotherMode)
{
  Segment const from(kTestNumMwmId, 0, 0, true);
  Segment const to(kTestNumMwmId, 1, 0, true);
  LegsCache legs;
  TEST(!legs.IsFailed(from, to, WorldGraphMode::JointSingleMwm), ());
  legs.AddFailed(from, to, WorldGraphMode::JointSingleMwm);
  TEST(legs.IsFailed(from, to, WorldGraphMode::JointSingleMwm), ());
  TEST(!legs.IsFailed(from, to, WorldGraphMode::Joints), ());

  LegsCache::Result leg;
  leg.m_path = {from, to};
  auto const * added = legs.Add(from, to, std::move(leg));
  // Asked for again in the first mode, as ProcessLeapsJoints does.
  TEST(!legs.IsFailed(from, to, WorldGraphMode::JointSingleMwm), ());
  TEST_EQUAL(legs.Find(from, to), added, ());
}

UNIT_TEST(Truck_LimitAtBorderIsNoDetour)
{
  classificator::Load();
  auto loader = std::make_unique<TestGeometryLoader>();
  RoadGeometry::Points points;
  for (auto const & p : Points{{0, 0}, {300, 0}, {600, 0}})
    points.push_back(mercator::FromLatLon(At(p)));
  loader->AddRoad(0 /* featureId */, false /* oneWay */, 50.0 /* speed */, points);
  auto const estimator = CreateEstimatorForCar(nullptr);
  estimator->SetTruckLimits(MakeLimits({{{kLowBridge}, {{300, 0}, {600, 0}}}}));
  auto const graph = BuildWorldGraph(std::move(loader), estimator, {});

  Segment const first(kTestNumMwmId, 0, 0, true);
  Segment const last(kTestNumMwmId, 0, 1, true);
  Segment const fake(kFakeNumMwmId, FakeFeatureIds::kIndexGraphStarterId, 0, true);
  RouteWeight const expected(1000.0);
  // The real weight has the cost of the bridge: 10 hours and 20 minutes for every kilometre.
  RouteWeight const weight(1000.0 + 100.0 + 36000.0 + 0.3 * 1200.0);
  for (auto const & path : std::vector<std::vector<Segment>>{{first, last}, {first, fake, last}, {last}})
    TEST_ALMOST_EQUAL_ABS(LeapsGraph::CalcLegDetour(*graph, path, weight, expected), 100.0, 2.0, (path));
  // Already on the limited road: no cost of entry.
  TEST_ALMOST_EQUAL_ABS(LeapsGraph::CalcLegDetour(*graph, {last, last}, RouteWeight(1460.0), expected), 100.0, 2.0, ());
}

UNIT_TEST(Truck_DamagedCoordinates)
{
  auto const all = [](Limit const &) { return true; };
  std::string const header("TRK1\x01\x01\x05\x00\x00\x00\x01\x00\x00\x02", 14);
  // From 40.2, -3.8 by 0.001 degrees, and by 2^31 units.
  std::string const start("\xe0\x89\xf5\x03\xbf\xb1\x2e", 7);
  TEST(truck::ReadArea(header + start + std::string("\xc8\x01\xc8\x01", 4), all), ());
  TEST(!truck::ReadArea(header + start + std::string("\xfe\xff\xff\xff\x0f\xc8\x01", 7), all), ());
}

UNIT_TEST(Truck_WeightsWithoutTruck)
{
  Points const line = {{0, 0}, {300, 0}};
  auto const road = MakeRoad(line);
  Segment const segment(kTestNumMwmId, 0, 0, true);
  auto const plain = CreateEstimatorForCar(nullptr);
  auto const truck = CreateEstimatorForCar(nullptr);
  truck->SetTruckLimits(MakeLimits({{{{LimitKind::Weight, 750}}, line}}));
  using Purpose = EdgeEstimator::Purpose;
  using Strategy = EdgeEstimator::Strategy;
  for (auto const strategy : {Strategy::Normal, Strategy::DistanceBiased, Strategy::FuelEfficient})
  {
    plain->SetStrategy(strategy);
    truck->SetStrategy(strategy);
    TEST_EQUAL(truck->CalcSegmentWeight(segment, road, Purpose::ETA),
               plain->CalcSegmentWeight(segment, road, Purpose::ETA), ());
    // The same whatever the style of the route.
    TEST_ALMOST_EQUAL_ABS(
        truck->CalcSegmentWeight(segment, road, Purpose::Weight),
        plain->CalcSegmentWeight(segment, road, Purpose::Weight) + truck->GetTruckPenalty(segment, road), 1e-6, ());
    TEST_GREATER(truck->GetTruckPenalty(segment, road), 60.0, ());
    TEST_EQUAL(plain->GetTruckPenalty(segment, road), 0.0, ());
  }
  truck->SetTruckLimits(nullptr);
  truck->SetStrategy(Strategy::Normal);
  plain->SetStrategy(Strategy::Normal);
  TEST_EQUAL(truck->CalcSegmentWeight(segment, road, Purpose::Weight),
             plain->CalcSegmentWeight(segment, road, Purpose::Weight), ());
}
}  // namespace truck_limits_tests
