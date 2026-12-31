#include "testing/testing.hpp"

#include "drape_frontend/drape_frontend_tests/visual_params_fixture.hpp"
#include "drape_frontend/frontend_renderer.hpp"
#include "drape_frontend/navigator.hpp"
#include "drape_frontend/screen_operations.hpp"
#include "drape_frontend/terrain/terrain_pack.hpp"
#include "drape_frontend/terrain/terrain_patch.hpp"
#include "drape_frontend/terrain/terrain_renderer.hpp"
#include "drape_frontend/visual_params.hpp"

#include "drape_frontend/terrain/terrain_structures.hpp"
#include "indexer/scales.hpp"

#include "coding/reader.hpp"
#include "coding/zlib.hpp"

#include "geometry/mercator.hpp"
#include "geometry/screenbase.hpp"

#include "base/logging.hpp"
#include "base/math.hpp"
#include "base/timer.hpp"

#include <algorithm>
#include <cmath>
#include <cstring>
#include <functional>
#include <iterator>
#include <memory>
#include <optional>
#include <string>
#include <vector>

namespace terrain_tests
{
using namespace df;

uint32_t constexpr kTile = TerrainPack::kTileSide;
float constexpr kMetresInUnit = 2.0f;

template <typename T>
void Put(std::string & out, T value)
{
  out.append(reinterpret_cast<char const *>(&value), sizeof(value));
}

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
  std::string const m_data;
};

struct TestTile
{
  uint32_t m_x;
  uint32_t m_y;
  // Metres by the sample of the tile, nullptr for the sea.
  std::function<double(uint32_t, uint32_t)> m_height;
};

struct TestLevel
{
  uint32_t m_zoom;
  std::vector<TestTile> m_tiles;  // Sorted by (y, x).
};

// Writes what tools/python/terrain/build_terrain_pack.py writes.
std::unique_ptr<TerrainPack> MakePack(std::vector<TestLevel> const & levels)
{
  std::vector<std::vector<std::string>> packed(levels.size());
  size_t headerSize = 4 + 4 + 4 + 4 + 4;
  for (size_t l = 0; l < levels.size(); ++l)
  {
    headerSize += 8 + levels[l].m_tiles.size() * 20;
    for (auto const & tile : levels[l].m_tiles)
    {
      std::string data;
      if (tile.m_height)
      {
        std::vector<int16_t> units(kTile * kTile);
        for (uint32_t y = 0; y < kTile; ++y)
          for (uint32_t x = 0; x < kTile; ++x)
            units[y * kTile + x] = static_cast<int16_t>(std::lround(tile.m_height(x, y) / kMetresInUnit));
        std::string bytes(2 * kTile * kTile, '\0');
        for (uint32_t y = 0; y < kTile; ++y)
        {
          for (uint32_t x = 0; x < kTile; ++x)
          {
            uint32_t const i = y * kTile + x;
            int32_t predicted = 0;
            if (x > 0 && y > 0)
              predicted = units[i - 1] + units[i - kTile] - units[i - kTile - 1];
            else if (x > 0)
              predicted = units[i - 1];
            else if (y > 0)
              predicted = units[i - kTile];
            int32_t const residual = units[i] - predicted;
            auto const zigzag = static_cast<uint32_t>((residual << 1) ^ (residual >> 31));
            bytes[i] = static_cast<char>(zigzag & 0xFF);
            bytes[kTile * kTile + i] = static_cast<char>((zigzag >> 8) & 0xFF);
          }
        }
        coding::ZLib::Deflate const deflate(coding::ZLib::Deflate::Format::ZLib,
                                            coding::ZLib::Deflate::Level::BestCompression);
        TEST(deflate(bytes.data(), bytes.size(), std::back_inserter(data)), ());
      }
      packed[l].push_back(std::move(data));
    }
  }

  std::string file = "SCTR";
  Put<uint32_t>(file, 1);
  Put<float>(file, kMetresInUnit);
  Put<uint32_t>(file, kTile);
  Put<uint32_t>(file, static_cast<uint32_t>(levels.size()));
  uint64_t offset = headerSize;
  for (size_t l = 0; l < levels.size(); ++l)
  {
    Put<uint32_t>(file, levels[l].m_zoom);
    Put<uint32_t>(file, static_cast<uint32_t>(levels[l].m_tiles.size()));
    for (size_t t = 0; t < levels[l].m_tiles.size(); ++t)
    {
      Put<uint32_t>(file, levels[l].m_tiles[t].m_x);
      Put<uint32_t>(file, levels[l].m_tiles[t].m_y);
      Put<uint64_t>(file, offset);
      Put<uint32_t>(file, static_cast<uint32_t>(packed[l][t].size()));
      offset += packed[l][t].size();
    }
  }
  TEST_EQUAL(file.size(), headerSize, ());
  for (auto const & level : packed)
    for (auto const & data : level)
      file += data;

  return TerrainPack::Open(std::make_unique<StringReader>(std::move(file)));
}

// Tiles of a block, all of the same heights. A level is taken in full only where a tile has all its neighbours.
std::vector<TestTile> Block(uint32_t x0, uint32_t x1, uint32_t y0, uint32_t y1,
                            std::function<double(uint32_t, uint32_t)> const & height)
{
  std::vector<TestTile> tiles;
  for (uint32_t y = y0; y <= y1; ++y)
    for (uint32_t x = x0; x <= x1; ++x)
      tiles.push_back({x, y, height});
  return tiles;
}

// The mercator point of the sample of a tile.
m2::PointD SamplePoint(uint32_t zoom, uint32_t tileX, uint32_t tileY, double x, double y)
{
  double const tiles = 1u << zoom;
  double const size = mercator::Bounds::kRangeX / tiles;
  return {mercator::Bounds::kMinX + (tileX + (x + 0.5) / kTile) * size,
          mercator::Bounds::kMaxY - (tileY + (y + 0.5) / kTile) * size};
}

UNIT_TEST(TerrainPack_RejectsOtherFiles)
{
  std::string const other = "Not a pack of heights at all, but long enough";
  TEST(TerrainPack::Open(std::make_unique<StringReader>(other)) == nullptr, ());
  std::string const empty;
  TEST(TerrainPack::Open(std::make_unique<StringReader>(empty)) == nullptr, ());
}

UNIT_TEST(TerrainPack_DecodesAndInterpolates)
{
  // A slope with a step in it: the predictor has to survive both.
  auto const height = [](uint32_t x, uint32_t y) { return 10.0 * x - 4.0 * y + (x > 100 ? 600.0 : 0.0); };
  auto pack = MakePack({{3, Block(3, 5, 2, 4, height)}});
  TEST(pack != nullptr, ());
  TEST_EQUAL(pack->GetLevelsCount(), 1, ());

  TEST_ALMOST_EQUAL_ABS(pack->GetHeight(SamplePoint(3, 4, 3, 10, 20)), height(10, 20), 1e-3, ());
  TEST_ALMOST_EQUAL_ABS(pack->GetHeight(SamplePoint(3, 4, 3, 200, 255)), height(200, 255), 1e-3, ());
  TEST_ALMOST_EQUAL_ABS(pack->GetHeight(SamplePoint(3, 4, 3, 10.5, 20.5)), 0.5 * (height(10, 20) + height(11, 21)),
                        1e-3, ());
  // Nothing is known outside: the sea.
  TEST_ALMOST_EQUAL_ABS(pack->GetHeight(SamplePoint(3, 1, 1, 10, 20)), 0.0, 1e-3, ());
}

UNIT_TEST(TerrainPack_SeaTileAndCoarserLevel)
{
  auto const fine = [](uint32_t, uint32_t) { return 1000.0; };
  auto const coarse = [](uint32_t, uint32_t) { return 200.0; };
  // Zoom 3 has three rows of land with a tile of sea in them. Zoom 2 covers them and more.
  auto tiles = Block(2, 6, 3, 5, fine);
  tiles[5 + 3].m_height = nullptr;  // (5, 4)
  auto pack = MakePack({{3, tiles}, {2, Block(0, 3, 0, 3, coarse)}});
  TEST(pack != nullptr, ());
  TEST_EQUAL(pack->GetLevelsCount(), 2, ());

  TEST_ALMOST_EQUAL_ABS(pack->GetHeight(SamplePoint(3, 3, 4, 128, 128)), 1000.0, 1e-3, ());
  // The sea tile is known to be the sea, the coarser level is not asked.
  TEST_ALMOST_EQUAL_ABS(pack->GetHeight(SamplePoint(3, 5, 4, 128, 128)), 0.0, 1e-3, ());
  // No tile on the fine level: the coarser one.
  TEST_ALMOST_EQUAL_ABS(pack->GetHeight(SamplePoint(3, 3, 2, 128, 128)), 200.0, 1e-3, ());

  // From the fine tiles to the coarser level there is no jump.
  double previous = pack->GetHeight(SamplePoint(3, 3, 4, 128, 128));
  for (double y = 127.0; y >= -384.0; y -= 1.0)
  {
    double const h = pack->GetHeight(SamplePoint(3, 3, 4, 128, y));
    TEST_LESS(std::fabs(h - previous), 30.0, (y, h, previous));
    TEST(h <= 1000.0 + 1e-3 && h >= 200.0 - 1e-3, (y, h));
    previous = h;
  }
  TEST_ALMOST_EQUAL_ABS(previous, 200.0, 1e-3, ());
}

