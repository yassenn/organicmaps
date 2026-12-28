#include "testing/testing.hpp"

#include "map/timetable_json.hpp"
#include "map/transit/transit_display.hpp"
#include "map/transit/transit_reader.hpp"

#include "indexer/data_source.hpp"

#include "geometry/mercator.hpp"

#include "platform/platform.hpp"

#include "coding/reader.hpp"

#include <set>
#include <string>

namespace transit_display_tests
{
UNIT_TEST(TransitDisplay_TypesOfLines)
{
  TEST_EQUAL(GetTransitType("subway"), TransitType::Subway, ());
  TEST_EQUAL(GetTransitType("light_rail"), TransitType::LightRail, ());
  TEST_EQUAL(GetTransitType("train"), TransitType::Train, ());
  TEST_EQUAL(GetTransitType("rail"), TransitType::Train, ());
  TEST_EQUAL(GetTransitType("tram"), TransitType::Tram, ());
  TEST_EQUAL(GetTransitType("bus"), TransitType::Bus, ());
  TEST_EQUAL(GetTransitType("trolleybus"), TransitType::Trolleybus, ());
  TEST_EQUAL(GetTransitType("ferry"), TransitType::Ferry, ());
}

UNIT_TEST(TransitDisplay_UnknownTypeIsNeutral)
{
  for (auto const * type : {"", "hyperloop", "Bus", "subway "})
    TEST_EQUAL(GetTransitType(type), TransitType::Unknown, (type));
  TEST_EQUAL(DebugPrint(TransitType::Unknown), "Unknown", ());
  TEST_EQUAL(kTransitSymbols.at(TransitType::Unknown), "transit_other", ());
}

UNIT_TEST(TransitDisplay_SymbolsOfTypes)
{
  TEST_EQUAL(kTransitSymbols.at(TransitType::Bus), "transit_bus", ());
  TEST_EQUAL(kTransitSymbols.at(TransitType::Trolleybus), "transit_bus", ());
  TEST_EQUAL(kTransitSymbols.at(TransitType::Tram), "transit_tram", ());
  TEST_EQUAL(kTransitSymbols.at(TransitType::LightRail), "transit_light_rail", ());
  TEST_EQUAL(kTransitSymbols.at(TransitType::Train), "transit_train", ());
  TEST_EQUAL(kTransitSymbols.at(TransitType::Ferry), "transit_ferry", ());

  for (auto type = static_cast<uint32_t>(TransitType::Subway); type <= static_cast<uint32_t>(TransitType::Unknown);
       ++type)
    TEST_EQUAL(kTransitSymbols.count(static_cast<TransitType>(type)), 1, (type));
}

// CreateTransitMarks needs the size of every symbol, so all of them have to be in the skins of every density.
UNIT_TEST(TransitDisplay_SymbolsAreInSkins)
{
  std::set<std::string> symbols;
  for (auto const & [_, symbol] : kTransitSymbols)
    symbols.insert(symbol);

  for (std::string const density : {"mdpi", "hdpi", "xhdpi", "6plus", "xxhdpi", "xxxhdpi"})
  {
    for (std::string const theme : {"light", "dark"})
    {
      std::string skins;
      for (std::string const skin : {"symbols", "night3d-symbols"})
      {
        std::string xml;
        GetPlatform().GetReader("symbols/" + density + "/" + theme + "/" + skin + ".xml")->ReadAsString(xml);
        skins += xml;
      }
      for (auto const & symbol : symbols)
        for (std::string const suffix : {"-s", "-m"})
          TEST(skins.find("name=\"" + symbol + suffix + "\"") != std::string::npos, (density, theme, symbol + suffix));
    }
  }
}
routing::TimetableTrip MakeTimetableTrip()
{
  using routing::TimetableTrip;
  auto const point = [](double lon) { return mercator::FromLatLon(36.0, lon); };
  TimetableTrip trip;
  trip.m_start = 1000 * 60;
  trip.m_end = 1100 * 60;
  trip.m_rides = 1;
  trip.m_firstUnknown = 1;
  trip.m_validUntil = 20700;

  TimetableTrip::Leg walk;
  walk.m_isWalk = true;
  walk.m_start = 1000 * 60;
  walk.m_end = 1010 * 60;
  walk.m_meters = 800;
  walk.m_endSegment = 2;
  walk.m_stops = {{"", point(-5.0), walk.m_start, 3600}, {"Port \"A\"", point(-4.99), walk.m_end, 3600}};

  TimetableTrip::Leg ferry;
  ferry.m_kind = timetable::Kind::Ferry;
  ferry.m_isTimeUnknown = true;
  ferry.m_operator = "One / Two";
  ferry.m_start = 1040 * 60;
  ferry.m_end = 1100 * 60;
  ferry.m_meters = 30000;
  ferry.m_endSegment = 3;
  ferry.m_stops = {{"Port \"A\"", point(-4.99), ferry.m_start, 3600}, {"Port B", point(-4.6), ferry.m_end, 0}};
  trip.m_legs = {walk, ferry};
  timetable::FeedInfo feed;
  feed.m_credit = "© Somebody";
  trip.m_feeds = {feed, feed};
  return trip;
}

UNIT_TEST(TransitDisplay_TimetableTripOnTheMap)
{
  auto const trip = MakeTimetableTrip();
  std::vector<routing::RouteSegment> segments;
  double distance = 0;
  for (double const lon : {-5.0, -4.99, -4.6})
  {
    segments.emplace_back(routing::Segment(), routing::turns::TurnItem(),
                          geometry::PointWithAltitude(mercator::FromLatLon(36.0, lon)),
                          routing::RouteSegment::RoadNameInfo());
    segments.back().SetDistancesAndTime(distance, 0, 0);
    distance += 1000;
  }

  FrozenDataSource dataSource;
  TransitReadManager manager(dataSource, [](auto const &, auto const &) {},
                             [](m2::RectD const &) { return std::vector<MwmSet::MwmId>(); });
  StringsBundle const strings;
  std::map<std::string, m2::PointF> const sizes;
  TransitRouteDisplay display(manager, [](routing::NumMwmId) { return MwmSet::MwmId(); },
                              [&strings]() -> StringsBundle const & { return strings; }, nullptr, sizes);
  df::Subroute subroute;
  subroute.m_polyline.Add(mercator::FromLatLon(36.0, -5.0));
  TEST(display.ProcessTimetableTrip(trip, segments, subroute), ());

  TEST_EQUAL(subroute.m_polyline.GetSize(), 3, ());
  TEST_EQUAL(subroute.m_style.size(), 2, ());
  TEST_EQUAL(subroute.m_style[0].m_color, df::kRoutePedestrian, ());
  TEST_EQUAL(subroute.m_style[0].m_endIndex, subroute.m_style[1].m_startIndex, ());
  TEST_EQUAL(subroute.m_markers.size(), 2, ());

  auto const & info = display.GetRouteInfo();
  TEST_EQUAL(info.m_steps.size(), 2, ());
  TEST_EQUAL(info.m_steps[1].m_type, TransitType::Ferry, ());
  TEST_EQUAL(info.m_totalTimeInSec, 6000, ());
  TEST_EQUAL(info.m_totalPedestrianTimeInSec, 600, ());
}

UNIT_TEST(TransitDisplay_TimetableJson)
{
  routing::RoutesResult result;
  TEST_EQUAL(GetTimetableJson(result, {}), "", ());

  result.m_timetableStatus = routing::TimetableStatus::Trips;
  result.m_routes.resize(1);
  result.m_routes[0].SetTimetableTrip(std::make_shared<routing::TimetableTrip const>(MakeTimetableTrip()));
  auto const json = GetTimetableJson(result, {false, true, 77});
  for (std::string const part :
       {"\"status\":1", "\"isNow\":false", "\"isArriveBy\":true", "\"time\":77", "\"active\":true", "\"type\":8",
        "\"firstUnknown\":1", "\"unknown\":true", "\"name\":\"Port \\\"A\\\"\"", "\"validUntil\":20700"})
    TEST(json.find(part) != std::string::npos, (part, json));

  // The same source is named once.
  auto const sources = GetTimetableSourcesJson(MakeTimetableTrip().m_feeds);
  TEST(sources.find("\"credit\":\"© Somebody\"") != std::string::npos, (sources));
  TEST_EQUAL(sources.find("© Somebody"), sources.rfind("© Somebody"), ());
}
}  // namespace transit_display_tests
