#pragma once

#include "routing/travel_time.hpp"

#include "geometry/point2d.hpp"

#include <cstdint>
#include <functional>
#include <mutex>
#include <optional>
#include <string>
#include <unordered_map>
#include <vector>

namespace routing
{
class Route;

/// Learns from finished drives how much longer or shorter than calculated they really take: on the
/// same road, in the same part of the city, and by hour, weekday and part of the month. Where little
/// is known it falls back to what is known around, and in the end to the calculated time.
/// Every new drive counts, and old ones fade out, so it follows changes. Stays on the device. Thread-safe.
class DriveHistory
{
public:
  /// A driven stretch of road.
  struct Stretch
  {
    m2::PointD m_from;  // mercator
    m2::PointD m_to;
    LocalMoment m_moment;
    // Without anything learned.
    double m_calculatedS = 0.0;
    double m_actualS = 0.0;
  };

  /// A whole drive to the destination, without its places.
  struct Trip
  {
    int64_t m_startTime = 0;     // unix time
    double m_promisedS = 0.0;    // as shown to the driver
    double m_calculatedS = 0.0;  // without anything learned
    double m_actualS = 0.0;

    bool operator==(Trip const &) const = default;
  };

  void Learn(Stretch const & stretch);
  void AddTrip(Trip const & trip);

  /// \returns by how much to multiply the calculated time of the road |from| - |to| at |moment|.
  double GetFactor(m2::PointD const & from, m2::PointD const & to, LocalMoment const & moment) const;

  /// The latest ones, in the order they were driven.
  std::vector<Trip> GetTrips() const;

  /// While disabled nothing is learned or applied, but nothing is forgotten either.
  void SetEnabled(bool enabled);
  bool IsEnabled() const;
  void Erase();

  std::string Serialize() const;
  /// Replaces everything learned. \returns false and changes nothing if |data| is not understood.
  bool Deserialize(std::string const & data);

private:
  struct Times
  {
    double m_calculatedS = 0.0;
    double m_actualS = 0.0;
  };
  using Key = uint64_t;
  struct Keys;

  static Keys MakeKeys(m2::PointD const & from, m2::PointD const & to, LocalMoment const & moment);
  void Add(Key key, double calculatedS, double actualS, double memoryS);
  Times Get(Key key) const;
  /// \returns learned factor, which starts from |prior| and moves away from it as data comes.
  static double Blend(Times const & times, double prior, double priorS);
  /// The same for |times| without its |part|.
  static double BlendRest(Times const & times, Times const & part, double prior, double priorS);
  /// Everything but the part of the month.
  double GetPlaceFactor(Keys const & keys) const;
  void Shrink();

  mutable std::mutex m_mutex;
  bool m_isEnabled = true;
  std::unordered_map<Key, Times> m_times;
  std::vector<Trip> m_trips;
};

/// Watches the navigation and passes what was driven to DriveHistory. Breaks do not count.
class DriveRecorder
{
public:
  /// |onLearned| is called now and then when there is something new to save.
  DriveRecorder(DriveHistory & history, std::function<void()> && onLearned);

  /// |route| is the followed one, already moved to |position|, or nullptr when the car is not on it.
  void OnPosition(Route const * route, m2::PointD const & position, double unixTime);
  void OnRouteChanged() { m_stretch.reset(); }
  void OnArrived(double unixTime);
  /// The navigation is over or goes to another place.
  void OnStopped();

private:
  struct Start
  {
    m2::PointD m_position;
    double m_time = 0.0;
    double m_distanceM = 0.0;
    double m_calculatedS = 0.0;
  };

  DriveHistory & m_history;
  std::function<void()> const m_onLearned;

  std::optional<Start> m_stretch;
  std::optional<DriveHistory::Trip> m_trip;
  double m_tripStart = 0.0;
  bool m_hadBreak = false;
  bool m_hasDeparted = false;
  // Where and when the car was before it moved the last time.
  m2::PointD m_lastPlace;
  double m_lastMoveTime = 0.0;
  size_t m_unsavedCount = 0;
};
}  // namespace routing
