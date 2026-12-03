#include "map/route_highlights.hpp"

#include "geometry/mercator.hpp"
#include "geometry/parametrized_segment.hpp"
#include "geometry/rect2d.hpp"

#include <algorithm>
#include <limits>
#include <optional>

namespace route_highlights
{
namespace
{
// Reuse the route traffic colours, so no style recompilation is needed: red #D93025 and
// yellow #E0B93B (their style opacity is ignored, the route renderer draws them opaque).
std::string const kRed = "RouteTrafficG1";
std::string const kYellow = "RouteTrafficG3";

bool IsRed(RouteHighlight::Kind kind)
{
  return kind != RouteHighlight::Kind::ModerateJam;
}

// Distance in metres along |polyline| of |p|'s projection, or nullopt when |p| is off the route.
std::optional<double> Project(std::vector<m2::PointD> const & polyline, std::vector<double> const & cumulativeM,
                              m2::PointD const & p)
{
  double bestM = std::numeric_limits<double>::max();
  double along = 0.0;
  for (size_t i = 0; i + 1 < polyline.size(); ++i)
  {
    m2::ParametrizedSegment<m2::PointD> const segment(polyline[i], polyline[i + 1]);
    m2::PointD const closest = segment.ClosestPointTo(p);
    double const d = mercator::DistanceOnEarth(closest, p);
    if (d < bestM)
    {
      bestM = d;
      along = cumulativeM[i] + mercator::DistanceOnEarth(polyline[i], closest);
    }
  }
  if (bestM > kMatchRadiusM)
    return std::nullopt;
  return along;
}
}  // namespace

std::string const & GetColor(RouteHighlight::Kind kind)
{
  return IsRed(kind) ? kRed : kYellow;
}

std::vector<std::string> ComputeSegmentColors(std::vector<m2::PointD> const & polyline,
                                              std::vector<RouteHighlight> const & highlights)
{
  if (polyline.size() < 2 || highlights.empty())
    return {};

  std::vector<double> cumulativeM(polyline.size(), 0.0);
  m2::RectD bounds;
  bounds.Add(polyline[0]);
  for (size_t i = 1; i < polyline.size(); ++i)
  {
    cumulativeM[i] = cumulativeM[i - 1] + mercator::DistanceOnEarth(polyline[i - 1], polyline[i]);
    bounds.Add(polyline[i]);
  }
  // MetersToMercator() is exact at the equator only; x2 keeps the margin safe up to 60 deg.
  double const marginMerc = 2.0 * mercator::MetersToMercator(kMatchRadiusM);
  bounds.Inflate(marginMerc, marginMerc);

  std::vector<std::string> colors(polyline.size() - 1);
  bool any = false;
  for (auto const & h : highlights)
  {
    m2::PointD const to = mercator::FromLatLon(h.m_to);
    m2::PointD const from = mercator::FromLatLon(h.m_from);
    if (!bounds.IsPointInside(to) && !bounds.IsPointInside(from))
      continue;

    auto const toM = Project(polyline, cumulativeM, to);
    if (!toM)
      continue;

    double startM = 0.0;
    double endM = *toM;
    if (h.m_from == h.m_to)
    {
      startM = std::max(0.0, endM - kPointHighlightLengthM);
    }
    else
    {
      auto const fromM = Project(polyline, cumulativeM, from);
      // Both ends must be on the route, in the route's direction (else it is the other carriageway).
      if (!fromM || *fromM >= endM)
        continue;
      startM = *fromM;
    }

    std::string const & color = GetColor(h.m_kind);
    for (size_t i = 0; i + 1 < polyline.size(); ++i)
    {
      if (cumulativeM[i + 1] <= startM || cumulativeM[i] >= endM)
        continue;
      if (colors[i].empty() || (IsRed(h.m_kind) && colors[i] != kRed))
        colors[i] = color;
      any = true;
    }
  }
  if (!any)
    return {};
  return colors;
}
}  // namespace route_highlights
