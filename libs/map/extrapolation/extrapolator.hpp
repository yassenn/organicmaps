#pragma once

#include "map/extrapolation/motion_predictor.hpp"

#include "platform/location.hpp"

#include <chrono>
#include <cstdint>
#include <functional>
#include <memory>

namespace extrapolation
{
/// \brief Returns extrapolated position after |point2| in |timeAfterPoint2Ms|.
/// \note |timeAfterPoint2Ms| should be reasonably small (several seconds maximum).
location::GpsInfo LinearExtrapolation(location::GpsInfo const & gpsInfo1, location::GpsInfo const & gpsInfo2,
                                      uint64_t timeAfterPoint2Ms);

/// \returns true if linear extrapolation based on |info1| and |info2| should be done.
/// \param info1 location information about point gotten before last one.
/// \param info2 the latest location information.
bool AreCoordsGoodForExtrapolation(location::GpsInfo const & info1, location::GpsInfo const & info2);

/// \brief Calls back about five times a second with the place where the marker of the car should be, see MotionPredictor.
///
/// The calls go on in even steps when a new fix comes: in uneven ones the marker would drive unevenly. They end
/// |kMaxExtrapolationTimeMs| after the last fix.
/// \note Everything is done on the gui thread, the background one only waits.
class Extrapolator
{
public:
  using ExtrapolatedLocationUpdateFn = std::function<void(location::GpsInfo const &)>;

  // |kMaxExtrapolationTimeMs| is time in milliseconds showing how long location will be
  // extrapolated after last location gotten from GPS.
  static uint64_t constexpr kMaxExtrapolationTimeMs = 2000;
  static uint64_t constexpr kExtrapolationPeriodMs = 200;
  // The place is the one a bit later: the marker needs some time to get there, see kPositionUpdateDurationSec.
  static uint64_t constexpr kLookAheadMs = 200;

  /// \param update is a function which is called with params according to extrapolated position.
  /// |update| will be called on gui thread.
  /// \param road is what the car follows. May be null.
  explicit Extrapolator(ExtrapolatedLocationUpdateFn const & update, std::unique_ptr<Road> road = nullptr);

  /// Should be called from gui thread when new data from gps is available.
  void OnLocationUpdate(location::GpsInfo const & gpsInfo);

  enum class Mode
  {
    Off,      // Positions are passed on as they are.
    Driving,  // Predicted when faster than a pedestrian.
    Always
  };
  void SetMode(Mode mode) { m_mode = mode; }

  /// \returns true if positions after |info| are predicted in this |mode|.
  static bool IsPredicted(Mode mode, location::GpsInfo const & info);

private:
  using Clock = std::chrono::steady_clock;

  void Update();
  void ScheduleUpdate();

  Mode m_mode = Mode::Driving;
  ExtrapolatedLocationUpdateFn m_extrapolatedLocationUpdate;
  std::unique_ptr<Road> m_road;
  MotionPredictor m_predictor;

  location::GpsInfo m_lastGpsInfo;
  Clock::time_point m_lastGpsInfoTime;
  Clock::time_point m_nextUpdateTime;
  bool m_isRunning = false;
};
}  // namespace extrapolation
