#include "map/road_lanes.hpp"

#include "indexer/classificator.hpp"
#include "indexer/feature.hpp"
#include "indexer/feature_data.hpp"
#include "indexer/scales.hpp"

#include "coding/byte_stream.hpp"
#include "coding/varint.hpp"

#include "geometry/mercator.hpp"
#include "geometry/parametrized_segment.hpp"

#include "base/assert.hpp"
#include "base/math.hpp"

#include <algorithm>
#include <cmath>
#include <limits>
#include <sstream>

namespace
{
// Same as in tools/python/lanes/build_lanes_pack.py.
uint32_t constexpr kUnitsInCell = 16384;
uint32_t constexpr kRows = 64;
uint32_t constexpr kUnitsInRow = kUnitsInCell / kRows;
uint8_t constexpr kUnknown = 255;
std::array<char const *, 14> constexpr kClasses = {
    "motorway",      "trunk",   "primary",       "secondary",  "tertiary",     "unclassified",   "residential",
    "living_street", "service", "motorway_link", "trunk_link", "primary_link", "secondary_link", "tertiary_link"};

// The points are at most 200 metres apart, and one is in the middle of a shorter road.
double constexpr kMaxDistanceAlongM = 110.0;
// Covers rounding in the file and in the maps. Parallel roads of one class are farther from each other.
double constexpr kMaxDistanceFromRoadM = 2.0;
// A point on the next road can be that near to the end of this one. The points of this one are never beyond its ends.
double constexpr kMaxDistanceFromEndM = 0.5;
double constexpr kMaxAngle = math::pi / 8.0;

std::optional<uint8_t> ToLanes(uint8_t value)
{
  return value == kUnknown ? std::nullopt : std::optional<uint8_t>(value);
}
}  // namespace

std::string const RoadLanesPack::kFileName = "road_lanes.sctr";

std::string DebugPrint(RoadLanes const & lanes)
{
  std::ostringstream out;
  auto const print = [&out](char const * name, std::optional<uint8_t> const & value)
  { out << name << (value ? std::to_string(*value) : "?"); };
  print("RoadLanes [total: ", lanes.m_total);
  print(", forward: ", lanes.m_forward);
  print(", backward: ", lanes.m_backward);
  print(", both ways: ", lanes.m_bothWays);
  out << "]";
  return out.str();
}

// static
std::unique_ptr<RoadLanesPack> RoadLanesPack::Open(std::unique_ptr<Reader> reader)
{
  auto file = df::CellsFile::Open(std::move(reader), "SCLN");
  if (file == nullptr)
    return nullptr;
  auto pack = std::make_unique<RoadLanesPack>();
  pack->m_file = std::move(file);
  return pack;
}

// static
RoadLanesPack * RoadLanesPack::GetDefault()
{
  static auto const pack = df::OpenPackOfApp<RoadLanesPack>();
  return pack.get();
}

