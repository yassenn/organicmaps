#include "testing/testing.hpp"

#include "map/junction_ways.hpp"
#include "map/signs_ahead.hpp"

#include "generator/feature_builder.hpp"
#include "generator/generator_tests_support/test_feature.hpp"
#include "generator/generator_tests_support/test_mwm_builder.hpp"

#include "indexer/classificator.hpp"
#include "indexer/classificator_loader.hpp"
#include "indexer/data_source.hpp"

#include "platform/country_file.hpp"
#include "platform/local_country_file.hpp"
#include "platform/platform.hpp"
#include "platform/platform_tests_support/scoped_dir.hpp"

#include "coding/point_coding.hpp"

#include "geometry/mercator.hpp"

#include "base/file_name_utils.hpp"

#include <algorithm>
#include <string>
#include <utility>
#include <vector>

namespace road_signs_ahead_tests
{
using namespace platform;
using generator::tests_support::TestPOI;
using generator::tests_support::TestStreet;
using junction_ways::RoadKind;
using signs_ahead::Kind;

// About 111 m.
double constexpr kStep = 0.001;

/// As a map keeps it: routes consist of points read from maps.
m2::PointD P(double x, double y)
{
  return PointUToPointD(PointDToPointU({x * kStep, y * kStep}, kFeatureSorterPointCoordBits),
                        kFeatureSorterPointCoordBits);
}

struct Tags
{
  std::string m_ref;
  std::string m_destination;
  std::string m_destinationRef;
  std::string m_exitNumber;
};

/// A road with more types than its class, such as oneway.
class TypedRoad : public TestStreet
{
public:
  using TestStreet::TestStreet;

  void Serialize(feature::FeatureBuilder & fb) const override
  {
    TestStreet::Serialize(fb);
    for (uint32_t const type : m_types)
      fb.AddType(type);
  }

  std::vector<uint32_t> m_types;
};

base::StringIL const kOneWay = {"hwtag", "oneway"};
base::StringIL const kRing = {"junction", "roundabout"};

TypedRoad Road(std::vector<m2::PointD> const & points, base::StringIL const & type, std::string const & name = {},
               Tags const & tags = {}, std::vector<base::StringIL> const & types = {})
{
  TypedRoad res(points, name, "default");
  res.SetType(type);
  res.SetRoadNumber(tags.m_ref);
  auto & meta = res.GetMetadata();
  meta.Set(feature::Metadata::FMD_DESTINATION, tags.m_destination);
  meta.Set(feature::Metadata::FMD_DESTINATION_REF, tags.m_destinationRef);
  meta.Set(feature::Metadata::FMD_JUNCTION_REF, tags.m_exitNumber);
  for (auto const & t : types)
    res.m_types.push_back(classif().GetTypeByPath(t));
  return res;
}

TestPOI Node(m2::PointD const & point, base::StringIL const & type)
{
  TestPOI res(point, "", "");
  res.SetTypes({classif().GetTypeByPath(type)});
  return res;
}

class Map
{
public:
  explicit Map(std::vector<TypedRoad> const & roads, std::vector<TestPOI> const & nodes = {})
    : m_dir(base::JoinPath(GetPlatform().WritableDir(), "road_signs_ahead_test"))
  {
    LocalCountryFile country(m_dir, CountryFile("Spain_Test"), 1);
    {
      generator::tests_support::TestMwmBuilder builder(country, feature::DataHeader::MapType::Country);
      for (auto const & road : roads)
        builder.Add(road);
      for (auto const & node : nodes)
        builder.Add(node);
    }
    auto const res = m_dataSource.RegisterMap(country);
    TEST_EQUAL(res.second, MwmSet::RegResult::Success, ());
    m_id = res.first;
  }

  junction_ways::Junction ReadJunction(m2::PointD const & before, m2::PointD const & at, m2::PointD const & after) const
  {
    return junction_ways::Read(m_dataSource, m_id, before, at, after);
  }