UNIT_TEST(TerrainPack_SampleAveragesCells)
{
  auto const height = [](uint32_t x, uint32_t) { return x % 2 == 0 ? 0.0 : 100.0; };
  auto pack = MakePack({{3, Block(3, 5, 2, 4, height)}});
  TEST(pack != nullptr, ());

  // Cells of four samples: the stripes are gone.
  double const sample = mercator::Bounds::kRangeX / 8 / kTile;
  m2::PointD const corner = SamplePoint(3, 4, 3, 63.5, 191.5);
  std::vector<float> heights;
  pack->Sample(corner, 4.0 * sample, 16, heights);
  TEST_EQUAL(heights.size(), 256, ());
  for (float h : heights)
    TEST_ALMOST_EQUAL_ABS(h, 50.0f, 1.0f, ());

  // Cells of a quarter of a sample: a smooth ramp between the stripes.
  pack->Sample(SamplePoint(3, 4, 3, 64.0, 100.0), 0.25 * sample, 4, heights);
  TEST_ALMOST_EQUAL_ABS(heights[0], 12.5f, 0.1f, ());
  TEST_ALMOST_EQUAL_ABS(heights[3], 87.5f, 0.1f, ());
}

std::vector<float> MakeHeights(std::function<double(uint32_t, uint32_t)> const & fn)
{
  std::vector<float> heights(TerrainPatch::kSide * TerrainPatch::kSide);
  for (uint32_t y = 0; y < TerrainPatch::kSide; ++y)
    for (uint32_t x = 0; x < TerrainPatch::kSide; ++x)
      heights[y * TerrainPatch::kSide + x] = static_cast<float>(fn(x, y));
  return heights;
}

UNIT_TEST(TerrainPatch_GroundHeights)
{
  m2::PointD const origin(10.0, 20.0);
  double const texel = 0.001;
  TerrainPatch const patch(origin, texel, MakeHeights([](uint32_t x, uint32_t y) { return 3.0 * x + y - 100.0; }), {});
  TEST(!patch.HasStructures(), ());

  auto const at = [&](double x, double y) { return origin + m2::PointD(x + 0.5, y + 0.5) * texel; };
  TEST_ALMOST_EQUAL_ABS(patch.GetHeight(at(7, 9), m2::HeightField::kGround), 3.0 * 7 + 9 - 100.0, 0.26, ());
  TEST_ALMOST_EQUAL_ABS(patch.GetHeight(at(7.5, 9.5), m2::HeightField::kGround), 3.0 * 7.5 + 9.5 - 100.0, 0.26, ());
  // The edge goes on outside.
  TEST_ALMOST_EQUAL_ABS(patch.GetHeight(at(-50, 9), m2::HeightField::kGround), 9 - 100.0, 0.26, ());
  TEST_ALMOST_EQUAL_ABS(patch.GetHeight(at(1000, 600), m2::HeightField::kGround), 3.0 * 511 + 511 - 100.0, 0.26, ());
  // A direction changes nothing without structures.
  TEST_ALMOST_EQUAL_ABS(patch.GetHeight(at(7, 9), 1.0), 3.0 * 7 + 9 - 100.0, 0.26, ());

  // Out of the range of the texel: clamped, not wrapped.
  TerrainPatch const high({}, texel, MakeHeights([](uint32_t, uint32_t) { return 9000.0; }), {});
  TEST_GREATER(high.GetHeight({0.1, 0.1}, m2::HeightField::kGround), 7000.0, ());
  TerrainPatch const deep({}, texel, MakeHeights([](uint32_t, uint32_t) { return -900.0; }), {});
  TEST_ALMOST_EQUAL_ABS(deep.GetHeight({0.1, 0.1}, m2::HeightField::kGround), TerrainPatch::kMinHeight, 1e-6, ());
}

UNIT_TEST(TerrainPatch_FarPartOnlyWhereItIsSeen)
{
  ScreenBase world;
  world.OnSize(0, 0, 1080, 1920);
  world.SetFromParams({0.0, 0.0}, 0.0, 360.0 / 1080.0);
  TEST(!TerrainPatch::HasFarPart(TerrainRenderer::CalculatePatch(world).m_texelSize), ());

  size_t seen = 0;
  for (auto const & size : {m2::PointI(1080, 1920), m2::PointI(1440, 3200), m2::PointI(1920, 720)})
  {
    for (double const azimuth : {0.0, 0.8})
    {
      for (double scale = 1e-6; scale < 0.1; scale *= 1.1)
      {
        ScreenBase screen;
        screen.OnSize(0, 0, size.x, size.y);
        screen.SetFromParams({-3.7, 39.9}, azimuth, scale);
        double const tilt = ScreenBase::CalculateManualTiltLimit(scale);
        if (tilt <= 0.0)
          continue;
        screen.ApplyPerspective(tilt, tilt, math::pi / 3.0);
        auto const request = TerrainRenderer::CalculatePatch(screen);
        double const side = request.m_texelSize * TerrainPatch::kSide;
        m2::RectD const rect(request.m_origin, request.m_origin + m2::PointD(side, side));
        auto const ground = screen.GetVisibleGround();
        if (std::all_of(ground.begin(), ground.end(),
                        [&rect](m2::PointD const & pt) { return rect.IsPointInside(pt); }))
          continue;
        ++seen;
        TEST(TerrainPatch::HasFarPart(request.m_texelSize), (size, azimuth, scale, request.m_texelSize));
      }
    }
  }
  TEST_GREATER(seen, 0, ());
}

UNIT_TEST(TerrainPack_ManyWorldsSideBySide)
{
  // As the far part of a wide view: beyond the poles there is the sea level.
  auto pack = MakePack({{2, Block(0, 3, 0, 3, [](uint32_t, uint32_t) { return 500.0; })}});
  std::vector<float> heights;
  uint32_t constexpr kCells = 64;
  double constexpr kStep = 64.0;
  pack->Sample({-0.5 * kCells * kStep, -0.5 * kCells * kStep}, kStep, kCells, heights);
  TEST_EQUAL(heights.size(), kCells * kCells, ());
  for (uint32_t i = 0; i < kCells; ++i)
  {
    TEST_EQUAL(heights[i], 0.0f, (i));
    TEST_EQUAL(heights[(kCells - 1) * kCells + i], 0.0f, (i));
    // Every world has its land.
    TEST_GREATER(heights[kCells / 2 * kCells + i], 100.0f, (i));
  }
}

