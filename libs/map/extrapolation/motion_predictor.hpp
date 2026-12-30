#pragma once

#include "platform/location.hpp"

#include "geometry/point2d.hpp"

#include <cstdint>
#include <optional>

namespace extrapolation
{
/// \brief The route the car follows, measured in metres from its start.
class Road
{
public:
  struct Point
  {
    m2::PointD m_pt{0.0, 0.0};  // Mercator.
    double m_bearing = 0.0;     // Degrees.
  };

  virtual ~Road() = default;

  /// \returns changes when the distances do not mean the same places any more, 0 if there is no road now.
  virtual uint64_t GetId() const = 0;
  /// \returns how far along the road |info| is, nothing if the car is not on it or drives another way.
  virtual std::optional<double> Find(location::GpsInfo const & info) const = 0;
  virtual std::optional<Point> At(double distM) const = 0;
};

/// \brief Where the marker of a moving car should be drawn between the fixes of the receiver, which come about once a
/// second, late by a different time each and a few metres off.
///
/// The way of the car is estimated from its speed, its acceleration and the time that has passed, along the road or, if
/// there is none, along the arc it drives. What a new fix says about the distance driven corrects the place and the
/// speed. The marker drives after this estimate: it takes up a difference by going somewhat faster or slower for a
/// while. It does not leap and does not turn back.
/// \note Times are seconds of any steady clock.
class MotionPredictor
{
public:
  void OnFix(location::GpsInfo const & info, double now, Road const * road);

  /// \param isPredicted false: the marker is where the last fix was.
  /// \returns invalid info before the first fix.
  location::GpsInfo Move(double now, Road const * road, bool isPredicted);

  /// \returns true if it was faster than a pedestrian not long ago. A car in a jam still is a car.
  bool IsDriving(double now) const { return m_drivingTime && now - *m_drivingTime < kDrivingTimeS; }

private:
  static double constexpr kDrivingTimeS = 10.0;

  struct State
  {
    m2::PointD m_pt{0.0, 0.0};
    std::optional<double> m_roadM;
    double m_speed = 0.0;
    double m_bearing = 0.0;
    bool m_isBearingKnown = false;
  };

  /// \returns the state |timeS| later. Negative times are not supported.
  State Advance(State const & from, double timeS, Road const * road) const;
  void MatchToRoad(Road const * road);
  /// \returns |timestamp| or the one told last, if that is a bit later.
  double KeepTimeGoing(double timestamp);

  location::GpsInfo m_lastFix;
  double m_lastFixTime = 0.0;  // When it came.
  std::optional<double> m_drivingTime;
  // The one which the acceleration was counted from.
  location::GpsInfo m_reference;

  // The estimate: |m_state| at |m_stateTime|.
  State m_state;
  double m_stateTime = 0.0;
  double m_acceleration = 0.0;     // m/s^2
  double m_turnRate = 0.0;         // Degrees per second.
  double m_speedCorrection = 0.0;  // Learned from the distance between the fixes, m/s.
  double m_variance = 0.0;         // Of the place, m^2.
  bool m_wasOutlier = false;
  // The last fix came out of or after an estimate in a tunnel: it may take the car back, and the route went back too.
  bool m_isTold = false;

  // What is drawn.
  std::optional<State> m_drawn;
  double m_drawnTime = 0.0;
  double m_lastTimestamp = 0.0;

  uint64_t m_roadId = 0;
};
}  // namespace extrapolation
