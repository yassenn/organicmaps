#include "map/junction_ways.hpp"

#include "indexer/classificator.hpp"
#include "indexer/data_source.hpp"
#include "indexer/feature.hpp"
#include "indexer/feature_data.hpp"
#include "indexer/ftypes_matcher.hpp"
#include "indexer/scales.hpp"

#include "geometry/mercator.hpp"

#include "base/assert.hpp"
#include "base/math.hpp"

#include <algorithm>
#include <cmath>
#include <optional>
#include <utility>

namespace junction_ways
{
namespace
{
// Exits leave at a few degrees and the first segment may lean the wrong way, so directions are taken a bit further on.
double constexpr kDirectionM = 40.0;
double constexpr kTurnBackDeg = 150.0;

std::optional<RoadKind> GetKind(feature::TypesHolder const & types)
{
  static uint32_t const motorway = classif().GetTypeByPath({"highway", "motorway"});
  static uint32_t const motorwayLink = classif().GetTypeByPath({"highway", "motorway_link"});
  for (uint32_t const type : types)
  {
    uint32_t const t = ftype::Trunc(type, 2);
    if (t == motorway || t == motorwayLink)
      return RoadKind::Motorway;
  }

  switch (ftypes::GetHighwayClass(types))
  {
    using enum ftypes::HighwayClass;
  case Trunk: return RoadKind::Trunk;
  case Primary: return RoadKind::Primary;
  case Secondary: return RoadKind::Secondary;
  case Tertiary: return RoadKind::Tertiary;
  case LivingStreet: return RoadKind::Minor;
  // Driveways, footpaths and ferries have no boards.
  default: return {};
  }
}

double ToAngleDeg(m2::PointD const & direction)
{
  return math::RadToDeg(std::atan2(direction.y, direction.x));
}

/// Where the road is |kDirectionM| after its point |index|.
m2::PointD GetPointAhead(FeatureType & road, size_t index, bool isForward)
{
  double left = kDirectionM;
  m2::PointD from = road.GetPoint(index);
  size_t const end = isForward ? road.GetPointsCount() - 1 : 0;
  while (index != end)
  {
    index += isForward ? 1 : -1;
    m2::PointD const to = road.GetPoint(index);
    double const length = mercator::DistanceOnEarth(from, to);
    if (length >= left)
      return from + (to - from) * (left / length);
    left -= length;
    from = to;
  }
  return from;
}

Way MakeWay(FeatureType & road, std::string const & region)
{
  Way way;
  way.m_isLink = ftypes::IsLinkChecker::Instance()(road);
  way.m_name = road.GetDefaultName();
  way.m_destination = road.GetMetadata(feature::Metadata::FMD_DESTINATION);
  way.m_exitNumber = road.GetMetadata(feature::Metadata::FMD_JUNCTION_REF);
  std::string const signedRef(road.GetMetadata(feature::Metadata::FMD_DESTINATION_REF));
  way.m_shields = ftypes::GetRoadShields(region, signedRef.empty() ? std::string(road.GetRef()) : signedRef);
  return way;
}
}  // namespace

Junction Read(DataSource const & dataSource, MwmSet::MwmId const & mwmId, m2::PointD const & before,
              m2::PointD const & junction, m2::PointD const & after)
{
  Junction res;
  if (!mwmId.IsAlive())
    return res;
  res.m_region = mwmId.GetInfo()->GetCountryName();

  auto const isSame = [](m2::PointD const & a, m2::PointD const & b)
  { return a.EqualDxDy(b, mercator::kPointEqualityEps); };

  double const directionDeg = ToAngleDeg(junction - before);
  auto const addWay = [&](FeatureType & road, size_t index, bool isForward, RoadKind kind)
  {
    auto const next = road.GetPoint(isForward ? index + 1 : index - 1);
    bool const isTaken = isSame(next, after);
    if (!isTaken && isSame(next, before))
      return;

    double angleDeg = directionDeg - ToAngleDeg(GetPointAhead(road, index, isForward) - junction);
    if (angleDeg <= -180.0)
      angleDeg += 360.0;
    else if (angleDeg > 180.0)
      angleDeg -= 360.0;
    if (!isTaken && std::fabs(angleDeg) > kTurnBackDeg)
      return;

    auto way = MakeWay(road, res.m_region);
    way.m_kind = kind;
    way.m_isTaken = isTaken;
    way.m_angleDeg = angleDeg;
    res.m_ways.push_back(std::move(way));
  };

  auto const & isOneWay = ftypes::IsOneWayChecker::Instance();
  auto const & isRoundabout = ftypes::IsRoundAboutChecker::Instance();
  dataSource.ForEachInRectForMWM([&](FeatureType & road)
  {
    if (road.GetGeomType() != feature::GeomType::Line)
      return;
    auto const kind = GetKind(feature::TypesHolder(road));
    if (!kind)
      return;

    road.ParseGeometry(FeatureType::BEST_GEOMETRY);
    size_t const count = road.GetPointsCount();
    bool const isForwardOnly = isOneWay(road) || isRoundabout(road);
    for (size_t i = 0; i < count; ++i)
    {
      if (!isSame(road.GetPoint(i), junction))
        continue;
      if ((i > 0 && isSame(road.GetPoint(i - 1), before)) || (i + 1 < count && isSame(road.GetPoint(i + 1), before)))
        res.m_from = *kind;
      if (i + 1 < count)
        addWay(road, i, true /* isForward */, *kind);
      if (i > 0 && !isForwardOnly)
        addWay(road, i, false /* isForward */, *kind);
    }
  }, mercator::RectByCenterXYAndOffset(junction, mercator::kPointEqualityEps), scales::GetUpperScale(), mwmId);

  if (std::none_of(res.m_ways.begin(), res.m_ways.end(), [](Way const & way) { return way.m_isTaken; }))
    res.m_ways.clear();
  std::stable_sort(res.m_ways.begin(), res.m_ways.end(),
                   [](Way const & a, Way const & b) { return a.m_angleDeg < b.m_angleDeg; });
  return res;
}

std::string DebugPrint(RoadKind kind)
{
  switch (kind)
  {
  case RoadKind::Motorway: return "Motorway";
  case RoadKind::Trunk: return "Trunk";
  case RoadKind::Primary: return "Primary";
  case RoadKind::Secondary: return "Secondary";
  case RoadKind::Tertiary: return "Tertiary";
  case RoadKind::Minor: return "Minor";
  }
  UNREACHABLE();
}
}  // namespace junction_ways