UNIT_TEST(TerrainPatch_FarPartAround)
{
  // A slope of the fine square, which the coarse one around it knows as a plateau of another height.
  double constexpr kTexel = 1.0e-4;
  uint32_t constexpr kSide = TerrainPatch::kSide;
  m2::PointD const origin(2.0, 45.0);
  std::vector<float> heights(kSide * kSide);
  for (uint32_t y = 0; y < kSide; ++y)
    for (uint32_t x = 0; x < kSide; ++x)
      heights[y * kSide + x] = 100.0f + x;
  m2::PointD const farOrigin = TerrainPatch::GetFarOrigin(origin, kTexel);
  double const farTexel = kTexel * TerrainPatch::kFarTexels;
  // The same center.
  TEST(m2::PointD(origin.x + 0.5 * kSide * kTexel, origin.y + 0.5 * kSide * kTexel)
           .EqualDxDy({farOrigin.x + 0.5 * kSide * farTexel, farOrigin.y + 0.5 * kSide * farTexel}, 1e-12),
       ());
  auto const farPart = std::make_shared<TerrainPatch>(farOrigin, farTexel, std::vector<float>(kSide * kSide, 900.0f),
                                                      std::vector<TerrainStructure>());
  TerrainPatch const patch(origin, kTexel, heights, {}, farPart);
  TerrainPatch const alone(origin, kTexel, heights, {});

  auto const at = [&](double x, double y) { return origin + m2::PointD(x + 0.5, y + 0.5) * kTexel; };
  double constexpr kGround = m2::HeightField::kGround;
  // Deep inside: the fine heights, as without the far part.
  TEST_ALMOST_EQUAL_ABS(patch.GetHeight(at(200.25, 256.0), kGround), 300.25, 0.26, ());
  TEST_EQUAL(patch.GetHeight(at(200.25, 256.0), kGround), alone.GetHeight(at(200.25, 256.0), kGround), ());
  // Outside: the coarse ones, to the end of the far part and beyond it.
  TEST_ALMOST_EQUAL_ABS(patch.GetHeight(at(-1.0, 256.0), kGround), 900.0, 1e-6, ());
  TEST_ALMOST_EQUAL_ABS(patch.GetHeight(at(3000.0, -2000.0), kGround), 900.0, 1e-6, ());
  TEST_ALMOST_EQUAL_ABS(patch.GetHeight(at(1.0e5, 256.0), kGround), 900.0, 1e-6, ());
  // At the edge one goes over into the other without a step.
  double previous = patch.GetHeight(at(-1.0, 256.0), kGround);
  for (double x = -0.5; x <= TerrainPatch::kBlendTexels + 1.0; x += 0.5)
  {
    double const height = patch.GetHeight(at(x, 256.0), kGround);
    TEST_LESS(std::fabs(height - previous), 30.0, (x));
    previous = height;
  }
  TEST_ALMOST_EQUAL_ABS(previous, 100.0 + TerrainPatch::kBlendTexels + 1.0, 0.26, ());

  // For the shaders: the fine texels, then the coarse ones. Without a far part, the heights of the edge go on.
  auto const texels = patch.GetAllTexels();
  TEST_EQUAL(texels.size(), 2 * kSide * kSide, ());
  TEST_EQUAL(texels[0], patch.GetTexels()[0], ());
  TEST_EQUAL(texels[kSide * kSide + 7], farPart->GetTexels()[7], ());
  auto const aloneTexels = alone.GetAllTexels();
  TEST_EQUAL(aloneTexels.size(), 2 * kSide * kSide, ());
  // The first coarse texel of a row is left of the fine square, the last one is right of it.
  uint32_t constexpr kMask = (1u << TerrainPatch::kHeightBits) - 1;
  auto const metres = [&](uint32_t texel)
  { return (texel & kMask) * TerrainPatch::kMetresInUnit + TerrainPatch::kMinHeight; };
  TEST_ALMOST_EQUAL_ABS(metres(aloneTexels[kSide * kSide + 256 * kSide]), 100.0, 0.26, ());
  TEST_ALMOST_EQUAL_ABS(metres(aloneTexels[kSide * kSide + 256 * kSide + kSide - 1]), 100.0 + kSide - 1, 0.26, ());
}

UNIT_TEST(TerrainPatch_TunnelGoesStraight)
{
  double const texel = 0.001;
  // A ridge across x, a tunnel under it along x from 100 m to 140 m.
  auto const ground = [](uint32_t x, uint32_t)
  { return 100.0 + 800.0 * std::max(0.0, 1.0 - std::fabs(x - 256.0) / 100.0); };
  TerrainStructure tunnel;
  tunnel.m_points = {m2::PointD(150.5, 200.5) * texel, m2::PointD(350.5, 200.5) * texel};
  tunnel.m_heights = {100.0f, 140.0f};
  tunnel.m_isTunnel = true;
  TerrainPatch const patch({}, texel, MakeHeights(ground), {tunnel});
  TEST(patch.HasStructures(), ());

  auto const at = [&](double x, double y) { return m2::PointD(x + 0.5, y + 0.5) * texel; };
  TEST(patch.IsInTunnel(at(250, 200), 0.0), ());
  TEST(patch.IsInTunnel(at(250, 200), math::pi), ());
  TEST(!patch.IsInTunnel(at(250, 200), math::pi2), ());
  TEST(!patch.IsInTunnel(at(250, 210), 0.0), ());
  TEST(!patch.IsInTunnel(at(400, 200), 0.0), ());
  TEST(!patch.IsInTunnel(at(-5, 200), 0.0), ());
  // Along the tunnel, both ways: its own heights.
  TEST_ALMOST_EQUAL_ABS(patch.GetHeight(at(250, 200), 0.0), 120.0, 0.3, ());
  TEST_ALMOST_EQUAL_ABS(patch.GetHeight(at(250, 200), math::pi), 120.0, 0.3, ());
  TEST_ALMOST_EQUAL_ABS(patch.GetHeight(at(300, 200.4), 0.3), 130.0, 0.3, ());
  // The ground and what crosses the tunnel stay on the mountain.
  TEST_ALMOST_EQUAL_ABS(patch.GetHeight(at(250, 200), m2::HeightField::kGround), ground(250, 0), 0.3, ());
  TEST_ALMOST_EQUAL_ABS(patch.GetHeight(at(250, 200), math::pi2), ground(250, 0), 0.3, ());
  TEST_ALMOST_EQUAL_ABS(patch.GetHeight(at(250, 200), 1.0), ground(250, 0), 0.3, ());
  // Away from the tunnel nothing goes along it.
  TEST_ALMOST_EQUAL_ABS(patch.GetHeight(at(250, 204), 0.0), ground(250, 0), 0.3, ());
  TEST_ALMOST_EQUAL_ABS(patch.GetHeight(at(100, 200), 0.0), ground(100, 0), 0.3, ());
}

UNIT_TEST(TerrainPatch_ShadeOfFlatGroundAndSlopes)
{
  double const texel = 0.001;
  TerrainPatch const flat({}, texel, MakeHeights([](uint32_t, uint32_t) { return 300.0; }), {});
  for (uint8_t shade : flat.GetShade())
    TEST_EQUAL(shade, TerrainPatch::kFlatShade, ());

  // A ridge from south to north: its western side faces the light.
  TerrainPatch const ridge({}, texel,
                           MakeHeights([](uint32_t x, uint32_t) { return 2000.0 - 20.0 * std::fabs(x - 256.0); }), {});
  auto const & shade = ridge.GetShade();
  TEST_GREATER(shade[100 * TerrainPatch::kSide + 100], TerrainPatch::kFlatShade, ());
  TEST_LESS(shade[100 * TerrainPatch::kSide + 400], TerrainPatch::kFlatShade, ());
}

class TestHeights : public m2::HeightField
{
public:
  explicit TestHeights(std::function<double(m2::PointD const &)> fn) : m_fn(std::move(fn)) {}
  double GetHeight(m2::PointD const & pt, double direction) const override
  {
    return direction >= 0.0 ? m_roadHeight : m_fn(pt);
  }

  double m_roadHeight = 0.0;

private:
  std::function<double(m2::PointD const &)> m_fn;
};

ScreenBase MakeScreen(double scale, double angle)
{
  ScreenBase screen;
  screen.OnSize(0, 0, 1080, 1920);
  screen.SetFromParams(m2::PointD(2.0, 45.0), 0.3, scale);
  screen.ApplyPerspective(angle, angle, math::pi / 3.0);
  return screen;
}

UNIT_TEST(ScreenBase_FlatMapIgnoresHeights)
{
  ScreenBase screen;
  screen.OnSize(0, 0, 1080, 1920);
  screen.SetFromParams(m2::PointD(2.0, 45.0), 0.3, 1e-5);
  screen.SetHeights(std::make_shared<TestHeights>([](m2::PointD const &) { return 500.0; }), 1.0);
  TEST_EQUAL(screen.GetHeightToZ(), 0.0, ());
  TEST_EQUAL(screen.GetGroundZ({2.0, 45.0}), 0.0, ());
  m2::PointD const pt(300.0, 700.0);
  TEST(screen.P3dtoG(pt).EqualDxDy(screen.PtoG(pt), 1e-12), ());
}

UNIT_TEST(ScreenBase_AnchorStaysInThePlane)
{
  // A slope to the north.
  auto const heights =
      std::make_shared<TestHeights>([](m2::PointD const & pt) { return 400.0 + 20000.0 * (pt.y - 45.0); });
  for (double const scale : {2e-6, 1e-5, 1e-4})
  {
    ScreenBase const flat = MakeScreen(scale, 0.9);
    ScreenBase screen = flat;
    screen.SetHeights(heights, 1.0);
    TEST_GREATER(screen.GetHeightToZ(), 0.0, ());

    // The center of the viewport is the anchor: the same on the ground as in the plane.
    m2::PointD const center = screen.PixelRectIn3d().Center();
    m2::PointD const centerG = flat.PtoG(flat.P3dtoP(center));
    TEST_ALMOST_EQUAL_ABS(screen.GetRefHeight(), 400.0 + 20000.0 * (centerG.y - 45.0), 1e-6, ());
    TEST_ALMOST_EQUAL_ABS(screen.GetGroundZ(centerG), 0.0, 1e-9, ());
    TEST(screen.PtoP3d(screen.GtoP(centerG)).EqualDxDy(center, 1e-3), (scale));
    TEST(screen.P3dtoG(center).EqualDxDy(centerG, scale * 1e-3), (scale));

    // The higher ground is seen higher on the screen, the lower one lower.
    m2::PointD const up = centerG + flat.PtoG(flat.P3dtoP(center - m2::PointD(0.0, 300.0))) - centerG;
    TEST_LESS(screen.GetGroundZ(up), 0.0, ());
    TEST_LESS(screen.PtoP3d(screen.GtoP(up)).y, flat.PtoP3d(flat.GtoP(up)).y, (scale));
  }
}

