#include "map/hazard_mark.hpp"

#include "drape_frontend/visual_params.hpp"

namespace
{
// One pre-built drape symbol per hazard type — all present in the generated
// raster atlases (data/symbols/<density>/<light|dark>/symbols.png), verified for
// light and dark styles. No atlas regeneration and no custom SVG pipeline needed.
char const * const kSymbolFixedCamera = "speedcam-alert-l";
char const * const kSymbolMobileCamera = "speedcam-m";
char const * const kSymbolPolice = "police-m";
char const * const kSymbolAccident = "warning-unpaved_road";
char const * const kSymbolHazard = "cycle_barrier-s";
char const * const kSymbolTrafficJam = "traffic_signals-m";

int constexpr kWorldZoomLevel = 1;
}  // namespace

HazardMark::HazardMark(m2::PointD const & ptOrg) : UserMark(ptOrg, UserMark::Type::HAZARD) {}

void HazardMark::SetHazardId(std::string const & hazardId)
{
  SetDirty();
  m_hazardId = hazardId;
}

std::string const & HazardMark::GetHazardId() const { return m_hazardId; }

void HazardMark::SetHazardType(Type type)
{
  SetDirty();
  m_hazardType = type;
}

drape_ptr<df::UserPointMark::SymbolNameZoomInfo> HazardMark::GetSymbolNames() const
{
  auto info = make_unique_dp<df::UserPointMark::SymbolNameZoomInfo>();
  info->emplace(kWorldZoomLevel, SymbolName(m_hazardType));
  return info;
}

// static
char const * HazardMark::SymbolName(Type type)
{
  switch (type)
  {
  case Type::FixedCamera: return kSymbolFixedCamera;
  case Type::MobileCamera: return kSymbolMobileCamera;
  case Type::Police: return kSymbolPolice;
  case Type::Accident: return kSymbolAccident;
  case Type::Hazard: return kSymbolHazard;
  case Type::TrafficJam: return kSymbolTrafficJam;
  case Type::Count: UNREACHABLE();
  }
  UNREACHABLE();
}