  std::vector<signs_ahead::Sign> ReadSigns(std::vector<m2::PointD> const & points) const
  {
    std::vector<double> distancesM = {0.0};
    for (size_t i = 1; i < points.size(); ++i)
      distancesM.push_back(distancesM.back() + mercator::DistanceOnEarth(points[i - 1], points[i]));
    return signs_ahead::Read(m_dataSource, {m_id}, points, distancesM);
  }

private:
  std::string const m_dir;
  tests_support::ScopedDirCleanup m_scopedDir{m_dir};
  FrozenDataSource m_dataSource;
  MwmSet::MwmId m_id;
};

UNIT_TEST(JunctionWays_MotorwayExit)
{
  classificator::Load();
  Map const map({Road({P(0, 0), P(0, 5)}, {"highway", "motorway"}, "", {.m_ref = "AP-7"}, {kOneWay}),
                 Road({P(0, 5), P(0, 10)}, {"highway", "motorway"}, "", {.m_ref = "AP-7"}, {kOneWay}),
                 Road({P(0, 5), P(0.1, 6), P(2, 8)}, {"highway", "motorway_link"}, "",
                      {.m_destination = "Girona;Figueres", .m_destinationRef = "N-II", .m_exitNumber = "7"}, {kOneWay}),
                 // Joins there, but nobody may drive into it.
                 Road({P(-2, 0), P(0, 5)}, {"highway", "motorway_link"}, "Entry", {}, {kOneWay})});

  auto const exit = map.ReadJunction(P(0, 0), P(0, 5), P(0.1, 6));
  TEST_EQUAL(exit.m_region, "Spain_Test", ());
  TEST_EQUAL(exit.m_from, RoadKind::Motorway, ());
  TEST_EQUAL(exit.m_ways.size(), 2, ());

  auto const & ahead = exit.m_ways[0];
  TEST(!ahead.m_isTaken, ());
  TEST(!ahead.m_isLink, ());
  TEST_EQUAL(ahead.m_kind, RoadKind::Motorway, ());
  TEST_EQUAL(ahead.m_shields.size(), 1, ());
  TEST_EQUAL(ahead.m_shields[0].m_name, "AP-7", ());
  TEST_ALMOST_EQUAL_ABS(ahead.m_angleDeg, 0.0, 0.1, ());

  auto const & taken = exit.m_ways[1];
  TEST(taken.m_isTaken, ());
  TEST(taken.m_isLink, ());
  TEST_EQUAL(taken.m_destination, "Girona;Figueres", ());
  TEST_EQUAL(taken.m_exitNumber, "7", ());
  TEST_EQUAL(taken.m_shields.size(), 1, ());
  TEST_EQUAL(taken.m_shields[0].m_name, "N-II", ());
  TEST_GREATER(taken.m_angleDeg, 3.0, ());
  TEST_LESS(taken.m_angleDeg, 8.0, ());

  // Staying on the motorway: the same roads, the other one bright.
  auto const stay = map.ReadJunction(P(0, 0), P(0, 5), P(0, 10));
  TEST_EQUAL(stay.m_ways.size(), 2, ());
  TEST(stay.m_ways[0].m_isTaken, ());
  TEST(!stay.m_ways[1].m_isTaken, ());
}

UNIT_TEST(JunctionWays_Crossing)
{
  classificator::Load();
  // The bent main road goes through the junction, driven from the south to the west.
  Map const map({Road({P(0, -3), P(0, 0), P(0.5, 3)}, {"highway", "primary"}, "Main Street"),
                 Road({P(-3, 0), P(0, 0)}, {"highway", "secondary"}, "West Street"),
                 Road({P(0, 0), P(3, 0)}, {"highway", "residential"}, "East Street"),
                 Road({P(0, 0), P(2, 2)}, {"highway", "footway"}, "Path"),
                 Road({P(0, 0), P(-2, 2)}, {"highway", "service"}, "Yard")});

  auto const junction = map.ReadJunction(P(0, -3), P(0, 0), P(-3, 0));
  TEST_EQUAL(junction.m_from, RoadKind::Primary, ());
  TEST_EQUAL(junction.m_ways.size(), 3, ());
  TEST_EQUAL(junction.m_ways[0].m_name, "West Street", ());
  TEST_ALMOST_EQUAL_ABS(junction.m_ways[0].m_angleDeg, -90.0, 0.1, ());
  TEST(junction.m_ways[0].m_isTaken, ());
  TEST_EQUAL(junction.m_ways[1].m_name, "Main Street", ());
  TEST_EQUAL(junction.m_ways[2].m_name, "East Street", ());
  TEST_EQUAL(junction.m_ways[2].m_kind, RoadKind::Minor, ());

  // The route isn't on the roads of the map.
  TEST(map.ReadJunction(P(0, -3), P(0, 0), P(1, 1)).m_ways.empty(), ());
  TEST(map.ReadJunction(P(8, 8), P(9, 9), P(10, 10)).m_ways.empty(), ());
}

UNIT_TEST(SignsAhead_Read)
{
  classificator::Load();
  Map const map(
      {Road({P(0, 0), P(0, 10)}, {"highway", "primary"}), Road({P(0, 10), P(0, 11)}, {"highway", "primary", "tunnel"}),
       Road({P(0, 11), P(0, 12)}, {"highway", "primary", "tunnel"}),
       // Too short for a sign.
       Road({P(0, 12), P(0, 13)}, {"highway", "primary"}),
       Road({P(0, 13), P(0, 13.3)}, {"highway", "primary", "tunnel"}),
       // Passes above.
       Road({P(-1, 5), P(1, 5)}, {"highway", "primary", "tunnel"})},
      {Node(P(0, 2), {"highway", "traffic_signals"}), Node(P(0, 2.2), {"highway", "traffic_signals"}),
       Node(P(0.1, 3), {"highway", "traffic_signals"}), Node(P(0, 4), {"railway", "level_crossing"}),
       Node(P(0, 8), {"barrier", "toll_booth"}), Node(P(0, 9), {"highway", "bus_stop"})});

  auto const signs = map.ReadSigns({P(0, 0), P(0, 10), P(0, 11), P(0, 12), P(0, 13), P(0, 13.3)});
  std::vector<Kind> kinds;
  for (auto const & sign : signs)
    kinds.push_back(sign.m_kind);
  TEST_EQUAL(kinds, std::vector<Kind>({Kind::TrafficLights, Kind::LevelCrossing, Kind::TollBooth, Kind::Tunnel}),
             (signs));
  TEST_ALMOST_EQUAL_ABS(signs[0].m_distanceM, 222.4, 1.0, ());
  TEST_ALMOST_EQUAL_ABS(signs[3].m_distanceM, 1111.9, 3.0, ());
}

UNIT_TEST(RoadSigns_Roundabout)
{
  classificator::Load();
  auto const entry = P(0, 4);
  auto const inRing = P(0.3, 4.3);
  Map const map({Road({P(0, 0), entry}, {"highway", "primary"}),
                 Road({entry, inRing, P(0, 4.6), P(-0.3, 4.3), entry}, {"highway", "primary"}, "", {}, {kRing})});

  auto const signs = map.ReadSigns({P(0, 0), entry, inRing, P(0, 4.6)});
  TEST_EQUAL(signs.size(), 1, (signs));
  TEST_EQUAL(signs[0].m_kind, Kind::Roundabout, ());
  TEST_ALMOST_EQUAL_ABS(signs[0].m_distanceM, 444.8, 1.0, ());

  // Nobody may drive round it the wrong way.
  auto const junction = map.ReadJunction(P(0, 0), entry, inRing);
  TEST_EQUAL(junction.m_ways.size(), 1, ());
  TEST(junction.m_ways[0].m_isTaken, ());
}

UNIT_TEST(SignsAhead_FindNext)
{
  std::vector<signs_ahead::Sign> const signs = {{Kind::TrafficLights, 100}, {Kind::Tunnel, 500}};
  TEST_EQUAL(signs_ahead::FindNext(signs, 0, 150)->m_kind, Kind::TrafficLights, ());
  TEST(!signs_ahead::FindNext(signs, 0, 50), ());
  // Passed.
  TEST(!signs_ahead::FindNext(signs, 100, 300), ());
  TEST_EQUAL(signs_ahead::FindNext(signs, 100, 400)->m_kind, Kind::Tunnel, ());
  TEST(!signs_ahead::FindNext(signs, 600, 1000), ());
  TEST(!signs_ahead::FindNext({}, 0, 1000), ());
}
}  // namespace road_signs_ahead_tests