UNIT_TEST(ScreenBase_GroundRoundTrip)
{
  auto const heights = std::make_shared<TestHeights>([](m2::PointD const & pt)
  { return 300.0 + 20.0 * std::sin(pt.x * 1000.0) * std::cos(pt.y * 700.0); });
  for (double const scale : {2e-6, 2e-5})
  {
    ScreenBase screen = MakeScreen(scale, 0.9);
    screen.SetHeights(heights, 1.0);
    m2::RectD const viewport = screen.PixelRectIn3d();
    for (double x = 0.1; x < 1.0; x += 0.2)
    {
      for (double y = 0.2; y < 1.0; y += 0.2)
      {
        m2::PointD const pt(viewport.SizeX() * x, viewport.SizeY() * y);
        m2::PointD const g = screen.P3dtoG(pt);
        TEST(screen.PtoP3d(screen.GtoP(g)).EqualDxDy(pt, 1.5), (scale, pt, screen.PtoP3d(screen.GtoP(g))));
      }
    }
  }
}

UNIT_TEST(ScreenBase_RoadAnchorAndRiseLimit)
{
  auto const heights = std::make_shared<TestHeights>([](m2::PointD const &) { return 3000.0; });
  heights->m_roadHeight = 100.0;
  ScreenBase screen = MakeScreen(2e-6, 0.9);
  screen.SetHeights(heights, 1.0);
  TEST_ALMOST_EQUAL_ABS(screen.GetRefHeight(), 3000.0, 1e-9, ());

  // In a tunnel the anchor is as low as the road, and the mountain over it doesn't reach the camera.
  screen.SetHeightAnchor(m2::PointD(540.0, 1500.0), true /* isOnRoad */);
  TEST_ALMOST_EQUAL_ABS(screen.GetRefHeight(), 100.0, 1e-9, ());
  TEST_ALMOST_EQUAL_ABS(screen.GetGroundZ({2.0, 45.0}), -ScreenBase::kMaxGroundRise, 1e-9, ());
  TEST_ALMOST_EQUAL_ABS(screen.GetGroundZ({2.0, 45.0}, 0.5), 0.0, 1e-9, ());

  // More exaggeration on the zoomed out map, none close to the ground.
  TEST_ALMOST_EQUAL_ABS(ScreenBase::CalculateHeightExaggeration(1e-7), 1.0, 1e-9, ());
  TEST_GREATER(ScreenBase::CalculateHeightExaggeration(1e-3), ScreenBase::CalculateHeightExaggeration(1e-4), ());
}
}  // namespace terrain_tests

