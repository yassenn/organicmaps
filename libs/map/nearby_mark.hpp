#pragma once

#include "map/user_mark.hpp"

#include <cstdint>
#include <string>

// Nearby marks are the runtime icon layer of app.scarpirates.nearby (Scar Hazard
// Maps): fuel stations and SOS/emergency providers taken from the on-device
// store, refreshed by the Android JNI bridge in `nearby/NearbyMarksJni.cpp`.
//
// Session-scoped: the BookmarkManager group for the mark type is cleared and
// refilled on every update, so nothing persists into the user's bookmarks. The
// rows themselves live in the Android-side store and are re-pushed on every view
// change.
//
// The marks are deliberately not selectable. They carry no place-page payload in
// this wave (the list screens are the detail surface), and a selectable mark with
// no Framework::FillUserMarkInfo case would trip that switch's default CHECK.
class NearbyMark : public UserMark
{
public:
  enum class Kind : uint8_t
  {
    Fuel = 0,
    SosEmergencyPhone,
    SosDefibrillator,
    SosFireStation,
    SosPolice,
    SosHospital,
    SosDoctor,
    SosOther,
    Count
  };

  explicit NearbyMark(m2::PointD const & ptOrg);

  // Client id of the underlying row ("osm-n123456", "stub-*"); lets the Android
  // side dedup what it has already pushed and grow this layer later.
  void SetPlaceId(std::string const & placeId);
  std::string const & GetPlaceId() const;

  void SetKind(Kind kind);
  Kind GetKind() const { return m_kind; }

  // df::UserPointMark overrides.
  bool SymbolIsPOI() const override { return true; }
  bool IsSymbolSelectable() const override { return false; }
  uint16_t GetPriority() const override { return static_cast<uint16_t>(Priority::Default); }
  int GetMinZoom() const override { return kMinZoom; }

  drape_ptr<df::UserPointMark::SymbolNameZoomInfo> GetSymbolNames() const override;

  static char const * SymbolName(Kind kind);

private:
  // Fuel stations and SOS points are street-scale POIs; show them from z9 up so a
  // driver still sees the next one while approaching a junction.
  static int constexpr kMinZoom = 9;

  Kind m_kind = Kind::Fuel;
  std::string m_placeId;
};