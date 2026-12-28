#pragma once

#include "routing/travel_time.hpp"

#include "geometry/point2d.hpp"

#include <array>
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
  struct Sums;

  /// \returns the key of a road, in one direction, on a weekday in some hours.
  static Key MakeKey(m2::PointD const & from, m2::PointD const & to, LocalMoment const & moment);
  static size_t GetMonthPart(LocalMoment const & moment);
  static Sums MakeSums(Key key);

  /// \returns by how much |times| has changed. The latest |memoryS| seconds make its ratio.
  static Times Update(Times & times, double calculatedS, double actualS, double memoryS);
  void AddToSums(Key key, Times const & change);
  void RebuildSums();
  Times GetSum(Key key) const;
  /// Everything but the part of the month.
  double GetPlaceFactor(Key key) const;

  mutable std::mutex m_mutex;
  bool m_isEnabled = true;
  std::unordered_map<Key, Times> m_roads;
  // Of the areas, hours and roads: always the exact sums of |m_roads|.
  std::unordered_map<Key, Times> m_sums;
  std::array<Times, 3> m_monthParts;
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
  m2::PointD m_tripPlace;
  bool m_hasDeparted = false;
  // Where and when the car was before it moved the last time.
  m2::PointD m_lastPlace;
  double m_lastMoveTime = 0.0;
  size_t m_unsavedCount = 0;
};
}  // namespace routing
