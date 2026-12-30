#pragma once

#include <cstdint>
#include <functional>
#include <optional>
#include <string>
#include <string_view>

namespace df
{
/// How much of the 3D is drawn: what a phone can do differs by an order of magnitude.
enum class DetailLevel : uint8_t
{
  Off,  // The flat map, for the phones that cannot keep up even with the lowest detail.
  Low,
  Medium,
  High
};

/// What a level means for the drawing.
struct DetailParams
{
  /// The most blocks of cells of the relief mesh along a side, see TerrainRenderer.
  uint32_t m_reliefBlocks;
  /// Whether the relief is shaded far from the eye, too.
  bool m_hasFarRelief;
  /// Size of the picture of the 3D buildings against the size of the viewport.
  double m_buildingsScale;
  /// The distance, in the distances of the nearest ground, where the coarser tiles of a tilted view begin.
  double m_coarserTilesDepth;
  /// The least time of a frame of the 3D view that does not follow the position, see CalculateMinFrameTime().
  double m_frameTime;
};

DetailParams const & GetDetailParams(DetailLevel level);

struct DetailEstimate
{
  DetailLevel m_start = DetailLevel::High;
  /// Nothing over it is tried, whatever the frame rate is.
  DetailLevel m_max = DetailLevel::High;
};

/// A guess for a phone that has not drawn anything yet.
/// @param memoryBytes All the memory of the phone, 0 when it is not known.
DetailEstimate EstimateDetail(std::string_view gpuName, uint64_t memoryBytes);

/// How hot the phone is, the steps of Android.
enum class Heat : uint8_t
{
  Normal,
  Moderate,
  Severe,
  Critical
};

/// Chooses the level from how long the frames take, the heat and the memory. The level goes down soon when the map
/// is not smooth, and up only after a long time with much to spare, never back to a level that was too slow.
class DetailGovernor
{
public:
  /// A level chosen by the user, which nothing changes.
  void SetFixed(DetailLevel level);
  void SetAutomatic(DetailEstimate const & estimate);
  bool IsAutomatic() const { return !m_fixed.has_value(); }

  void SetHeat(Heat heat, double nowSeconds);
  void OnMemoryWarning();

  /// To be called for every frame that draws the 3D map while it moves.
  /// @param workSeconds The time of the frame without the waiting for the limit of the frame rate.
  void OnFrame(double workSeconds);
  /// To be called from time to time: the limit of the heat goes off some time after the heat.
  void OnTime(double nowSeconds);

  /// The level to draw with.
  DetailLevel GetLevel() const;
  /// The level for the next start of the app: of the phone itself, without the heat.
  DetailLevel GetLevelToKeep() const;

  // The frames of a window tell whether the map is smooth.
  static uint32_t constexpr kWindowFrames = 90;
  static uint32_t constexpr kSlowWindows = 2;
  static uint32_t constexpr kFastWindows = 20;
  // The frames after a change of the level are not of the level itself: all the tiles are read again.
  static uint32_t constexpr kSettlingFrames = 60;
  static double constexpr kCoolingSeconds = 60.0;

private:
  void SetOwnLevel(DetailLevel level);
  void GiveUpLevel();
  void ResetWindow();

  std::optional<DetailLevel> m_fixed = DetailLevel::High;
  DetailLevel m_level = DetailLevel::High;
  DetailLevel m_max = DetailLevel::High;
  // The levels above it were too much for the phone: not tried again, also when the user switches the automatic mode
  // off and on.
  DetailLevel m_learnedMax = DetailLevel::High;

  Heat m_heat = Heat::Normal;
  DetailLevel m_heatLimit = DetailLevel::High;
  double m_heatTime = 0.0;

  uint32_t m_settlingFrames = 0;
  uint32_t m_frames = 0;
  uint32_t m_slowFrames = 0;
  uint32_t m_fastFrames = 0;
  uint32_t m_slowWindows = 0;
  uint32_t m_fastWindows = 0;
};

/// What the user chose, and what is known of the phone.
struct DetailMode
{
  /// Called on the rendering thread with the level that is drawn from now on and the one for the next start.
  using Listener = std::function<void(DetailLevel level, DetailLevel levelToKeep)>;

  /// Not set: automatic.
  std::optional<DetailLevel> m_fixed;
  /// The level that the last run came to, for the automatic mode.
  std::optional<DetailLevel> m_kept;
  uint64_t m_memoryBytes = 0;
  Listener m_listener;
};

std::string DebugPrint(DetailLevel level);
std::string DebugPrint(Heat heat);
}  // namespace df
