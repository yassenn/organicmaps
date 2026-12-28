#include "map/route_highlights.hpp"

#include "geometry/mercator.hpp"
#include "geometry/parametrized_segment.hpp"
#include "geometry/rect2d.hpp"

#include "base/assert.hpp"
#include "base/math.hpp"

#include <algorithm>
#include <cmath>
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
// Roadworks: orange #FF7A00 by day and by night. A raw colour behind the transit line prefix needs no
// style change either; df::GetColorConstant() changes its lightness only outside 0.2-0.8 (this one is
// 0.5). The palette's own orange (transit_line_orange) is a dark brown at night. Mind the full prefix:
// an unknown "transit_" name silently turns into purple.
std::string const kOrange = "transit_line_#FF7A00";
std::string const kPurple = kPossibleRadarColor;

// Higher wins where highlights overlap.
int Priority(std::string const & color)
{
  if (color == kRed)
    return 4;
  if (color == kOrange)
    return 3;
  if (color == kYellow)
    return 2;
  return color.empty() ? 0 : 1;
}

// Half the side of a mercator box around |p| that holds everything within kMatchRadiusM of it.
// A metre grows with 1/cos(lat) in mercator; the 10% is slack for rounding.
double MatchMarginMerc(m2::PointD const & p)
{
  return 1.1 * mercator::MetersToMercator(kMatchRadiusM) / std::cos(math::DegToRad(mercator::YToLat(p.y)));
}

struct Projection
{
  double m_distanceM;
  double m_alongM;
};

// Projections of |p| on every segment of |polyline| within the match radius, in route order.
std::vector<Projection> ProjectOnSegments(std::vector<m2::PointD> const & polyline,
                                          std::vector<double> const & cumulativeM, m2::PointD const & p)
{
  std::vector<Projection> result;
  double const margin = MatchMarginMerc(p);
  for (size_t i = 0; i + 1 < polyline.size(); ++i)
  {
    // Nearly every segment of a long route is far from |p|: skip it before any trigonometry.
    auto const & a = polyline[i];
    auto const & b = polyline[i + 1];
    if (std::max(a.x, b.x) < p.x - margin || std::min(a.x, b.x) > p.x + margin || std::max(a.y, b.y) < p.y - margin ||
        std::min(a.y, b.y) > p.y + margin)
      continue;
    m2::ParametrizedSegment<m2::PointD> const segment(polyline[i], polyline[i + 1]);
    m2::PointD const closest = segment.ClosestPointTo(p);
    double const d = mercator::DistanceOnEarth(closest, p);
    if (d <= kMatchRadiusM)
      result.push_back({d, cumulativeM[i] + mercator::DistanceOnEarth(polyline[i], closest)});
  }
  return result;
}

// Distance in metres along |polyline| of |p|'s projection, or nullopt when |p| is off the route.
std::optional<double> Project(std::vector<m2::PointD> const & polyline, std::vector<double> const & cumulativeM,
                              m2::PointD const & p)
{
  auto const all = ProjectOnSegments(polyline, cumulativeM, p);
  auto const best = std::min_element(all.begin(), all.end(), [](Projection const & l, Projection const & r)
  { return l.m_distanceM < r.m_distanceM; });
  if (best == all.end())
    return std::nullopt;
  return best->m_alongM;
}

// Every place where the route passes |p| as near as it ever does: two on a trip out and back over
// the same road, whose two ways cannot be told apart by position.
std::vector<double> ProjectOnEveryPass(std::vector<m2::PointD> const & polyline,
                                       std::vector<double> const & cumulativeM, m2::PointD const & p)
{
  double constexpr kSamePlaceM = 1.0;
  auto const all = ProjectOnSegments(polyline, cumulativeM, p);
  double nearestM = kMatchRadiusM;
  for (auto const & one : all)
    nearestM = std::min(nearestM, one.m_distanceM);
  std::vector<double> result;
  for (auto const & one : all)
    if (one.m_distanceM <= nearestM + kSamePlaceM && (result.empty() || one.m_alongM - result.back() > 2 * kSamePlaceM))
      result.push_back(one.m_alongM);
  return result;
}

