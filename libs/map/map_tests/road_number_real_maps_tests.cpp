#include "testing/testing.hpp"

#include "map/framework.hpp"
#include "map/road_speed_limit.hpp"

#include "indexer/data_source.hpp"
#include "indexer/feature.hpp"
#include "indexer/ftypes_matcher.hpp"
#include "indexer/scales.hpp"

#include "routing_common/car_model.hpp"

#include "geometry/mercator.hpp"

#include "platform/country_file.hpp"
#include "platform/local_country_file.hpp"

#include <chrono>
#include <cstdlib>
#include <filesystem>
#include <fstream>
#include <iomanip>
#include <string>
#include <thread>
#include <vector>

namespace road_number_real_maps_tests
{
struct Position
{
  double m_lat = 0.0;
  double m_lon = 0.0;
  double m_bearing = 0.0;
};

UNIT_TEST(RoadNumber_NoMap)
{
  Framework frm({} /* params */, false /* loadMaps */);
  TEST_EQUAL(frm.GetRoadNumber(ms::LatLon(39.47, -6.32), 90.0), "", ());
  TEST_EQUAL(frm.GetRoadNumbersAround(ms::LatLon(39.47, -6.32)), "", ());
  TEST_EQUAL(frm.GetRoadNumber(ms::LatLon(1000.0, 1000.0), 90.0), "", ());
}

// On real maps, when SCAR_MAPS names their folder ("Spain_*.mwm"); SCAR_ROADS is a folder to work in:
//   boxes.txt ("ref minLat minLon maxLat maxLon")  -> roads.txt, the numbered roads, links and roundabouts in the box
//   places.txt ("lat lon")                       -> around.txt ("microseconds<TAB>numbers")
//   positions.txt ("lat lon bearing")              -> numbers.txt ("microseconds<TAB>number")
// The same positions are then read on three threads at once: the answers have to be the same.
UNIT_TEST(RoadNumber_RealMaps)
{
  char const * maps = std::getenv("SCAR_MAPS");
  char const * work = std::getenv("SCAR_ROADS");
  if (!maps || !work)
    return;

  Framework frm({} /* params */, false /* loadMaps */);
  for (auto const & entry : std::filesystem::directory_iterator(maps))
  {
    if (entry.path().extension() != ".mwm")
      continue;
    platform::LocalCountryFile file(maps, platform::CountryFile(entry.path().stem().string()), 260714);
    file.SyncWithDisk();
    TEST(frm.RegisterMap(file).second == MwmSet::RegResult::Success, (entry.path().string()));
  }
  std::string const dir = std::string(work) + "/";

  {
    std::ifstream in(dir + "boxes.txt");
    std::ofstream out(dir + "roads.txt");
    out << std::setprecision(9);
    std::string ref;
    double minLat, minLon, maxLat, maxLon;
    while (in >> ref >> minLat >> minLon >> maxLat >> maxLon)
    {
      m2::RectD const rect(mercator::FromLatLon(minLat, minLon), mercator::FromLatLon(maxLat, maxLon));
      frm.GetDataSource().ForEachInRect([&](FeatureType & ft)
      {
        if (ft.GetGeomType() != feature::GeomType::Line || !routing::CarModel::AllLimitsInstance().IsRoad(feature::TypesHolder(ft)) ||
            (ft.GetRef().empty() && !ftypes::IsLinkChecker::Instance()(ft) && !ftypes::IsRoundAboutChecker::Instance()(ft)))
          return;
        ft.ParseGeometry(FeatureType::BEST_GEOMETRY);
        out << ref << '\t' << road_speed_limit::PlainNumbers(ft.GetRef()) << '\t';
        for (size_t i = 0; i < ft.GetPointsCount(); ++i)
        {
          auto const ll = mercator::ToLatLon(ft.GetPoint(i));
          out << ll.m_lat << ' ' << ll.m_lon << ' ';
        }
        out << '\n';
      }, rect, scales::GetUpperScale());
    }
  }

  {
    std::ifstream in(dir + "places.txt");
    std::ofstream out(dir + "around.txt");
    double lat, lon;
    while (in >> lat >> lon)
    {
      auto const start = std::chrono::steady_clock::now();
      auto const numbers = frm.GetRoadNumbersAround(ms::LatLon(lat, lon));
      auto const us = std::chrono::duration_cast<std::chrono::microseconds>(std::chrono::steady_clock::now() - start);
      out << us.count() << '\t' << numbers << '\n';
    }
  }

  std::vector<Position> positions;
  {
    std::ifstream in(dir + "positions.txt");
    Position p;
    while (in >> p.m_lat >> p.m_lon >> p.m_bearing)
      positions.push_back(p);
  }
  auto const read = [&frm](Position const & p) { return frm.GetRoadNumber(ms::LatLon(p.m_lat, p.m_lon), p.m_bearing); };

  std::vector<std::string> numbers;
  std::ofstream out(dir + "numbers.txt");
  for (auto const & p : positions)
  {
    auto const start = std::chrono::steady_clock::now();
    numbers.push_back(read(p));
    auto const us = std::chrono::duration_cast<std::chrono::microseconds>(std::chrono::steady_clock::now() - start);
    out << us.count() << '\t' << numbers.back() << '\n';
  }

  std::vector<size_t> wrong(3);
  std::vector<std::thread> threads;
  for (size_t t = 0; t < wrong.size(); ++t)
  {
    threads.emplace_back([&, t]
    {
      for (size_t i = t; i < positions.size(); i += 7)
        if (read(positions[i]) != numbers[i])
          ++wrong[t];
    });
  }
  // As the app does meanwhile on the main thread, with the state it keeps there.
  for (size_t i = 0; i < positions.size(); i += 7)
    frm.GetRoadSpeedLimitMps(ms::LatLon(positions[i].m_lat, positions[i].m_lon), positions[i].m_bearing);
  for (auto & thread : threads)
    thread.join();
  TEST_EQUAL(wrong, std::vector<size_t>(3), ());
}
}  // namespace road_number_real_maps_tests
