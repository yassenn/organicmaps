#include "map/hazard_mark.hpp"
#include "map/route_highlights.hpp"

#include "drape_frontend/color_constants.hpp"
#include "drape_frontend/shape_view_params.hpp"
#include "drape_frontend/visual_params.hpp"

namespace
{
// One drape symbol per hazard type. The SCA-54 Rev 10 marker spec calls for the
// six Material Symbols glyphs vendored under
// data/styles/<style>/<theme>/symbols/scar-hazard-*.svg; those land in the
// raster atlases after `tools/unix/generate_symbols.sh` (+ skin_generator_tool).
// Until that atlas pass ships, these pre-built atlas names stand in so the plate
// colour work below is independently verifiable.
char const * const kSymbolFixedCamera = "speedcam-alert-l";
char const * const kSymbolMobileCamera = "speedcam-m";
char const * const kSymbolPolice = "police-m";
char const * const kSymbolAccident = "warning-unpaved_road";
char const * const kSymbolHazard = "cycle_barrier-s";
char const * const kSymbolTrafficJam = "traffic_signals-m";
// Stand-in for the red-light type until a dedicated scar-hazard-red_light glyph
// ships with the next atlas pass; a traffic-signal glyph reads correctly at size.
char const * const kSymbolRedLight = "traffic_signals-m";
// Live DGT/SCT incident glyphs. As with the six above, these are stand-in atlas
// names until the dedicated `scar-hazard-<type>.svg` assets land in the raster
// atlas via `tools/unix/generate_symbols.sh`; distinct plate colours (below) keep
// them visually separable on the map today.
// Closure and roadworks have their own glyphs, the same shapes as the report sheet (no-entry disc,
// striped cone), added by tools/python/scar_add_atlas_glyphs.py.
char const * const kSymbolRoadworks = "scar-hazard-roadworks";
char const * const kSymbolClosure = "scar-hazard-closure";
char const * const kSymbolWeather = "warning-unpaved_road"; // weather-warning glyph
char const * const kSymbolObstacle = "cycle_barrier-s";     // obstacle glyph
// Packed by tools/python/scar_hazard_glyphs.py (SVG sources in data/styles/default/*/symbols).
char const * const kSymbolDangerZone = "scar-hazard-danger_zone";    // zone ring + "!"
char const * const kSymbolSurveillance = "scar-hazard-surveillance";  // eye
char const * const kSymbolPossibleRadar = "scar-hazard-possible_radar";  // "?" between radar waves
char const * const kSymbolTruckLimit = "scar-hazard-truck_limit";        // truck
char const * const kSymbolBridge = "scar-hazard-bridge_height";          // bridge with a "?" under it

// Reserved severity colour constants (SCA-47 Rev B §3.6). Defined in the styles'
// `colors` block and packed into every style variant, both light and dark.
df::ColorConstant constexpr kScarCritical = "ScarHazardCritical";
df::ColorConstant constexpr kScarWarning = "ScarHazardWarning";
df::ColorConstant constexpr kScarCaution = "ScarHazardCaution";
df::ColorConstant constexpr kScarInfo = "ScarHazardInfo";
df::ColorConstant constexpr kScarNeutral = "ScarHazardNeutral";

// SCA-54 Rev 10: dedicated identity colour for the mobile speed camera — green
// (#2E7D32 day / #81C784 night). It is deliberately NOT a `scar_severity_*`
// token: the mobile camera is a category (temporary, driver-reported), not a
// severity step, and no other type maps to it.
df::ColorConstant constexpr kScarCamera = "ScarHazardCamera";

// Red-light cameras: dedicated token (same SCA-47 palette family), distinct from
// the fixed-camera Caution token so the two read apart at marker size.
df::ColorConstant constexpr kScarRedLight = "ScarHazardRedLight";

// Green "other side" camera tile: same footprint as the red speedcam-alert-l tile (24 dp).
char const * const kSymbolCameraGlyph = "scar-hazard-fixed_camera";  // white camera, transparent
float constexpr kCameraTileSize = 24.0f;
float constexpr kCameraTileCorner = 4.0f;

// SCA-54 §3 marker spec: 35 dp plate (17.5 dp radius, was 12 px), 1.5 dp outline.
float constexpr kSeverityRingRadius = 17.5f;
float constexpr kSeverityRingOutlineWidth = 1.5f;

// Zoom ladder (SCA-54 §3/§5). The plate scales up as you zoom in; the glyph is
// shown from z11 down, so z<=10 renders as severity-coloured plates only.
int constexpr kWorldZoomLevel = 1;    // base scale entry — covers every zoom <= 12
int constexpr kPlateZoomMid = 13;     // z13-14
int constexpr kPlateZoomLarge = 15;   // z15+
int constexpr kGlyphMinZoom = 11;     // first zoom at which the glyph appears
int constexpr kBridgeGlyphMinZoom = 14;
float constexpr kPlateScaleBase = 1.00f;
float constexpr kPlateScaleMid = 1.10f;
float constexpr kPlateScaleLarge = 1.20f;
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
  // Cameras have no plate, so their red glyph must show from the layer's first zoom.
  // Other types: plates only below z11; the type glyph joins the plate from z11 up (§5).
  if (IsCamera(m_hazardType))
    // Red camera tile; "other side" cameras: the white camera glyph on a green tile (below).
    info->emplace(kMinZoom, m_otherSide ? kSymbolCameraGlyph : SymbolName(m_hazardType));
  else
    info->emplace(m_hazardType == Type::BridgeWithoutHeight ? kBridgeGlyphMinZoom : kGlyphMinZoom,
                  SymbolName(m_hazardType));
  return info;
}

