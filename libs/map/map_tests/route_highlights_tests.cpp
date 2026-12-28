#include "testing/testing.hpp"

#include "map/route_highlights.hpp"

#include "drape_frontend/color_constants.hpp"

#include "indexer/classificator_loader.hpp"
#include "indexer/map_style_reader.hpp"

#include "geometry/mercator.hpp"

#include "drape/color.hpp"

#include "base/logging.hpp"
#include "base/math.hpp"
#include "base/scope_guard.hpp"
#include "base/timer.hpp"

#include <algorithm>
#include <cmath>
#include <cstdlib>
#include <functional>
#include <vector>

namespace route_highlights_tests
{
using route_highlights::ComputeSegmentColors;

// A straight road heading north from (41.0, 2.0): 10 segments of ~111 m.
std::vector<m2::PointD> Road()
{
  std::vector<m2::PointD> pts;
  for (int i = 0; i <= 10; ++i)
    pts.push_back(mercator::FromLatLon(41.0 + i * 0.001, 2.0));
  return pts;
}

UNIT_TEST(RouteHighlights_SectionAlongRoute)
{
  // Entry at ~222 m, exit at ~555 m, a few metres off the road.
  RouteHighlight const tramo{{41.002, 2.0001}, {41.005, 2.0001}, RouteHighlight::Kind::SectionCamera};
  auto const colors = ComputeSegmentColors(Road(), {tramo});
  TEST_EQUAL(colors.size(), 10, ());
  for (size_t i = 0; i < colors.size(); ++i)
    TEST_EQUAL(colors[i].empty(), !(i >= 2 && i < 5), (i));
  TEST_EQUAL(colors[2], route_highlights::GetColor(RouteHighlight::Kind::SectionCamera), ());
}

UNIT_TEST(RouteHighlights_LongRouteWithFiftyZones)
{
  // 50,000 points, 15 m apart, on a road that winds; 50 radar zones of 5 km, 10 km apart.
  std::vector<ms::LatLon> road;
  for (int i = 0; i < 50000; ++i)
    road.emplace_back(35.0 + i * 0.000135, -5.0 + 0.02 * std::sin(i * 0.002));
  std::vector<m2::PointD> pts;
  for (auto const & p : road)
    pts.push_back(mercator::FromLatLon(p));
  std::vector<RouteHighlight> zones;
  for (int k = 0; k < 50; ++k)
    zones.push_back({road[200 + k * 990], road[200 + k * 990 + 330], RouteHighlight::Kind::PossibleRadar});

  base::Timer timer;
  auto const colors = ComputeSegmentColors(pts, zones);
  LOG(LINFO, ("50 zones on a route of", pts.size(), "points:", timer.ElapsedMilliseconds(), "ms"));

  TEST_EQUAL(colors.size(), pts.size() - 1, ());
  for (int i = 0; i < static_cast<int>(colors.size()); ++i)
  {
    int const k = (i - 200) / 990;
    bool const inside = i >= 200 && k < 50 && (i - 200) % 990 < 330;
    TEST_EQUAL(!colors[i].empty(), inside, (i));
  }
}

UNIT_TEST(RouteHighlights_SnapsWithinItsRadiusAtAnyLatitude)
{
  // 45 m beside the road is on it, 55 m is not, near the equator as in the far north.
  for (double const lat : {1.0, 35.0, 41.0, 60.0, 70.0})
  {
    std::vector<m2::PointD> pts;
    for (int i = 0; i <= 10; ++i)
      pts.push_back(mercator::FromLatLon(lat + i * 0.001, 2.0));
    double const perLon = 111320.0 * std::cos(lat * math::pi / 180.0);
    for (double const m : {45.0, 55.0})
    {
      RouteHighlight const zone{{lat + 0.002, 2.0 + m / perLon}, {lat + 0.005, 2.0 + m / perLon}, RouteHighlight::Kind::PossibleRadar};
      TEST_EQUAL(ComputeSegmentColors(pts, {zone}).empty(), m > 50.0, (lat, m));
    }
  }
}

UNIT_TEST(RouteHighlights_OppositeDirectionAndFarAwayIgnored)
{
  RouteHighlight const reversed{{41.005, 2.0}, {41.002, 2.0}, RouteHighlight::Kind::HeavyJam};
  RouteHighlight const farAway{{41.002, 2.01}, {41.005, 2.01}, RouteHighlight::Kind::HeavyJam};
  TEST(ComputeSegmentColors(Road(), {reversed, farAway}).empty(), ());
}

UNIT_TEST(RouteHighlights_PointJamPaintsStretchBeforeIt)
{
  RouteHighlight const jam{{41.008, 2.0}, {41.008, 2.0}, RouteHighlight::Kind::ModerateJam};
  auto const colors = ComputeSegmentColors(Road(), {jam});
  TEST_EQUAL(colors.size(), 10, ());
  // ~400 m before ~888 m: segments 4..7.
  for (size_t i = 0; i < colors.size(); ++i)
    TEST_EQUAL(colors[i].empty(), !(i >= 4 && i < 8), (i));
}

UNIT_TEST(RouteHighlights_RedWinsOverYellow)
{
  RouteHighlight const moderate{{41.001, 2.0}, {41.006, 2.0}, RouteHighlight::Kind::ModerateJam};
  RouteHighlight const heavy{{41.003, 2.0}, {41.004, 2.0}, RouteHighlight::Kind::HeavyJam};
  auto const red = route_highlights::GetColor(RouteHighlight::Kind::HeavyJam);
  auto const yellow = route_highlights::GetColor(RouteHighlight::Kind::ModerateJam);
  for (auto const & order : {std::vector{moderate, heavy}, std::vector{heavy, moderate}})
  {
    auto const colors = ComputeSegmentColors(Road(), order);
    TEST_EQUAL(colors[3], red, ());
    TEST_EQUAL(colors[1], yellow, ());
    TEST_EQUAL(colors[5], yellow, ());
  }
}
UNIT_TEST(RouteHighlights_RouteJoinsSectionPartway)
{
  // The section starts ~222 m before the route does: paint from the route start to the exit.
  RouteHighlight const tramo{{40.998, 2.0}, {41.004, 2.0}, RouteHighlight::Kind::SectionCamera};
  auto const colors = ComputeSegmentColors(Road(), {tramo});
  TEST_EQUAL(colors.size(), 10, ());
  for (size_t i = 0; i < colors.size(); ++i)
    TEST_EQUAL(colors[i].empty(), i >= 4, (i));
}

UNIT_TEST(RouteHighlights_RouteLeavesSectionPartway)
{
  // The section ends ~333 m after the route does: paint from the entry to the route end.
  RouteHighlight const tramo{{41.006, 2.0}, {41.013, 2.0}, RouteHighlight::Kind::SectionCamera};
  auto const colors = ComputeSegmentColors(Road(), {tramo});
  TEST_EQUAL(colors.size(), 10, ());
  for (size_t i = 0; i < colors.size(); ++i)
    TEST_EQUAL(colors[i].empty(), i < 6, (i));
}

UNIT_TEST(RouteHighlights_PartialSectionAgainstRouteIgnored)
{
  // Same partial overlaps, but the sections run against the route: the other carriageway.
  RouteHighlight const endsOnRoute{{41.013, 2.0}, {41.006, 2.0}, RouteHighlight::Kind::SectionCamera};
  RouteHighlight const startsOnRoute{{41.004, 2.0}, {40.998, 2.0}, RouteHighlight::Kind::SectionCamera};
  TEST(ComputeSegmentColors(Road(), {endsOnRoute, startsOnRoute}).empty(), ());
}

// The hazard layer can push the highlights before the session reports the route built: they must
// still redraw a route that has been delivered (on the phone the red bands never appeared).
UNIT_TEST(RouteHighlights_RedrawDeliveredCarRouteBeforeItIsBuilt)
{
  TEST(route_highlights::RedrawOnChange(true /* isCarRoute */, true /* hasRouteResult */), ());
  TEST(!route_highlights::RedrawOnChange(true /* isCarRoute */, false /* hasRouteResult */), ());
  TEST(!route_highlights::RedrawOnChange(false /* isCarRoute */, true /* hasRouteResult */), ());
}

// Roadworks paint their stretch orange, in either direction (works close both ways or their
// direction is unknown); a point paints about 300 m centred on it.
UNIT_TEST(RouteHighlights_RoadworksStretchInEitherDirection)
{
  auto const orange = route_highlights::GetColor(RouteHighlight::Kind::Roadworks);
  TEST_NOT_EQUAL(orange, route_highlights::GetColor(RouteHighlight::Kind::SectionCamera), ());
  TEST_NOT_EQUAL(orange, route_highlights::GetColor(RouteHighlight::Kind::ModerateJam), ());
  for (auto const & works : {RouteHighlight{{41.002, 2.0}, {41.005, 2.0}, RouteHighlight::Kind::Roadworks},
                             RouteHighlight{{41.005, 2.0}, {41.002, 2.0}, RouteHighlight::Kind::Roadworks}})
  {
    auto const colors = ComputeSegmentColors(Road(), {works});
    TEST_EQUAL(colors.size(), 10, ());
    for (size_t i = 0; i < colors.size(); ++i)
      TEST_EQUAL(colors[i].empty() ? "" : colors[i], (i >= 2 && i < 5) ? orange : "", (i));
  }
}

UNIT_TEST(RouteHighlights_RoadworksPointPaintsAroundIt)
{
  // Point at ~555 m: 150 m either side covers ~405..705 m, segments 3..6.
  RouteHighlight const works{{41.005, 2.0}, {41.005, 2.0}, RouteHighlight::Kind::Roadworks};
  auto const colors = ComputeSegmentColors(Road(), {works});
  TEST_EQUAL(colors.size(), 10, ());
  for (size_t i = 0; i < colors.size(); ++i)
    TEST_EQUAL(colors[i].empty(), !(i >= 3 && i < 7), (i));
}

UNIT_TEST(RouteHighlights_RedWinsOverRoadworksAndRoadworksOverYellow)
{
  RouteHighlight const moderate{{41.001, 2.0}, {41.008, 2.0}, RouteHighlight::Kind::ModerateJam};
  RouteHighlight const works{{41.002, 2.0}, {41.006, 2.0}, RouteHighlight::Kind::Roadworks};
  RouteHighlight const tramo{{41.003, 2.0}, {41.004, 2.0}, RouteHighlight::Kind::SectionCamera};
  auto const red = route_highlights::GetColor(RouteHighlight::Kind::SectionCamera);
  auto const orange = route_highlights::GetColor(RouteHighlight::Kind::Roadworks);
  auto const yellow = route_highlights::GetColor(RouteHighlight::Kind::ModerateJam);
  for (auto const & order : {std::vector{moderate, works, tramo}, std::vector{tramo, works, moderate}})
  {
    auto const colors = ComputeSegmentColors(Road(), order);
    TEST_EQUAL(colors[1], yellow, ());
    TEST_EQUAL(colors[2], orange, ());
    TEST_EQUAL(colors[3], red, ());
    TEST_EQUAL(colors[5], orange, ());
    TEST_EQUAL(colors[7], yellow, ());
  }
}

// Runs |fn| in a light and a dark style, with the colours the renderer uses.
void ForLightAndDark(std::function<void(MapStyle)> const & fn)
{
  auto const old = GetStyleReader().GetCurrentStyle();
  SCOPE_GUARD(restore, [old]
  {
    GetStyleReader().SetCurrentStyle(old);
    classificator::Load();
  });
  for (auto const style : {MapStyleVehicleLight, MapStyleVehicleDark})
  {
    GetStyleReader().SetCurrentStyle(style);
    classificator::Load();
    df::LoadTransitColors();
    fn(style);
  }
}

// The exact colours the route line gets, by day and by night: raw "transit_line_#RRGGBB" names go
// through dp::HSL::AdjustLightness, which must leave both alone.
UNIT_TEST(RouteHighlights_RoadworksAreOrange)
{
  TEST_EQUAL(route_highlights::GetColor(RouteHighlight::Kind::Roadworks), "transit_line_#FF7A00", ());
  ForLightAndDark([](MapStyle style)
  {
    auto const color = df::GetColorConstant(route_highlights::GetColor(RouteHighlight::Kind::Roadworks));
    TEST_EQUAL(color, dp::Color(0xFF, 0x7A, 0x00), (style));
  });
}

UNIT_TEST(RouteHighlights_PossibleRadarIsPurple)
{
  TEST_EQUAL(route_highlights::GetColor(RouteHighlight::Kind::PossibleRadar), "transit_line_#AB47FF", ());
  ForLightAndDark([](MapStyle style)
  {
    auto const color = df::GetColorConstant(route_highlights::GetColor(RouteHighlight::Kind::PossibleRadar));
    TEST_EQUAL(color, dp::Color(0xAB, 0x47, 0xFF), (style));
    // Not the fallback an unknown "transit_" name turns into.
    TEST(!(color == dp::Color::Purple()), (style));
  });
}

// Red, orange, yellow and purple are four different colours on screen, by day and by night.
UNIT_TEST(RouteHighlights_ColorsDiffer)
{
  using Kind = RouteHighlight::Kind;
  ForLightAndDark([](MapStyle style)
  {
    Kind const kinds[] = {Kind::SectionCamera, Kind::ModerateJam, Kind::Roadworks, Kind::PossibleRadar};
    for (auto const a : kinds)
    {
      for (auto const b : kinds)
      {
        if (a == b)
          continue;
        auto const ca = df::GetColorConstant(route_highlights::GetColor(a));
        auto const cb = df::GetColorConstant(route_highlights::GetColor(b));
        // Far apart, not just unequal: at least 60 of 255 on one channel.
        int const dr = abs(int(ca.GetRed()) - int(cb.GetRed()));
        int const dg = abs(int(ca.GetGreen()) - int(cb.GetGreen()));
        int const db = abs(int(ca.GetBlue()) - int(cb.GetBlue()));
        TEST_GREATER_OR_EQUAL(std::max({dr, dg, db}), 60, (style, static_cast<int>(a), static_cast<int>(b), ca, cb));
      }
    }
  });
}

// An official radar zone paints its stretch purple whichever way its line runs.
UNIT_TEST(RouteHighlights_PossibleRadarStretchInEitherDirection)
{
  auto const purple = route_highlights::GetColor(RouteHighlight::Kind::PossibleRadar);
  for (auto const & zone : {RouteHighlight{{41.002, 2.0}, {41.007, 2.0}, RouteHighlight::Kind::PossibleRadar},
                            RouteHighlight{{41.007, 2.0}, {41.002, 2.0}, RouteHighlight::Kind::PossibleRadar}})
  {
    auto const colors = ComputeSegmentColors(Road(), {zone});
    TEST_EQUAL(colors.size(), 10, ());
    for (size_t i = 0; i < colors.size(); ++i)
      TEST_EQUAL(colors[i].empty() ? "" : colors[i], (i >= 2 && i < 7) ? purple : "", (i));
  }
}

// A zone on another road, or one the app did not cut to the route, paints nothing it should not.
UNIT_TEST(RouteHighlights_PossibleRadarOutAndBackOverTheSameRoad)
{
  // 40 km out and back over the very same points, which do not lie on whole numbers.
  std::vector<ms::LatLon> way;
  for (int i = 0; i <= 400; ++i)
    way.emplace_back(41.0 + i * 0.000917, 2.0 + 0.003 * std::sin(i * 0.37));
  std::vector<m2::PointD> pts;
  for (auto const & p : way)
    pts.push_back(mercator::FromLatLon(p));
  for (size_t i = way.size() - 1; i-- > 0;)
    pts.push_back(mercator::FromLatLon(way[i]));

  // Ends between two points of the road, as the app cuts them.
  auto const between = [&way](int i, double t)
  { return ms::LatLon(way[i].m_lat + t * (way[i + 1].m_lat - way[i].m_lat), way[i].m_lon + t * (way[i + 1].m_lon - way[i].m_lon)); };
  for (double const t : {0.0, 0.1, 0.33, 0.5, 0.77, 0.9})
  {
    for (int const first : {20, 63, 140})
    {
      int const last = first + 80;
      RouteHighlight const there{between(first, t), between(last, t), RouteHighlight::Kind::PossibleRadar};
      RouteHighlight const back{there.m_to, there.m_from, RouteHighlight::Kind::PossibleRadar};
      auto const colors = ComputeSegmentColors(pts, {there, back});
      TEST_EQUAL(colors.size(), 800, ());
      for (int i = 0; i < 800; ++i)
      {
        int const segment = i < 400 ? i : 799 - i;
        if (segment == first || segment == last)
          continue;  // Cut at one of the ends.
        TEST_EQUAL(!colors[i].empty(), segment > first && segment < last, (i, first, t));
      }
    }
  }
}

UNIT_TEST(RouteHighlights_PossibleRadarShortcutBackToTheStartIsNotPainted)
{
  // 1 km north over the zone's bend to the east, then straight back to where the zone starts.
  std::vector<ms::LatLon> const way = {{40.999, 2.0}, {41.0, 2.0},   {41.003, 2.012}, {41.007, 2.012},
                                       {41.01, 2.0},  {41.005, 2.0}, {41.0, 2.0},     {40.999, 2.0}};
  std::vector<m2::PointD> pts;
  for (auto const & p : way)
    pts.push_back(mercator::FromLatLon(p));
  RouteHighlight const zone{{41.0, 2.0}, {41.01, 2.0}, RouteHighlight::Kind::PossibleRadar};
  auto const colors = ComputeSegmentColors(pts, {zone});
  TEST_EQUAL(colors.size(), 7, ());
  for (size_t i = 0; i < colors.size(); ++i)
    TEST_EQUAL(!colors[i].empty(), i >= 1 && i < 4, (i));
}

UNIT_TEST(RouteHighlights_PossibleRadarOffTheRouteIgnored)
{
  RouteHighlight const farAway{{41.002, 2.01}, {41.007, 2.01}, RouteHighlight::Kind::PossibleRadar};
  TEST(ComputeSegmentColors(Road(), {farAway}).empty(), ());
}

// Purple lies below everything else: a camera section, roadworks or a jam inside a zone stay visible.
UNIT_TEST(RouteHighlights_EveryOtherColourWinsOverPurple)
{
  using Kind = RouteHighlight::Kind;
  RouteHighlight const zone{{41.0, 2.0}, {41.010, 2.0}, Kind::PossibleRadar};
  RouteHighlight const tramo{{41.001, 2.0}, {41.002, 2.0}, Kind::SectionCamera};
  RouteHighlight const works{{41.003, 2.0}, {41.004, 2.0}, Kind::Roadworks};
  RouteHighlight const moderate{{41.005, 2.0}, {41.006, 2.0}, Kind::ModerateJam};
  RouteHighlight const heavy{{41.007, 2.0}, {41.008, 2.0}, Kind::HeavyJam};
  auto const purple = route_highlights::GetColor(Kind::PossibleRadar);
  for (auto const & order : {std::vector{zone, tramo, works, moderate, heavy}, std::vector{heavy, moderate, works, tramo, zone}})
  {
    auto const colors = ComputeSegmentColors(Road(), order);
    TEST_EQUAL(colors.size(), 10, ());
    TEST_EQUAL(colors[0], purple, ());
    TEST_EQUAL(colors[1], route_highlights::GetColor(Kind::SectionCamera), ());
    TEST_EQUAL(colors[2], purple, ());
    TEST_EQUAL(colors[3], route_highlights::GetColor(Kind::Roadworks), ());
    TEST_EQUAL(colors[4], purple, ());
    TEST_EQUAL(colors[5], route_highlights::GetColor(Kind::ModerateJam), ());
    TEST_EQUAL(colors[6], purple, ());
    TEST_EQUAL(colors[7], route_highlights::GetColor(Kind::HeavyJam), ());
    TEST_EQUAL(colors[8], purple, ());
    TEST_EQUAL(colors[9], purple, ());
  }
}

UNIT_TEST(RouteHighlights_FindJams)
{
  using Kind = RouteHighlight::Kind;
  ms::LatLon const south(41.002, 2.0);
  ms::LatLon const north(41.005, 2.0);
  auto const jams = route_highlights::FindJams(Road(), {{south, north, Kind::HeavyJam},
                                                        {south, north, Kind::ModerateJam},
                                                        {south, north, Kind::Roadworks},
                                                        {south, north, Kind::SectionCamera},
                                                        {north, south, Kind::HeavyJam}});
  // The last one is on the other carriageway.
  TEST_EQUAL(jams.size(), 2, ());
  for (auto const & jam : jams)
  {
    TEST_ALMOST_EQUAL_ABS(jam.m_startM, 222.4, 2.0, ());
    TEST_ALMOST_EQUAL_ABS(jam.m_endM, 556.0, 2.0, ());
  }
  TEST_EQUAL(jams[0].m_speedMpS, route_highlights::kHeavyJamSpeedMpS, ());
  TEST_EQUAL(jams[1].m_speedMpS, route_highlights::kModerateJamSpeedMpS, ());

  TEST(route_highlights::FindJams(Road(), {}).empty(), ());
  TEST(route_highlights::FindJams({}, {{south, north, Kind::HeavyJam}}).empty(), ());
}
}  // namespace route_highlights_tests
