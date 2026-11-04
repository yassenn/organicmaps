#pragma once

#include "routing_common/vehicle_model.hpp"

#include <cstdint>
#include <string>

namespace routing
{
namespace drivestyle
{
/// User-selectable driving flavour. It is applied as a multiplier on the normal routing weight
/// (Purpose::Weight) only — ETA is always the real time, so a biased route still shows a truthful
/// duration. Normal keeps the plain route; Fun favours curvy, climbing roads away from motorways;
/// Relaxing favours scenic roads (parks, water, forest, viewpoints) with few turns.
///
/// These are routing-time heuristics, not a physical model: they scale the weight that the vehicle
/// model already produced, so avoided/toll/eco/vehicle preferences and every other cost (surface,
/// traffic, climb) keep applying unchanged.
enum class DriveStyle : uint8_t
{
  Normal,
  Fun,
  Relaxing
};

/// A small bitmask describing why a road is scenic, derived from its OSM types at load time
/// (see RoadGeometry). Many segments share one classification, so it is packed, not scored.
using ScenicMask = uint16_t;

constexpr ScenicMask kScenicNone = 0;
constexpr ScenicMask kScenicViewpoint = 1u << 0;  ///< tourism=viewpoint / attraction / camp_site
constexpr ScenicMask kScenicPark = 1u << 1;       ///< leisure=park / garden / common
constexpr ScenicMask kScenicForest = 1u << 2;     ///< landuse=forest / natural=wood
constexpr ScenicMask kScenicWater = 1u << 3;      ///< natural=water / bay / beach / coastline
constexpr ScenicMask kScenicProtected = 1u << 4;  ///< leisure=nature_reserve / boundary=protected_area
constexpr ScenicMask kScenicRidge = 1u << 5;      ///< natural=peak / bare_rock / scrub / wetland

/// Everything the scorer needs about one segment, gathered from RoadGeometry so this package stays
/// independent of the road graph internals (rebase hygiene).
struct SegmentTraits
{
  double distanceM = 0.0;
  /// 0 = straight, ~1 = very curvy. Mean turn angle per metre, normalised.
  double curviness = 0.0;
  /// Cumulative absolute altitude gain along the segment, per kilometre (>= 0).
  double climbPerKmM = 0.0;
  bool hasHighwayType = false;
  HighwayType highwayType = HighwayType::HighwayResidential;
  bool isInCity = false;
  ScenicMask scenic = kScenicNone;
};

/// Weight multiplier for |style|. Always 1.0 for DriveStyle::Normal, and callers must only apply it
/// to Purpose::Weight. The returned value is finite and positive.
double CalcWeightFactor(DriveStyle style, SegmentTraits const & traits);

std::string DebugPrint(DriveStyle style);
std::string DebugPrint(ScenicMask mask);

}  // namespace drivestyle
}  // namespace routing
