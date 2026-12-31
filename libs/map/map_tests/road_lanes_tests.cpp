#include "testing/testing.hpp"

#include "map/road_lanes.hpp"

#include "coding/reader.hpp"
#include "coding/varint.hpp"
#include "coding/writer.hpp"
#include "coding/zlib.hpp"

#include "geometry/mercator.hpp"

#include <algorithm>
#include <array>
#include <cmath>
#include <cstring>
#include <iterator>
#include <map>
#include <memory>
#include <string>
#include <utility>
#include <vector>

namespace road_lanes_tests
{
uint8_t constexpr kUnknown = 255;
uint8_t constexpr kPrimary = 2;
uint8_t constexpr kResidential = 6;

class StringReader : public Reader
{
public:
  explicit StringReader(std::string data) : m_data(std::move(data)) {}
  uint64_t Size() const override { return m_data.size(); }
  void Read(uint64_t pos, void * p, size_t size) const override
  {
    TEST_LESS_OR_EQUAL(pos + size, m_data.size(), ());
    memcpy(p, m_data.data() + pos, size);
  }
  std::unique_ptr<Reader> CreateSubReader(uint64_t pos, uint64_t size) const override
  {
    return std::make_unique<StringReader>(m_data.substr(pos, size));
  }

private:
  std::string m_data;
};

struct Point
{
  m2::PointD m_pt;
  // From the east to the north.
  double m_angle;
  uint8_t m_class;
  std::array<uint8_t, 4> m_lanes;
};

/// The layout is described in build_lanes_pack.py.
std::unique_ptr<RoadLanesPack> MakePack(std::vector<Point> const & points)
{
  uint32_t constexpr kZoom = 11, kUnits = 16384, kRows = 64;
  double constexpr kUnit = mercator::Bounds::kRangeX / (1u << kZoom) / kUnits;

  struct Row
  {
    uint32_t m_x;
    uint8_t m_y, m_direction;
    Point const * m_point;
  };
  std::map<std::pair<uint32_t, uint32_t>, std::vector<std::vector<Row>>> cells;
  for (auto const & p : points)
  {
    auto const x = static_cast<uint32_t>((p.m_pt.x - mercator::Bounds::kMinX) / kUnit);
    auto const y = static_cast<uint32_t>((mercator::Bounds::kMaxY - p.m_pt.y) / kUnit);
    auto & rows = cells[{y / kUnits, x / kUnits}];
    rows.resize(kRows);
    auto const direction = static_cast<uint8_t>(std::lround(-p.m_angle / (2 * math::pi) * 256));
    rows[y % kUnits / 256].push_back({x % kUnits, static_cast<uint8_t>(y % 256), direction, &p});
  }

  std::string index, data;
  auto const append = [](std::string & to, uint32_t value)
  { to.append(reinterpret_cast<char const *>(&value), sizeof(value)); };
  for (auto & [key, rows] : cells)
  {
    std::string bytes;
    MemWriter<std::string> writer(bytes);
    for (auto & row : rows)
    {
      std::ranges::sort(row, {}, &Row::m_x);
      WriteVarUint(writer, static_cast<uint32_t>(row.size()));
      uint32_t x = 0;
      for (auto const & r : row)
        WriteVarUint(writer, r.m_x - std::exchange(x, r.m_x));
      for (auto const & r : row)
        WriteToSink(writer, r.m_y);
      for (auto const & r : row)
        WriteToSink(writer, r.m_direction);
      for (auto const & r : row)
        WriteToSink(writer, r.m_point->m_class);
      for (size_t i = 0; i < 4; ++i)
        for (auto const & r : row)
          WriteToSink(writer, r.m_point->m_lanes[i]);
    }
    std::string packed;
    coding::ZLib::Deflate const deflate(coding::ZLib::Deflate::Format::ZLib, coding::ZLib::Deflate::Level::BestSpeed);
    TEST(deflate(bytes.data(), bytes.size(), std::back_inserter(packed)), ());
    append(index, key.second);
    append(index, key.first);
    append(index, static_cast<uint32_t>(16 + cells.size() * 16 + data.size()));
    append(index, static_cast<uint32_t>(packed.size()));
    data += packed;
  }

  std::string file = "SCLN";
  append(file, 1);
  append(file, kZoom);
  append(file, static_cast<uint32_t>(cells.size()));
  auto pack = RoadLanesPack::Open(std::make_unique<StringReader>(file + index + data));
  TEST(pack, ());
  return pack;
}

/// Metres to the east and to the north of a place in Rabat.
m2::PointD At(double x, double y)
{
  auto const rabat = mercator::FromLatLon(34.0, -6.85);
  double const metre = mercator::MetersToMercator(1.0) / std::cos(math::DegToRad(34.0));
  return {rabat.x + x * metre, rabat.y + y * metre};
}

std::vector<m2::PointD> const kRoad = {At(0, 0), At(150, 0), At(400, 0)};

UNIT_TEST(RoadLanes_OnlyWhatIsTagged)
{
  auto const pack = MakePack({{At(100, 0), 0.0, kPrimary, {4, kUnknown, kUnknown, kUnknown}},
                              {At(300, 0), 0.0, kPrimary, {4, kUnknown, kUnknown, kUnknown}}});
  RoadLanes const four{4, {}, {}, {}};
  TEST_EQUAL(pack->Get(kRoad, "primary", At(0, 0)), four, ());
  TEST_EQUAL(pack->Get(kRoad, "primary", At(200, 0)), four, ());
  TEST_EQUAL(pack->Get(kRoad, "primary", At(400, 0)), four, ());

  TEST(pack->Get(kRoad, "secondary", At(200, 0)).IsUnknown(), ());
  TEST(pack->Get(kRoad, "footway", At(200, 0)).IsUnknown(), ());
  TEST(pack->Get({}, "primary", At(200, 0)).IsUnknown(), ());
  // Another place on the Earth.
  TEST(pack->Get({{0, 0}, {0.01, 0}}, "primary", {0.005, 0}).IsUnknown(), ());
}

UNIT_TEST(RoadLanes_Directions)
{
  auto const pack = MakePack({{At(200, 0), 0.0, kPrimary, {4, 3, 1, 0}}});
  TEST_EQUAL(pack->Get(kRoad, "primary", At(200, 0)), (RoadLanes{4, 3, 1, 0}), ());

  // The points of the map go the other way.
  auto reversed = kRoad;
  std::ranges::reverse(reversed);
  TEST_EQUAL(pack->Get(reversed, "primary", At(200, 0)), (RoadLanes{4, 1, 3, 0}), ());
}

UNIT_TEST(RoadLanes_OtherRoadsNearby)
{
  auto const pack = MakePack({
      // A crossing one, a parallel one, and the next one behind the end.
      {At(200, 1), math::pi / 2, kPrimary, {2, kUnknown, kUnknown, kUnknown}},
      {At(200, 9), 0.0, kPrimary, {3, kUnknown, kUnknown, kUnknown}},
      {At(401.5, 0), 0.0, kPrimary, {5, kUnknown, kUnknown, kUnknown}},
      {At(200, 0), 0.0, kResidential, {1, kUnknown, kUnknown, kUnknown}},
  });
  TEST(pack->Get(kRoad, "primary", At(200, 0)).IsUnknown(), ());
  TEST(pack->Get(kRoad, "primary", At(400, 0)).IsUnknown(), ());
}

UNIT_TEST(RoadLanes_ChangeAlongTheRoad)
{
  // The map has one road where OpenStreetMap has two now.
  auto const pack = MakePack({{At(100, 0), 0.0, kPrimary, {2, kUnknown, kUnknown, kUnknown}},
                              {At(200, 0), 0.0, kPrimary, {3, kUnknown, kUnknown, kUnknown}}});
  TEST_EQUAL(pack->Get(kRoad, "primary", At(90, 0)), (RoadLanes{2, {}, {}, {}}), ());
  TEST_EQUAL(pack->Get(kRoad, "primary", At(210, 0)), (RoadLanes{3, {}, {}, {}}), ());
  TEST(pack->Get(kRoad, "primary", At(150, 0)).IsUnknown(), ());
  // Too far from a known place.
  TEST(pack->Get(kRoad, "primary", At(390, 0)).IsUnknown(), ());
}

UNIT_TEST(RoadLanes_BrokenFile)
{
  TEST(!RoadLanesPack::Open(nullptr), ());
  TEST(!RoadLanesPack::Open(std::make_unique<StringReader>(std::string("SCBH1234567890123456"))), ());
}
}  // namespace road_lanes_tests
