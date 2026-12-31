#include "testing/testing.hpp"

#include "drape_frontend/buildings/heights_pack.hpp"
#include "drape_frontend/buildings/outlines_pack.hpp"

#include "coding/reader.hpp"
#include "coding/varint.hpp"
#include "coding/writer.hpp"
#include "coding/zlib.hpp"

#include "geometry/mercator.hpp"

#include <cmath>
#include <cstdint>
#include <cstring>
#include <initializer_list>
#include <iterator>
#include <memory>
#include <string>
#include <utility>
#include <vector>

namespace outlines_pack_tests
{
using namespace df;
using Points = std::vector<m2::PointI>;

uint32_t constexpr kZoom = 15;
double constexpr kCell = 360.0 / (1u << kZoom);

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

/// A file with cells side by side, the first one at |x|. The layout is described in build_buildings_pack.py.
std::string PackCells(std::string const & magic, uint32_t x, uint32_t y, std::vector<std::string> const & raws)
{
  std::string file = magic;
  auto const add = [&file](std::initializer_list<size_t> values)
  {
    for (auto const v : values)
    {
      auto const value = static_cast<uint32_t>(v);
      file.append(reinterpret_cast<char const *>(&value), sizeof(value));
    }
  };
  add({1u, kZoom, raws.size()});
  std::string cells;
  for (size_t i = 0; i < raws.size(); ++i)
  {
    std::string cell;
    coding::ZLib::Deflate const deflate(coding::ZLib::Deflate::Format::ZLib,
                                        coding::ZLib::Deflate::Level::BestCompression);
    TEST(deflate(raws[i].data(), raws[i].size(), std::back_inserter(cell)), ());
    add({x + i, y, 16 + 16 * raws.size() + cells.size(), cell.size()});
    cells += cell;
  }
  return file + cells;
}

std::string MakeFile(uint32_t x, uint32_t y, std::vector<Points> const & outlines)
{
  std::string raw;
  MemWriter<std::string> writer(raw);
  m2::PointI first(0, 0);
  for (auto const & points : outlines)
  {
    WriteVarUint(writer, static_cast<uint32_t>(points.size()));
    m2::PointI previous = first;
    for (auto const & pt : points)
    {
      WriteVarInt(writer, pt.x - previous.x);
      WriteVarInt(writer, pt.y - previous.y);
      previous = pt;
    }
    first = points.front();
  }
  return PackCells("SCBL", x, y, {raw});
}

double GetArea(std::vector<m2::PointD> const & points, std::vector<uint32_t> const & triangles)
{
  double area = 0.0;
  for (size_t i = 0; i < triangles.size(); i += 3)
  {
    auto const & a = points[triangles[i]];
    double const cross = m2::CrossProduct(points[triangles[i + 1]] - a, points[triangles[i + 2]] - a);
    TEST_LESS_OR_EQUAL(cross, 1e-12, ("Clockwise", i));
    area -= cross * 0.5;
  }
  return area;
}

UNIT_TEST(OutlinesPack_Read)
{
  // Rabat. The second one goes the other way round, the third one reaches into the next cell.
  uint32_t constexpr kX = 15756, kY = 13065;
  Points const house = {{100, 200}, {140, 200}, {140, 240}, {100, 240}};
  Points const lShape = {{1000, 1000}, {1000, 1100}, {1050, 1100}, {1050, 1050}, {1100, 1050}, {1100, 1000}};
  Points const atTheSide = {{4080, 2000}, {4110, 2000}, {4110, 2030}, {4080, 2030}};
  auto const pack = OutlinesPack::Open(std::make_unique<StringReader>(MakeFile(kX, kY, {house, lShape, atTheSide})));
  TEST(pack != nullptr, ());

  m2::PointD const corner(-180.0 + kX * kCell, 180.0 - kY * kCell);
  auto const count = [&pack](m2::RectD const & rect)
  {
    size_t res = 0;
    pack->ForEach(rect, [&res](OutlinesPack::Outline const &) { ++res; });
    return res;
  };
  m2::RectD const cell(corner.x, corner.y - kCell, corner.x + kCell, corner.y);

  std::vector<OutlinesPack::Outline> outlines;
  pack->ForEach(cell, [&outlines](OutlinesPack::Outline const & o) { outlines.push_back(o); });
  TEST_EQUAL(outlines.size(), 3, ());
  double const unit = kCell / 4096.0;
  double const metres = unit * 111319.5 * std::cos(math::DegToRad(mercator::YToLat(corner.y)));
  double const areas[] = {1600.0, 7500.0, 900.0};
  for (size_t i = 0; i < 3; ++i)
  {
    TEST_ALMOST_EQUAL_ABS(outlines[i].m_areaM2 / (metres * metres), areas[i], areas[i] * 0.01, (i));
    // Whatever the direction in the file was, and nothing is filled twice or outside.
    auto const & points = outlines[i].m_points;
    double const area = GetArea(points, TriangulateOutline(points));
    TEST_ALMOST_EQUAL_ABS(area / (unit * unit), areas[i], 1e-3, (i));
  }
  m2::RectD box;
  for (auto const & pt : outlines[0].m_points)
    box.Add(pt);
  TEST_ALMOST_EQUAL_ABS(box.minX(), corner.x + 100 * unit, 1e-9, ());
  TEST_ALMOST_EQUAL_ABS(box.maxY(), corner.y - 200 * unit, 1e-9, ());

  // The four tiles of the next zoom level have each of them once.
  size_t sum = 0;
  for (int i = 0; i < 4; ++i)
  {
    m2::PointD const from = cell.LeftBottom() + m2::PointD(i % 2, i / 2) * (kCell / 2.0);
    sum += count(m2::RectD(from, from + m2::PointD(kCell / 2.0, kCell / 2.0)));
  }
  TEST_EQUAL(sum, 3, ());
  // Cut by the side of a tile: only where its centre is.
  double const middle = corner.x + 120 * unit;
  TEST_EQUAL(count({corner.x, corner.y - kCell / 10.0, middle, corner.y}), 0, ());
  TEST_EQUAL(count({middle, corner.y - kCell / 10.0, middle + kCell / 10.0, corner.y}), 1, ());
  // Nothing in the cells around and at the ends of the world.
  TEST_EQUAL(count(m2::RectD(cell.LeftTop(), cell.LeftTop() + m2::PointD(kCell, kCell))), 0, ());
  TEST_EQUAL(count({179.0, 179.0, 181.0, 181.0}), 0, ());
}

UNIT_TEST(OutlinesPack_BrokenFile)
{
  TEST(OutlinesPack::Open(nullptr) == nullptr, ());
  auto const file = MakeFile(1, 1, {{{0, 0}, {9, 0}, {9, 9}}});
  TEST(OutlinesPack::Open(std::make_unique<StringReader>(file)) != nullptr, ());
  TEST(OutlinesPack::Open(std::make_unique<StringReader>(file.substr(0, 10))) == nullptr, ());
  TEST(OutlinesPack::Open(std::make_unique<StringReader>(file.substr(0, 20))) == nullptr, ("No index"));
  TEST(OutlinesPack::Open(std::make_unique<StringReader>("SCTR" + file.substr(4))) == nullptr, ());
}

UNIT_TEST(OutlinesPack_Triangulate)
{
  // Clockwise: a comb, a point in the middle of a wall, all on one line.
  std::vector<m2::PointD> const comb = {{0, 0}, {0, 5}, {1, 5}, {1, 1}, {2, 1}, {2, 5}, {3, 5}, {3, 1}, {4, 1}, {4, 0}};
  TEST_EQUAL(TriangulateOutline(comb).size(), (comb.size() - 2) * 3, ());
  TEST_ALMOST_EQUAL_ABS(GetArea(comb, TriangulateOutline(comb)), 12.0, 1e-9, ());
  std::vector<m2::PointD> const wall = {{0, 0}, {0, 1}, {0, 2}, {2, 2}, {2, 0}};
  TEST_ALMOST_EQUAL_ABS(GetArea(wall, TriangulateOutline(wall)), 4.0, 1e-9, ());
  TEST_EQUAL(TriangulateOutline({{0, 0}, {1, 0}, {2, 0}, {3, 0}}).size(), 6, ());
  TEST(TriangulateOutline({{0, 0}, {1, 0}}).empty(), ());
}

UNIT_TEST(OutlinesPack_DefaultStoreys)
{
  size_t three = 0;
  for (uint32_t hash = 0; hash < 1000; ++hash)
  {
    int const storeys = GetDefaultStoreys(100.0, hash);
    TEST(storeys == 2 || storeys == 3, (storeys));
    three += storeys == 3;
    TEST_EQUAL(GetDefaultStoreys(20.0, hash), 1, ());
  }
  TEST(three > 400 && three < 600, (three));
}

struct Estimate
{
  int m_x, m_y, m_halfX, m_halfY, m_storeys;
};

/// The layout is described in build_heights_pack.py.
std::string MakeHeightsCell(std::vector<Estimate> const & buildings)
{
  int constexpr kSquares = 32, kSide = 4096 / kSquares;
  std::string raw;
  MemWriter<std::string> writer(raw);
  for (int square = 0; square < kSquares * kSquares; ++square)
  {
    std::string inside;
    for (auto const & b : buildings)
      if (b.m_y / kSide * kSquares + b.m_x / kSide == square)
        for (int const value : {b.m_x % kSide, b.m_y % kSide, b.m_halfX / 2, b.m_halfY / 2, b.m_storeys})
          inside += static_cast<char>(value);
    WriteVarUint(writer, static_cast<uint32_t>(inside.size() / 5));
    writer.Write(inside.data(), inside.size());
  }
  return raw;
}

UNIT_TEST(HeightsPack_GetStoreys)
{
  // Rabat, a unit is about 0.25 m.
  uint32_t constexpr kX = 15756, kY = 13065;
  std::vector<Estimate> left = {
      // A house and another one 20 m from it.
      {1000, 1000, 20, 20, 3},
      {1080, 1000, 20, 20, 7},
      // Four of a big building and its neighbour.
      {2000, 2000, 40, 40, 4},
      {2100, 2000, 40, 40, 5},
      {2000, 2100, 40, 40, 5},
      {2100, 2100, 40, 40, 5},
      {2250, 2250, 40, 40, 1},
      // A long one, and one inside another.
      {3000, 1000, 200, 60, 2},
      {3100, 1000, 60, 60, 8},
      // At the side of the cell.
      {4094, 3000, 20, 20, 6},
  };
  // More of them in a square than a byte of a varint can tell.
  for (int i = 0; i < 200; ++i)
    left.push_back({3200 + i % 100, 3600 + i / 100, 2, 2, 9});
  std::vector<Estimate> const right = {{3, 3000, 20, 20, 4}, {10, 1500, 20, 20, 5}};
  auto const pack = HeightsPack::Open(
      std::make_unique<StringReader>(PackCells("SCBH", kX, kY, {MakeHeightsCell(left), MakeHeightsCell(right)})));
  TEST(pack != nullptr, ());

  auto const getStoreys = [&pack](double x, double y, double size)
  {
    double const unit = kCell / 4096.0;
    m2::PointD const center(-180.0 + kX * kCell + x * unit, 180.0 - kY * kCell - y * unit);
    m2::PointD const half(size * unit / 2.0, size * unit / 2.0);
    return pack->GetStoreys({center - half, center + half}).value_or(0);
  };
  TEST_EQUAL(getStoreys(1000, 1000, 40), 3, ());
  TEST_EQUAL(getStoreys(1010, 990, 40), 3, ("The outline is a bit different"));
  TEST_EQUAL(getStoreys(1080, 1000, 40), 7, ());
  TEST_EQUAL(getStoreys(1040, 1000, 20), 0, ("Between the two"));
  // The mean of 4, 5, 5 and 5, without the one at its corner.
  TEST_EQUAL(getStoreys(2050, 2050, 420), 5, ());
  TEST_EQUAL(getStoreys(2850, 950, 40), 2, ("A part of a bigger one"));
  TEST_EQUAL(getStoreys(3000, 850, 40), 0, ("It is not that high on the map"));
  TEST_EQUAL(getStoreys(3140, 1000, 40), 8, ("In both, the smaller one counts"));
  TEST_EQUAL(getStoreys(3250, 3600, 40), 9, ());
  TEST_EQUAL(getStoreys(4098, 3000, 40), 5, ("The mean of 6 and 4, of both cells"));
  TEST_EQUAL(getStoreys(4106, 1500, 40), 5, ());
  TEST_EQUAL(getStoreys(4090, 1500, 40), 5, ("From the cell before"));
  TEST_EQUAL(getStoreys(-20, 100, 40), 0, ("The cell is not in the file"));
  TEST_EQUAL(getStoreys(100, 100, 40), 0, ());
  // At the ends of the world.
  TEST(!pack->GetStoreys({179.999, 179.999, 180.001, 180.001}), ());

  TEST(HeightsPack::Open(nullptr) == nullptr, ());
  TEST(HeightsPack::Open(std::make_unique<StringReader>(MakeFile(1, 1, {}))) == nullptr, ("Outlines, not heights"));
}
}  // namespace outlines_pack_tests
