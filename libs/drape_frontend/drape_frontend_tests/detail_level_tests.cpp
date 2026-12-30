#include "testing/testing.hpp"

#include "drape_frontend/detail_level.hpp"
#include "drape_frontend/terrain/terrain_patch.hpp"
#include "drape_frontend/terrain/terrain_renderer.hpp"

#include "geometry/screenbase.hpp"

#include "base/math.hpp"

#include <algorithm>
#include <vector>

namespace detail_level_tests
{
using namespace df;

uint64_t constexpr kGiB = 1024ull * 1024 * 1024;
double constexpr kSmooth = 0.012;
double constexpr kMedium = 0.03;
double constexpr kSlow = 0.05;
double constexpr kVerySlow = 0.09;

DetailGovernor MakeGovernor(DetailLevel start, DetailLevel max = DetailLevel::High)
{
  DetailGovernor governor;
  governor.SetAutomatic({start, max});
  return governor;
}

void Draw(DetailGovernor & governor, double seconds, uint32_t windows)
{
  for (uint32_t i = 0; i < windows * DetailGovernor::kWindowFrames; ++i)
    governor.OnFrame(seconds);
}

// With the frames that do not count after a change of the level.
void DrawAfterChange(DetailGovernor & governor, double seconds, uint32_t windows)
{
  for (uint32_t i = 0; i < DetailGovernor::kSettlingFrames; ++i)
    governor.OnFrame(seconds);
  Draw(governor, seconds, windows);
}

UNIT_TEST(DetailLevel_SlowMapGoesDownStepByStep)
{
  auto governor = MakeGovernor(DetailLevel::High);
  DrawAfterChange(governor, kSlow, DetailGovernor::kSlowWindows - 1);
  TEST_EQUAL(governor.GetLevel(), DetailLevel::High, ());
  Draw(governor, kSlow, 1);
  TEST_EQUAL(governor.GetLevel(), DetailLevel::Medium, ());
  DrawAfterChange(governor, kSlow, DetailGovernor::kSlowWindows);
  TEST_EQUAL(governor.GetLevel(), DetailLevel::Low, ());
  // The lowest 3D is worth some frames.
  DrawAfterChange(governor, kSlow, 10);
  TEST_EQUAL(governor.GetLevel(), DetailLevel::Low, ());
  DrawAfterChange(governor, kVerySlow, DetailGovernor::kSlowWindows);
  TEST_EQUAL(governor.GetLevel(), DetailLevel::Off, ());
  // The next start tries the 3D again.
  TEST_EQUAL(governor.GetLevelToKeep(), DetailLevel::Low, ());
  // And in this one it does not come back.
  DrawAfterChange(governor, kSmooth, 2 * DetailGovernor::kFastWindows);
  TEST_EQUAL(governor.GetLevel(), DetailLevel::Off, ());
}

UNIT_TEST(DetailLevel_FastMapGoesUpButNotBack)
{
  auto governor = MakeGovernor(DetailLevel::Low);
  DrawAfterChange(governor, kSmooth, DetailGovernor::kFastWindows - 1);
  TEST_EQUAL(governor.GetLevel(), DetailLevel::Low, ());
  Draw(governor, kSmooth, 1);
  TEST_EQUAL(governor.GetLevel(), DetailLevel::Medium, ());
  TEST_EQUAL(governor.GetLevelToKeep(), DetailLevel::Medium, ());

  // Neither slow nor fast: it stays.
  DrawAfterChange(governor, kMedium, 3 * DetailGovernor::kFastWindows);
  TEST_EQUAL(governor.GetLevel(), DetailLevel::Medium, ());

  // The level that was too slow is not tried again.
  DrawAfterChange(governor, kSlow, DetailGovernor::kSlowWindows);
  TEST_EQUAL(governor.GetLevel(), DetailLevel::Low, ());
  DrawAfterChange(governor, kSmooth, 3 * DetailGovernor::kFastWindows);
  TEST_EQUAL(governor.GetLevel(), DetailLevel::Low, ());
}

UNIT_TEST(DetailLevel_HitchesDoNotCount)
{
  auto governor = MakeGovernor(DetailLevel::High);
  for (uint32_t i = 0; i < 20 * DetailGovernor::kWindowFrames; ++i)
    governor.OnFrame(i % 3 == 0 ? 0.3 : kMedium);
  TEST_EQUAL(governor.GetLevel(), DetailLevel::High, ());
}

UNIT_TEST(DetailLevel_SlowFramesWhileSettlingDoNotCount)
{
  auto governor = MakeGovernor(DetailLevel::High);
  for (uint32_t i = 0; i < DetailGovernor::kSettlingFrames; ++i)
    governor.OnFrame(1.0);
  Draw(governor, kSlow, 1);
  Draw(governor, kMedium, 1);
  Draw(governor, kSlow, 1);
  TEST_EQUAL(governor.GetLevel(), DetailLevel::High, ());
}

UNIT_TEST(DetailLevel_FixedByTheUser)
{
  auto governor = MakeGovernor(DetailLevel::Low);
  governor.SetFixed(DetailLevel::High);
  TEST(!governor.IsAutomatic(), ());
  DrawAfterChange(governor, kVerySlow, 10);
  governor.SetHeat(Heat::Critical, 0.0);
  governor.OnMemoryWarning();
  TEST_EQUAL(governor.GetLevel(), DetailLevel::High, ());

  // The heat of now counts from the moment it is automatic again.
  governor.SetAutomatic({DetailLevel::High, DetailLevel::High});
  TEST_EQUAL(governor.GetLevel(), DetailLevel::Off, ());
}

UNIT_TEST(DetailLevel_MemoryWarningWithAnotherLevelDrawn)
{
  auto governor = MakeGovernor(DetailLevel::High);
  governor.SetFixed(DetailLevel::Low);
  governor.OnMemoryWarning();
  governor.SetAutomatic({DetailLevel::High, DetailLevel::High});
  TEST_EQUAL(governor.GetLevel(), DetailLevel::High, ());
  governor.SetHeat(Heat::Severe, 0.0);
  governor.OnMemoryWarning();
  TEST_EQUAL(governor.GetLevelToKeep(), DetailLevel::High, ());

  // Medium because of the heat, and even that takes too much memory.
  auto warm = MakeGovernor(DetailLevel::High);
  warm.SetHeat(Heat::Moderate, 0.0);
  warm.OnMemoryWarning();
  TEST_EQUAL(warm.GetLevel(), DetailLevel::Low, ());
}

UNIT_TEST(DetailLevel_LearnedForTheWholeSession)
{
  auto governor = MakeGovernor(DetailLevel::High);
  DrawAfterChange(governor, kSlow, DetailGovernor::kSlowWindows);
  TEST_EQUAL(governor.GetLevel(), DetailLevel::Medium, ());
  // Another choice and back: what was too slow is not tried again.
  governor.SetFixed(DetailLevel::High);
  governor.SetAutomatic({DetailLevel::High, DetailLevel::High});
  TEST_EQUAL(governor.GetLevel(), DetailLevel::Medium, ());
  DrawAfterChange(governor, kSmooth, 3 * DetailGovernor::kFastWindows);
  TEST_EQUAL(governor.GetLevel(), DetailLevel::Medium, ());
}

UNIT_TEST(DetailLevel_HeatLimitsAndCoolsDown)
{
  auto governor = MakeGovernor(DetailLevel::High);
  governor.SetHeat(Heat::Moderate, 100.0);
  TEST_EQUAL(governor.GetLevel(), DetailLevel::Medium, ());
  governor.SetHeat(Heat::Severe, 110.0);
  TEST_EQUAL(governor.GetLevel(), DetailLevel::Low, ());
  governor.SetHeat(Heat::Critical, 120.0);
  TEST_EQUAL(governor.GetLevel(), DetailLevel::Off, ());
  // Not of the phone itself: the next start does not remember the heat.
  TEST_EQUAL(governor.GetLevelToKeep(), DetailLevel::High, ());

  // Slow frames of a hot phone tell nothing about its own level.
  DrawAfterChange(governor, kVerySlow, 10);
  TEST_EQUAL(governor.GetLevelToKeep(), DetailLevel::High, ());

  governor.SetHeat(Heat::Normal, 200.0);
  governor.OnTime(200.0 + 0.5 * DetailGovernor::kCoolingSeconds);
  TEST_EQUAL(governor.GetLevel(), DetailLevel::Off, ());
  // Hot again meanwhile: the time begins anew.
  governor.SetHeat(Heat::Moderate, 240.0);
  governor.OnTime(240.0 + 0.9 * DetailGovernor::kCoolingSeconds);
  TEST_EQUAL(governor.GetLevel(), DetailLevel::Off, ());
  governor.OnTime(240.0 + DetailGovernor::kCoolingSeconds);
  TEST_EQUAL(governor.GetLevel(), DetailLevel::Medium, ());
  governor.SetHeat(Heat::Normal, 400.0);
  governor.OnTime(400.0 + DetailGovernor::kCoolingSeconds);
  TEST_EQUAL(governor.GetLevel(), DetailLevel::High, ());
}

UNIT_TEST(DetailLevel_MemoryWarning)
{
  auto governor = MakeGovernor(DetailLevel::High);
  governor.OnMemoryWarning();
  TEST_EQUAL(governor.GetLevel(), DetailLevel::Medium, ());
  DrawAfterChange(governor, kSmooth, 3 * DetailGovernor::kFastWindows);
  TEST_EQUAL(governor.GetLevel(), DetailLevel::Medium, ());
  governor.OnMemoryWarning();
  governor.OnMemoryWarning();
  // The 3D itself is not given up for it.
  TEST_EQUAL(governor.GetLevel(), DetailLevel::Low, ());
}

UNIT_TEST(DetailLevel_Estimate)
{
  auto const start = [](char const * gpu, uint64_t memory) { return EstimateDetail(gpu, memory).m_start; };
  TEST_EQUAL(start("Adreno (TM) 830", 11 * kGiB), DetailLevel::High, ());
  TEST_EQUAL(start("Adreno (TM) 619", 5 * kGiB), DetailLevel::Medium, ());
  TEST_EQUAL(start("Adreno (TM) 610", 5 * kGiB), DetailLevel::Low, ());
  TEST_EQUAL(start("Adreno (TM) 506", 5 * kGiB), DetailLevel::Low, ());
  TEST_EQUAL(start("Mali-G57 MC2", 5 * kGiB), DetailLevel::Medium, ());
  TEST_EQUAL(start("Mali-G52", 5 * kGiB), DetailLevel::Medium, ());
  TEST_EQUAL(start("Mali-T830", 5 * kGiB), DetailLevel::Low, ());
  TEST_EQUAL(start("Mali-G715", 11 * kGiB), DetailLevel::High, ());
  TEST_EQUAL(start("PowerVR Rogue GE8320", 5 * kGiB), DetailLevel::Low, ());
  // An unknown GPU is taken as a good one, unless the memory tells another thing.
  TEST_EQUAL(start("Something New 1", 11 * kGiB), DetailLevel::High, ());
  TEST_EQUAL(start("", 0), DetailLevel::High, ());
  TEST_EQUAL(start("Something New 1", 37 * kGiB / 10), DetailLevel::Medium, ());

  auto const small = EstimateDetail("Adreno (TM) 830", 2 * kGiB);
  TEST_EQUAL(small.m_start, DetailLevel::Low, ());
  TEST_EQUAL(small.m_max, DetailLevel::Medium, ());
}

TerrainPatch MakePatch(ScreenBase const & screen)
{
  auto const request = TerrainRenderer::CalculatePatch(screen);
  return TerrainPatch(request.m_origin, request.m_texelSize,
                      std::vector<float>(TerrainPatch::kSide * TerrainPatch::kSide, 0.0f), {});
}

UNIT_TEST(DetailLevel_ReliefBlocks)
{
  // While driving, the finest texels are much finer than the heights: fewer cells for every phone.
  double const finest = std::exp2(-14);
  TEST_EQUAL(TerrainRenderer::CalculateBlocks(finest, TerrainRenderer::kMaxBlocks), 4, ());
  TEST_EQUAL(TerrainRenderer::CalculateBlocks(2.0 * finest, TerrainRenderer::kMaxBlocks), 8, ());
  TEST_EQUAL(TerrainRenderer::CalculateBlocks(4.0 * finest, TerrainRenderer::kMaxBlocks), TerrainRenderer::kMaxBlocks,
             ());
  TEST_EQUAL(TerrainRenderer::CalculateBlocks(1.0, TerrainRenderer::kMaxBlocks), TerrainRenderer::kMaxBlocks, ());
  TEST_EQUAL(TerrainRenderer::CalculateBlocks(1.0, 8), 8, ());
  TEST_EQUAL(TerrainRenderer::CalculateBlocks(1.0, 4), 4, ());
  TEST_EQUAL(TerrainRenderer::CalculateBlocks(finest, 4), 4, ());
}

UNIT_TEST(DetailLevel_SeenBlocksCoverTheView)
{
  for (double const tilt : {0.3, 0.7, 0.95, 1.3})
  {
    for (double const azimuth : {0.0, 0.7, 2.0, 4.5})
    {
      for (double const scale : {1e-6, 1e-5, 1e-3})
      {
        ScreenBase screen;
        screen.OnSize(0, 0, 1080, 1920);
        screen.SetFromParams({-3.7, 39.9}, azimuth, scale);
        screen.ApplyPerspective(tilt, tilt, math::pi / 3.0);
        TerrainPatch const patch = MakePatch(screen);

        for (uint32_t const blocks : {4u, 8u, TerrainRenderer::kMaxBlocks})
        {
          auto const ranges = TerrainRenderer::CalculateSeenBlocks(patch, screen, blocks);
          std::vector<bool> isSeen(blocks * blocks, false);
          for (auto const & range : ranges)
          {
            TEST_GREATER(range.m_count, 0, ());
            TEST_LESS_OR_EQUAL(range.m_first + range.m_count, isSeen.size(), ());
            for (uint32_t i = 0; i < range.m_count; ++i)
            {
              TEST(!isSeen[range.m_first + i], ("Drawn twice"));
              isSeen[range.m_first + i] = true;
            }
          }

          double const blockSize = patch.GetTexelSize() * TerrainPatch::kSide / blocks;
          double const sky = screen.GetSkyHeight();
          for (double y = sky + 25.0; y <= 1920.0; y += 40.0)
          {
            for (double x = 0.0; x <= 1080.0; x += 40.0)
            {
              m2::PointD const pt = (screen.PtoG(screen.P3dtoP({x, y})) - patch.GetOrigin()) / blockSize;
              if (pt.x < 0.0 || pt.y < 0.0 || pt.x >= blocks || pt.y >= blocks)
                continue;
              TEST(isSeen[static_cast<uint32_t>(pt.y) * blocks + static_cast<uint32_t>(pt.x)],
                   (tilt, azimuth, scale, blocks, x, y));
            }
          }
        }
      }
    }
  }
}

UNIT_TEST(DetailLevel_NoBlocksOfAFarPatch)
{
  ScreenBase screen;
  screen.OnSize(0, 0, 1080, 1920);
  screen.SetFromParams({-3.7, 39.9}, 0.7, 1e-5);
  TerrainPatch const patch = MakePatch(screen);
  screen.SetFromParams({12.0, 39.9}, 0.7, 1e-5);
  TEST(TerrainRenderer::CalculateSeenBlocks(patch, screen, 8).empty(), ());
  screen.SetFromParams({-3.7, -10.0}, 0.7, 1e-5);
  TEST(TerrainRenderer::CalculateSeenBlocks(patch, screen, 8).empty(), ());
}
}  // namespace detail_level_tests