namespace terrain_structures_tests
{
using namespace df;

double constexpr kDrawnLevel = kLevelHeight * kLevelScale;

UNIT_TEST(TerrainStructures_TunnelOfSeveralLines)
{
  // A ridge between x = 0 and x = 10: the ground is 100 at the west portal, 160 at the east one, 900 inside.
  auto const ground = [](m2::PointD const & pt)
  {
    if (pt.x <= 0.0)
      return 100.0;
    if (pt.x >= 10.0)
      return 160.0;
    return 900.0;
  };

  // Three lines of one tunnel, the middle one against the others, and a bridge that starts at its east portal.
  std::vector<StructureLine> const lines = {
      {{{0.0, 0.0}, {2.0, 0.0}, {4.0, 0.0}}, true},
      {{{7.0, 0.0}, {4.0, 0.0}}, true},
      {{{7.0, 0.0}, {10.0, 0.0}}, true},
      {{{10.0, 0.0}, {20.0, 0.0}}, false},
  };
  auto const structures = BuildTerrainStructures(lines, ground);
  TEST_EQUAL(structures.size(), 4, ());

  size_t checked = 0;
  for (auto const & s : structures)
  {
    TEST_EQUAL(s.m_points.size(), s.m_heights.size(), ());
    for (size_t i = 0; i < s.m_points.size(); ++i)
    {
      double const x = s.m_points[i].x;
      // The tunnel climbs straight from portal to portal, the bridge is level between its ends.
      double const expected =
          x <= 10.0 && s.m_points.back().x <= 10.0 && s.m_points.front().x <= 10.0 ? 100.0 + 6.0 * x : 160.0;
      TEST_ALMOST_EQUAL_ABS(static_cast<double>(s.m_heights[i]), expected, 1e-3, (x));
      ++checked;
    }
  }
  TEST_EQUAL(checked, 9, ());
}

UNIT_TEST(TerrainStructures_ForkAndUnseenEnd)
{
  auto const ground = [](m2::PointD const & pt) { return pt.x <= 0.0 ? 50.0 : 700.0; };

  // A tunnel that forks inside the mountain: nothing is known beyond the fork but the portal.
  std::vector<StructureLine> const lines = {
      {{{0.0, 0.0}, {5.0, 0.0}}, true},
      {{{5.0, 0.0}, {9.0, 1.0}}, true},
      {{{5.0, 0.0}, {9.0, -1.0}}, true},
  };
  auto const structures = BuildTerrainStructures(lines, ground);
  TEST_EQUAL(structures.size(), 3, ());
  for (auto const & s : structures)
  {
    if (s.m_points.front().x == 0.0)
    {
      // From the portal to the fork: level, not up to the mountain.
      for (float h : s.m_heights)
        TEST_ALMOST_EQUAL_ABS(h, 50.0f, 1e-3f, ());
    }
  }

  // Degenerate lines are skipped, not crashed on.
  TEST(BuildTerrainStructures({{{}, true}, {{{1.0, 1.0}}, false}}, ground).empty(), ());
}

// Metres in the mercator axes, at the equator.
double constexpr kMetre = mercator::Bounds::kDegreesInMeter;

StructureLine MakeLine(std::vector<m2::PointD> const & metres, char kind, int8_t layer = 0)
{
  StructureLine line;
  for (auto const & pt : metres)
    line.m_points.push_back(pt * kMetre);
  line.m_isTunnel = kind == 't';
  line.m_isOnGround = kind == 'g';
  line.m_layer = layer;
  return line;
}

/// The height at a place in metres of the structure that goes along x or y, none when nothing is moved there.
std::optional<double> GetHeightAt(std::vector<TerrainStructure> const & structures, m2::PointD const & metres,
                                  bool isAlongX)
{
  m2::PointD const pt = metres * kMetre;
  for (auto const & s : structures)
  {
    for (size_t i = 0; !s.m_isGround && i + 1 < s.m_points.size(); ++i)
    {
      m2::PointD const d = s.m_points[i + 1] - s.m_points[i];
      if ((std::fabs(d.x) > std::fabs(d.y)) != isAlongX)
        continue;
      double const t = m2::DotProduct(pt - s.m_points[i], d) / d.SquaredLength();
      if (t < -1e-6 || t > 1.0 + 1e-6 || (s.m_points[i] + d * t).Length(pt) > 0.1 * kMetre)
        continue;
      return std::lerp(static_cast<double>(s.m_heights[i]), static_cast<double>(s.m_heights[i + 1]), t);
    }
  }
  return {};
}

double constexpr kEps = 0.3;
double GetFlatGround(m2::PointD const &)
{
  return 50.0;
}

UNIT_TEST(TerrainLevels_UnderpassOnFlatGround)
{
  // A road along x dips under a street along y, and another road goes beside it on the ground.
  std::vector<StructureLine> lines = {
      MakeLine({{-500, 0}, {-30, 0}}, 'g'),
      MakeLine({{-30, 0}, {30, 0}}, 't', -1),
      MakeLine({{30, 0}, {500, 0}}, 'g'),
      MakeLine({{0, -300}, {0, 300}}, 'g'),
      MakeLine({{-500, 12}, {-15, 12}, {500, 12}}, 'g'),
  };
  auto const structures = BuildTerrainStructures(lines, GetFlatGround);

  // The whole tunnel is under the street, which stays.
  for (double const x : {-30.0, 0.0, 30.0})
    TEST_ALMOST_EQUAL_ABS(GetHeightAt(structures, {x, 0}, true).value(), 50.0 - kDrawnLevel, kEps, (x));
  TEST(!GetHeightAt(structures, {0, 0}, false), ());
  // The ramps come up to the ground without steps, and no steeper than a road is.
  double last = 50.0 - kDrawnLevel;
  for (double x = 30.0; x < 140.0; x += 5.0)
  {
    double const height = GetHeightAt(structures, {x, 0}, true).value_or(50.0);
    TEST_GREATER_OR_EQUAL(height, last - 0.01, (x));
    TEST_LESS(height - last, 5.0 * 0.12 * kLevelScale, (x));
    TEST_ALMOST_EQUAL_ABS(GetHeightAt(structures, {-x, 0}, true).value_or(50.0), height, kEps, (x));
    last = height;
  }
  TEST_ALMOST_EQUAL_ABS(GetHeightAt(structures, {160, 0}, true).value_or(50.0), 50.0, kEps, ());

  // The road beside is given as the ground, and does not take the height of the tunnel in the patch.
  TEST(!GetHeightAt(structures, {-50, 12}, true), ());
  double const texel = 6.0 * kMetre;
  std::vector<float> const ground(TerrainPatch::kSide * TerrainPatch::kSide, 50.0f);
  m2::PointD const origin(-texel * TerrainPatch::kSide / 2, -texel * TerrainPatch::kSide / 2);
  TerrainPatch const patch(origin, texel, ground, structures);
  TEST_ALMOST_EQUAL_ABS(patch.GetHeight(m2::PointD(-30, 0) * kMetre, 0.0), 50.0 - kDrawnLevel, 0.6, ());
  TEST_ALMOST_EQUAL_ABS(patch.GetHeight(m2::PointD(-30, 12) * kMetre, 0.0), 50.0, 0.6, ());
  TEST_ALMOST_EQUAL_ABS(patch.GetHeight(m2::PointD(0, 0), math::pi2), 50.0, 0.01, ());

  // In the tunnel only on its road: not on the street over it, on the ramps or on the road beside.
  TEST(patch.IsInTunnel(m2::PointD(0, 0), 0.0), ());
  TEST(!patch.IsInTunnel(m2::PointD(0, 0), math::pi2), ());
  TEST(!patch.IsInTunnel(m2::PointD(60, 0) * kMetre, 0.0), ());
  TEST(!patch.IsInTunnel(m2::PointD(-60, 12) * kMetre, 0.0), ());
  // A car over the tunnel of a railway or a path is not in it.
  for (auto const way : {StructureLine::Way::Rail, StructureLine::Way::Path})
  {
    lines[1].m_way = way;
    TerrainPatch const other(origin, texel, ground, BuildTerrainStructures(lines, GetFlatGround));
    TEST(other.HasStructures(), ());
    TEST(!other.IsInTunnel(m2::PointD(0, 0), 0.0), ());
  }
}

UNIT_TEST(TerrainLevels_BridgeOverRoad)
{
  // Nothing near the bridge: it goes over the road, with ramps.
  std::vector<StructureLine> lines = {
      MakeLine({{-500, 0}, {-25, 0}}, 'g'),
      MakeLine({{-25, 0}, {25, 0}}, 'b', 1),
      MakeLine({{25, 0}, {500, 0}}, 'g'),
      MakeLine({{0, -500}, {0, 500}}, 'g'),
  };
  auto structures = BuildTerrainStructures(lines, GetFlatGround);
  TEST_ALMOST_EQUAL_ABS(GetHeightAt(structures, {0, 0}, true).value(), 50.0 + kDrawnLevel, kEps, ());
  TEST_GREATER(GetHeightAt(structures, {50, 0}, true).value(), 52.0, ());
  TEST(!GetHeightAt(structures, {0, 1}, false), ());

  // Streets right at both ends of the bridge leave no room for the ramps: the road goes under it in a cutting,
  // though the map does not call it a tunnel.
  lines.push_back(MakeLine({{-30, -200}, {-30, 0}, {-30, 200}}, 'g'));
  lines.push_back(MakeLine({{30, -200}, {30, 0}, {30, 200}}, 'g'));
  lines[0] = MakeLine({{-500, 0}, {-30, 0}, {-25, 0}}, 'g');
  lines[2] = MakeLine({{25, 0}, {30, 0}, {500, 0}}, 'g');
  structures = BuildTerrainStructures(lines, GetFlatGround);
  TEST_ALMOST_EQUAL_ABS(GetHeightAt(structures, {0, 0}, true).value(), 50.0, kEps, ());
  TEST_ALMOST_EQUAL_ABS(GetHeightAt(structures, {0, 0}, false).value(), 50.0 - kDrawnLevel, kEps, ());
  TEST_ALMOST_EQUAL_ABS(GetHeightAt(structures, {0, 200}, false).value_or(50.0), 50.0, kEps, ());
}

UNIT_TEST(TerrainLevels_NothingToMove)
{
  // A bridge over a valley with a road in it, 30 metres deep, and a tunnel through a mountain under a path.
  auto const ground = [](m2::PointD const & pt)
  {
    double const x = pt.x / kMetre;
    return x < 500.0 ? 50.0 - 30.0 * std::max(0.0, 1.0 - std::fabs(x) / 100.0)
                     : 50.0 + 200.0 * std::max(0.0, 1.0 - std::fabs(x - 1000.0) / 300.0);
  };
  std::vector<StructureLine> const lines = {
      MakeLine({{-400, 0}, {-100, 0}}, 'g'),    MakeLine({{-100, 0}, {100, 0}}, 'b', 1),
      MakeLine({{100, 0}, {700, 0}}, 'g'),      MakeLine({{0, -300}, {0, 300}}, 'g'),
      MakeLine({{700, 0}, {1300, 0}}, 't', -1), MakeLine({{1000, -300}, {1000, 300}}, 'g'),
      MakeLine({{1300, 0}, {1500, 0}}, 'g'),
  };
  auto const structures = BuildTerrainStructures(lines, ground);
  for (double const x : {-100.0, 0.0, 100.0, 700.0, 1000.0, 1300.0})
    TEST_ALMOST_EQUAL_ABS(GetHeightAt(structures, {x, 0}, true).value(), 50.0, kEps, (x));
  TEST(!GetHeightAt(structures, {-120, 0}, true), ());
  TEST(!GetHeightAt(structures, {0, 100}, false), ());
}

UNIT_TEST(TerrainLevels_ThreeLevels)
{
  // A deep tunnel under a tunnel under a street, and a bridge over a bridge.
  std::vector<StructureLine> const lines = {
      MakeLine({{0, -300}, {0, 300}}, 'g'),         MakeLine({{-200, 1}, {200, 1}}, 't', -1),
      MakeLine({{100, -200}, {100, 200}}, 't', -2), MakeLine({{1000, -500}, {1000, 500}}, 'g'),
      MakeLine({{800, 0}, {1200, 0}}, 'b', 1),      MakeLine({{1010, -300}, {1010, 300}}, 'b', 2),
  };
  auto const structures = BuildTerrainStructures(lines, GetFlatGround);
  TEST_ALMOST_EQUAL_ABS(GetHeightAt(structures, {100, 1}, true).value(), 50.0 - kDrawnLevel, kEps, ());
  TEST_ALMOST_EQUAL_ABS(GetHeightAt(structures, {100, 1}, false).value(), 50.0 - 2 * kDrawnLevel, kEps, ());
  TEST_ALMOST_EQUAL_ABS(GetHeightAt(structures, {1000, 0}, true).value(), 50.0 + kDrawnLevel, kEps, ());
  TEST_ALMOST_EQUAL_ABS(GetHeightAt(structures, {1010, 0}, false).value(), 50.0 + 2 * kDrawnLevel, kEps, ());
}

UNIT_TEST(TerrainLevels_TunnelMouths)
{
  // A tunnel of two lines with a fork at the end of the second, and the first line once more from another map.
  std::vector<TunnelEnd> const ends = {
      {{0, 0}, {1, 0}},   {{10, 0}, {9, 0}},  {{0, 0}, {1, 0}},   {{10, 0}, {9, 0}},   {{10, 0}, {11, 0}},
      {{20, 0}, {19, 0}}, {{20, 0}, {21, 1}}, {{30, 9}, {29, 8}}, {{20, 0}, {21, -1}}, {{30, -9}, {29, -8}},
  };
  std::vector<bool> const expected = {true, false, true, false, false, false, false, true, false, true};
  TEST_EQUAL(FindTunnelMouths(ends, {}), expected, ());
  // One that joins the first line from the side.
  TEST_EQUAL(FindTunnelMouths({{{5, 0}, {5, 5}}, {{5, 9}, {5, 5}}}, {{5, 0}}), std::vector<bool>({false, true}), ());
  // Two tunnels that begin at the same point.
  TEST_EQUAL(FindTunnelMouths({{{0, 0}, {1, 1}}, {{0, 0}, {1, -0.5}}}, {}), std::vector<bool>({true, true}), ());
  TEST(FindTunnelMouths({}, {}).empty(), ());
}

UNIT_TEST(TerrainLevels_OddLines)
{
  // Points one on another, a line of no length, a roundabout over a tunnel, a railway on a bridge: a train does not
  // climb as a car does.
  std::vector<StructureLine> const lines = {
      MakeLine({{5000, 0}, {5000, 0}}, 't', -1),
      MakeLine({{-60, 0}, {-30, 0}, {-30, 0}, {60, 0}}, 't', -1),
      MakeLine({{-300, 0}, {-60, 0}, {-60, 0}}, 'g'),
      MakeLine({{60, 0}, {300, 0}}, 'g'),
      MakeLine({{20, 0.5}, {0, 20}, {-20, 0.5}, {0, -20}, {20, 0.5}}, 'g'),
      MakeLine({{0, 0}}, 'g'),
      MakeLine({}, 'b', 1),
  };
  auto structures = BuildTerrainStructures(lines, GetFlatGround);
  TEST_ALMOST_EQUAL_ABS(GetHeightAt(structures, {0, 0}, true).value(), 50.0 - kDrawnLevel, kEps, ());

  std::vector<StructureLine> rails = {
      MakeLine({{-800, 0}, {-20, 0}}, 'g'),
      MakeLine({{-20, 0}, {20, 0}}, 'b', 1),
      MakeLine({{20, 0}, {800, 0}}, 'g'),
      MakeLine({{0, -50}, {0, 50}}, 'g'),
      MakeLine({{-40, 50}, {0, 50}, {40, 50}}, 'g'),
      MakeLine({{-40, -50}, {0, -50}, {40, -50}}, 'g'),
  };
  for (size_t i = 0; i < 3; ++i)
    rails[i].m_way = StructureLine::Way::Rail;
  structures = BuildTerrainStructures(rails, GetFlatGround);
  TEST_ALMOST_EQUAL_ABS(GetHeightAt(structures, {0, 0}, true).value(), 50.0 + kDrawnLevel, kEps, ());
  // 100 metres on a road would be down.
  TEST_GREATER(GetHeightAt(structures, {130, 0}, true).value(), 52.0, ());
  // With room for it the road goes under the railway.
  rails.resize(3);
  rails.push_back(MakeLine({{0, -500}, {0, 500}}, 'g'));
  structures = BuildTerrainStructures(rails, GetFlatGround);
  TEST_ALMOST_EQUAL_ABS(GetHeightAt(structures, {0, 0}, true).value(), 50.0, kEps, ());
  TEST_ALMOST_EQUAL_ABS(GetHeightAt(structures, {0, 0}, false).value(), 50.0 - kDrawnLevel, kEps, ());
}

UNIT_TEST(TerrainLevels_DenseCity)
{
  // 9 x 9 kilometres of streets every 60 metres, and every tenth avenue with an underpass at every tenth street.
  std::vector<StructureLine> lines;
  int constexpr kStreets = 150;
  double constexpr kStep = 60.0;
  for (int i = 0; i < kStreets; ++i)
  {
    bool const isAvenue = i % 10 == 5;
    for (int j = 0; j < kStreets; ++j)
    {
      double const from = j * kStep;
      double const to = from + kStep;
      lines.push_back(MakeLine({{i * kStep, from}, {i * kStep, to}}, 'g'));
      // A street of a multiple of ten goes over the avenue between the points of it.
      bool const isTunnel = isAvenue && j % 10 == 5;
      lines.push_back(
          MakeLine({{from - 30, i * kStep}, {to - 30, i * kStep}}, isTunnel ? 't' : 'g', isTunnel ? -1 : 0));
    }
  }
  base::Timer timer;
  auto const structures = BuildTerrainStructures(lines, GetFlatGround);
  LOG(LINFO, (lines.size(), "lines", structures.size(), "structures in", timer.ElapsedMilliseconds(), "ms"));
  TEST_GREATER(structures.size(), 225, ());
  TEST_ALMOST_EQUAL_ABS(GetHeightAt(structures, {300, 300}, true).value(), 50.0 - kDrawnLevel, kEps, ());
}
}  // namespace terrain_structures_tests

