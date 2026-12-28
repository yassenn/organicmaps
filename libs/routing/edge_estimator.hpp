#pragma once

#include "routing/drive_style/drive_style.hpp"
#include "routing/segment.hpp"
#include "routing/vehicle_mask.hpp"

#include "routing_common/num_mwm_id.hpp"
#include "routing_common/vehicle_model.hpp"

#include "geometry/latlon.hpp"
#include "geometry/point_with_altitude.hpp"

#include <algorithm>
#include <functional>
#include <memory>
#include <utility>

class DataSource;

namespace routing
{
namespace truck
{
class RoadLimits;
}
class RoadGeometry;
class TrafficStash;

class EdgeEstimator
{
public:
  enum class Purpose
  {
    Weight,
    ETA
  };

  /// \brief Calculation strategy. Normal — full road model (speed, traffic, penalties, climb).
  /// DistanceBiased — roads whose Normal weight speed is at or above the per-vehicle
  /// |distanceBiasCapSpeedKMpH| are ranked purely by distance (weight = distance / cap), while
  /// slower roads keep their Normal weight, so the search yields the shortest chain of reasonable
  /// roads without gaining from segments the model considers unreasonably slow (tracks, footways,
  /// steps, bad surfaces — see issue #12953). Weights never drop below distance / cap and thus
  /// below distance / GetMaxWeightSpeedMpS(), so CalcHeuristic() stays admissible and may even
  /// divide by the cap where no faster-priced edges exist (see |tightAllowed| there).
  /// Non-segment penalties applied at the graph layer (u-turn, ferry, etc. in
  /// IndexGraph::CalculateEdgeWeight) still take effect. Used to compute a reasonable,
  /// distance-biased alternative alongside the normal route.
  /// FuelEfficient — biases the Normal |weight| (time) away from both very slow segments (idling,
  /// traffic, stop-and-go: worst real-world fuel economy) and very fast ones (aerodynamic drag
  /// dominates above ~90 km/h), via a quadratic penalty centered on a cruising speed that is a
  /// reasonable fuel-efficiency sweet spot. This is a routing-time proxy, not a physical fuel model;
  /// it scales the Normal weight rather than replacing it, so every other cost already in that
  /// weight (traffic, climb, surface) still applies. ETA stays the real time, same as DistanceBiased.
  enum class Strategy
  {
    Normal,
    DistanceBiased,
    FuelEfficient
  };

  EdgeEstimator(double maxWeightSpeedKMpH, double distanceBiasCapSpeedKMpH, SpeedKMpH const & offroadSpeedKMpH,
                DataSource * dataSourcePtr = nullptr, std::shared_ptr<NumMwmIds> numMwmIds = nullptr);
  virtual ~EdgeEstimator() = default;

  /// |tightHeuristicAllowed| == false keeps CalcHeuristic() on the loose max-speed bound even under
  /// DistanceBiased. Needed when guides are attached: guides edges are priced at max speed
  /// (see GuidesGraph::CalcSegmentWeight), i.e. cheaper per meter than the cap.
  void SetStrategy(Strategy strategy, bool tightHeuristicAllowed = true)
  {
    m_strategy = strategy;
    m_tightHeuristicAllowed = tightHeuristicAllowed;
  }
  Strategy GetStrategy() const { return m_strategy; }

  /// Drive-style bias (Fun/Relaxing), applied by the car estimator on top of the vehicle model's
  /// normal weight for Purpose::Weight only. Independent of Strategy — Normal means "no bias".
  void SetDriveStyle(drivestyle::DriveStyle style) { m_driveStyle = style; }
  drivestyle::DriveStyle GetDriveStyle() const { return m_driveStyle; }

  /// Makes roads which the driver's truck may not pass a last resort, for Purpose::Weight only. Null for no truck.
  void SetTruckLimits(std::shared_ptr<truck::RoadLimits> limits) { m_truckLimits = std::move(limits); }
  bool HasTruckLimits() const { return m_truckLimits != nullptr; }

