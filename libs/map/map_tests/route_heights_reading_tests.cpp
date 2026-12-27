#include "testing/testing.hpp"

#include "routing/route_heights.hpp"

#include "generator/altitude_generator.hpp"
#include "generator/generator_tests_support/test_feature.hpp"
#include "generator/generator_tests_support/test_mwm_builder.hpp"

#include "indexer/classificator_loader.hpp"
#include "indexer/data_source.hpp"
#include "indexer/feature_processor.hpp"

#include "platform/country_file.hpp"
#include "platform/local_country_file.hpp"
#include "platform/platform.hpp"
#include "platform/platform_tests_support/scoped_dir.hpp"

#include "geometry/mercator.hpp"

#include "base/file_name_utils.hpp"

#include "defines.hpp"

#include <algorithm>
#include <chrono>
#include <cmath>
#include <functional>
#include <future>
#include <map>
#include <memory>
#include <optional>
#include <string>
#include <utility>
#include <vector>

namespace route_heights_reading_tests
{
using namespace platform;
using namespace routing;

// 5 m in about 111 m to the north.
double constexpr kGrade = 0.045;
double constexpr kStep = 0.001;
// The ground is much lower under a bridge.
double constexpr kBridgeFrom = 0.0105;
double constexpr kBridgeTo = 0.0155;

double GetRoadHeight(m2::PointD const & p)
{
  return 100.0 + 5.0 * p.y / kStep;
}

class HillGetter : public AltitudeGetter
{
public:
  geometry::Altitude GetAltitude(m2::PointD const & p) override
  {
    double const depth = p.y > kBridgeFrom && p.y < kBridgeTo ? 40.0 : 0.0;
    return static_cast<geometry::Altitude>(std::lround(GetRoadHeight(p) - depth));
  }
};

std::vector<m2::PointD> MakePoints(int from, int to)
{
  std::vector<m2::PointD> res;
  int const step = from < to ? 1 : -1;
  for (int i = from; i != to + step; i += step)
    res.emplace_back(0.0, i * kStep);
  return res;
}

class HeightsReader
{
public:
  HeightsReader() : m_dir(base::JoinPath(GetPlatform().WritableDir(), "route_heights_test"))
  {
    classificator::Load();
    using generator::tests_support::TestStreet;
    // To the south from the beginning, so the route takes its first road backwards.
    AddMap(0, true /* hasHeights */,
           {TestStreet(MakePoints(10, 0), "", ""), MakeBridge(MakePoints(10, 16)),
            TestStreet(MakePoints(16, 30), "", "")});
    AddMap(1, false /* hasHeights */, {TestStreet(MakePoints(30, 60), "", "")});
  }

  /// Along x = 0 to the north.
  RouteRoads MakeRoads(std::vector<m2::PointD> points)
  {
    RouteRoads roads;
    roads.m_points = std::move(points);
    roads.m_distancesM.push_back(0.0);
    for (size_t i = 0; i + 1 < roads.m_points.size(); ++i)
    {
      auto const & from = roads.m_points[i];
      auto const & to = roads.m_points[i + 1];
      roads.m_distancesM.push_back(roads.m_distancesM.back() + mercator::DistanceOnEarth(from, to));
      roads.m_segments.push_back(FindSegment(from, to));
    }
    return roads;
  }

  std::shared_ptr<RouteHeightsReader> MakeReader(RouteRoads roads) const
  {
    auto mwmIds = m_mwmIds;
    return std::make_shared<RouteHeightsReader>(m_dataSource, std::move(roads), std::move(mwmIds));
  }

  RouteHeights Read(RouteRoads const & roads) const
  {
    auto const reader = MakeReader(roads);
    TEST(reader->Read(std::chrono::hours(1)), ());
    return reader->GetHeights();
  }

  std::map<NumMwmId, MwmSet::MwmId> m_mwmIds;

private:
  static generator::tests_support::TestStreet MakeBridge(std::vector<m2::PointD> const & points)
  {
    generator::tests_support::TestStreet res(points, "", "");
    res.SetType({"highway", "primary", "bridge"});
    return res;
  }

  void AddMap(NumMwmId id, bool hasHeights, std::vector<generator::tests_support::TestStreet> const & streets)
  {
    std::string const name = "heights" + std::to_string(id);
    LocalCountryFile country(m_dir, CountryFile(name), 1);
    {
      generator::tests_support::TestMwmBuilder builder(country, feature::DataHeader::MapType::Country);
      for (auto const & street : streets)
        builder.Add(street);
    }
    auto const path = base::JoinPath(m_dir, name + DATA_FILE_EXTENSION);
    if (hasHeights)
    {
      HillGetter getter;
      BuildRoadAltitudes(path, getter);
    }
    auto const res = m_dataSource.RegisterMap(country);
    TEST_EQUAL(res.second, MwmSet::RegResult::Success, ());
    m_mwmIds.emplace(id, res.first);
    feature::ForEachFeature(path, [&](FeatureType & f, uint32_t featureId)
    {
      f.ParseGeometry(FeatureType::BEST_GEOMETRY);
      for (uint32_t i = 0; i + 1 < f.GetPointsCount(); ++i)
        m_segments.emplace_back(Segment(id, featureId, i, true /* forward */),
                                std::make_pair(f.GetPoint(i).y, f.GetPoint(i + 1).y));
    });
  }