namespace terrain_renderer_tests
{
using namespace df;

ScreenBase MakeScreen(m2::PointD const & center, double scale, double tilt)
{
  ScreenBase screen;
  screen.OnSize(0, 0, 1080, 1920);
  screen.SetFromParams(center, 0.7, scale);
  if (tilt > 0.0)
    screen.ApplyPerspective(tilt, tilt, math::pi / 3.0);
  return screen;
}

TerrainPatch MakePatch(TerrainRenderer::PatchRequest const & request)
{
  std::vector<float> const heights(TerrainPatch::kSide * TerrainPatch::kSide, 0.0f);
  std::shared_ptr<TerrainPatch const> farPart;
  if (TerrainPatch::HasFarPart(request.m_texelSize))
  {
    farPart = std::make_shared<TerrainPatch>(TerrainPatch::GetFarOrigin(request.m_origin, request.m_texelSize),
                                             request.m_texelSize * TerrainPatch::kFarTexels, heights,
                                             std::vector<TerrainStructure>());
  }
  return TerrainPatch(request.m_origin, request.m_texelSize, heights, {}, farPart);
}

UNIT_TEST(TerrainRenderer_PatchCoversTheScreen)
{
  for (double const tilt : {0.0, 0.7, 0.95})
  {
    for (double scale = 1e-6; scale < 1e-2; scale *= 3.0)
    {
      ScreenBase const screen = MakeScreen({-3.7, 39.9}, scale, tilt);
      auto const request = TerrainRenderer::CalculatePatch(screen);

      // Texels of a power of 2, the origin on the grid of the origins: the same patch for the screens around.
      double const log = std::log2(request.m_texelSize);
      TEST_ALMOST_EQUAL_ABS(log, std::round(log), 1e-9, (scale, tilt));
      double const step = 32.0 * request.m_texelSize;
      TEST_ALMOST_EQUAL_ABS(request.m_origin.x / step, std::round(request.m_origin.x / step), 1e-6, ());
      TEST_ALMOST_EQUAL_ABS(request.m_origin.y / step, std::round(request.m_origin.y / step), 1e-6, ());

      TerrainPatch const patch = MakePatch(request);
      m2::RectD const clip = screen.ClipRect();
      TEST(patch.GetRect().IsRectInside(clip), (scale, tilt, patch.GetRect(), clip));
      TEST(TerrainRenderer::IsPatchGoodFor(patch, screen), (scale, tilt));

      // Room to move by a twentieth of what is seen without a new patch.
      ScreenBase moved = screen;
      moved.MoveG({0.05 * clip.SizeX(), -0.05 * clip.SizeY()});
      TEST(TerrainRenderer::IsPatchGoodFor(patch, moved), (scale, tilt));

      // For a view four times wider only when it still covers it, as the finest texels may. Not for another place.
      ScreenBase const wide = MakeScreen({-3.7, 39.9}, scale * 4.0, tilt);
      TEST_EQUAL(TerrainRenderer::IsPatchGoodFor(patch, wide), patch.GetRect().IsRectInside(wide.ClipRect()),
                 (scale, tilt));
      TEST(!TerrainRenderer::IsPatchGoodFor(patch, MakeScreen({-3.7 + 600.0 * request.m_texelSize, 39.9}, scale, tilt)),
           ());
    }
  }
}

UNIT_TEST(TerrainRenderer_FrameValuesFindTheGround)
{
  // What the shaders are given leads to the same ground as the screen has for the code.
  ScreenBase screen = MakeScreen({-3.7, 39.9}, 2e-5, 0.9);
  auto const request = TerrainRenderer::CalculatePatch(screen);
  std::vector<float> heights(TerrainPatch::kSide * TerrainPatch::kSide);
  for (uint32_t y = 0; y < TerrainPatch::kSide; ++y)
    for (uint32_t x = 0; x < TerrainPatch::kSide; ++x)
      heights[y * TerrainPatch::kSide + x] = 400.0f + 1.5f * x - 0.5f * y;
  auto const patch =
      std::make_shared<TerrainPatch>(request.m_origin, request.m_texelSize, heights, std::vector<TerrainStructure>());
  screen.SetHeights(patch, 1.0);
  TEST_GREATER(screen.GetHeightToZ(), 0.0, ());

  glsl::vec4 row0, row1;
  TerrainRenderer::CalculateFrameValues(*patch, screen, row0, row1);

  m2::RectD const pixelRect = screen.PixelRect();
  for (double x = 0.05; x < 1.0; x += 0.15)
  {
    for (double y = 0.05; y < 1.0; y += 0.15)
    {
      m2::PointD const pixel(pixelRect.SizeX() * x, pixelRect.SizeY() * y);
      // As in the shaders: the normalized point of the map plane, the texel, the height, the z.
      double const nx = 2.0 * x - 1.0;
      double const ny = 1.0 - 2.0 * y;
      double const u = row0.x * nx + row0.y * ny + row0.z;
      double const v = row1.x * nx + row1.y * ny + row1.z;
      m2::PointD const g = screen.PtoG(pixel);
      TEST_ALMOST_EQUAL_ABS(u, (g.x - request.m_origin.x) / request.m_texelSize, 0.01, (x, y));
      TEST_ALMOST_EQUAL_ABS(v, (g.y - request.m_origin.y) / request.m_texelSize, 0.01, (x, y));

      double const units =
          (patch->GetHeight(g, m2::HeightField::kGround) - TerrainPatch::kMinHeight) / TerrainPatch::kMetresInUnit;
      double const z = std::max((row1.w - units) * row0.w, -ScreenBase::kMaxGroundRise);
      TEST_ALMOST_EQUAL_ABS(z, screen.GetGroundZ(g), 1e-4, (x, y));
    }
  }
}

UNIT_TEST(TerrainRenderer_AskedPatchIsGood)
{
  // What is asked for a screen is good for it, or it would be asked for again and again.
  for (m2::PointD const & center : {m2::PointD(-3.7, 39.9), m2::PointD(179.99, 0.0), m2::PointD(-179.99, 84.0),
                                    m2::PointD(10.0, -84.9), m2::PointD(0.0, 0.0)})
  {
    for (double const tilt : {0.0, 0.5, 0.95})
    {
      for (double scale = 2e-8; scale < 0.5; scale *= 1.7)
      {
        ScreenBase const screen = MakeScreen(center, scale, tilt);
        TEST(TerrainRenderer::IsPatchGoodFor(MakePatch(TerrainRenderer::CalculatePatch(screen)), screen),
             (center, tilt, scale));
      }
    }
  }
}

UNIT_TEST(TerrainRenderer_FinestTexels)
{
  // Zoomed in to a street the texels stop getting finer: one patch serves a district.
  auto const close = TerrainRenderer::CalculatePatch(MakeScreen({-3.7, 39.9}, 1e-7, 0.0));
  auto const closer = TerrainRenderer::CalculatePatch(MakeScreen({-3.7, 39.9}, 2e-8, 0.0));
  TEST_EQUAL(close.m_texelSize, closer.m_texelSize, ());
  TEST_EQUAL(close.m_texelSize, 1.0 / 16384.0, ());
  TEST(close == closer, ());
}

UNIT_TEST(TerrainRenderer_KeepsThePatchOverTheBorderOfTexels)
{
  // Turning and zooming a little around the scale where the size of the texels changes asks for nothing new.
  m2::PointD const center(-3.7, 39.9);
  for (double scale = 1e-5; scale < 2e-5; scale *= 1.02)
  {
    ScreenBase const screen = MakeScreen(center, scale, 0.7);
    ScreenBase const wider = MakeScreen(center, scale * 1.02, 0.7);
    auto const request = TerrainRenderer::CalculatePatch(screen);
    auto const widerRequest = TerrainRenderer::CalculatePatch(wider);
    if (request.m_texelSize == widerRequest.m_texelSize)
      continue;

    TerrainPatch const coarse = MakePatch(widerRequest);
    TEST(TerrainRenderer::IsPatchGoodFor(coarse, wider), ());
    TEST(TerrainRenderer::IsPatchGoodFor(coarse, screen), ());
    TEST(TerrainRenderer::IsPatchGoodFor(coarse, MakeScreen(center, scale * 0.9, 0.7)), ());
    // Much closer the finer texels are worth a new patch.
    TEST(!TerrainRenderer::IsPatchGoodFor(coarse, MakeScreen(center, scale * 0.4, 0.7)), ());
    return;
  }
  TEST(false, ("No border of texel sizes among the scales."));
}

UNIT_TEST(TerrainRenderer_AsksOneAtATime)
{
  TerrainRenderer renderer;
  ScreenBase const screen = MakeScreen({-3.7, 39.9}, 1e-5, 0.7);
  ScreenBase const other = MakeScreen({2.1, 41.4}, 1e-5, 0.7);
  // Off: nothing is asked.
  TEST(!renderer.Update(screen).has_value(), ());
  TEST(renderer.GetPatch() == nullptr, ());

  TEST(renderer.SetEnabled(true), ());
  TEST(!renderer.SetEnabled(true), ());
  auto const request = renderer.Update(screen);
  TEST(request.has_value(), ());
  TEST(*request == TerrainRenderer::CalculatePatch(screen), ());
  // Nothing more until the answer, wherever the map goes meanwhile.
  TEST(!renderer.Update(screen).has_value(), ());
  TEST(!renderer.Update(other).has_value(), ());

  // Without a patch the shaders get zeros: the flat map.
  FrameValues values;
  values.m_terrainRow0 = glsl::vec4(1.0f, 1.0f, 1.0f, 1.0f);
  renderer.FillFrameValues(screen, values);
  TEST_EQUAL(values.m_terrainRow0.w, 0.0f, ());
  TEST_EQUAL(values.m_terrainRow1.w, 0.0f, ());

  // The answer is late: the map is elsewhere, so the next patch is asked for.
  auto const patch = std::make_shared<TerrainPatch>(MakePatch(*request));
  renderer.SetPatch(patch);
  TEST(renderer.GetPatch() == patch, ());
  auto const next = renderer.Update(other);
  TEST(next.has_value(), ());
  TEST(*next == TerrainRenderer::CalculatePatch(other), ());
  renderer.SetPatch(std::make_shared<TerrainPatch>(MakePatch(*next)));
  TEST(!renderer.Update(other).has_value(), ());

  // No textures yet, so still the flat map for the shaders.
  values.m_terrainRow0 = glsl::vec4(1.0f, 1.0f, 1.0f, 1.0f);
  renderer.FillFrameValues(other, values);
  TEST_EQUAL(values.m_terrainRow0.w, 0.0f, ());
}

UNIT_TEST(TerrainRenderer_OffWhileWaiting)
{
  TerrainRenderer renderer;
  ScreenBase const screen = MakeScreen({-3.7, 39.9}, 1e-5, 0.7);
  renderer.SetEnabled(true);
  auto const request = renderer.Update(screen);
  TEST(request.has_value(), ());

  // Switched off and on with the answer on its way: it is not asked twice.
  renderer.SetEnabled(false);
  TEST(!renderer.Update(screen).has_value(), ());
  renderer.SetEnabled(true);
  TEST(!renderer.Update(screen).has_value(), ());
  renderer.SetPatch(std::make_shared<TerrainPatch>(MakePatch(*request)));
  TEST(renderer.GetPatch() != nullptr, ());
  TEST(!renderer.Update(screen).has_value(), ());

  // The answer that comes when off is dropped, and the next time on starts anew.
  ScreenBase const other = MakeScreen({2.1, 41.4}, 1e-5, 0.7);
  auto const next = renderer.Update(other);
  TEST(next.has_value(), ());
  renderer.SetEnabled(false);
  renderer.SetPatch(std::make_shared<TerrainPatch>(MakePatch(*next)));
  TEST(renderer.GetPatch() == nullptr, ());
  renderer.SetEnabled(true);
  TEST(renderer.GetPatch() == nullptr, ());
  TEST(renderer.Update(other).has_value(), ());
}

UNIT_TEST(TerrainRenderer_NoHeightsAtAll)
{
  // Without the file of heights: asked once, then the flat map for good.
  TerrainRenderer renderer;
  ScreenBase const screen = MakeScreen({-3.7, 39.9}, 1e-5, 0.7);
  renderer.SetEnabled(true);
  TEST(renderer.Update(screen).has_value(), ());
  renderer.SetPatch(nullptr);
  TEST(renderer.GetPatch() == nullptr, ());
  TEST(!renderer.Update(screen).has_value(), ());
  TEST(!renderer.Update(MakeScreen({2.1, 41.4}, 1e-5, 0.7)).has_value(), ());
  renderer.SetEnabled(false);
  renderer.SetEnabled(true);
  TEST(!renderer.Update(screen).has_value(), ());
}
}  // namespace terrain_renderer_tests

