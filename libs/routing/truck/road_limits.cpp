#include "routing/truck/road_limits.hpp"

#include "routing/geometry.hpp"

#include "platform/platform.hpp"

#include "coding/reader.hpp"

#include "geometry/point2d.hpp"

#include "base/logging.hpp"
#include "base/math.hpp"
#include "base/string_utils.hpp"

#include <algorithm>
#include <cmath>
#include <limits>
#include <string_view>

namespace routing::truck
{
namespace
{
// The constants up to kSpotOvershootM mean the same as in TruckRoute.kt.
// Both lines are OpenStreetMap's, the stretches simplified and rounded by a metre.
double constexpr kOnM = 2.0;
double constexpr kSpotM = 3.0;
double constexpr kStepM = 5.0;
double constexpr kGapM = 12.0;
double constexpr kSureM = 40.0;
double constexpr kLeastM = 12.0;
double constexpr kExactM = 0.6;
double constexpr kCovered = 0.8;
double constexpr kShortM = 10.0;
double const kAlignedCos = std::cos(math::DegToRad(20.0));
double const kShortCos = std::cos(math::DegToRad(45.0));
double constexpr kMetersPerDegree = 111'320.0;

// A place this near to a road for deliveries only is a destination there, and which roads around it may be driven.
double constexpr kDestinationM = 20.0;
double constexpr kDestinationZoneM = 1000.0;

// A spot this far beyond the end of a road is on the next one.
double constexpr kSpotOvershootM = 1.0;

double constexpr kCellDeg = 0.002;
// Stretches are put into all cells within the margin, roads are looked up at points twice as dense.
double constexpr kCellMarginDeg = 0.0005;

uint64_t GetCell(int64_t row, int64_t col)
{
  return (static_cast<uint64_t>(row + 90'000) << 32) | static_cast<uint64_t>(col + 180'000);
}

int64_t ToCell(double deg)
{
  return static_cast<int64_t>(std::floor(deg / kCellDeg));
}

/// Calls |fn| with points of the line from |a| to |b|, not farther than |stepDeg| from each other.
template <class Fn>
void Walk(ms::LatLon const & a, ms::LatLon const & b, double stepDeg, Fn && fn)
{
  double const dLat = b.m_lat - a.m_lat;
  double const dLon = b.m_lon - a.m_lon;
  int const steps = std::max(1, static_cast<int>(std::ceil(std::max(std::fabs(dLat), std::fabs(dLon)) / stepDeg)));
  for (int k = 0; k <= steps; ++k)
    fn(ms::LatLon(a.m_lat + dLat * k / steps, a.m_lon + dLon * k / steps));
}

/// A stretch in metres around its first point.
class Line
{
public:
  explicit Line(std::vector<ms::LatLon> const & points)
    : m_origin(points.front())
    , m_metersPerLon(kMetersPerDegree * std::cos(math::DegToRad(m_origin.m_lat)))
  {
    m_points.reserve(points.size());
    m_along.reserve(points.size());
    for (auto const & point : points)
    {
      auto const p = ToMeters(point);
      m_along.push_back(m_points.empty() ? 0.0 : m_along.back() + (p - m_points.back()).Length());
      m_points.push_back(p);
    }
  }

  struct Projection
  {
    double m_offM = std::numeric_limits<double>::max();
    double m_alongM = 0.0;
    m2::PointD m_direction;
    double m_minCos = 1.0;
  };

  double GetLength() const { return m_along.back(); }

  m2::PointD ToMeters(ms::LatLon const & ll) const
  {
    return {(ll.m_lon - m_origin.m_lon) * m_metersPerLon, (ll.m_lat - m_origin.m_lat) * kMetersPerDegree};
  }

  Projection Project(m2::PointD const & p) const
  {
    Projection res;
    for (size_t i = 0; i + 1 < m_points.size(); ++i)
    {
      double const length = m_along[i + 1] - m_along[i];
      if (length <= 0.0)
        continue;
      auto const d = m_points[i + 1] - m_points[i];
      double const t = std::clamp(m2::DotProduct(p - m_points[i], d) / (length * length), 0.0, 1.0);
      double const off = (m_points[i] + d * t - p).Length();
      if (off >= res.m_offM)
        continue;
      res.m_offM = off;
      res.m_alongM = m_along[i] + t * length;
      res.m_direction = d / length;
      // Points are rounded to about a metre, which turns a short piece.
      res.m_minCos = length < kShortM ? kShortCos : kAlignedCos;
    }
    return res;
  }

  m2::PointD GetPointAt(double m) const
  {
    for (size_t i = 0; i + 1 < m_points.size(); ++i)
    {
      if (m > m_along[i + 1] && i + 2 != m_points.size())
        continue;
      double const length = m_along[i + 1] - m_along[i];
      double const t = length <= 0.0 ? 0.0 : std::clamp((m - m_along[i]) / length, 0.0, 1.0);
      return m_points[i] + (m_points[i + 1] - m_points[i]) * t;
    }
    return m_points.front();
  }

private:
  ms::LatLon const m_origin;
  double const m_metersPerLon;
  std::vector<m2::PointD> m_points;
  std::vector<double> m_along;
};

enum class Sense
{
  Along,
  Against,
  OtherRoad
};

Sense GetSense(Line::Projection const & projection, m2::PointD const & direction)
{
  double const cos = m2::DotProduct(direction, projection.m_direction) / direction.Length();
  if (cos >= projection.m_minCos)
    return Sense::Along;
  return cos <= -projection.m_minCos ? Sense::Against : Sense::OtherRoad;
}

/// Calls |fn| with the index of each segment of |road| which lies on |stretch|, and how it runs there.
template <class Fn>
void MatchWhole(Line const & line, RoadGeometry const & road, Fn && fn)
{
  uint32_t const segmentsCount = road.GetPointsCount() - 1;
  std::vector<double> along(segmentsCount + 1, 0.0);
  for (uint32_t i = 0; i < segmentsCount; ++i)
    along[i + 1] = along[i] + road.GetDistance(i);

  auto sense = Sense::OtherRoad;
  double startM = 0.0, endM = 0.0, lowM = 0.0, highM = 0.0, offs = 0.0;
  size_t samples = 0;

  auto const close = [&]
  {
    if (sense == Sense::OtherRoad)
      return;
    double const drivenM = highM - lowM;
    bool const isExact = offs / samples <= kExactM;
    // Where two roads part they lie together for some metres, farther and farther off each other.
    // Unlike a route, a road may be short as a whole.
    bool const isOnIt = drivenM >= kSureM || drivenM >= kCovered * line.GetLength() ||
                        (isExact && (drivenM >= kLeastM || drivenM >= kCovered * along.back()));
    if (isOnIt)
    {
      for (uint32_t i = 0; i < segmentsCount; ++i)
      {
        // The run may reach some metres into the road's next segment.
        double const commonM = std::min(endM, along[i + 1]) - std::max(startM, along[i]);
        if (commonM > 0.0 && (commonM >= kLeastM || commonM >= 0.5 * (along[i + 1] - along[i])))
          fn(i, sense);
      }
    }
    sense = Sense::OtherRoad;
  };

  for (uint32_t i = 0; i < segmentsCount; ++i)
  {
    auto const a = line.ToMeters(road.GetPoint(i));
    auto const d = line.ToMeters(road.GetPoint(i + 1)) - a;
    double const size = d.Length();
    if (size <= 0.0)
      continue;
    int const steps = std::max(1, static_cast<int>(std::ceil(size / kStepM)));
    for (int k = 0; k <= steps; ++k)
    {
      double const t = static_cast<double>(k) / steps;
      auto const projection = line.Project(a + d * t);
      auto const here = projection.m_offM <= kOnM ? GetSense(projection, d) : Sense::OtherRoad;
      if (here == Sense::OtherRoad)
        continue;
      double const m = along[i] + t * (along[i + 1] - along[i]);
      if (here != sense || m - endM > kGapM)
        close();
      if (sense == Sense::OtherRoad)
      {
        sense = here;
        startM = m;
        lowM = highM = projection.m_alongM;
        offs = 0.0;
        samples = 0;
      }
      endM = m;
      lowM = std::min(lowM, projection.m_alongM);
      highM = std::max(highM, projection.m_alongM);
      offs += projection.m_offM;
      ++samples;
    }
  }
  close();
}

/// The same for a limit at one spot, like a low bridge over the road.
template <class Fn>
void MatchSpot(Line const & line, int spot, RoadGeometry const & road, Fn && fn)
{
  auto const p = line.GetPointAt(spot / 255.0 * line.GetLength());
  auto const projection = line.Project(p);

  // Both segments at a common point have the limit.
  double constexpr kSameM = 0.01;
  double nearest = kSpotM;
  std::vector<std::pair<uint32_t, Sense>> found;
  for (uint32_t i = 0; i + 1 < road.GetPointsCount(); ++i)
  {
    auto const a = line.ToMeters(road.GetPoint(i));
    auto const d = line.ToMeters(road.GetPoint(i + 1)) - a;
    double const size = d.Length();
    if (size <= 0.0)
      continue;
    double const alongM = m2::DotProduct(p - a, d) / size;
    if (alongM < -kSpotOvershootM || alongM > size + kSpotOvershootM)
      continue;
    double const off = (a + d * std::clamp(alongM / size, 0.0, 1.0) - p).Length();
    auto const sense = GetSense(projection, d);
    if (off > nearest + kSameM || sense == Sense::OtherRoad)
      continue;
    if (off < nearest - kSameM)
      found.clear();
    nearest = std::min(nearest, off);
    found.emplace_back(i, sense);
  }
  for (auto const & [i, sense] : found)
    fn(i, sense);
}
}  // namespace

RoadLimits::RoadLimits(Profile const & profile, AreaLoader areaLoader, RoadNumbersGetter roadNumbersGetter)
  : m_profile(profile)
  , m_areaLoader(std::move(areaLoader))
  , m_roadNumbersGetter(std::move(roadNumbersGetter))
  , m_lastArea(std::numeric_limits<int>::max(), std::numeric_limits<int>::max())
{}

// static
std::optional<std::string> RoadLimits::LoadAreaFromResources(std::string const & areaName)
{
  try
  {
    std::string data;
    GetPlatform().GetReader("trucks/" + areaName + ".trk", "r")->ReadAsString(data);
    return data;
  }
  catch (RootException const &)
  {
    // The sea and countries without data have no files.
    return {};
  }
}

void RoadLimits::ClearRoads()
{
  m_roads.clear();
  m_flags.clear();
  m_destinations.clear();
}

void RoadLimits::SetDestinations(std::vector<ms::LatLon> const & destinations)
{
  m_destinations.clear();
  for (auto const & destination : destinations)
    if (IsOnDestinationRoad(destination))
      m_destinations.push_back(destination);
}

bool RoadLimits::IsOnDestinationRoad(ms::LatLon const & point)
{
  LoadArea(point);
  auto const it = m_grid.find(GetCell(ToCell(point.m_lat), ToCell(point.m_lon)));
  return it != m_grid.end() && std::any_of(it->second.begin(), it->second.end(), [&](uint32_t index)
  {
    auto const & stretch = m_stretches[index];
    if (std::none_of(stretch.m_limits.begin(), stretch.m_limits.end(),
                     [](Limit const & limit) { return limit.m_exceptDestination; }))
      return false;
    Line const line(stretch.m_points);
    return line.Project(line.ToMeters(point)).m_offM <= kDestinationM;
  });
}

bool RoadLimits::IsNearDestination(RoadGeometry const & road, uint32_t segmentIdx) const
{
  if (m_destinations.empty())
    return false;
  Line const line({road.GetPoint(segmentIdx), road.GetPoint(segmentIdx + 1)});
  return std::any_of(m_destinations.begin(), m_destinations.end(), [&line](ms::LatLon const & destination)
  { return line.Project(line.ToMeters(destination)).m_offM <= kDestinationZoneM; });
}

uint8_t RoadLimits::GetStopsOfRoad(uint32_t index, Segment const & segment) const
{
  auto const & flags = m_flags[index];
  size_t const i = 2 * segment.GetSegmentIdx() + (segment.IsForward() ? 0 : 1);
  return i < flags.size() ? flags[i] : 0;
}

void RoadLimits::LoadArea(ms::LatLon const & point)
{
  std::pair const area(static_cast<int>(std::floor(point.m_lat)), static_cast<int>(std::floor(point.m_lon)));
  if (area == m_lastArea)
    return;
  m_lastArea = area;
  if (!m_loadedAreas.insert(area).second)
    return;

  auto const name = GetAreaName(point);
  auto const data = m_areaLoader(name);
  if (!data)
    return;
  auto stretches = ReadArea(*data, [this](Limit const & limit) { return m_profile.IsAvoiding(limit); });
  if (!stretches)
  {
    LOG(LWARNING, ("Damaged truck limits of", name));
    return;
  }

  for (auto & stretch : *stretches)
  {
    auto const index = static_cast<uint32_t>(m_stretches.size());
    for (size_t i = 0; i + 1 < stretch.m_points.size(); ++i)
    {
      Walk(stretch.m_points[i], stretch.m_points[i + 1], kCellMarginDeg, [&](ms::LatLon const & p)
      {
        for (int64_t row = ToCell(p.m_lat - kCellMarginDeg); row <= ToCell(p.m_lat + kCellMarginDeg); ++row)
        {
          for (int64_t col = ToCell(p.m_lon - kCellMarginDeg); col <= ToCell(p.m_lon + kCellMarginDeg); ++col)
          {
            auto & cell = m_grid[GetCell(row, col)];
            if (cell.empty() || cell.back() != index)
              cell.push_back(index);
          }
        }
      });
    }
    m_stretches.push_back(std::move(stretch));
  }
}

void RoadLimits::CollectNear(RoadGeometry const & road, std::vector<uint32_t> & near)
{
  uint64_t last = std::numeric_limits<uint64_t>::max();
  for (uint32_t i = 0; i + 1 < road.GetPointsCount(); ++i)
  {
    Walk(road.GetPoint(i), road.GetPoint(i + 1), kCellMarginDeg / 2, [&](ms::LatLon const & p)
    {
      LoadArea(p);
      uint64_t const cell = GetCell(ToCell(p.m_lat), ToCell(p.m_lon));
      if (cell == last)
        return;
      last = cell;
      if (auto const it = m_grid.find(cell); it != m_grid.end())
        near.insert(near.end(), it->second.begin(), it->second.end());
    });
  }
  std::sort(near.begin(), near.end());
  near.erase(std::unique(near.begin(), near.end()), near.end());
}

uint32_t RoadLimits::FindRoad(Segment const & segment, RoadGeometry const & road)
{
  std::vector<uint32_t> near;
  CollectNear(road, near);
  if (near.empty())
    return 0;

  Flags flags;
  std::optional<std::set<std::string>> ownNumbers;
  for (uint32_t const index : near)
  {
    auto const & stretch = m_stretches[index];
    Line const line(stretch.m_points);
    if (line.GetLength() <= 0.0)
      continue;

    std::vector<std::pair<uint32_t, Sense>> found;
    auto const add = [&found](uint32_t i, Sense sense) { found.emplace_back(i, sense); };
    if (stretch.m_spot >= 0)
      MatchSpot(line, stretch.m_spot, road, add);
    else
      MatchWhole(line, road, add);
    if (found.empty())
      continue;

    if (!stretch.m_roadNumbers.empty())
    {
      // Both have a number and share none: two roads one above the other.
      if (!ownNumbers)
        ownNumbers = GetRoadNumberDigits(m_roadNumbersGetter(segment));
      auto const numbers = GetRoadNumberDigits(stretch.m_roadNumbers);
      if (!ownNumbers->empty() && !numbers.empty() &&
          std::none_of(numbers.begin(), numbers.end(), [&](auto const & n) { return ownNumbers->count(n) != 0; }))
      {
        continue;
      }
    }

    flags.resize(2 * (road.GetPointsCount() - 1));
    for (auto const & [i, sense] : found)
    {
      bool const isNearDestination = IsNearDestination(road, i);
      for (auto const & limit : stretch.m_limits)
      {
        if (limit.m_exceptDestination && isNearDestination)
          continue;
        bool const isAlong = limit.m_direction != 2;
        bool const isAgainst = limit.m_direction != 1;
        auto const stop = GetStop(limit.m_kind);
        if (sense == Sense::Along ? isAlong : isAgainst)
          flags[2 * i] |= stop;
        if (sense == Sense::Along ? isAgainst : isAlong)
          flags[2 * i + 1] |= stop;
      }
    }
  }
  if (flags.empty())
    return 0;

  m_flags.push_back(std::move(flags));
  return static_cast<uint32_t>(m_flags.size());
}

std::set<std::string> GetRoadNumberDigits(std::string const & roadNumbers)
{
  std::set<std::string> res;
  strings::Tokenize(roadNumbers, ";,", [&res](std::string_view number)
  {
    if (auto const slash = number.rfind('/'); slash != std::string_view::npos)
      number.remove_prefix(slash + 1);
    std::string digits;
    for (char const c : number)
      if (c >= '0' && c <= '9' && !(c == '0' && digits.empty()))
        digits.push_back(c);
    if (!digits.empty())
      res.insert(std::move(digits));
  });
  return res;
}
}  // namespace routing::truck
