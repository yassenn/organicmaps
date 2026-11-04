#include "routing/drive_style/drive_style.hpp"

#include "base/assert.hpp"

#include <algorithm>
#include <sstream>

namespace routing
{
namespace drivestyle
{
namespace
{
// Fun: steer away from fast, sterile roads. Motorways are the least fun and the most traffic-heavy,
// so they get the strongest penalty; link/primary roads get a milder one. The values are deliberately
// below the alt-route rejection threshold (IsAlternativeEtaAcceptable) for typical road mixes so a
// fun route still shows up next to the fastest one.
double constexpr kFunMotorwayPenalty = 1.8;
double constexpr kFunMotorwayLinkPenalty = 1.35;
double constexpr kFunPrimaryPenalty = 1.15;
double constexpr kFunInCityPenalty = 1.1;
// Curvy roads are the point of a "fun" drive: a fully curvy road is up to kFunCurvinessGain cheaper.
double constexpr kFunCurvinessGain = 0.6;
// A road gaining the reference climb every km is up to kFunClimbGain cheaper (mountains).
double constexpr kFunClimbRefM = 60.0;
double constexpr kFunClimbGain = 0.5;

// Relaxing: reward scenery, penalise turns (a scenic cruise is smooth, not twisty) and motorways.
double constexpr kRelaxScenicGain = 0.9;
double constexpr kRelaxScenicMaxUnits = 2.0;  // so the scenic discount never exceeds 1 + gain*max.
double constexpr kRelaxCurvinessPenalty = 0.8;
double constexpr kRelaxMotorwayPenalty = 1.4;
double constexpr kRelaxInCityPenalty = 1.05;

double Clamp01(double v) { return std::clamp(v, 0.0, 1.0); }

/// Preference weight of a scenic bitmask, summing per-feature contributions so a coast road through a
/// park outranks a plain forest road.
double ScenicUnits(ScenicMask mask)
{
  double units = 0.0;
  if (mask & kScenicViewpoint)
    units += 1.0;
  if (mask & kScenicProtected)
    units += 0.9;
  if (mask & kScenicPark)
    units += 0.8;
  if (mask & kScenicWater)
    units += 0.7;
  if (mask & kScenicForest)
    units += 0.5;
  if (mask & kScenicRidge)
    units += 0.5;
  return units;
}

double FunFactor(SegmentTraits const & t)
{
  double f = 1.0;
  if (t.hasHighwayType)
  {
    switch (t.highwayType)
    {
    case HighwayType::HighwayMotorway:
    case HighwayType::HighwayTrunk: f *= kFunMotorwayPenalty; break;
    case HighwayType::HighwayMotorwayLink:
    case HighwayType::HighwayTrunkLink: f *= kFunMotorwayLinkPenalty; break;
    case HighwayType::HighwayPrimary:
    case HighwayType::HighwayPrimaryLink: f *= kFunPrimaryPenalty; break;
    default: break;
    }
  }
  // Curvy and climbing roads are the point of a "fun" drive, so they get cheaper (divide): a fully
  // curvy road is down to 1/(1+gain) of its normal weight.
  f /= 1.0 + kFunCurvinessGain * Clamp01(t.curviness);
  f /= 1.0 + kFunClimbGain * Clamp01(t.climbPerKmM / kFunClimbRefM);
  if (t.isInCity)
    f *= kFunInCityPenalty;
  return f;
}

double RelaxingFactor(SegmentTraits const & t)
{
  double f = 1.0;
  double const units = std::min(ScenicUnits(t.scenic), kRelaxScenicMaxUnits);
  f /= 1.0 + kRelaxScenicGain * units;
  f *= 1.0 + kRelaxCurvinessPenalty * Clamp01(t.curviness);
  if (t.hasHighwayType && (t.highwayType == HighwayType::HighwayMotorway || t.highwayType == HighwayType::HighwayTrunk))
    f *= kRelaxMotorwayPenalty;
  if (t.isInCity)
    f *= kRelaxInCityPenalty;
  return f;
}
}  // namespace

double CalcWeightFactor(DriveStyle style, SegmentTraits const & traits)
{
  switch (style)
  {
  case DriveStyle::Normal: return 1.0;
  case DriveStyle::Fun: return FunFactor(traits);
  case DriveStyle::Relaxing: return RelaxingFactor(traits);
  }
  UNREACHABLE();
}

std::string DebugPrint(DriveStyle style)
{
  switch (style)
  {
  case DriveStyle::Normal: return "Normal";
  case DriveStyle::Fun: return "Fun";
  case DriveStyle::Relaxing: return "Relaxing";
  }
  return "Unknown";
}

std::string DebugPrint(ScenicMask mask)
{
  std::ostringstream ss;
  ss << "Scenic{";
  bool first = true;
  auto const append = [&](char const * name)
  {
    if (!first)
      ss << "|";
    ss << name;
    first = false;
  };
  if (mask & kScenicViewpoint)
    append("viewpoint");
  if (mask & kScenicPark)
    append("park");
  if (mask & kScenicForest)
    append("forest");
  if (mask & kScenicWater)
    append("water");
  if (mask & kScenicProtected)
    append("protected");
  if (mask & kScenicRidge)
    append("ridge");
  if (first)
    append("none");
  ss << "}";
  return ss.str();
}

}  // namespace drivestyle
}  // namespace routing