  Segment FindSegment(m2::PointD const & from, m2::PointD const & to) const
  {
    double const middle = (from.y + to.y) / 2;
    if (from.x == 0.0 && to.x == 0.0)
    {
      for (auto const & [segment, ys] : m_segments)
      {
        if (middle > std::min(ys.first, ys.second) && middle < std::max(ys.first, ys.second))
          return (ys.first < ys.second) == (from.y < to.y) ? segment : segment.GetReversed();
      }
    }
    return Segment(kFakeNumMwmId, 0, 0, true);
  }

  std::string const m_dir;
  tests_support::ScopedDirCleanup m_scopedDir{m_dir};
  FrozenDataSource m_dataSource;
  std::vector<std::pair<Segment, std::pair<double, double>>> m_segments;
};

UNIT_TEST(RouteHeights_ReadFromMaps)
{
  HeightsReader reader;

  // The way from a house to the road, a part of a segment at both ends, a road backwards, a bridge and a road.
  std::vector<m2::PointD> points = {{0.0003, 0.0004}, {0.0, 0.0004}};
  for (auto const & p : MakePoints(1, 20))
    points.push_back(p);
  points.push_back({0.0, 0.0206});

  auto const roads = reader.MakeRoads(points);
  TEST(!roads.m_segments[0].IsRealSegment(), ());
  TEST(!roads.m_segments[1].IsForward(), ());
  TEST(roads.m_segments.back().IsForward(), ());

  auto const heights = reader.Read(roads);
  auto const & altitudes = heights.GetAltitudes();
  TEST_EQUAL(altitudes.size(), points.size(), ());
  for (size_t i = 1; i < points.size(); ++i)
    TEST_LESS_OR_EQUAL(std::fabs(altitudes[i] - GetRoadHeight(points[i])), 1.0, (i, points[i]));
  for (double d = 200.0; d < roads.m_distancesM.back() - 200.0; d += 50.0)
    TEST_ALMOST_EQUAL_ABS(*heights.GetGrade(d), kGrade, 0.01, (d));

  // The way back.
  std::reverse(points.begin(), points.end());
  auto const back = reader.Read(reader.MakeRoads(points));
  TEST_ALMOST_EQUAL_ABS(*back.GetGrade(500.0), -kGrade, 0.01, ());
}

UNIT_TEST(RouteHeights_ReadingLetsOthersWork)
{
  Platform::ThreadRunner runner;
  HeightsReader maps;
  auto const roads = maps.MakeRoads(MakePoints(0, 29));
  auto const whole = maps.Read(roads);

  for (bool const isReplaced : {false, true})
  {
    // Only on the background thread, until the end of the test.
    size_t otherTasks = 0;
    size_t otherTasksBeforeHeights = 0;
    std::optional<RouteHeights> heights;
    std::promise<void> done;

    // Like the position updates: every task adds the next one.
    std::function<void()> const other = [&]
    {
      if (++otherTasks == 100)
        done.set_value();
      else
        GetPlatform().RunTask(Platform::Thread::Background, other);
    };
    GetPlatform().RunTask(Platform::Thread::Background, [&]
    {
      ReadRouteHeightsInBackground(maps.MakeReader(roads), [&] { return isReplaced && otherTasks == 3; },
                                   [&](RouteHeights && res)
      {
        otherTasksBeforeHeights = otherTasks;
        heights = std::move(res);
      }, std::chrono::seconds(0));
      other();
    });
    done.get_future().wait();

    TEST_EQUAL(heights.has_value(), !isReplaced, ());
    if (isReplaced)
      continue;
    // One segment at a time.
    TEST_GREATER_OR_EQUAL(otherTasksBeforeHeights, roads.m_segments.size() - 1, ());
    TEST_EQUAL(heights->GetAltitudes(), whole.GetAltitudes(), ());
  }
}

UNIT_TEST(RouteHeights_MapsWithoutHeights)
{
  HeightsReader reader;

  // The second map has no heights: they are known only in the first one.
  auto const both = reader.MakeRoads(MakePoints(20, 50));
  TEST_EQUAL(both.m_segments.front().GetMwmId(), 0, ());
  TEST_EQUAL(both.m_segments.back().GetMwmId(), 1, ());
  auto const heights = reader.Read(both);
  TEST(heights.GetAltitudes().empty(), ());
  TEST_ALMOST_EQUAL_ABS(*heights.GetGrade(500.0), kGrade, 0.01, ());
  TEST(!heights.GetGrade(2000.0), ());

  // A map that was deleted.
  reader.m_mwmIds.clear();
  auto const unknown = reader.Read(both);
  TEST(unknown.GetAltitudes().empty(), ());
  TEST(!unknown.GetGrade(500.0), ());

  // No route.
  TEST(reader.Read(RouteRoads()).GetAltitudes().empty(), ());
}
}  // namespace route_heights_reading_tests
