#include "map/nearby_mark.hpp"

#include "base/assert.hpp"
#include "drape/pointers.hpp"

namespace
{
// Pre-built atlas symbols (data/symbols/<density>/<theme>/symbols.xml); using them
// avoids an atlas regeneration pass. Fuel gets the pump glyph, medical SOS points
// the cross, and everything else the generic bookmark pin.
char const * const kSymbolFuel = "bookmark-gas-m";
char const * const kSymbolMedical = "bookmark-medicine-m";
char const * const kSymbolGeneric = "bookmark-default-m";
}  // namespace

NearbyMark::NearbyMark(m2::PointD const & ptOrg) : UserMark(ptOrg, UserMark::Type::NEARBY) {}

void NearbyMark::SetPlaceId(std::string const & placeId)
{
  SetDirty();
  m_placeId = placeId;
}

std::string const & NearbyMark::GetPlaceId() const { return m_placeId; }

void NearbyMark::SetKind(Kind kind)
{
  SetDirty();
  m_kind = kind;
}

drape_ptr<df::UserPointMark::SymbolNameZoomInfo> NearbyMark::GetSymbolNames() const
{
  auto info = make_unique_dp<df::UserPointMark::SymbolNameZoomInfo>();
  info->emplace(kMinZoom, SymbolName(m_kind));
  return info;
}

// static
char const * NearbyMark::SymbolName(Kind kind)
{
  switch (kind)
  {
  case Kind::Fuel: return kSymbolFuel;
  case Kind::SosDefibrillator:
  case Kind::SosDoctor:
  case Kind::SosHospital: return kSymbolMedical;
  case Kind::SosEmergencyPhone:
  case Kind::SosFireStation:
  case Kind::SosPolice:
  case Kind::SosOther: return kSymbolGeneric;
  case Kind::Count: UNREACHABLE();
  }
  UNREACHABLE();
}