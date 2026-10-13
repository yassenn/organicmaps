#pragma once

#include "map/user_mark.hpp"

#include <cstdint>

// Parking marks are the runtime icon layer of app.scarpirates.parking (Scar
// Hazard Maps): a single mark for the user's remembered parking spot, refreshed
// by the Android JNI bridge in `parking_marks_jni.cpp`. They are session-scoped —
// the BookmarkManager group for the mark type is cleared and refilled on every
// update, so nothing persists into the user's bookmark list. The spot itself
// lives in the on-device SharedPreferences store on the Android side and is
// re-pushed here on every app start.
class ParkingMark : public UserMark
{
public:
  explicit ParkingMark(m2::PointD const & ptOrg);

  // df::UserPointMark overrides.
  bool SymbolIsPOI() const override { return true; }
  bool IsSymbolSelectable() const override { return true; }
  uint16_t GetPriority() const override { return static_cast<uint16_t>(Priority::Default); }
  int GetMinZoom() const override { return kMinZoom; }

  drape_ptr<df::UserPointMark::SymbolNameZoomInfo> GetSymbolNames() const override;

private:
  // A parking spot is a point of interest at street scale; show it from z10 up.
  static int constexpr kMinZoom = 10;
};
