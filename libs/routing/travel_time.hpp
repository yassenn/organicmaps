#pragma once

#include "geometry/point2d.hpp"

#include <cstdint>
#include <memory>
#include <optional>
#include <vector>

namespace routing
{
// Usual travel time of a car route: driving time from the speed model plus what the model does not
// know, waiting at traffic lights and the usual traffic of big cities at that hour. All of it comes
// from the maps and the clock, so it works offline. It is an average and not live traffic.

/// A big city: its usual traffic slows down the roads within |m_radiusM|.
struct CongestedCity
{
  m2::PointD m_center;  // mercator
  double m_radiusM = 0.0;
  // How much longer than on empty roads a drive in the city takes on average, 0.4 = 40%.
  double m_delayShare = 0.0;
};

/// \returns nullopt for a place too small to have usual traffic jams.
std::optional<CongestedCity> MakeCongestedCity(m2::PointD const & center, uint64_t population);

/// Traffic at local |hour| [0, 24) of |weekday| (0 = Sunday) as a share of the city's average delay.
double GetTrafficLevel(int weekday, double hour);

/// Local date and hour of a moment.
struct LocalMoment
{
  int m_weekday = 0;  // 0 = Sunday
  double m_hour = 0.0;
  int m_monthday = 1;
};
LocalMoment ToLocalMoment(int64_t unixTime);

class DriveHistory;

/// Adds up the time of a route piece by piece, from its start.
class TravelTime
{
public:
  struct Piece
  {
    m2::PointD m_end;  // mercator
    double m_lengthM = 0.0;
    double m_drivingS = 0.0;
    // False for ferries and other parts without road traffic.
    bool m_isRoad = true;
    bool m_hasLightsAtEnd = false;
  };

  TravelTime(std::vector<CongestedCity> cities, LocalMoment const & departure,
             std::shared_ptr<DriveHistory const> history = {});

  /// \returns time from the start of the route to the end of |piece|.
  double Add(Piece const & piece);

  double GetTimeS() const { return m_timeS; }
  /// Without what was learned from the drives.
  double GetCalculatedTimeS() const { return m_calculatedS; }
  size_t GetLightsCount() const { return m_lightsCount; }

private:
  double GetCityDelayShare(m2::PointD const & point) const;
  LocalMoment GetMoment() const;

  std::vector<CongestedCity> const m_cities;
  LocalMoment const m_departure;
  std::shared_ptr<DriveHistory const> const m_history;

  double m_timeS = 0.0;
  double m_calculatedS = 0.0;
  double m_distanceM = 0.0;
  size_t m_lightsCount = 0;
  std::optional<double> m_lastLightsM;
  // The share is looked up once per kCityStepM of road.
  double m_delayShare = 0.0;
  double m_nextCityLookupM = 0.0;
  // What was learned is looked up once per kHistoryStepM.
  double m_learnedFactor = 1.0;
  double m_lastHistoryLookupM = 0.0;
  std::optional<m2::PointD> m_lastHistoryPoint;
};
}  // namespace routing
