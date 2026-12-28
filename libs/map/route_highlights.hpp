#pragma once

#include "routing/route.hpp"

#include "geometry/latlon.hpp"
#include "geometry/point2d.hpp"

#include <cstdint>
#include <string>
#include <vector>

// A stretch of road painted over the active car route: average-speed (tramo) camera sections,
// traffic jams and roadworks. Drawn by recolouring the route line itself (see df::Subroute::m_segmentColors).
struct RouteHighlight
{
  enum class Kind : uint8_t
  {
    SectionCamera,  // red
    HeavyJam,       // red
    ModerateJam,    // yellow
    Roadworks,      // orange; either direction, a point paints kPointRoadworksLengthM around it
    PossibleRadar,  // purple; official radar zone, either direction, below every other highlight
    Count
  };

  // Direction of travel. |m_from| == |m_to| marks a point (e.g. a reported jam): the stretch is
  // then the kPointHighlightLengthM of route right before it.
  ms::LatLon m_from;
  ms::LatLon m_to;
  Kind m_kind = Kind::ModerateJam;

  bool operator==(RouteHighlight const &) const = default;
};

namespace route_highlights
{
// Purple of the official radar zones, on the route line and on their icon: #AB47FF by day and by night
// (a raw colour needs no style change, and its lightness, 0.64, is not adjusted per theme).
char constexpr kPossibleRadarColor[] = "transit_line_#AB47FF";

// Max distance from the route for a highlight end to snap onto it. Tighter than a dual
// carriageway's width would be unsafe, so direction (from before to) also has to match.
double constexpr kMatchRadiusM = 50.0;
double constexpr kPointHighlightLengthM = 400.0;
double constexpr kPointRoadworksLengthM = 300.0;

/// Colour constant per polyline segment (|polyline|.size() - 1 entries, "" = not highlighted).
/// Returns an empty vector when nothing lands on the route. On overlaps red wins over orange (roadworks),
/// orange over yellow, and yellow over purple (radar zones are kilometres long, the others short).
std::vector<std::string> ComputeSegmentColors(std::vector<m2::PointD> const & polyline,
                                              std::vector<RouteHighlight> const & highlights);

/// Assumed speeds in a reported jam. The feeds tell only how bad it is, so these are estimates.
double constexpr kHeavyJamSpeedMpS = 25 / 3.6;
double constexpr kModerateJamSpeedMpS = 50 / 3.6;

/// The jams of |highlights| on the route, in metres from its beginning; other kinds are skipped.
std::vector<routing::RouteBase::Jam> FindJams(std::vector<m2::PointD> const & polyline,
                                              std::vector<RouteHighlight> const & highlights);

std::string const & GetColor(RouteHighlight::Kind kind);

/// Whether a changed highlight set must redraw the route now: any delivered car route, whether
/// or not the routing session has switched to its "built" state yet.
bool RedrawOnChange(bool isCarRoute, bool hasRouteResult);
}  // namespace route_highlights
