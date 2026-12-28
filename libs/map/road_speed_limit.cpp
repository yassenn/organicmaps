#include "map/road_speed_limit.hpp"

#include "geometry/mercator.hpp"
#include "geometry/parametrized_segment.hpp"

#include "base/string_utils.hpp"

#include <algorithm>
#include <cmath>
#include <limits>
#include <numbers>
#include <set>

namespace road_speed_limit
{
namespace
{
// Extra distance for a road whose axis is more than 45 degrees off the travel direction.
double constexpr kCrossingPenaltyM = 15.0;

// Course of a mercator segment, clockwise from north, in [0, 360).
double SegmentCourseDeg(m2::PointD const & a, m2::PointD const & b)
{
  double const deg = std::atan2(b.x - a.x, b.y - a.y) * 180.0 / std::numbers::pi;
  return deg < 0 ? deg + 360.0 : deg;
}

// Smallest angle between two courses, in [0, 180].
double CourseDiffDeg(double a, double b)
{
  double const d = std::fmod(std::fabs(a - b), 360.0);
  return d > 180.0 ? 360.0 - d : d;
}

// Farther from its axis than this, a driver is not known to be on a road.
double constexpr kOnRoadM = 20.0;
// A road whose axis is this far off the travel direction is another road than the driver's.
double constexpr kAlongDeg = 45.0;

struct Near
{
  double m_distanceM = 0.0;       // To the road.
  double m_alongDistanceM = 0.0;  // To its nearest part that runs along the travel direction.
};

Near MeasureRoad(Road const & road, m2::PointD const & pt, double bearingDeg)
{
  double constexpr kFar = std::numeric_limits<double>::max();
  Near near{kFar, kFar};
  auto const & points = road.m_points;
  for (size_t j = 1; j < points.size(); ++j)
  {
    if (points[j - 1].EqualDxDy(points[j], 1e-12))
      continue;
    m2::ParametrizedSegment<m2::PointD> const segment(points[j - 1], points[j]);
    double const distanceM = mercator::DistanceOnEarth(pt, segment.ClosestPointTo(pt));
    near.m_distanceM = std::min(near.m_distanceM, distanceM);
    double const diff = CourseDiffDeg(SegmentCourseDeg(points[j - 1], points[j]), bearingDeg);
    if (diff <= kAlongDeg || diff >= 180.0 - kAlongDeg)
      near.m_alongDistanceM = std::min(near.m_alongDistanceM, distanceM);
  }
  return near;
}

// The numbers in a road's ref; European ones (E-15) are signed beside a road's own and tell nothing.
std::vector<std::string> ReadRefs(std::string const & ref)
{
  std::vector<std::string> res;
  strings::Tokenize(ref, ";", [&res](std::string_view token)
  {
    std::string number;
    for (char const c : token)
      if (c != ' ' && c != '-')
        number.push_back(c);
    if (number.empty() || (number.size() > 1 && number[0] == 'E' && number[1] >= '0' && number[1] <= '9'))
      return;
    res.push_back(std::move(number));
  });
  return res;
}

// "ES:A-road", "GL:AG-highway", "e-road", "ma:national": a network, and not another number of the road.
bool IsNetwork(std::string_view text)
{
  return text.find(':') != std::string_view::npos || text.ends_with("road") || text.ends_with("highway");
}
}  // namespace

std::optional<Match> PickNearestRoad(std::vector<Road> const & roads, m2::PointD const & pt, double bearingDeg,
                                     double maxDistanceM)
{
  bool const knownBearing = bearingDeg >= 0.0;
  std::optional<Match> best;
  double bestScore = 0.0;
  for (size_t i = 0; i < roads.size(); ++i)
  {
    auto const & points = roads[i].m_points;
    for (size_t j = 1; j < points.size(); ++j)
    {
      m2::ParametrizedSegment<m2::PointD> const segment(points[j - 1], points[j]);
      double const distanceM = mercator::DistanceOnEarth(pt, segment.ClosestPointTo(pt));
      if (distanceM > maxDistanceM)
        continue;

      bool forward = true;
      double score = distanceM;
      if (knownBearing && !points[j - 1].EqualDxDy(points[j], 1e-12))
      {
        double const diff = CourseDiffDeg(SegmentCourseDeg(points[j - 1], points[j]), bearingDeg);
        forward = diff <= 90.0;
        if (diff > 45.0 && diff < 135.0)
          score += kCrossingPenaltyM;
      }
      if (!best || score < bestScore)
      {
        best = Match{i, j - 1, forward, distanceM};
        bestScore = score;
      }
    }
  }
  return best;
}

std::string SureRoadNumber(std::vector<NumberedRoad> const & roads, m2::PointD const & pt, double bearingDeg)
{
  if (bearingDeg < 0.0)
    return {};

  std::vector<Near> near;
  near.reserve(roads.size());
  for (auto const & road : roads)
    near.push_back(MeasureRoad(road, pt, bearingDeg));

  // The road he is on: the nearest one that runs his way.
  auto const it = std::min_element(near.begin(), near.end(),
                                   [](Near const & a, Near const & b) { return a.m_alongDistanceM < b.m_alongDistanceM; });
  if (it == near.end() || it->m_alongDistanceM > kOnRoadM)
    return {};
  auto const & mine = roads[std::distance(near.begin(), it)];
  auto const refs = ReadRefs(mine.m_ref);
  if (refs.empty() || mine.m_isUnsure)
    return {};

  for (size_t i = 0; i < roads.size(); ++i)
  {
    if (near[i].m_distanceM > kRoadNumberRadiusM)
      continue;
    auto const others = ReadRefs(roads[i].m_ref);
    // A street that only crosses says nothing; one alongside may be the road he is really on.
    if (others.empty() ? near[i].m_alongDistanceM <= kRoadNumberRadiusM
                       : std::find_first_of(refs.begin(), refs.end(), others.begin(), others.end()) == refs.end())
    {
      return {};
    }
  }
  return mine.m_ref;
}

bool HaveCommonNumber(std::string const & ref1, std::string const & ref2)
{
  auto const refs1 = ReadRefs(ref1);
  auto const refs2 = ReadRefs(ref2);
  return std::find_first_of(refs1.begin(), refs1.end(), refs2.begin(), refs2.end()) != refs1.end();
}

std::string PlainNumbers(std::string const & ref)
{
  std::string numbers;
  strings::Tokenize(ref, ";", [&numbers](std::string_view number)
  {
    // Only the network goes: "ma:national/N1/N6" is a road of two numbers.
    auto const slash = number.find('/');
    if (slash != std::string_view::npos && IsNetwork(number.substr(0, slash)))
      number.remove_prefix(slash + 1);
    if (number.empty())
      return;
    if (!numbers.empty())
      numbers += ';';
    numbers += number;
  });
  return numbers;
}

std::string NumbersWithin(std::vector<NumberedRoad> const & roads, m2::PointD const & pt, double radiusM)
{
  std::set<std::string> refs;
  for (auto const & road : roads)
    if (!road.m_ref.empty() && MeasureRoad(road, pt, 0.0 /* bearingDeg */).m_distanceM <= radiusM)
      refs.insert(road.m_ref);
  return strings::JoinStrings(refs, ';');
}
}  // namespace road_speed_limit
