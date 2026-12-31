#include "map/route_ahead.hpp"

#include "indexer/data_source.hpp"
#include "indexer/feature.hpp"

#include "geometry/mercator.hpp"

#include "base/assert.hpp"

#include <algorithm>
#include <utility>

namespace route_ahead
{
std::vector<Point> Collect(std::vector<m2::PointD> const & points, std::vector<double> const & segDistancesM,
                           size_t end, size_t current, double currentM, double behindM, double aheadM,
                           std::function<bool(size_t)> const & isTunnel)
{
  if (points.size() < 2 || segDistancesM.size() + 1 != points.size() || end > segDistancesM.size() || current >= end)
    return {};

  size_t from = current;
  while (from > 0 && currentM - segDistancesM[from - 1] < behindM)
    --from;
  size_t to = current;
  while (to + 1 < end && segDistancesM[to] - currentM < aheadM)
    ++to;

  // The first segment may be much longer than |behindM|.
  double const startM = from > 0 ? segDistancesM[from - 1] : 0.0;
  double const lengthM = segDistancesM[from] - startM;
  double const skippedM = currentM - behindM - startM;
  m2::PointD start = points[from];
  if (skippedM > 0.0 && skippedM < lengthM)
    start += (points[from + 1] - points[from]) * (skippedM / lengthM);

  std::vector<Point> res;
  res.reserve(to - from + 2);
  for (size_t i = from; i <= to; ++i)
    res.push_back({mercator::ToLatLon(i == from ? start : points[i]), isTunnel(i)});
  res.push_back({mercator::ToLatLon(points[to + 1]), false});
  return res;
}

std::pair<size_t, size_t> SegmentsToAvoid(std::vector<double> const & segDistancesM, size_t end, double currentM,
                                          double gapM, double lengthM)
{
  end = std::min(end, segDistancesM.size());
  // The first segment that begins behind the gap, i.e. the one after the first that ends there.
  double const fromM = currentM + gapM;
  auto const last = segDistancesM.begin() + end;
  size_t const from =
      std::min<size_t>(end, std::lower_bound(segDistancesM.begin(), last, fromM) - segDistancesM.begin() + 1);
  size_t to = from;
  while (to < end && segDistancesM[to - 1] < fromM + lengthM)
    ++to;
  return {from, to};
}

TunnelReader::TunnelReader(DataSource const & dataSource, MwmIdGetter mwmIdGetter)
  : m_dataSource(dataSource)
  , m_mwmIdGetter(std::move(mwmIdGetter))
{}

TunnelReader::~TunnelReader() = default;

bool TunnelReader::IsTunnel(routing::Segment const & segment)
{
  if (!segment.IsRealSegment())
    return false;

  if (segment.GetMwmId() != m_numMwmId)
  {
    m_numMwmId = segment.GetMwmId();
    m_isRoadRead = false;
    m_features.reset();
    auto const mwmId = m_mwmIdGetter(m_numMwmId);
    if (mwmId.IsAlive())
      m_features = std::make_unique<FeaturesLoaderGuard>(m_dataSource, mwmId);
  }
  // The map may have been replaced or deleted since the route was built.
  if (!m_features || !m_features->GetHandle().IsAlive() || segment.GetFeatureId() >= m_features->GetNumFeatures())
    return false;

  if (!m_isRoadRead || m_roadId != segment.GetFeatureId())
  {
    m_isRoadRead = true;
    m_roadId = segment.GetFeatureId();
    auto const road = m_features->GetOriginalFeatureByIndex(m_roadId);
    m_isRoadInTunnel = road && m_isTunnel(*road);
  }
  return m_isRoadInTunnel;
}
}  // namespace route_ahead
