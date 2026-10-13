#include "map/parking_mark.hpp"

#include "drape/pointers.hpp"

namespace
{
// Pre-built atlas symbol for a parking bookmark (data/symbols/<density>/<theme>/
// symbols.xml); using it avoids an atlas regeneration pass.
char const * const kSymbolParking = "bookmark-parking-m";
}  // namespace

ParkingMark::ParkingMark(m2::PointD const & ptOrg) : UserMark(ptOrg, UserMark::Type::PARKING) {}

drape_ptr<df::UserPointMark::SymbolNameZoomInfo> ParkingMark::GetSymbolNames() const
{
  auto info = make_unique_dp<df::UserPointMark::SymbolNameZoomInfo>();
  info->emplace(kMinZoom, kSymbolParking);
  return info;
}