// Route points count as inside a section when they lie in this ellipse around its two ends:
// room for the road to bend between them, but not for the route to run far past either end.
double constexpr kSectionSlack = 1.15;

bool InsideSection(m2::PointD const & p, m2::PointD const & from, m2::PointD const & to, double lengthM)
{
  return mercator::DistanceOnEarth(p, from) + mercator::DistanceOnEarth(p, to) <= kSectionSlack * lengthM;
}

// Point at |m| metres along |polyline|.
m2::PointD PointAt(std::vector<m2::PointD> const & polyline, std::vector<double> const & cumulativeM, double m)
{
  for (size_t i = 0; i + 1 < polyline.size(); ++i)
  {
    if (m > cumulativeM[i + 1])
      continue;
    double const len = cumulativeM[i + 1] - cumulativeM[i];
    double const t = len > 0.0 ? (m - cumulativeM[i]) / len : 0.0;
    return polyline[i] + (polyline[i + 1] - polyline[i]) * t;
  }
  return polyline.back();
}

std::vector<double> CumulativeLengths(std::vector<m2::PointD> const & polyline)
{
  std::vector<double> res(polyline.size(), 0.0);
  for (size_t i = 1; i < polyline.size(); ++i)
    res[i] = res[i - 1] + mercator::DistanceOnEarth(polyline[i - 1], polyline[i]);
  return res;
}

// Calls |fn| with every highlight and each stretch of |polyline| it covers, in metres from the beginning.
template <class Fn>
void ForEachStretch(std::vector<m2::PointD> const & polyline, std::vector<double> const & cumulativeM,
                    std::vector<RouteHighlight> const & highlights, Fn && fn)
{
  m2::RectD bounds;
  for (auto const & p : polyline)
    bounds.Add(p);
  auto const nearBounds = [&bounds](m2::PointD const & p)
  {
    double const margin = MatchMarginMerc(p);
    return p.x >= bounds.minX() - margin && p.x <= bounds.maxX() + margin && p.y >= bounds.minY() - margin &&
           p.y <= bounds.maxY() + margin;
  };

  for (auto const & h : highlights)
  {
    m2::PointD const to = mercator::FromLatLon(h.m_to);
    m2::PointD const from = mercator::FromLatLon(h.m_from);
    if (!nearBounds(to) && !nearBounds(from))
      continue;

    auto const paint = [&](double startM, double endM) { fn(h, startM, endM); };

    if (h.m_kind == RouteHighlight::Kind::PossibleRadar && !(h.m_from == h.m_to))
    {
      auto const froms = ProjectOnEveryPass(polyline, cumulativeM, from);
      auto const tos = ProjectOnEveryPass(polyline, cumulativeM, to);
      if (!froms.empty() && !tos.empty())
      {
        // The ends come in the order they are driven: a shortcut back to the first one is no zone.
        // A zone is watched either way, so ends listed against the route count when there is no other
        // way. The two ends of one drive over a zone are the nearest to each other; from one way to
        // the other is the whole trip.
        auto const paintShortest = [&](std::vector<double> const & starts, std::vector<double> const & ends)
        {
          double shortestM = std::numeric_limits<double>::max();
          for (double const s : starts)
            for (double const e : ends)
              if (s < e)
                shortestM = std::min(shortestM, e - s);
          for (double const s : starts)
            for (double const e : ends)
              if (s < e && e - s <= shortestM + 2 * kMatchRadiusM)
                paint(s, e);
          return shortestM < std::numeric_limits<double>::max();
        };
        if (!paintShortest(froms, tos))
          paintShortest(tos, froms);
        continue;
      }
    }

    auto const toM = Project(polyline, cumulativeM, to);
    double startM = 0.0;
    double endM = 0.0;
    bool const isRoadworks = h.m_kind == RouteHighlight::Kind::Roadworks;
    if (h.m_from == h.m_to)
    {
      if (!toM)
        continue;
      if (isRoadworks)
      {
        startM = std::max(0.0, *toM - kPointRoadworksLengthM / 2);
        endM = std::min(cumulativeM.back(), *toM + kPointRoadworksLengthM / 2);
      }
      else
      {
        endM = *toM;
        startM = std::max(0.0, endM - kPointHighlightLengthM);
      }
    }
    else if (auto const fromM = Project(polyline, cumulativeM, from); isRoadworks && fromM && toM)
    {
      // Works close the road whichever way the source lists their ends.
      startM = std::min(*fromM, *toM);
      endM = std::max(*fromM, *toM);
    }
    else
    {
      if (fromM && toM)
      {
        // Both ends on the route, in the route's direction (else it is the other carriageway).
        if (*fromM >= *toM)
          continue;
        startM = *fromM;
        endM = *toM;
      }
      else if (fromM || toM)
      {
        // The route joins or leaves the section partway: paint only the stretch it covers,
        // walking from the end on the route while the route stays inside the section.
        double const lengthM = mercator::DistanceOnEarth(from, to);
        if (toM)
        {
          endM = startM = *toM;
          for (size_t i = polyline.size(); i-- > 0;)
          {
            if (cumulativeM[i] >= endM)
              continue;
            if (!InsideSection(polyline[i], from, to, lengthM))
              break;
            startM = cumulativeM[i];
          }
        }
        else
        {
          startM = endM = *fromM;
          for (size_t i = 0; i < polyline.size(); ++i)
          {
            if (cumulativeM[i] <= startM)
              continue;
            if (!InsideSection(polyline[i], from, to, lengthM))
              break;
            endM = cumulativeM[i];
          }
        }
        if (endM <= startM)
          continue;
        // The covered stretch must run from the entry towards the exit (else: other carriageway).
        m2::PointD const a = PointAt(polyline, cumulativeM, startM);
        m2::PointD const b = PointAt(polyline, cumulativeM, endM);
        if (mercator::DistanceOnEarth(b, to) >= mercator::DistanceOnEarth(a, to))
          continue;
      }
      else
      {
        continue;
      }
    }

    paint(startM, endM);
  }
}
}  // namespace

