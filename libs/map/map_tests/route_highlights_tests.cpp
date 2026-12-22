#include "testing/testing.hpp"

#include "map/route_highlights.hpp"

#include "geometry/mercator.hpp"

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

}  // namespace route_highlights_tests
