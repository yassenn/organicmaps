#pragma once

#include "map/user_mark.hpp"

#include "drape_frontend/color_constants.hpp"

#include <string>

// Hazard marks are the runtime icon layer of app.scarpirates.hazards (Scar Hazard
// Maps): one mark per hazard from the on-device store, refreshed by the Android
// JNI bridge in `hazard_marks_jni.cpp`. They are session-scoped — the
// BookmarkManager group for the mark type is cleared and refilled on every
// update, so nothing persists into the user's bookmark list.
class HazardMark : public UserMark
{
public:
  enum class Type : uint8_t
  {
    FixedCamera = 0,
    MobileCamera,
    Police,
    Accident,
    Hazard,
    TrafficJam,
    RedLightCamera,
    // Live DGT/SCT DATEX II incident types (import_dgt_live on the backend).
    // Ordinals MUST mirror HazardLayerController.ordinalFor (Java side).
    Roadworks,
    Closure,
    Weather,
    Obstacle,
    // Radar bundles: France's danger zones (never a device position) and traffic CCTV /
    // number-plate readers (watched road, not speed enforcement).
    DangerZone,
    Surveillance,
    // Stretch of road where an official text allows radar checks: never a device position.
    PossibleRadar,
    // Only on a planned route, for the truck entered in the settings: a limit it exceeds, and a
    // bridge whose height nobody recorded.
    TruckLimit,
    BridgeWithoutHeight,
    Count
  };

  explicit HazardMark(m2::PointD const & ptOrg);

  // Client id of the underlying hazard row ("osm-*", "dgt-*", "r-*"); used by the
  // Android side to dedup proximity alerts and to route place-page actions back.
  void SetHazardId(std::string const & hazardId);
  std::string const & GetHazardId() const;

  // A radar the driver marked himself (RadarHere.MARK_PREFIX on the Android side). Tapped, it opens
  // the place page where he removes it. The other cameras open theirs by the rules of hazard_tap.hpp.
  bool IsDriversOwn() const { return m_hazardId.starts_with("local-here-"); }

  void SetHazardType(Type type);
  Type GetHazardType() const { return m_hazardType; }

  // Compass direction (0..359) the camera enforces, or -1 when unknown (most
  // imports). Selects the direction-indicator glyph (SCA traffic-surveillance wave).
  void SetHeading(int heading);
  int GetHeading() const { return m_heading; }

  // The driver answered "other side" for this camera: still drawn (the answer may be wrong),
  // but GREEN instead of red so it reads as "not enforcing you".
  void SetOtherSide(bool otherSide);
  bool IsOtherSide() const { return m_otherSide; }

  // Speed / mobile / red-light cameras: drawn as the red camera glyph with no plate.
  static bool IsCamera(Type type);

  // df::UserPointMark overrides.
  // Not a POI: POI symbols take part in overlay collision and can be hidden by other marks or
  // labels. Hazards must ALWAYS be drawn, so they render as plain (never displaced) quads.
  bool SymbolIsPOI() const override { return false; }
  bool IsMarkAboveText() const override { return true; }
  bool IsSymbolSelectable() const override { return true; }
  uint16_t GetPriority() const override { return static_cast<uint16_t>(Priority::SpeedCamera); }
  int GetMinZoom() const override
  {
    // Quiet: many on a long route, and none of them a warning.
    return m_hazardType == Type::BridgeWithoutHeight ? kBridgeMinZoom : kMinZoom;
  }

  drape_ptr<df::UserPointMark::SymbolNameZoomInfo> GetSymbolNames() const override;

  // Severity ring: a coloured plate drawn behind the hazard glyph, coloured by the
  // reserved severity token (§3.6). Shape/label keep the level separable without hue.
  drape_ptr<df::UserPointMark::ColoredSymbolZoomInfo> GetColoredSymbols() const override;

  static char const * SymbolName(Type type);

  // Reserved severity colour constant (defined in the styles' colours block) that a
  // hazard type maps to, per the approved SCA-47 Rev B §3.6 mapping.
  static df::ColorConstant SeverityColor(Type type);

private:
  // SCA-54 §5: plates-only city view — hazards visible from z7.
  static int constexpr kMinZoom = 7;
  static int constexpr kBridgeMinZoom = 11;

  Type m_hazardType = Type::FixedCamera;
  int m_heading = -1;
  bool m_otherSide = false;
  std::string m_hazardId;
};