RoadLanes RoadLanesPack::Get(std::vector<m2::PointD> const & road, std::string const & highway, m2::PointD const & at)
{
  auto const itClass = std::ranges::find(kClasses, highway);
  if (itClass == kClasses.end() || road.size() < 2)
    return {};
  auto const roadClass = static_cast<uint8_t>(itClass - kClasses.begin());

  double const metre = mercator::MetersToMercator(1.0) / std::cos(math::DegToRad(mercator::YToLat(at.y)));

  struct Projection
  {
    double m_distance2 = std::numeric_limits<double>::max();
    double m_along = 0.0;
    m2::PointD m_direction;
  };
  auto const project = [&road](m2::PointD const & pt)
  {
    Projection res;
    double along = 0.0;
    for (size_t i = 1; i < road.size(); ++i)
    {
      m2::ParametrizedSegment<m2::PointD> const segment(road[i - 1], road[i]);
      auto const closest = segment.ClosestPointTo(pt);
      if (double const d = closest.SquaredLength(pt); d < res.m_distance2)
        res = {d, along + road[i - 1].Length(closest), road[i] - road[i - 1]};
      along += road[i - 1].Length(road[i]);
    }
    return res;
  };
  double const atAlong = project(at).m_along;
  double length = 0.0;
  for (size_t i = 1; i < road.size(); ++i)
    length += road[i - 1].Length(road[i]);
  length *= 1.0 - 1e-9;

  // The nearest points before and after the place.
  struct Found
  {
    double m_distance = std::numeric_limits<double>::max();
    RoadLanes m_lanes;
  };
  Found before, after;

  double const unit = m_file->GetCellSize() / kUnitsInCell;
  auto const toUnits = [&](double distance)
  {
    double const last = static_cast<double>(m_file->GetCellsInRow()) * kUnitsInCell - 1.0;
    return static_cast<uint32_t>(math::Clamp(distance / unit, 0.0, last));
  };
  double const radius = (kMaxDistanceAlongM + kMaxDistanceFromRoadM) * metre;
  uint32_t const minX = toUnits(at.x - radius - mercator::Bounds::kMinX);
  uint32_t const maxX = toUnits(at.x + radius - mercator::Bounds::kMinX);
  uint32_t const minY = toUnits(mercator::Bounds::kMaxY - at.y - radius);
  uint32_t const maxY = toUnits(mercator::Bounds::kMaxY - at.y + radius);
  for (uint32_t cellY = minY / kUnitsInCell; cellY <= maxY / kUnitsInCell; ++cellY)
  {
    for (uint32_t cellX = minX / kUnitsInCell; cellX <= maxX / kUnitsInCell; ++cellX)
    {
      if (!m_file->Has(cellX, cellY))
        continue;
      auto const cell = m_cache.Get(df::CellsFile::MakeKey(cellX, cellY),
                                    [&] { return std::make_shared<Cell const>(Decode(*m_file->Read(cellX, cellY))); });
      auto const corner = m_file->GetCorner(cellX, cellY);
      for (auto const & point : *cell)
      {
        uint32_t const x = cellX * kUnitsInCell + point.m_x;
        uint32_t const y = cellY * kUnitsInCell + point.m_y;
        if (point.m_class != roadClass || x < minX || x > maxX || y < minY || y > maxY)
          continue;

        auto const p = project({corner.x + (point.m_x + 0.5) * unit, corner.y - (point.m_y + 0.5) * unit});
        bool const isEnd = p.m_along == 0.0 || p.m_along >= length;
        if (p.m_distance2 > math::Pow2((isEnd ? kMaxDistanceFromEndM : kMaxDistanceFromRoadM) * metre))
          continue;
        double const distance = std::fabs(p.m_along - atAlong);
        if (distance > kMaxDistanceAlongM * metre)
          continue;

        // In the file y goes down.
        double const angle = -point.m_direction / 256.0 * 2.0 * math::pi;
        double const cosine =
            m2::DotProduct(p.m_direction, m2::PointD(std::cos(angle), std::sin(angle))) / p.m_direction.Length();
        if (std::fabs(cosine) < std::cos(kMaxAngle))
          continue;

        RoadLanes lanes{ToLanes(point.m_lanes[0]), ToLanes(point.m_lanes[1]), ToLanes(point.m_lanes[2]),
                        ToLanes(point.m_lanes[3])};
        if (cosine < 0.0)
          std::swap(lanes.m_forward, lanes.m_backward);

        auto & found = p.m_along < atAlong ? before : after;
        if (distance < found.m_distance)
          found = {distance, lanes};
      }
    }
  }

  if (before.m_lanes.IsUnknown())
    return after.m_lanes;
  // The number changes somewhere in between.
  if (!after.m_lanes.IsUnknown() && before.m_lanes != after.m_lanes)
    return {};
  return before.m_lanes;
}

// static
RoadLanesPack::Cell RoadLanesPack::Decode(std::string const & bytes)
{
  Cell cell;
  ArrayByteSource source(bytes.data());
  for (uint32_t row = 0; row < kRows; ++row)
  {
    size_t const begin = cell.size();
    cell.resize(begin + ReadVarUint<uint32_t>(source));
    auto const forEach = [&](auto && fn)
    {
      for (size_t i = begin; i < cell.size(); ++i)
        fn(cell[i]);
    };

    uint32_t x = 0;
    forEach([&](Point & p) { p.m_x = static_cast<uint16_t>(x += ReadVarUint<uint32_t>(source)); });
    forEach([&](Point & p) { p.m_y = static_cast<uint16_t>(row * kUnitsInRow + source.ReadByte()); });
    forEach([&](Point & p) { p.m_direction = source.ReadByte(); });
    forEach([&](Point & p) { p.m_class = source.ReadByte(); });
    for (size_t i = 0; i < 4; ++i)
      forEach([&](Point & p) { p.m_lanes[i] = source.ReadByte(); });
  }
  ASSERT(source.PtrUint8() == reinterpret_cast<uint8_t const *>(bytes.data()) + bytes.size(), ());
  return cell;
}

RoadLanes GetRoadLanes(FeatureType & ft, m2::PointD const & at)
{
  auto * pack = RoadLanesPack::GetDefault();
  if (pack == nullptr || ft.GetGeomType() != feature::GeomType::Line)
    return {};

  static uint32_t const highwayType = classif().GetTypeByPath({"highway"});
  std::string highway;
  feature::TypesHolder const types(ft);
  for (uint32_t const type : types)
    if (ftype::Trunc(type, 1) == highwayType && ftype::GetLevel(type) > 1)
      highway = classif().GetFullObjectNamePath(type)[1];
  if (highway.empty())
    return {};

  std::vector<m2::PointD> road;
  ft.ForEachPoint([&road](m2::PointD const & p) { road.push_back(p); }, scales::GetUpperScale());
  return pack->Get(road, highway, at);
}
