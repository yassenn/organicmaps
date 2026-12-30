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

  /// \param isPredicted false: the car stays where the fix was until there is a newer one.
  /// \returns invalid info before the first fix.
  location::GpsInfo Move(double now, Road const * road, bool isPredicted);

  void Reset() { *this = {}; }

private:
  struct State
  {
    m2::PointD m_pt{0.0, 0.0};
    std::optional<double> m_roadM;
    double m_speed = 0.0;
    double m_bearing = 0.0;
  };

  /// \returns the state |timeS| later. Negative times are not supported.
  State Advance(State const & from, double timeS, Road const * road) const;
  void MatchToRoad(Road const * road);

  location::GpsInfo m_lastFix;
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

  // What is drawn.
  std::optional<State> m_drawn;
  double m_drawnTime = 0.0;

  uint64_t m_roadId = 0;
};
}  // namespace extrapolation
