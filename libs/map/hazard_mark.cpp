#include "map/hazard_mark.hpp"
#include "map/road_sign_country.hpp"

#include "drape_frontend/color_constants.hpp"
#include "drape_frontend/shape_view_params.hpp"
#include "drape_frontend/visual_params.hpp"

namespace
{
// Real road signs, drawn and packed into the atlases by tools/python/scar_road_signs.py.
// A bridge without a recorded height has no road sign: its glyph stands on a grey plate.
char const * const kSymbolBridge = "scar-hazard-bridge_height";  // bridge with a "?" under it

df::ColorConstant constexpr kScarNeutral = "ScarHazardNeutral";

// Behind the sign of a camera that watches the other side: "not for you".
df::ColorConstant constexpr kScarCamera = "ScarHazardCamera";
// Signs of the atlas are 36 dp; the radar boards are wider than tall in Spain, almost square in Morocco.
m2::PointF constexpr kOtherSideTileSpain = {42.0f, 34.0f};
m2::PointF constexpr kOtherSideTileMorocco = {42.0f, 41.0f};
float constexpr kOtherSideTileCorner = 5.0f;

// 35 dp plate, 1.5 dp outline.
float constexpr kSeverityRingRadius = 17.5f;
float constexpr kSeverityRingOutlineWidth = 1.5f;

int constexpr kWorldZoomLevel = 1;  // Covers every zoom below the next step.
int constexpr kBridgeGlyphMinZoom = 14;
// A bridge without a recorded height: a small dot, then a plate just around its glyph.
float constexpr kBridgeDotScale = 0.35f;
float constexpr kBridgePlateScale = 0.75f;

df::ColoredSymbolViewParams MakePlateParams(float scale)
{
  auto const vs = static_cast<float>(df::VisualParams::Instance().GetVisualScale());
  float const radius = kSeverityRingRadius * scale;

  df::ColoredSymbolViewParams params;
  params.m_anchor = dp::Center;
  params.m_shape = df::ColoredSymbolViewParams::Shape::Circle;
  params.m_radiusInPixels = radius * vs;
  params.m_sizeInPixels = m2::PointF(radius * 2.0f, radius * 2.0f) * vs;
  params.m_color = df::GetColorConstant(kScarNeutral);
  params.m_outlineColor = dp::Color::White();
  params.m_outlineWidth = kSeverityRingOutlineWidth * vs;
  params.m_depthTestEnabled = false;
  return params;
}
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

void HazardMark::SetHeading(int heading)
{
  SetDirty();
  m_heading = heading;
}

void HazardMark::SetOtherSide(bool otherSide)
{
  SetDirty();
  m_otherSide = otherSide;
}

drape_ptr<df::UserPointMark::SymbolNameZoomInfo> HazardMark::GetSymbolNames() const
{
  auto info = make_unique_dp<df::UserPointMark::SymbolNameZoomInfo>();
  info->emplace(m_hazardType == Type::BridgeWithoutHeight ? kBridgeGlyphMinZoom : kMinZoom,
                SymbolName(m_hazardType, IsMoroccanRoad(GetPivot())));
  return info;
}

// static
bool HazardMark::IsCamera(Type type)
{
  return type == Type::FixedCamera || type == Type::MobileCamera || type == Type::RedLightCamera ||
         type == Type::WatchedStretch || type == Type::MotorwayCamera;
}

// static
char const * HazardMark::SymbolName(Type type, bool isMoroccan)
{
  switch (type)
  {
  case Type::FixedCamera:
  case Type::MobileCamera: return RadarSignName(isMoroccan);
  case Type::MotorwayCamera: return isMoroccan ? RadarSignName(isMoroccan) : "scar-sign-radar_es_motorway";
  case Type::Police: return "scar-sign-police";
  case Type::Accident: return "scar-sign-accident";
  case Type::Hazard:
  case Type::UnsuitableForTrucks: return "scar-sign-hazard";
  case Type::TrafficJam: return "scar-sign-traffic_jam";
  case Type::RedLightCamera: return "scar-sign-red_light_camera";
  case Type::Roadworks: return "scar-sign-roadworks";
  case Type::Closure: return "scar-sign-closure";
  case Type::Weather: return "scar-sign-weather";
  case Type::Obstacle: return "scar-sign-obstacle";
  case Type::DangerZone: return "scar-sign-danger_zone";
  case Type::Surveillance: return "scar-sign-surveillance";
  case Type::PossibleRadar:
  case Type::WatchedStretch: return isMoroccan ? "scar-sign-possible_radar_ma" : "scar-sign-possible_radar_es";
  case Type::NoTrucks: return "scar-sign-truck_limit";
  case Type::MaxHeight: return "scar-sign-max_height";
  case Type::MaxWeight: return "scar-sign-max_weight";
  case Type::MaxAxleWeight: return "scar-sign-max_axle_weight";
  case Type::MaxLength: return "scar-sign-max_length";
  case Type::MaxWidth: return "scar-sign-max_width";
  case Type::BridgeWithoutHeight: return kSymbolBridge;
  case Type::Count: UNREACHABLE();
  }
  UNREACHABLE();
}

drape_ptr<df::UserPointMark::ColoredSymbolZoomInfo> HazardMark::GetColoredSymbols() const
{
  auto info = make_unique_dp<df::UserPointMark::ColoredSymbolZoomInfo>();
  if (m_hazardType == Type::BridgeWithoutHeight)
  {
    for (auto const & [zoom, scale] :
         {std::pair(kWorldZoomLevel, kBridgeDotScale), std::pair(kBridgeGlyphMinZoom, kBridgePlateScale)})
      info->m_zoomInfo[zoom] = MakePlateParams(scale);
    return info;
  }
  if (!IsCamera(m_hazardType) || !m_otherSide)
    return nullptr;

  auto const vs = static_cast<float>(df::VisualParams::Instance().GetVisualScale());
  bool const isTall = m_hazardType != Type::RedLightCamera && IsMoroccanRoad(GetPivot());
  df::ColoredSymbolViewParams params;
  params.m_anchor = dp::Center;
  params.m_shape = df::ColoredSymbolViewParams::Shape::RoundedRectangle;
  params.m_sizeInPixels = (isTall ? kOtherSideTileMorocco : kOtherSideTileSpain) * vs;
  params.m_radiusInPixels = kOtherSideTileCorner * vs;
  params.m_color = df::GetColorConstant(kScarCamera);
  params.m_outlineColor = dp::Color::White();
  params.m_outlineWidth = kSeverityRingOutlineWidth * vs;
  params.m_depthTestEnabled = false;
  // Never displaced, like the sign itself.
  info->m_needOverlay = false;
  info->m_zoomInfo[kWorldZoomLevel] = params;
  return info;
}