namespace terrain_view_tests
{
using namespace df;
using df::test_support::VisualParamsFixture;

UNIT_CLASS_TEST(VisualParamsFixture, Terrain_MagnifiedScales)
{
  // Fingers bring the map closer than the last scale of the styles, by so many scales and no more, and the tiles
  // and the styles stay of the last scale.
  Navigator navigator;
  navigator.OnSize(1080, 1920);
  m2::PointD const center = mercator::FromLatLon(36.7335, -3.69);
  m2::RectD rect = GetRectForDrawScale(scales::GetUpperStyleScale() - 1, center);
  navigator.SetFromRect(m2::AnyRectD(rect));
  double const startScale = navigator.Screen().GetScale();

  m2::PointD const pixelCenter = navigator.Screen().PixelRect().Center();
  for (int i = 0; i < 40; ++i)
  {
    // Two fingers apart by a little more every time.
    navigator.Scale(pixelCenter, 1.25);
    TEST_LESS_OR_EQUAL(GetDrawTileScale(navigator.Screen()), scales::GetUpperStyleScale(), (i));
    TEST(CheckMaxScale(navigator.Screen()), (i));
  }
  VisualParams const & p = VisualParams::Instance();
  int const reached = GetUnlimitedDrawTileScale(navigator.Screen(), p.GetTileSize(), p.GetVisualScale());
  TEST_EQUAL(reached, scales::GetUpperStyleScale() + kMagnifiedScales, ());
  // So many scales closer than before, where it stopped at the last scale.
  TEST_LESS(navigator.Screen().GetScale(), startScale / (1 << kMagnifiedScales), ());
  TEST_GREATER(navigator.Screen().GetScale(), startScale / (4 << kMagnifiedScales), ());
  TEST_EQUAL(GetDrawTileScale(navigator.Screen()), scales::GetUpperStyleScale(), ());
}

UNIT_CLASS_TEST(VisualParamsFixture, Terrain_LinesGrowWithTheMagnifiedMap)
{
  // The widths of the lines are in pixels: up to the last scale of the styles they are those of the styles, closer
  // they grow as the map does, so that a street keeps its width against the buildings beside it.
  Navigator navigator;
  navigator.OnSize(1080, 1920);
  m2::PointD const center = mercator::FromLatLon(36.7335, -3.69);
  navigator.SetFromRect(m2::AnyRectD(GetRectForDrawScale(scales::GetUpperStyleScale() - 2, center)));
  VisualParams const & p = VisualParams::Instance();

  m2::PointD const pixelCenter = navigator.Screen().PixelRect().Center();
  double lastMagnification = 1.0;
  double lastScale = navigator.Screen().GetScale();
  bool wasMagnified = false;
  for (int i = 0; i < 100; ++i)
  {
    navigator.Scale(pixelCenter, 1.1);
    ScreenBase const & screen = navigator.Screen();
    double const magnification = GetMagnification(screen);
    int const scale = GetUnlimitedDrawTileScale(screen, p.GetTileSize(), p.GetVisualScale());
    if (scale <= scales::GetUpperStyleScale())
    {
      TEST_EQUAL(magnification, 1.0, (i, scale));
    }
    else
    {
      TEST_GREATER(magnification, 1.0, (i, scale));
      // By as much as the map itself since the step before.
      if (wasMagnified)
        TEST_ALMOST_EQUAL_ABS(magnification / lastMagnification, lastScale / screen.GetScale(), 1e-6, (i));
      wasMagnified = true;
    }
    TEST_GREATER_OR_EQUAL(magnification, lastMagnification, (i));
    lastMagnification = magnification;
    lastScale = screen.GetScale();
  }
  TEST(wasMagnified, ());
  // No jump where the magnifying starts, and about 2^kMagnifiedScales at the closest.
  TEST_GREATER(lastMagnification, 0.9 * (1 << kMagnifiedScales), ());
  TEST_LESS(lastMagnification, 1.5 * (1 << kMagnifiedScales), ());
}

UNIT_TEST(Terrain_FrameRateLimits)
{
  auto const & high = GetDetailParams(DetailLevel::High);
  TEST_ALMOST_EQUAL_ABS(
      CalculateMinFrameTime(true /* followsPosition */, false /* inUserAction */, true /* is3dView */, high),
      1.0 / 30.0, 1e-9, ());
  TEST_ALMOST_EQUAL_ABS(CalculateMinFrameTime(true, true, true, high), 1.0 / 60.0, 1e-9, ());
  TEST_ALMOST_EQUAL_ABS(CalculateMinFrameTime(false, false, true, high), 1.0 / 60.0, 1e-9, ());
  TEST_ALMOST_EQUAL_ABS(CalculateMinFrameTime(false, true, true, high), 1.0 / 60.0, 1e-9, ());
  // A slow phone gives a steady rate under the fingers, too. The flat map is as quick as ever.
  auto const & low = GetDetailParams(DetailLevel::Low);
  TEST_ALMOST_EQUAL_ABS(CalculateMinFrameTime(false, true, true, low), 1.0 / 30.0, 1e-9, ());
  TEST_ALMOST_EQUAL_ABS(CalculateMinFrameTime(false, true, false, low), 1.0 / 60.0, 1e-9, ());
  TEST_ALMOST_EQUAL_ABS(CalculateMinFrameTime(true, false, false, low), 1.0 / 30.0, 1e-9, ());
}

UNIT_CLASS_TEST(VisualParamsFixture, Terrain_ChaseViewLineWidths)
{
  // Next to a marker of a real size the schematic streets are wider: in the chase view, on a close map only.
  ScreenBase screen;
  screen.OnSize(0, 0, 1080, 2340);
  screen.SetFromParams(mercator::FromLatLon(36.73735, -3.68975), 0.8 /* angle */, 2.0e-7);
  screen.SetAutoTilt({.m_driving = 1.0});
  double const magnification = GetMagnification(screen);
  TEST_GREATER(magnification, 1.0, ());
  TEST_ALMOST_EQUAL_ABS(GetLineWidthScale(screen), magnification, 1e-9, ());
  screen.SetAutoTilt({.m_chase = 1.0});
  TEST_ALMOST_EQUAL_ABS(GetLineWidthScale(screen), kChaseLineWidthScale * magnification, 1e-9, ());
  // A hand tilt and its release leave them as they are.
  screen.SetManualTilt(math::DegToRad(40.0));
  TEST_ALMOST_EQUAL_ABS(GetLineWidthScale(screen), kChaseLineWidthScale * magnification, 1e-9, ());
  screen.SetAutoTilt({.m_driving = 0.5, .m_chase = 0.5});
  screen.ResetManualTilt();
  TEST_ALMOST_EQUAL_ABS(GetLineWidthScale(screen), kChaseLineWidthScale * magnification, 1e-9, ());
  // They grow on the way in, and are the ordinary ones on a farther map.
  double previous = magnification;
  for (int i = 0; i <= 20; ++i)
  {
    screen.SetAutoTilt({.m_driving = 1.0 - i / 20.0, .m_chase = i / 20.0});
    TEST_GREATER_OR_EQUAL(GetLineWidthScale(screen), previous - 1e-9, (i));
    previous = GetLineWidthScale(screen);
  }
  screen.SetScale(1.0e-5);
  TEST_ALMOST_EQUAL_ABS(GetLineWidthScale(screen), GetMagnification(screen), 1e-9, ());
}

UNIT_CLASS_TEST(VisualParamsFixture, Terrain_ChaseViewTiles)
{
  // The chase view, and the way into it, takes no more tiles than a tilted view of a town. With the hand's lowest
  // tilt it sees the map for kilometres, with coarser tiles the farther.
  for (double const scale : {5.26e-8, 2.36e-7, 4.5e-7, 6.95e-7, 1.5e-6})
  {
    ScreenBase screen;
    screen.OnSize(0, 0, 1920, 1080);
    screen.SetFromParams(mercator::FromLatLon(36.73735, -3.68975), 0.8 /* angle */, scale);
    screen.SetAutoTilt({.m_chase = 1.0});
    TTilesCollection tiles;
    CalcTilesCoverageByDistance(screen, 20 /* tileZoom */, tiles);
    TEST_LESS(tiles.size(), 60, (scale));
    TEST_GREATER(tiles.size(), 0, (scale));

    screen.SetAutoTilt({.m_driving = 1.0});
    screen.SetManualTilt(math::DegToRad(76.0));
    tiles.clear();
    CalcTilesCoverageByDistance(screen, 20 /* tileZoom */, tiles);
    TEST_LESS(tiles.size(), 60, (scale));
    TEST_GREATER(tiles.size(), 5, (scale));
    int minZoom = 20;
    for (auto const & tile : tiles)
      minZoom = std::min(minZoom, static_cast<int>(tile.m_zoomLevel));
    TEST_LESS_OR_EQUAL(minZoom, scales::GetUpperScale() - 3, (scale));
  }
}
}  // namespace terrain_view_tests
