#include "map/hazard_mark.hpp"

#include "drape_frontend/color_constants.hpp"
#include "drape_frontend/shape_view_params.hpp"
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

// Reserved severity colour constants (SCA-47 Rev B §3.6). Defined in the styles'
// `colors` block and packed into every style variant, both light and dark.
df::ColorConstant constexpr kScarCritical = "ScarHazardCritical";
df::ColorConstant constexpr kScarWarning = "ScarHazardWarning";
df::ColorConstant constexpr kScarCaution = "ScarHazardCaution";
df::ColorConstant constexpr kScarInfo = "ScarHazardInfo";
df::ColorConstant constexpr kScarNeutral = "ScarHazardNeutral";

float constexpr kSeverityRingRadius = 12.0f;
float constexpr kSeverityRingOutlineWidth = 1.5f;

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

// static
df::ColorConstant HazardMark::SeverityColor(Type type)
{
  // §3.6 mapping: accident -> Critical; police & mobile camera -> Warning;
  // fixed camera -> Caution; traffic jam -> Info; barrier/other -> Neutral.
  switch (type)
  {
  case Type::Accident: return kScarCritical;
  case Type::MobileCamera:
  case Type::Police: return kScarWarning;
  case Type::FixedCamera: return kScarCaution;
  case Type::TrafficJam: return kScarInfo;
  case Type::Hazard: return kScarNeutral;
  case Type::Count: UNREACHABLE();
  }
  UNREACHABLE();
}

drape_ptr<df::UserPointMark::ColoredSymbolZoomInfo> HazardMark::GetColoredSymbols() const
{
  auto const vs = static_cast<float>(df::VisualParams::Instance().GetVisualScale());

  df::ColoredSymbolViewParams params;
  params.m_anchor = dp::Center;
  params.m_shape = df::ColoredSymbolViewParams::Shape::Circle;
  params.m_radiusInPixels = kSeverityRingRadius * vs;
  params.m_sizeInPixels = m2::PointF(kSeverityRingRadius * 2.0f, kSeverityRingRadius * 2.0f) * vs;
  params.m_color = df::GetColorConstant(SeverityColor(m_hazardType));
  params.m_outlineColor = dp::Color::White();
  params.m_outlineWidth = kSeverityRingOutlineWidth * vs;
  params.m_depthTestEnabled = false;

  auto info = make_unique_dp<df::UserPointMark::ColoredSymbolZoomInfo>();
  info->m_zoomInfo[kWorldZoomLevel] = params;
  return info;
}