  using RoadGetter = std::function<RoadGeometry const &(Segment const &)>;
  /// Extra weight in seconds for coming from |from| onto |to| with a limit that |from| does not have. Counted once per
  /// limit, however many segments it has: else the route avoids drawn points instead of limits, and takes a detour of
  /// any length around a long ban. Null |from| means a road without limits.
  double GetTruckEntryPenalty(Segment const * from, Segment const & to, RoadGetter const & getRoad) const;
  /// Extra weight in seconds of |segment| itself, small: it keeps the limited part of the route short. It is a part of
  /// CalcSegmentWeight().
  double GetTruckPenalty(Segment const & segment, RoadGeometry const & road) const
  {
    return m_truckLimits ? CalcTruckPenalty(segment, road) : 0.0;
  }

  /// \brief Transit alternative route bias, applied to the routing weight only (Purpose::Weight,
  /// ETA stays the real time): scales walking legs and adds a fixed penalty per boarding, to favour
  /// an alternative with less walking and fewer transfers (e.g. a direct bus over subway + walk).
  /// Defaults to no bias (factor 1.0, penalty 0).
  void SetTransitAltFactors(double walkWeightFactor, double boardingPenaltyS)
  {
    m_transitWalkWeightFactor = walkWeightFactor;
    m_transitAltBoardingPenaltyS = boardingPenaltyS;
  }
  double GetTransitWalkWeightFactor() const { return m_transitWalkWeightFactor; }
  double GetTransitAltBoardingPenaltyS() const { return m_transitAltBoardingPenaltyS; }

  /// A* heuristic: straight-line time at the maximum possible speed. Under Strategy::DistanceBiased
  /// every estimator weight is >= distance / cap, so when the caller guarantees the search sees no
  /// edges priced by other models (leap edges and precomputed cross-mwm weights in
  /// WorldGraphMode::LeapsOnly, guides edges — see SetStrategy), |tightAllowed| == true divides by
  /// the cap instead, keeping the heuristic admissible while much tighter.
  double CalcHeuristic(ms::LatLon const & from, ms::LatLon const & to, bool tightAllowed = false) const;
  // Estimates time in seconds it takes to go from point |from| to point |to| along a leap (fake)
  // edge |from|-|to| using real features.
  // Note 1. The result of the method should be used if it's necessary to add a leap (fake) edge
  // (|from|, |to|) in road graph.
  // Note 2. In WorldGraphMode::LeapsOnly, CalcHeuristic(|from|, |to|) must be less than or equal to
  // this result. The loose max-speed heuristic used in that mode provides this bound.
  // Note 3. It's assumed here that CalcLeapWeight(p1, p2) == CalcLeapWeight(p2, p1).
  double CalcLeapWeight(ms::LatLon const & from, ms::LatLon const & to, NumMwmId mwmId = kFakeNumMwmId);

  double GetMaxWeightSpeedMpS() const;

  // Estimates time in seconds it takes to go from point |from| to point |to| along direct fake edge.
  double CalcOffroad(ms::LatLon const & from, ms::LatLon const & to, Purpose purpose) const;

  virtual double CalcSegmentWeight(Segment const & segment, RoadGeometry const & road, Purpose purpose,
                                   time_t arrivalTime = 0) const = 0;
  virtual double GetUTurnPenalty(Purpose purpose) const = 0;
  virtual double GetFerryLandingPenalty(Purpose purpose) const = 0;
  /// Penalty for switching to another road at a junction, by |turnAngleDeg| in [0, 180]
  /// (0 = straight on). Defaults to none.
  virtual double GetTurnPenalty(Purpose /* purpose */, double /* turnAngleDeg */) const { return 0.0; }

  /// Car turn cost in seconds: free up to 30 deg, 8 s at 90 deg, 15 s at 180 deg (piecewise linear).
  /// Keeps the router from trading a straight road for a zig-zag through side streets to save a few
  /// seconds of modelled time that the extra turns never actually give back.
  static double CalcCarTurnPenaltySec(double turnAngleDeg);