bool RedrawOnChange(bool isCarRoute, bool hasRouteResult)
{
  return isCarRoute && hasRouteResult;
}

std::string const & GetColor(RouteHighlight::Kind kind)
{
  switch (kind)
  {
  case RouteHighlight::Kind::SectionCamera:
  case RouteHighlight::Kind::HeavyJam: return kRed;
  case RouteHighlight::Kind::ModerateJam: return kYellow;
  case RouteHighlight::Kind::Roadworks: return kOrange;
  case RouteHighlight::Kind::PossibleRadar: return kPurple;
  case RouteHighlight::Kind::Count: UNREACHABLE();
  }
  UNREACHABLE();
}

std::vector<std::string> ComputeSegmentColors(std::vector<m2::PointD> const & polyline,
                                              std::vector<RouteHighlight> const & highlights)
{
  if (polyline.size() < 2 || highlights.empty())
    return {};

  auto const cumulativeM = CumulativeLengths(polyline);
  std::vector<std::string> colors(polyline.size() - 1);
  bool any = false;
  ForEachStretch(polyline, cumulativeM, highlights, [&](RouteHighlight const & h, double startM, double endM)
  {
    std::string const & color = GetColor(h.m_kind);
    for (size_t i = 0; i + 1 < polyline.size(); ++i)
    {
      if (cumulativeM[i + 1] <= startM || cumulativeM[i] >= endM)
        continue;
      if (Priority(color) > Priority(colors[i]))
        colors[i] = color;
      any = true;
    }
  });
  if (!any)
    return {};
  return colors;
}

std::vector<routing::RouteBase::Jam> FindJams(std::vector<m2::PointD> const & polyline,
                                              std::vector<RouteHighlight> const & highlights)
{
  std::vector<routing::RouteBase::Jam> jams;
  if (polyline.size() < 2 || highlights.empty())
    return jams;

  ForEachStretch(polyline, CumulativeLengths(polyline), highlights,
                 [&jams](RouteHighlight const & h, double startM, double endM)
  {
    if (h.m_kind == RouteHighlight::Kind::HeavyJam)
      jams.push_back({startM, endM, kHeavyJamSpeedMpS});
    else if (h.m_kind == RouteHighlight::Kind::ModerateJam)
      jams.push_back({startM, endM, kModerateJamSpeedMpS});
  });
  return jams;
}
}  // namespace route_highlights
