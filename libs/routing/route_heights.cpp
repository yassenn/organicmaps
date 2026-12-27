#include "routing/route_heights.hpp"

#include "routing/route.hpp"

#include "indexer/altitude_loader.hpp"
#include "indexer/data_source.hpp"
#include "indexer/feature.hpp"
#include "indexer/ftypes_matcher.hpp"

#include "platform/platform.hpp"

#include "geometry/mercator.hpp"
#include "geometry/parametrized_segment.hpp"

#include "base/assert.hpp"
#include "base/math.hpp"

#include <algorithm>
#include <chrono>
#include <cmath>
#include <memory>
#include <utility>

namespace routing
{
namespace
{
double constexpr kStepM = 20.0;
// Heights are whole meters with an error of a few more: a grade needs a stretch of road. 160 m in all.
size_t constexpr kGradeHalfWindow = 4;
// A spike up to 40 m long is not a hill, but, for example, a bridge which the map does not know.
size_t constexpr kMedianHalfWindow = 2;
// A longer part without heights stays without them. The parts from a road to the start and the finish are shorter.
double constexpr kMaxGapM = 500.0;
// The point of a route is on its road, or it is not the road it was built on.
double constexpr kMaxDistanceToRoadM = 20.0;

using Height = RouteHeights::Height;

/// Fills the points without a height between the ones with it.
void FillGaps(std::vector<double> const & distancesM, std::vector<bool> const & isAboveGround,
              std::vector<Height> & heights)
{
  size_t const count = heights.size();
  auto const isInside = [&](size_t i)
  { return (i == 0 || isAboveGround[i - 1]) && (i + 1 == count || isAboveGround[i]); };

  // Of a bridge or a tunnel only the ends are on the ground. One end is enough where the route starts on it.
  std::vector<bool> isKnownRoad(count, false);
  for (size_t i = 0; i < count; ++i)
  {
    if (isInside(i))
    {
      isKnownRoad[i] = heights[i].has_value();
      heights[i].reset();
    }
  }

  std::optional<size_t> last;
  auto const fill = [&](size_t end, bool isEndKnown)
  {
    size_t const begin = last ? *last + 1 : 0;
    if (begin == end || (!last && !isEndKnown))
      return;

    double const from = distancesM[last ? *last : 0];
    double const to = distancesM[isEndKnown ? end : count - 1];
    bool const isRoad =
        std::all_of(isKnownRoad.begin() + begin, isKnownRoad.begin() + end, [](bool isKnown) { return isKnown; });
    if (!isRoad && to - from > kMaxGapM)
      return;

    for (size_t i = begin; i < end; ++i)
    {
      if (!last)
        heights[i] = heights[end];
      else if (!isEndKnown)
        heights[i] = heights[*last];
      else
      {
        double const part = to > from ? (distancesM[i] - from) / (to - from) : 0.0;
        heights[i] = *heights[*last] + (*heights[end] - *heights[*last]) * part;
      }
    }
  };

  for (size_t i = 0; i < count; ++i)
  {
    if (!heights[i])
      continue;
    fill(i, true /* isEndKnown */);
    last = i;
  }
  fill(count, false /* isEndKnown */);
}

/// \returns the heights at equal steps along the route.
std::vector<Height> Resample(std::vector<double> const & distancesM, std::vector<Height> const & heights, double stepM,
                             size_t stepsCount)
{
  std::vector<Height> result(stepsCount + 1);
  size_t next = 1;
  for (size_t i = 0; i <= stepsCount; ++i)
  {
    double const distance = std::min(stepM * i, distancesM.back());
    while (next + 1 < distancesM.size() && distancesM[next] < distance)
      ++next;
    if (!heights[next - 1] || !heights[next])
      continue;
    double const length = distancesM[next] - distancesM[next - 1];
    double const part = length > 0.0 ? math::Clamp((distance - distancesM[next - 1]) / length, 0.0, 1.0) : 1.0;
    result[i] = *heights[next - 1] + (*heights[next] - *heights[next - 1]) * part;
  }
  return result;
}

/// A road that only climbs or only descends stays as it is.
std::vector<Height> RemoveSpikes(std::vector<Height> const & heights)
{
  std::vector<Height> result(heights.size());
  std::vector<double> window;
  for (size_t i = 0; i < heights.size(); ++i)
  {
    if (!heights[i])
      continue;
    // The window has the same size to both sides, else a climb would turn flat near its ends.
    size_t const half = std::min({kMedianHalfWindow, i, heights.size() - 1 - i});
    window.clear();
    for (size_t j = i - half; j <= i + half; ++j)
      if (heights[j])
        window.push_back(*heights[j]);
    auto const middle = window.begin() + window.size() / 2;
    std::nth_element(window.begin(), middle, window.end());
    result[i] = *middle;
  }
  return result;
}

/// \returns the grade of the line that fits the heights around |center| best.
std::optional<float> CalculateGrade(std::vector<Height> const & heights, size_t center, double stepM)
{
  if (!heights[center])
    return {};

  // Up to the first unknown height on each side.
  size_t begin = center;
  while (begin > 0 && center - begin < kGradeHalfWindow && heights[begin - 1])
    --begin;
  size_t end = center;
  while (end + 1 < heights.size() && end - center < kGradeHalfWindow && heights[end + 1])
    ++end;
  if (begin == end)
    return {};

  double const count = end - begin + 1;
  double const middle = (begin + end) / 2.0;
  double sum = 0.0;
  for (size_t i = begin; i <= end; ++i)
    sum += *heights[i];
  double product = 0.0;
  double square = 0.0;
  for (size_t i = begin; i <= end; ++i)
  {
    double const x = i - middle;
    product += x * (*heights[i] - sum / count);
    square += x * x;
  }
  return static_cast<float>(
      math::Clamp(product / (square * stepM), -RouteHeights::kMaxGrade, RouteHeights::kMaxGrade));
}
}  // namespace

RouteHeights::RouteHeights(std::vector<double> const & distancesM, std::vector<Height> heights,
                           std::vector<bool> const & isAboveGround)
{
  CHECK_EQUAL(distancesM.size(), heights.size(), ());
  if (heights.size() < 2)
    return;
  CHECK_EQUAL(heights.size(), isAboveGround.size() + 1, ());

  FillGaps(distancesM, isAboveGround, heights);

  if (std::all_of(heights.begin(), heights.end(), [](Height const & height) { return height.has_value(); }))
  {
    m_altitudes.reserve(heights.size());
    for (auto const & height : heights)
      m_altitudes.push_back(static_cast<geometry::Altitude>(std::lround(*height)));
  }

  double const lengthM = distancesM.back();
  if (lengthM < kStepM)
    return;
  auto const stepsCount = static_cast<size_t>(lengthM / kStepM);
  m_stepM = lengthM / stepsCount;

  auto const samples = RemoveSpikes(Resample(distancesM, heights, m_stepM, stepsCount));
  m_grades.reserve(samples.size());
  for (size_t i = 0; i < samples.size(); ++i)
    m_grades.push_back(CalculateGrade(samples, i, m_stepM));
}

std::optional<double> RouteHeights::GetGrade(double distanceM) const
{
  if (m_grades.empty())
    return {};

  double const position = math::Clamp(distanceM / m_stepM, 0.0, static_cast<double>(m_grades.size() - 1));
  auto const index = std::min(static_cast<size_t>(position), m_grades.size() - 2);
  auto const & from = m_grades[index];
  auto const & to = m_grades[index + 1];
  if (!from || !to)
    return {};
  return *from + (*to - *from) * (position - index);
}

RouteRoads::RouteRoads(Route const & route)
{
  auto const & segments = route.GetRouteSegments();
  // The distances by which the position on the route is known. Those of the segments do not count the first one.
  auto const & distances = route.GetSegDistanceMeters();
  if (!route.IsValid() || !route.RouteBase::IsValid() || distances.size() != segments.size())
    return;

  m_segments.reserve(segments.size());
  for (auto const & segment : segments)
    m_segments.push_back(segment.GetSegment());
  m_distancesM.reserve(segments.size() + 1);
  m_distancesM.push_back(0.0);
  m_distancesM.insert(m_distancesM.end(), distances.begin(), distances.end());
  m_points.reserve(segments.size() + 1);
  route.ForEachPoint([this](geometry::PointWithAltitude const & point) { m_points.push_back(point.GetPoint()); });
}

RouteHeightsReader::RouteHeightsReader(DataSource const & dataSource, RouteRoads && roads,
                                       std::map<NumMwmId, MwmSet::MwmId> && mwmIds)
  : m_dataSource(dataSource)
  , m_roads(std::move(roads))
  , m_mwmIds(std::move(mwmIds))
  , m_heights(m_roads.m_points.size())
  , m_isAboveGround(m_roads.m_segments.size(), false)
{}

bool RouteHeightsReader::Read(std::chrono::steady_clock::duration duration)
{
  struct Mwm
  {
    Mwm(DataSource const & dataSource, MwmSet::MwmId const & id) : m_features(dataSource, id)
    {
      if (m_features.GetHandle().IsAlive())
        m_loader = std::make_unique<feature::AltitudeLoaderBase>(*m_features.GetHandle().GetValue());
    }

    FeaturesLoaderGuard m_features;
    std::unique_ptr<feature::AltitudeLoaderBase> m_loader;
  };

  ftypes::IsBridgeOrTunnelChecker const isBridgeOrTunnel;

  std::unique_ptr<Mwm> mwm;
  NumMwmId numMwmId = kFakeNumMwmId;
  std::unique_ptr<FeatureType> road;
  uint32_t roadId = 0;
  bool isRoadAboveGround = false;
  geometry::Altitudes altitudes;

  // A route goes along a road for many segments, and through a map for many roads.
  auto const loadRoad = [&](Segment const & segment)
  {
    if (segment.GetMwmId() != numMwmId)
    {
      numMwmId = segment.GetMwmId();
      road.reset();
      altitudes.clear();
      // Not two maps at once.
      mwm.reset();
      auto const it = m_mwmIds.find(numMwmId);
      if (it != m_mwmIds.end() && it->second.IsAlive())
        mwm = std::make_unique<Mwm>(m_dataSource, it->second);
    }
    else if (road && roadId == segment.GetFeatureId())
      return;

    road.reset();
    altitudes.clear();
    if (!mwm || !mwm->m_loader || !mwm->m_loader->HasAltitudes())
      return;

    roadId = segment.GetFeatureId();
    // The map may have been replaced since the route was built.
    if (roadId >= mwm->m_features.GetNumFeatures())
      return;
    road = mwm->m_features.GetOriginalFeatureByIndex(roadId);
    if (!road)
      return;
    road->ParseGeometry(FeatureType::BEST_GEOMETRY);
    isRoadAboveGround = isBridgeOrTunnel(*road);
    if (road->GetPointsCount() >= 2 && mwm->m_loader->HasAltitudes(roadId))
      altitudes = mwm->m_loader->GetAltitudes(roadId, road->GetPointsCount());
  };

  // The first and the last segment of a route are often only a part of the segment of the road.
  auto const getHeight = [&](Segment const & segment, m2::PointD const & point) -> Height
  {
    if (altitudes.size() <= segment.GetMaxPointId())
      return {};
    m2::PointD const from = road->GetPoint(segment.GetMinPointId());
    m2::PointD const to = road->GetPoint(segment.GetMaxPointId());
    m2::PointD const onRoad = m2::ParametrizedSegment<m2::PointD>(from, to).ClosestPointTo(point);
    if (mercator::DistanceOnEarth(onRoad, point) > kMaxDistanceToRoadM)
      return {};
    double const length = from.Length(to);
    double const part = length > 0.0 ? from.Length(onRoad) / length : 0.0;
    double const altitude = altitudes[segment.GetMinPointId()];
    return altitude + (altitudes[segment.GetMaxPointId()] - altitude) * part;
  };

  // Without the time to open the first map, which may be longer than |duration| on a slow device.
  std::optional<std::chrono::steady_clock::time_point> end;
  while (m_next < m_roads.m_segments.size())
  {
    size_t const i = m_next++;
    auto const & segment = m_roads.m_segments[i];
    if (segment.IsRealSegment())
    {
      loadRoad(segment);
      if (road && !altitudes.empty())
      {
        m_isAboveGround[i] = isRoadAboveGround;
        if (!m_heights[i])
          m_heights[i] = getHeight(segment, m_roads.m_points[i]);
        m_heights[i + 1] = getHeight(segment, m_roads.m_points[i + 1]);
      }
    }

    auto const now = std::chrono::steady_clock::now();
    if (!end)
      end = now + duration;
    if (now >= *end)
      break;
  }
  return m_next >= m_roads.m_segments.size();
}

RouteHeights RouteHeightsReader::GetHeights()
{
  ASSERT_GREATER_OR_EQUAL(m_next, m_roads.m_segments.size(), ());
  return RouteHeights(m_roads.m_distancesM, std::move(m_heights), m_isAboveGround);
}

void ReadRouteHeightsInBackground(std::shared_ptr<RouteHeightsReader> reader, std::function<bool()> isCancelled,
                                  std::function<void(RouteHeights &&)> onReady,
                                  std::chrono::steady_clock::duration partDuration)
{
  GetPlatform().RunTask(Platform::Thread::Background, [reader = std::move(reader), isCancelled = std::move(isCancelled),
                                                       onReady = std::move(onReady), partDuration]() mutable
  {
    if (isCancelled())
      return;
    if (reader->Read(partDuration))
      onReady(reader->GetHeights());
    else
      ReadRouteHeightsInBackground(std::move(reader), std::move(isCancelled), std::move(onReady), partDuration);
  });
}
}  // namespace routing
