#include "map/signs_ahead.hpp"

#include "indexer/classificator.hpp"
#include "indexer/data_source.hpp"
#include "indexer/feature.hpp"
#include "indexer/feature_covering.hpp"
#include "indexer/feature_data.hpp"
#include "indexer/ftypes_matcher.hpp"
#include "indexer/scales.hpp"

#include "geometry/mercator.hpp"
#include "geometry/parametrized_segment.hpp"

#include "base/assert.hpp"

#include <algorithm>
#include <map>
#include <sstream>
#include <utility>

namespace signs_ahead
{
namespace
{
double constexpr kOnRoadM = 1.5;
// The same in mercator, with some room.
double constexpr kOnRoad = 2e-5;
// The lights of one crossing, the booths of one toll plaza.
double constexpr kSameSignM = 60.0;
// Underpasses that are shorter have no sign.
double constexpr kMinTunnelM = 60.0;

std::optional<Kind> GetPointKind(feature::TypesHolder const & types)
{
  static std::vector<std::pair<uint32_t, Kind>> const kinds = {
      {classif().GetTypeByPath({"highway", "traffic_signals"}), Kind::TrafficLights},
      {classif().GetTypeByPath({"railway", "level_crossing"}), Kind::LevelCrossing},
      {classif().GetTypeByPath({"barrier", "toll_booth"}), Kind::TollBooth},
  };
  for (uint32_t const type : types)
  {
    for (auto const & [t, kind] : kinds)
      if (t == type)
        return kind;
  }
  return {};
}

class Stretch
{
public:
  Stretch(std::vector<m2::PointD> const & points, std::vector<double> const & distancesM)
    : m_points(points)
    , m_distancesM(distancesM)
  {}

  /// \returns the distance of |p| along the route if it is on it.
  std::optional<double> Find(m2::PointD const & p) const
  {
    for (size_t i = 0; i + 1 < m_points.size(); ++i)
    {
      auto const & a = m_points[i];
      auto const & b = m_points[i + 1];
      auto rect = m2::RectD(a, b);
      rect.Inflate(kOnRoad, kOnRoad);
      if (!rect.IsPointInside(p))
        continue;
      auto const closest = m2::ParametrizedSegment<m2::PointD>(a, b).ClosestPointTo(p);
      if (mercator::DistanceOnEarth(closest, p) < kOnRoadM)
        return m_distancesM[i] + mercator::DistanceOnEarth(a, closest);
    }
    return {};
  }

  /// \returns the points of the route, [first, second], along which it goes on |road|.
  std::optional<std::pair<size_t, size_t>> FindRoad(FeatureType & road) const
  {
    auto const isOnRoad = [&road](m2::PointD const & p)
    {
      for (size_t i = 0; i < road.GetPointsCount(); ++i)
        if (road.GetPoint(i).EqualDxDy(p, mercator::kPointEqualityEps))
          return true;
      return false;
    };
    for (size_t i = 0; i + 1 < m_points.size(); ++i)
    {
      if (!isOnRoad(m_points[i]) || !isOnRoad(m_points[i + 1]))
        continue;
      size_t last = i + 1;
      while (last + 1 < m_points.size() && isOnRoad(m_points[last + 1]))
        ++last;
      return std::make_pair(i, last);
    }
    return {};
  }

private:
  std::vector<m2::PointD> const & m_points;
  std::vector<double> const & m_distancesM;
};
}  // namespace

std::vector<Sign> Read(DataSource const & dataSource, std::vector<MwmSet::MwmId> const & mwmIds,
                       std::vector<m2::PointD> const & points, std::vector<double> const & distancesM)
{
  CHECK_EQUAL(points.size(), distancesM.size(), ());

  static ftypes::IsTunnelChecker const isTunnel;
  auto const & isRoundabout = ftypes::IsRoundAboutChecker::Instance();
  auto const & isRoad = ftypes::IsWayChecker::Instance();
  Stretch const stretch(points, distancesM);
  std::vector<Sign> found;
  // A tunnel or a roundabout may consist of several roads, [begin, end] in meters.
  std::vector<std::pair<double, double>> tunnels;

  for (auto const & mwmId : mwmIds)
  {
    if (!mwmId.IsAlive())
      continue;

    covering::AggCovering covering(scales::GetUpperScale());
    for (size_t i = 0; i + 1 < points.size(); ++i)
    {
      m2::RectD rect(points[i], points[i + 1]);
      rect.Inflate(kOnRoad, kOnRoad);
      covering.Add(rect);
    }
    if (covering.IsEmpty())
      continue;

    dataSource.ForEachInCoveringForMWM([&](FeatureType & ft)
    {
      feature::TypesHolder const types(ft);
      if (ft.GetGeomType() == feature::GeomType::Point)
      {
        if (auto const kind = GetPointKind(types))
        {
          if (auto const distanceM = stretch.Find(ft.GetCenter()))
            found.push_back({*kind, *distanceM});
        }
        return;
      }

      if (ft.GetGeomType() != feature::GeomType::Line || !isRoad(types))
        return;
      bool const isRing = isRoundabout(types);
      if (!isRing && !isTunnel(types))
        return;
      ft.ParseGeometry(FeatureType::BEST_GEOMETRY);
      if (auto const range = stretch.FindRoad(ft))
      {
        if (isRing)
          found.push_back({Kind::Roundabout, distancesM[range->first]});
        else
          tunnels.emplace_back(distancesM[range->first], distancesM[range->second]);
      }
    }, covering, scales::GetUpperScale(), mwmId);
  }

  std::sort(tunnels.begin(), tunnels.end());
  for (size_t i = 0; i < tunnels.size();)
  {
    auto [beginM, endM] = tunnels[i];
    for (++i; i < tunnels.size() && tunnels[i].first <= endM + 1.0; ++i)
      endM = std::max(endM, tunnels[i].second);
    if (endM - beginM >= kMinTunnelM)
      found.push_back({Kind::Tunnel, beginM});
  }

  std::stable_sort(found.begin(), found.end(),
                   [](Sign const & a, Sign const & b) { return a.m_distanceM < b.m_distanceM; });
  std::vector<Sign> res;
  std::map<Kind, double> lastM;
  for (auto const & sign : found)
  {
    auto const [it, isNew] = lastM.try_emplace(sign.m_kind, sign.m_distanceM);
    if (isNew || sign.m_distanceM - it->second > kSameSignM)
      res.push_back(sign);
    it->second = sign.m_distanceM;
  }
  return res;
}

std::optional<Sign> FindNext(std::vector<Sign> const & signs, double currentM, double aheadM)
{
  for (auto const & sign : signs)
    if (sign.m_distanceM > currentM)
      return sign.m_distanceM - currentM <= aheadM ? std::optional(sign) : std::nullopt;
  return {};
}

std::string DebugPrint(Kind kind)
{
  switch (kind)
  {
  case Kind::TrafficLights: return "TrafficLights";
  case Kind::LevelCrossing: return "LevelCrossing";
  case Kind::Roundabout: return "Roundabout";
  case Kind::TollBooth: return "TollBooth";
  case Kind::Tunnel: return "Tunnel";
  }
  UNREACHABLE();
}

std::string DebugPrint(Sign const & sign)
{
  std::ostringstream os;
  os << "Sign [" << DebugPrint(sign.m_kind) << ", " << sign.m_distanceM << "]";
  return os.str();
}
}  // namespace signs_ahead