// static
bool HazardMark::IsCamera(Type type)
{
  return type == Type::FixedCamera || type == Type::MobileCamera || type == Type::RedLightCamera;
}

// static
char const * HazardMark::SymbolName(Type type)
{
  // Every camera type uses the red camera glyph (speedcam-alert-l, #F51E30).
  if (IsCamera(type))
    return kSymbolFixedCamera;

  switch (type)
  {
  case Type::FixedCamera: return kSymbolFixedCamera;
  case Type::MobileCamera: return kSymbolMobileCamera;
  case Type::Police: return kSymbolPolice;
  case Type::Accident: return kSymbolAccident;
  case Type::Hazard: return kSymbolHazard;
  case Type::TrafficJam: return kSymbolTrafficJam;
  case Type::RedLightCamera: return kSymbolRedLight;
  case Type::Roadworks: return kSymbolRoadworks;
  case Type::Closure: return kSymbolClosure;
  case Type::Weather: return kSymbolWeather;
  case Type::Obstacle: return kSymbolObstacle;
  case Type::DangerZone: return kSymbolDangerZone;
  case Type::Surveillance: return kSymbolSurveillance;
  case Type::PossibleRadar: return kSymbolPossibleRadar;
  case Type::TruckLimit: return kSymbolTruckLimit;
  case Type::BridgeWithoutHeight: return kSymbolBridge;
  case Type::Count: UNREACHABLE();
  }
  UNREACHABLE();
}

// static
df::ColorConstant HazardMark::SeverityColor(Type type)
{
  // §3.6 mapping: accident -> Critical; police -> Warning; fixed camera ->
  // Caution; mobile camera -> dedicated ScarHazardCamera (Rev 10, green);
  // red-light camera -> dedicated ScarHazardRedLight; traffic jam -> Info;
  // hazard/other -> Neutral.
  switch (type)
  {
  case Type::Accident: return kScarCritical;
  case Type::Police: return kScarWarning;
  case Type::FixedCamera: return kScarCaution;
  case Type::MobileCamera: return kScarCamera;
  case Type::RedLightCamera: return kScarRedLight;
  case Type::TrafficJam: return kScarInfo;
  case Type::Hazard: return kScarNeutral;
  case Type::Roadworks: return kScarCaution;
  case Type::Closure: return kScarCritical;
  case Type::Weather: return kScarInfo;
  case Type::Obstacle: return kScarWarning;
  case Type::DangerZone: return kScarWarning;
  case Type::Surveillance: return kScarInfo;
  case Type::PossibleRadar: return route_highlights::kPossibleRadarColor;
  case Type::TruckLimit: return kScarCritical;
  case Type::BridgeWithoutHeight: return kScarNeutral;
  case Type::Count: UNREACHABLE();
  }
  UNREACHABLE();
}

drape_ptr<df::UserPointMark::ColoredSymbolZoomInfo> HazardMark::GetColoredSymbols() const
{
  if (IsCamera(m_hazardType))
  {
    // Red cameras: the red glyph alone (no plate — it read as a yellow circle).
    if (!m_otherSide)
      return nullptr;
    // "Other side" cameras: a green rounded tile, the same shape as the red camera tile, with
    // the white camera glyph on top. Never displaced, like the glyph itself.
    auto const vs = static_cast<float>(df::VisualParams::Instance().GetVisualScale());
    df::ColoredSymbolViewParams params;
    params.m_anchor = dp::Center;
    params.m_shape = df::ColoredSymbolViewParams::Shape::RoundedRectangle;
    params.m_sizeInPixels = m2::PointF(kCameraTileSize, kCameraTileSize) * vs;
    params.m_radiusInPixels = kCameraTileCorner * vs;
    params.m_color = df::GetColorConstant(kScarCamera);
    params.m_outlineColor = dp::Color::White();
    params.m_outlineWidth = kSeverityRingOutlineWidth * vs;
    params.m_depthTestEnabled = false;
    auto info = make_unique_dp<df::UserPointMark::ColoredSymbolZoomInfo>();
    info->m_needOverlay = false;
    info->m_zoomInfo[kWorldZoomLevel] = params;
    return info;
  }

  auto const color = df::GetColorConstant(SeverityColor(m_hazardType));

  struct ZoomScale
  {
    int zoom;
    float scale;
  };
  std::initializer_list<ZoomScale> const plates = {
      {kWorldZoomLevel, kPlateScaleBase},
      {kPlateZoomMid, kPlateScaleMid},
      {kPlateZoomLarge, kPlateScaleLarge},
  };
  std::initializer_list<ZoomScale> const bridge = {
      {kWorldZoomLevel, kBridgeDotScale},
      {kBridgeGlyphMinZoom, kBridgePlateScale},
  };

  auto info = make_unique_dp<df::UserPointMark::ColoredSymbolZoomInfo>();
  for (auto const & step : m_hazardType == Type::BridgeWithoutHeight ? bridge : plates)
  {
    auto params = MakePlateParams(step.scale);
    params.m_color = color;
    info->m_zoomInfo[step.zoom] = params;
  }
  return info;
}
