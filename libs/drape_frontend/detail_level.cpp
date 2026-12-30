#include "drape_frontend/detail_level.hpp"

#include "base/assert.hpp"
#include "base/macros.hpp"

#include <algorithm>
#include <array>

namespace df
{
namespace
{
// Under 24 frames a second the movement is not smooth.
double constexpr kSlowFrameSeconds = 1.0 / 24.0;
// The lowest detail is given up for the flat map only when it is far from smooth.
double constexpr kVerySlowFrameSeconds = 1.0 / 15.0;
// Waiting for a screen of 60 Hz is a part of the time of a frame, so it is no sign of a slow phone.
double constexpr kFastFrameSeconds = 0.02;

double constexpr kGiB = 1024.0 * 1024.0 * 1024.0;

DetailLevel Lower(DetailLevel level)
{
  ASSERT(level != DetailLevel::Off, ());
  return static_cast<DetailLevel>(static_cast<uint8_t>(level) - 1);
}

DetailLevel Higher(DetailLevel level)
{
  ASSERT(level != DetailLevel::High, ());
  return static_cast<DetailLevel>(static_cast<uint8_t>(level) + 1);
}

DetailLevel GetHeatLimit(Heat heat)
{
  switch (heat)
  {
  case Heat::Normal: return DetailLevel::High;
  case Heat::Moderate: return DetailLevel::Medium;
  case Heat::Severe: return DetailLevel::Low;
  case Heat::Critical: return DetailLevel::Off;
  }
  UNREACHABLE();
}

/// The first number of |name| from |pos| on, 0 when there is none.
uint32_t GetNumber(std::string_view name, size_t pos)
{
  while (pos < name.size() && (name[pos] < '0' || name[pos] > '9'))
    ++pos;
  uint32_t number = 0;
  for (; pos < name.size() && name[pos] >= '0' && name[pos] <= '9' && number < 100000; ++pos)
    number = number * 10 + static_cast<uint32_t>(name[pos] - '0');
  return number;
}

/// By the names that the drivers of OpenGL ES and Vulkan give. A new or unknown one is taken as good: the frame rate
/// soon tells if it is not.
DetailLevel EstimateByGpu(std::string_view name)
{
  if (auto const pos = name.find("Adreno"); pos != std::string_view::npos)
  {
    uint32_t const number = GetNumber(name, pos);
    if (number == 0)
      return DetailLevel::High;
    if (number < 530 || number == 610 || number == 702)
      return DetailLevel::Low;
    if (number < 620 || number == 710)
      return DetailLevel::Medium;
    return DetailLevel::High;
  }
  if (name.find("Mali-4") != std::string_view::npos || name.find("Mali-T") != std::string_view::npos)
    return DetailLevel::Low;
  if (auto const pos = name.find("Mali-G"); pos != std::string_view::npos)
  {
    uint32_t const number = GetNumber(name, pos);
    if (number == 31 || number == 51)
      return DetailLevel::Low;
    if (number == 52 || number == 57 || number == 71 || number == 72 || number == 310)
      return DetailLevel::Medium;
    return DetailLevel::High;
  }
  if (name.find("PowerVR Rogue") != std::string_view::npos)
    return DetailLevel::Low;
  if (name.find("PowerVR B") != std::string_view::npos)
    return DetailLevel::Medium;
  return DetailLevel::High;
}
}  // namespace

DetailParams const & GetDetailParams(DetailLevel level)
{
  static std::array<DetailParams, 4> constexpr kParams = {{
      // Off: the map is flat, this is for the frames until it is.
      {4 /* reliefBlocks */, false /* hasFarRelief */, 0.5 /* buildingsScale */, 1.4 /* coarserTilesDepth */,
       1.0 / 30.0 /* frameTime */},
      // Low
      {4, false, 0.5, 1.4, 1.0 / 30.0},
      // Medium
      {8, true, 0.7, 1.7, 1.0 / 60.0},
      // High
      {17, true, 1.0, 2.0, 1.0 / 60.0},
  }};
  return kParams[static_cast<size_t>(level)];
}

DetailEstimate EstimateDetail(std::string_view gpuName, uint64_t memoryBytes)
{
  DetailEstimate estimate;
  estimate.m_start = EstimateByGpu(gpuName);
  if (memoryBytes == 0)
    return estimate;

  // A phone reports less than what it is sold with: a part is of the kernel and the GPU.
  double const memory = static_cast<double>(memoryBytes) / kGiB;
  if (memory < 3.1)
    return {DetailLevel::Low, DetailLevel::Medium};
  if (memory < 4.1)
    estimate.m_start = std::min(estimate.m_start, DetailLevel::Medium);
  return estimate;
}

void DetailGovernor::SetFixed(DetailLevel level)
{
  m_fixed = level;
  ResetWindow();
}

void DetailGovernor::SetAutomatic(DetailEstimate const & estimate)
{
  m_fixed.reset();
  m_max = std::min(estimate.m_max, m_learnedMax);
  SetOwnLevel(std::min(estimate.m_start, m_max));
}

void DetailGovernor::SetHeat(Heat heat, double nowSeconds)
{
  if (m_heat == heat)
    return;
  m_heat = heat;
  m_heatTime = nowSeconds;
  if (auto const limit = GetHeatLimit(heat); limit < m_heatLimit)
  {
    m_heatLimit = limit;
    ResetWindow();
  }
}

void DetailGovernor::OnTime(double nowSeconds)
{
  auto const limit = GetHeatLimit(m_heat);
  if (m_heatLimit < limit && nowSeconds - m_heatTime >= kCoolingSeconds)
  {
    m_heatLimit = limit;
    ResetWindow();
  }
}

void DetailGovernor::OnMemoryWarning()
{
  // What is drawn is too much, which may be less than the own level when the phone is hot.
  if (!IsAutomatic() || GetLevel() <= DetailLevel::Low)
    return;
  m_level = GetLevel();
  GiveUpLevel();
}

void DetailGovernor::GiveUpLevel()
{
  m_max = m_learnedMax = Lower(m_level);
  SetOwnLevel(m_max);
}

void DetailGovernor::OnFrame(double workSeconds)
{
  // With another level than its own nothing is learned about it.
  if (!IsAutomatic() || GetLevel() != m_level || m_level == DetailLevel::Off)
    return;
  if (m_settlingFrames > 0)
  {
    --m_settlingFrames;
    return;
  }

  ++m_frames;
  if (workSeconds > (m_level == DetailLevel::Low ? kVerySlowFrameSeconds : kSlowFrameSeconds))
    ++m_slowFrames;
  else if (workSeconds < kFastFrameSeconds)
    ++m_fastFrames;
  if (m_frames < kWindowFrames)
    return;

  // Most of the frames, so that a hitch or two do not count.
  bool const isSlow = 2 * m_slowFrames > m_frames;
  bool const isFast = 10 * m_fastFrames >= 9 * m_frames;
  m_frames = m_slowFrames = m_fastFrames = 0;
  m_slowWindows = isSlow ? m_slowWindows + 1 : 0;
  m_fastWindows = isFast ? m_fastWindows + 1 : 0;

  if (m_slowWindows >= kSlowWindows)
  {
    GiveUpLevel();
  }
  else if (m_fastWindows >= kFastWindows && m_level < m_max)
  {
    SetOwnLevel(Higher(m_level));
  }
}

DetailLevel DetailGovernor::GetLevel() const
{
  return m_fixed.value_or(std::min(m_level, m_heatLimit));
}

DetailLevel DetailGovernor::GetLevelToKeep() const
{
  // The flat map would never tell whether the phone can do more, for example after an update of its system.
  return std::max(m_level, DetailLevel::Low);
}

void DetailGovernor::SetOwnLevel(DetailLevel level)
{
  m_level = level;
  ResetWindow();
}

void DetailGovernor::ResetWindow()
{
  m_settlingFrames = kSettlingFrames;
  m_frames = m_slowFrames = m_fastFrames = 0;
  m_slowWindows = m_fastWindows = 0;
}

std::string DebugPrint(DetailLevel level)
{
  switch (level)
  {
  case DetailLevel::Off: return "Off";
  case DetailLevel::Low: return "Low";
  case DetailLevel::Medium: return "Medium";
  case DetailLevel::High: return "High";
  }
  UNREACHABLE();
}

std::string DebugPrint(Heat heat)
{
  switch (heat)
  {
  case Heat::Normal: return "Normal";
  case Heat::Moderate: return "Moderate";
  case Heat::Severe: return "Severe";
  case Heat::Critical: return "Critical";
  }
  UNREACHABLE();
}
}  // namespace df
