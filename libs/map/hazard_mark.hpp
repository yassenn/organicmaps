#pragma once

#include "map/user_mark.hpp"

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
    Count
  };

  explicit HazardMark(m2::PointD const & ptOrg);

  // Client id of the underlying hazard row ("osm-*", "dgt-*", "r-*"); used by the
  // Android side to dedup proximity alerts and to route place-page actions back.
  void SetHazardId(std::string const & hazardId);
  std::string const & GetHazardId() const;

  void SetHazardType(Type type);
  Type GetHazardType() const { return m_hazardType; }

  // df::UserPointMark overrides.
  bool SymbolIsPOI() const override { return true; }
  bool IsSymbolSelectable() const override { return true; }
  uint16_t GetPriority() const override { return static_cast<uint16_t>(Priority::SpeedCamera); }
  int GetMinZoom() const override { return kMinZoom; }

  drape_ptr<df::UserPointMark::SymbolNameZoomInfo> GetSymbolNames() const override;

  static char const * SymbolName(Type type);

private:
  static int constexpr kMinZoom = 11;

  Type m_hazardType = Type::FixedCamera;
  std::string m_hazardId;
};