  static std::shared_ptr<EdgeEstimator> Create(VehicleType vehicleType, double maxWeighSpeedKMpH,
                                               SpeedKMpH const & offroadSpeedKMpH,
                                               std::shared_ptr<TrafficStash> trafficStash, DataSource * dataSourcePtr,
                                               std::shared_ptr<NumMwmIds> numMwmIds);

  static std::shared_ptr<EdgeEstimator> Create(VehicleType vehicleType, VehicleModelInterface const & vehicleModel,
                                               std::shared_ptr<TrafficStash> trafficStash, DataSource * dataSourcePtr,
                                               std::shared_ptr<NumMwmIds> numMwmIds);

protected:
  /// Applies Strategy::DistanceBiased or Strategy::FuelEfficient to a Normal |weight|. DistanceBiased:
  /// roads not slower than the cap tie by pure distance, slower ones keep their full cost.
  /// FuelEfficient: scales |weight| by a quadratic penalty centered on kFuelEfficientSpeedMpS (see
  /// Strategy). No-op for Purpose::ETA and Strategy::Normal.
  double ApplyStrategy(Purpose purpose, double weight, double distanceM) const
  {
    if (purpose != Purpose::Weight)
      return weight;
    if (m_strategy == Strategy::DistanceBiased)
      return std::max(weight, distanceM * m_distanceBiasSecPerM);
    if (m_strategy == Strategy::FuelEfficient && weight > 0.0)
    {
      double const speedMpS = distanceM / weight;
      double const relDiff = (speedMpS - kFuelEfficientSpeedMpS) / kFuelEfficientSpeedMpS;
      return weight * (1.0 + kFuelPenaltyCoeff * relDiff * relDiff);
    }
    return weight;
  }

private:
  double CalcTruckPenalty(Segment const & segment, RoadGeometry const & road) const;

  // ~72 km/h: a commonly cited real-world fuel-efficiency sweet spot for a car (EPA/DOE city-vs-
  // highway data puts the knee of the curve around 50-80 km/h; aero drag then grows with speed^2).
  static double constexpr kFuelEfficientSpeedMpS = 20.0;
  // At 2x or 0.5x the sweet-spot speed (relDiff == ±1), the fuel-biased weight is 1.6x Normal —
  // enough to steer the search toward moderate, steady roads without ignoring the real time cost.
  static double constexpr kFuelPenaltyCoeff = 0.6;

  double const m_maxWeightSpeedMpS;
  double const m_distanceBiasSecPerM;
  SpeedKMpH const m_offroadSpeedKMpH;
  Strategy m_strategy = Strategy::Normal;
  drivestyle::DriveStyle m_driveStyle = drivestyle::DriveStyle::Normal;
  bool m_tightHeuristicAllowed = true;
  std::shared_ptr<truck::RoadLimits> m_truckLimits;
  double m_transitWalkWeightFactor = 1.0;
  double m_transitAltBoardingPenaltyS = 0.0;

  // DataSource * m_dataSourcePtr;
  // std::shared_ptr<NumMwmIds> m_numMwmIds;
  // std::unordered_map<NumMwmId, double> m_leapWeightSpeedMpS;

  double ComputeDefaultLeapWeightSpeed() const;
  double GetLeapWeightSpeed(NumMwmId mwmId);
  // double LoadLeapWeightSpeed(NumMwmId mwmId);
};

double GetPedestrianClimbPenalty(EdgeEstimator::Purpose purpose, double tangent, geometry::Altitude altitudeM);
double GetBicycleClimbPenalty(EdgeEstimator::Purpose purpose, double tangent, geometry::Altitude altitudeM);
double GetCarClimbPenalty(EdgeEstimator::Purpose purpose, double tangent, geometry::Altitude altitudeM);

}  // namespace routing
