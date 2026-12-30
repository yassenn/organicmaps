#include "geometry/screenbase.hpp"
#include "geometry/angles.hpp"
#include "geometry/mercator.hpp"
#include "geometry/transformations.hpp"

#include "base/assert.hpp"
#include "base/math.hpp"

#include <algorithm>
#include <cmath>

double constexpr kPerspectiveAngleFOV = math::pi / 3.0;
double constexpr kMaxPerspectiveAngle1 = math::pi4;
double constexpr kMaxPerspectiveAngle2 = math::pi * 55.0 / 180.0;
// The lowest view by hand: 14 degrees from level. The end of the map is then a little above the middle of the
// viewport, and lower than this the middle, which the map is turned and tilted around, would be in the sky.
double constexpr kMaxManualTilt = math::pi * 76.0 / 180.0;
// The chase view is the lowest view without the sky: the top of the screen is 2 degrees under the horizon, and the
// ground there nearer than kFarDepth.
// With its long lens, kChaseFOV: the camera is far behind and low, and the top of the screen still 2 degrees under
// the horizon.
double constexpr kChaseFOV = math::pi * 24.0 / 180.0;
double constexpr kChaseTilt = math::pi * 76.0 / 180.0;
// How many times higher than real the buildings are in the chase view: from close and above they look low
// against the marker, which stands in front of them.
double constexpr kChaseHeights = 1.5;
// Only a map as close as the chase view brings it is seen so: farther, where a pinch or a block of the
// automatic zoom may leave it, the view is the one for driving.
// The farthest chase view, 60 m across a narrow screen, is at about 1.0e-6, and the scale a route starts in is
// not under 2.7e-6 on the densest screens.
double constexpr kChaseFullTiltScale = 1.05e-6;
double constexpr kChaseStartTiltScale = 2.5e-6;
// The most the plane of the map is larger than the viewport. A view that needs more (from about 47 degrees, and
// any size is not enough from 60 on) sees the end of the map, and the sky is over it, see GetSkyHeight(). It also
// bounds the tiles a tilted view needs: 16 viewports, when 54 degrees without it took 88.
double constexpr kMaxScale3d = 4.0;
// The sight lines this close to the end of the map, in the normalized height of the viewport, get its end.
double constexpr kHorizonMargin = 0.01;
// A view from close over the ground, as the chase view, has its nearest ground a few metres away, and the map
// would end after a couple of hundred: it is drawn up to about this distance then, in mercator units, some 6 km.
double constexpr kFarGround = 0.05;

double constexpr kStartPerspectiveScale1 = 1.7e-5;
double constexpr kEndPerspectiveScale1 = 0.3e-5;
double constexpr kEndPerspectiveScale2 = 0.13e-5;

// The limit of the manual tilt where the automatic perspective gives less. The plane is 2.9 times larger than the
// viewport at 40 degrees (3.7 at 45, 9.4 at 54), so a phone needs up to 64 tiles, when the
// automatic perspective needs up to 49. It is the same at every zoom, because the tiles grow with the scale.
double constexpr kWideTiltLimit = math::pi * 40.0 / 180.0;
// Full limit up to the view of a country, a thousand km wide on a phone, then flat in two zoom levels. With 40 degrees
// further on the plane would reach over a pole (from 0.02 at the latitude of 65 degrees) and the map would be moved.
double constexpr kStartTiltLimitScale = 1.28e-2;
double constexpr kEndTiltLimitScale = 4.0 * kStartTiltLimitScale;
// The lowest view up to the view of a region, 250 km wide on a phone, then up to the limit of the wide views in two
// zoom levels: the plane of the lowest view is larger, and has to stay in the world as well.
double constexpr kStartLowTiltLimitScale = kStartTiltLimitScale / 4.0;
// Smaller angles are drawn flat: the projection degenerates at 0.
double constexpr kMinTilt = 1.0e-3;

// Metres in a pixel up to which the ground is drawn as high as it is, and the most it is exaggerated.
double constexpr kTrueHeightsMetresInPixel = 4.0;
double constexpr kMaxAutoExaggeration = 12.0;
int constexpr kGroundSearchSteps = 6;

ScreenBase::ScreenBase()
  : m_Org(320, 240)
  , m_GlobalRect(m_Org, ang::AngleD(0), m2::RectD(-320, -240, 320, 240))
  , m_ClipRect(m_GlobalRect.GetGlobalRect())
  , m_ViewportRect(0, 0, 640, 480)
  , m_PixelRect(m_ViewportRect)
  , m_Scale(0.1)
  , m_Angle(0.0)
  , m_3dFOV(kPerspectiveAngleFOV)
  , m_3dNearZ(0.1)
  , m_3dFarZ(0.0)
  , m_3dAngleX(0.0)
  , m_3dMaxAngleX(0.0)
  , m_3dScale(1.0)
  , m_3dHorizonY(kNoHorizon)
  , m_isPerspective(false)
  , m_isAutoPerspective(false)
{
  m_GtoP = math::Identity<double, 3>();
  m_PtoG = math::Identity<double, 3>();
}

ScreenBase::ScreenBase(m2::RectI const & pxRect, m2::AnyRectD const & glbRect) : ScreenBase()
{
  OnSize(pxRect);
  SetFromRect(glbRect);
}

ScreenBase::ScreenBase(ScreenBase const & s, m2::PointD const & org, double scale, double angle) : ScreenBase(s)
{
  SetFromParams(org, angle, scale);
}

void ScreenBase::UpdateDependentParameters()
{
  // The lens first: the pixel rect depends on it.
  double const fov = CalculateFOV(m_Scale);
  bool const isFOVChanged = std::fabs(fov - m_3dFOV) > 1e-9;
  m_3dFOV = fov;
  m_PixelRect = CalculatePixelRect(m_Scale);

  m_PtoG = math::Shift(         /// 5. shifting on (E0, N0)
      math::Rotate(             /// 4. rotating on the screen angle
          math::Scale(          /// 3. scaling to translate pixel sizes to global
              math::Scale(      /// 2. swapping the Y axis??? why??? supposed to be a rotation on -pi /
                                /// 2 here.
                  math::Shift(  /// 1. shifting for the pixel center to become (0, 0)
                      math::Identity<double, 3>(), -m_PixelRect.Center()),
                  1, -1),
              m_Scale, m_Scale),
          m_Angle.cos(), m_Angle.sin()),
      m_Org);

  m_GtoP = math::Inverse(m_PtoG);

  m2::PointD const pxC = m_PixelRect.Center();
  m2::PointD const glbC = PtoG(pxC);
  double const szX = PtoG(m2::PointD(m_PixelRect.maxX(), pxC.y)).Length(glbC);
  double const szY = PtoG(m2::PointD(pxC.x, m_PixelRect.minY())).Length(glbC);

  m_GlobalRect = m2::AnyRectD(m_Org, m_Angle, m2::RectD(-szX, -szY, szX, szY));
  m_ClipRect = m_GlobalRect.GetGlobalRect();

  double constexpr kEps = 1.0E-5;
  double const angle = CalculatePerspectiveAngle(m_Scale);
  m_isPerspective = angle > 0.0;
  // The far depth is the one the projection was made with: it follows the scale in steps, not in every trifle.
  double const farDepth = CalculateFarDepth();
  // Its ends are taken exactly: the levels of the far tiles are counted from them.
  bool const isFarDepthChanged =
      m_isPerspective && (std::fabs(farDepth - m_farDepth) > 1e-3 * m_farDepth ||
                          (farDepth != m_farDepth && (farDepth == kFarDepth || farDepth == kMaxFarDepth)));
  if (isFarDepthChanged || !m_isPerspective)
    m_farDepth = farDepth;
  if (std::fabs(angle - m_3dAngleX) > kEps || isFarDepthChanged || (isFOVChanged && m_isPerspective))
  {
    m_3dMaxAngleX = angle;
    m_3dScale = CalculateScale3d(angle);
    SetRotationAngle(angle);
  }
  UpdateHeightParameters();
}

void ScreenBase::SetHeights(std::shared_ptr<m2::HeightField const> heights, double exaggeration)
{
  m_heights = std::move(heights);
  m_heightExaggeration = exaggeration;
  UpdateHeightParameters();
}

void ScreenBase::SetHeightAnchor(std::optional<m2::PointD> const & viewportPixel, bool isOnRoad)
{
  m_heightAnchor = viewportPixel;
  m_isHeightAnchorOnRoad = isOnRoad;
  UpdateHeightParameters();
}

// static
double ScreenBase::CalculateHeightExaggeration(double scale)
{
  double const metresInPixel = scale / mercator::Bounds::kDegreesInMeter;
  return math::Clamp(std::sqrt(metresInPixel / kTrueHeightsMetresInPixel), 1.0, kMaxAutoExaggeration);
}

void ScreenBase::UpdateHeightParameters()
{
  m_refHeight = 0.0;
  m_heightToZ = 0.0;
  if (m_heights == nullptr || !m_isPerspective || m_3dAngleX == 0.0)
    return;

  m2::PointD const anchorPixel = P3dtoP(m_heightAnchor.value_or(m_ViewportRect.Center()));
  m2::PointD const anchor = PtoG(anchorPixel);
  double direction = m2::HeightField::kGround;
  if (m_isHeightAnchorOnRoad)
  {
    m2::PointD const up = PtoG(anchorPixel - m2::PointD(0.0, 1.0)) - anchor;
    direction = ang::AngleIn2PI(std::atan2(up.y, up.x));
  }
  m_refHeight = m_heights->GetHeight(anchor, direction);

  // The mercator is stretched by 1 / cos(latitude), and the normalized z is in halves of the height of the viewport.
  double const cosLat = std::max(0.05, std::cos(math::DegToRad(mercator::YToLat(mercator::ClampY(anchor.y)))));
  m_heightToZ = m_heightExaggeration * CalculateHeightExaggeration(m_Scale) * mercator::Bounds::kDegreesInMeter /
                cosLat * 2.0 / (m_Scale * m_ViewportRect.SizeY());
}

double ScreenBase::GetGroundZ(m2::PointD const & globalPt, double direction) const
{
  if (m_heightToZ == 0.0)
    return 0.0;
  return std::max((m_refHeight - m_heights->GetHeight(globalPt, direction)) * m_heightToZ, -kMaxGroundRise);
}

m2::PointD ScreenBase::P3dtoG(m2::PointD const & pt) const
{
  m2::PointD g = PtoG(P3dtoP(pt));
  if (m_heightToZ == 0.0)
    return g;
  // The sight line meets the ground where the point of the plane under it has the height of the ground.
  for (int i = 0; i < kGroundSearchSteps; ++i)
    g = PtoG(P3dtoPOverPlane(pt, -GetGroundZ(g)));
  return g;
}

// static
double ScreenBase::CalculateAutoPerspectiveAngle(double scale)
{
  if (scale > kStartPerspectiveScale1)
    return 0.0;

  if (scale > kEndPerspectiveScale1)
  {
    double const k = (kStartPerspectiveScale1 - scale) / (kStartPerspectiveScale1 - kEndPerspectiveScale1);
    return kMaxPerspectiveAngle1 * k;
  }

  if (scale > kEndPerspectiveScale2)
  {
    double const k = (kEndPerspectiveScale1 - scale) / (kEndPerspectiveScale1 - kEndPerspectiveScale2);
    return kMaxPerspectiveAngle1 + (kMaxPerspectiveAngle2 - kMaxPerspectiveAngle1) * k;
  }

  return kMaxPerspectiveAngle2 * 0.99;
}

// static
double ScreenBase::GetStartPerspectiveScale()
{
  return kStartPerspectiveScale1;
}

double ScreenBase::CalculatePerspectiveAngle(double scale) const
{
  double angle;
  if (HasManualTilt())
    angle = std::min(m_manualTilt, CalculateManualTiltLimit(scale));
  else if (!m_isAutoPerspective)
    return m_3dAngleX;
  else
    angle = m_autoTilt.m_close * CalculateAutoPerspectiveAngle(scale) +
            m_autoTilt.m_driving * CalculateDrivingTiltLimit(scale) + m_autoTilt.m_chase * CalculateChaseTilt(scale);

  return angle < kMinTilt ? 0.0 : angle;
}

void ScreenBase::SetAutoPerspective(bool isAutoPerspective)
{
  m_isAutoPerspective = isAutoPerspective;
  m_autoTilt = {.m_close = isAutoPerspective ? 1.0 : 0.0, .m_driving = 0.0};
  UpdateDependentParameters();
}

void ScreenBase::SetAutoTilt(TiltShares const & tilt)
{
  ASSERT(tilt.m_close >= 0.0 && tilt.m_driving >= 0.0 && tilt.m_chase >= 0.0 &&
             tilt.m_close + tilt.m_driving + tilt.m_chase < 1.0 + 1e-9,
         (tilt.m_close, tilt.m_driving, tilt.m_chase));
  m_autoTilt = tilt;
  // Without the automatic perspective the angle is not calculated, but kept: make it 0 before.
  m_isAutoPerspective = true;
  UpdateDependentParameters();
  m_isAutoPerspective = tilt != TiltShares();
}

// static
double ScreenBase::GetChaseTilt()
{
  return kChaseTilt;
}

// static
double ScreenBase::CalculateChaseTilt(double scale)
{
  if (scale <= kChaseFullTiltScale)
    return kChaseTilt;
  double const driving = CalculateDrivingTiltLimit(scale);
  if (scale >= kChaseStartTiltScale)
    return driving;
  double const k = std::log(kChaseStartTiltScale / scale) / std::log(kChaseStartTiltScale / kChaseFullTiltScale);
  return driving + (kChaseTilt - driving) * k;
}

double ScreenBase::CalculateFOV(double scale) const
{
  // A perspective that is not the automatic one keeps the lens it was applied with.
  if (!m_isAutoPerspective)
    return m_isPerspective ? m_3dFOV : kPerspectiveAngleFOV;
  if (m_autoTilt.m_chase <= 0.0 || scale >= kChaseStartTiltScale)
    return kPerspectiveAngleFOV;
  double const k = scale <= kChaseFullTiltScale
                     ? 1.0
                     : std::log(kChaseStartTiltScale / scale) / std::log(kChaseStartTiltScale / kChaseFullTiltScale);
  // As the heights: a hand tilt takes a part of the share and gives it back, and the lens does not follow that.
  return kPerspectiveAngleFOV +
         (kChaseFOV - kPerspectiveAngleFOV) * k * std::min(1.0, m_autoTilt.m_chase / kChaseHeightsShare);
}

// static
double ScreenBase::GetMaxManualTilt()
{
  return kMaxManualTilt;
}

// static
double ScreenBase::CalculateManualTiltLimit(double scale)
{
  double const limit = CalculateDrivingTiltLimit(scale);
  if (limit <= 0.0 || scale >= kStartTiltLimitScale)
    return limit;
  if (scale <= kStartLowTiltLimitScale)
    return kMaxManualTilt;
  double const k = std::log(kStartTiltLimitScale / scale) / std::log(kStartTiltLimitScale / kStartLowTiltLimitScale);
  return limit + (kMaxManualTilt - limit) * k;
}

// static
double ScreenBase::CalculateDrivingTiltLimit(double scale)
{
  double limit = 0.0;
  if (scale <= kStartTiltLimitScale)
    limit = kWideTiltLimit;
  else if (scale < kEndTiltLimitScale)
    limit = kWideTiltLimit * std::log(kEndTiltLimitScale / scale) / std::log(kEndTiltLimitScale / kStartTiltLimitScale);

  // The automatic angle is a bit larger than its own maximum right before the last scale.
  return std::max(limit, CalculateAutoPerspectiveAngle(scale));
}

void ScreenBase::SetManualTilt(double angle)
{
  m_manualTilt = math::Clamp(angle, 0.0, GetMaxManualTilt());
  UpdateDependentParameters();
}

void ScreenBase::ResetManualTilt()
{
  if (!HasManualTilt())
    return;

  if (!m_isAutoPerspective)
  {
    // Without the automatic perspective the angle is not calculated, but kept.
    SetManualTilt(0.0);
  }
  m_manualTilt = kNoManualTilt;
  UpdateDependentParameters();
}

m2::AnyRectD ScreenBase::GetFlatGlobalRect() const
{
  ScreenBase flat = *this;
  flat.ResetPerspective();
  flat.MatchGandP3d(GetViewportCenter(), m_ViewportRect.Center());
  return flat.GlobalRect();
}

void ScreenBase::SetFromRects(m2::AnyRectD const & glbRect, m2::RectD const & pxRect)
{
  m2::RectD const & lRect = glbRect.GetLocalRect();
  ASSERT(lRect.IsValid(), (lRect));
  ASSERT(!pxRect.IsEmptyInterior(), (pxRect));

  double const hScale = lRect.SizeX() / pxRect.SizeX();
  double const vScale = lRect.SizeY() / pxRect.SizeY();
  m_Scale = std::max(hScale, vScale);
  ASSERT_GREATER(m_Scale, 0.0, ());

  m_Angle = glbRect.Angle();
  m_Org = glbRect.GlobalCenter();

  UpdateDependentParameters();
}

void ScreenBase::SetFromRect(m2::AnyRectD const & glbRect)
{
  SetFromRects(glbRect, m_PixelRect);
}

void ScreenBase::SetFromParams(m2::PointD const & org, double angle, double scale)
{
  ASSERT_GREATER(scale, 0.0, ());
  m_Scale = scale;
  m_Angle = ang::Angle<double>(angle);
  m_Org = org;
  UpdateDependentParameters();
}

void ScreenBase::MatchGandP3d(m2::PointD const & g, m2::PointD const & p3d)
{
  m2::PointD g_current = PtoG(P3dtoP(p3d));
  SetOrg(m_Org - g_current + g);
}

m2::PointD ScreenBase::GetViewportCenter() const
{
  return PtoG(P3dtoP(m_ViewportRect.Center()));
}

void ScreenBase::SetOrg(m2::PointD const & p)
{
  m_Org = p;
  UpdateDependentParameters();
}

void ScreenBase::Move(double dx, double dy)
{
  m_Org = PtoG(GtoP(m_Org) - m2::PointD(dx, dy));
  UpdateDependentParameters();
}

void ScreenBase::MoveG(m2::PointD const & p)
{
  m_Org -= p;
  UpdateDependentParameters();
}

void ScreenBase::Scale(double scale)
{
  ASSERT_GREATER(scale, 0, ());
  m_Scale /= scale;
  ASSERT_GREATER(m_Scale, 0.0, ());
  UpdateDependentParameters();
}

void ScreenBase::Rotate(double angle)
{
  m_Angle = ang::AngleD(m_Angle.val() + angle);
  UpdateDependentParameters();
}

void ScreenBase::OnSize(m2::RectI const & r)
{
  m_ViewportRect = m2::RectD(r);
  UpdateDependentParameters();
}

void ScreenBase::OnSize(int x0, int y0, int w, int h)
{
  OnSize(m2::RectI(x0, y0, x0 + w, y0 + h));
}

void ScreenBase::SetScale(double scale)
{
  ASSERT_GREATER(scale, 0.0, ());
  m_Scale = scale;
  UpdateDependentParameters();
}

void ScreenBase::SetAngle(double angle)
{
  m_Angle = ang::AngleD(angle);
  UpdateDependentParameters();
}

int ScreenBase::GetWidth() const
{
  return math::iround(m_PixelRect.SizeX());
}

int ScreenBase::GetHeight() const
{
  return math::iround(m_PixelRect.SizeY());
}

ScreenBase::MatrixT ScreenBase::CalcTransform(m2::PointD const & oldPt1, m2::PointD const & oldPt2,
                                              m2::PointD const & newPt1, m2::PointD const & newPt2, bool allowRotate,
                                              bool allowScale)
{
  double const s = allowScale ? newPt1.Length(newPt2) / oldPt1.Length(oldPt2) : 1.0;
  double const a = allowRotate ? ang::AngleTo(newPt1, newPt2) - ang::AngleTo(oldPt1, oldPt2) : 0.0;

  MatrixT m =
      math::Shift(math::Scale(math::Rotate(math::Shift(math::Identity<double, 3>(), -oldPt1.x, -oldPt1.y), a), s, s),
                  newPt1.x, newPt1.y);
  return m;
}

void ScreenBase::SetGtoPMatrix(MatrixT const & m)
{
  m_GtoP = m;
  m_PtoG = math::Inverse(m_GtoP);
  /// Extracting transformation params, assuming that the matrix
  /// somehow represent a valid screen transformation
  /// into m_PixelRectangle
  double dx, dy, a, s;
  ExtractGtoPParams(m, a, s, dx, dy);
  m_Angle = ang::AngleD(-a);
  ASSERT_GREATER(s, 0.0, ());
  m_Scale = 1 / s;
  ASSERT_GREATER(m_Scale, 0.0, ());
  m_Org = PtoG(m_PixelRect.Center());

  UpdateDependentParameters();
}

void ScreenBase::GtoP(m2::RectD const & glbRect, m2::RectD & pxRect) const
{
  pxRect = m2::RectD(GtoP(glbRect.LeftTop()), GtoP(glbRect.RightBottom()));
}

void ScreenBase::PtoG(m2::RectD const & pxRect, m2::RectD & glbRect) const
{
  glbRect = m2::RectD(PtoG(pxRect.LeftTop()), PtoG(pxRect.RightBottom()));
}

m2::AnyRectD ScreenBase::GetTouchRect(m2::PointD const & pixPoint, double const pxWidth, double const pxHeight) const
{
  double const width = pxWidth * m_Scale;
  double const height = pxHeight * m_Scale;
  return m2::AnyRectD(PtoG(pixPoint), m_Angle, m2::RectD(-width, -height, width, height));
}

void ScreenBase::ExtractGtoPParams(MatrixT const & m, double & a, double & s, double & dx, double & dy)
{
  s = sqrt(m(0, 0) * m(0, 0) + m(0, 1) * m(0, 1));

  a = ang::AngleIn2PI(atan2(-m(0, 1), m(0, 0)));

  dx = m(2, 0);
  dy = m(2, 1);
}

double ScreenBase::CalculateScale3d(double rotationAngle) const
{
  double const halfFOV = m_3dFOV / 2.0;
  double const cameraZ = 1.0 / tan(halfFOV);

  // The upper side of the viewport looks along the plane or over it: no plane is large enough.
  if (halfFOV + rotationAngle >= math::pi2 - 1e-3)
    return kMaxScale3d;

  // Ratio of the expanded plane's size to the original size.
  double const y3dScale = cos(rotationAngle) + sin(rotationAngle) * tan(halfFOV + rotationAngle);
  double const x3dScale = 1.0 + 2 * sin(rotationAngle) * cos(halfFOV) / (cameraZ * cos(halfFOV + rotationAngle));

  return std::min(std::max(x3dScale, y3dScale), kMaxScale3d);
}

m2::RectD ScreenBase::CalculatePixelRect(double scale) const
{
  double const angle = CalculatePerspectiveAngle(scale);
  if (angle > 0.0)
  {
    double const scale3d = CalculateScale3d(angle);

    return m2::RectD(m2::PointD(0.0, 0.0), m2::PointD(m_ViewportRect.maxX(), m_ViewportRect.maxY()) * scale3d);
  }

  return m_ViewportRect;
}

// Place the camera at the distance, where it gives the same view of plane as the
// orthogonal projection does. Calculate what part of the map would be visible,
// when it is rotated through maxRotationAngle around its near horizontal side.
void ScreenBase::ApplyPerspective(double currentRotationAngle, double maxRotationAngle, double angleFOV)
{
  ASSERT_GREATER(angleFOV, 0.0, ());
  ASSERT_LESS(angleFOV, math::pi2, ());
  ASSERT_GREATER_OR_EQUAL(maxRotationAngle, 0.0, ());
  ASSERT_LESS(maxRotationAngle, math::pi2, ());

  m_isPerspective = true;
  m_isAutoPerspective = false;
  m_manualTilt = kNoManualTilt;

  m_3dMaxAngleX = maxRotationAngle;
  m_3dAngleX = currentRotationAngle;
  m_3dFOV = angleFOV;

  double const old_dy = m_ViewportRect.SizeY() * (m_3dScale - 1.0);

  m_3dScale = CalculateScale3d(m_3dMaxAngleX);
  double const new_dy = m_ViewportRect.SizeY() * (m_3dScale - 1.0);

  SetRotationAngle(currentRotationAngle);

  Move(0.0, (new_dy - old_dy) / 2.0);
}

// Place the camera at the distance, where it gives the same view of plane as the
// orthogonal projection does and rotate the map plane around its near horizontal side.
void ScreenBase::SetRotationAngle(double rotationAngle)
{
  ASSERT(rotationAngle == 0.0 || (rotationAngle > 0.0 && m_isPerspective), ());
  ASSERT_GREATER_OR_EQUAL(rotationAngle, 0.0, ());
  ASSERT_LESS_OR_EQUAL(rotationAngle, m_3dMaxAngleX, ());

  if (rotationAngle > m_3dMaxAngleX)
    rotationAngle = m_3dMaxAngleX;

  m_3dAngleX = rotationAngle;

  double const halfFOV = m_3dFOV / 2.0;
  double const cameraZ = 1.0 / tan(halfFOV);

  double const offsetZ = cameraZ + sin(m_3dAngleX) * m_3dScale;
  double const offsetY = cos(m_3dAngleX) * m_3dScale - 1.0;

  Matrix3dT scaleM = math::Identity<double, 4>();
  scaleM(0, 0) = m_3dScale;
  scaleM(1, 1) = m_3dScale;

  Matrix3dT rotateM = math::Identity<double, 4>();
  rotateM(1, 1) = cos(m_3dAngleX);
  rotateM(1, 2) = sin(m_3dAngleX);
  rotateM(2, 1) = -sin(m_3dAngleX);
  rotateM(2, 2) = cos(m_3dAngleX);

  Matrix3dT translateM = math::Identity<double, 4>();
  translateM(3, 1) = offsetY;
  translateM(3, 2) = offsetZ;

  Matrix3dT projectionM = math::Zero<double, 4>();
  // The map is drawn farther than its plane, whose size is for what is near, see GetVisibleGround(): up to the
  // upper side of the viewport and GetFarDepth() at most.
  m_3dFarZ = cameraZ + 2.0 * sin(m_3dAngleX) * m_3dScale;
  {
    double const tanA = tan(m_3dAngleX);
    bool const isTopOnMap = halfFOV + m_3dAngleX < math::pi2 - 1e-3;
    double const topDistance = isTopOnMap ? cameraZ * (1.0 + 2.0 * tanA / (cameraZ - tanA)) : cameraZ * m_farDepth;
    m_3dFarZ = std::max(m_3dFarZ, std::min(topDistance, cameraZ * m_farDepth));
  }
  projectionM(0, 0) = projectionM(1, 1) = cameraZ;
  projectionM(2, 2) = m_3dAngleX != 0.0 ? (m_3dFarZ + m_3dNearZ) / (m_3dFarZ - m_3dNearZ) : 0.0;
  projectionM(2, 3) = 1.0;
  projectionM(3, 2) = m_3dAngleX != 0.0 ? -2.0 * m_3dFarZ * m_3dNearZ / (m_3dFarZ - m_3dNearZ) : 0.0;

  m_Pto3d = scaleM * rotateM * translateM * projectionM;
  m_3dtoP = math::Inverse(m_Pto3d);

  // Where the map ends in the viewport, when its farthest drawn part is under the upper side.
  m_3dHorizonY = kNoHorizon;
  if (m_3dAngleX != 0.0)
  {
    double const sinA = sin(m_3dAngleX);
    double const cosA = cos(m_3dAngleX);
    double const distance = cameraZ * m_farDepth;
    // From the near side of the plane, along it.
    double const way = (distance - cameraZ) / sinA;
    double const horizonY = cameraZ * (way * cosA - 1.0) / distance;
    if (horizonY < 1.0 - 1e-6)
      m_3dHorizonY = horizonY;
  }
  UpdateHeightParameters();
}

void ScreenBase::ResetPerspective()
{
  m_isPerspective = false;
  m_isAutoPerspective = false;
  m_manualTilt = kNoManualTilt;

  double const old_dy = m_ViewportRect.SizeY() * (m_3dScale - 1.0);

  m_3dScale = 1.0;
  m_3dHorizonY = kNoHorizon;
  m_3dAngleX = 0.0;
  m_3dMaxAngleX = 0.0;

  Move(0.0, -old_dy / 2.0);
}

double ScreenBase::CalculateFarDepth() const
{
  // The nearest ground is as far from the eye as the viewport, where the plane of the map goes through it.
  double const nearGround = 0.5 * m_ViewportRect.SizeY() * m_Scale / tan(m_3dFOV / 2.0);
  if (!(nearGround > 0.0))
    return kFarDepth;
  return math::Clamp(kFarGround / nearGround, kFarDepth, kMaxFarDepth);
}

double ScreenBase::GetSkyHeight() const
{
  if (!m_isPerspective || m_3dHorizonY >= 1.0)
    return 0.0;
  return 0.5 * (1.0 - m_3dHorizonY) * PixelRectIn3d().SizeY();
}

double ScreenBase::GetDepth(m2::PointD const & globalPt) const
{
  if (!m_isPerspective || m_3dAngleX == 0.0)
    return 1.0;
  m2::PointD const pt = GtoP(globalPt);
  Vector3dT const normalizedPoint{2.0 * pt.x / m_PixelRect.SizeX() - 1.0,
                                  -(2.0 * pt.y / m_PixelRect.SizeY() - 1.0), 0.0, 1.0};
  Vector3dT const perspectivePoint = normalizedPoint * m_Pto3d;
  return perspectivePoint(0, 3) * tan(m_3dFOV / 2.0);
}

std::array<m2::PointD, 4> ScreenBase::GetVisibleGround() const
{
  m2::RectD const viewport = PixelRectIn3d();
  if (!m_isPerspective)
    return {PtoG(viewport.LeftBottom()), PtoG(viewport.RightBottom()), PtoG(viewport.RightTop()),
            PtoG(viewport.LeftTop())};
  // The pixels grow downwards. The upper side is the end of the map, if it is in the viewport.
  // With what is under the soft edge of the sky, but not more than a quarter farther: the end of a map that is
  // drawn far is close under the horizon, and over the horizon there is no ground.
  double margin = 0.0;
  if (m_3dHorizonY < 1.0)
  {
    double const cameraZ = 1.0 / tan(m_3dFOV / 2.0);
    // The difference of the heights of the ends of the map at the depth and at 1.25 of it.
    double const farther = 0.2 * (cameraZ / tan(m_3dAngleX) + 1.0) / m_farDepth;
    margin = -std::min(kHorizonMargin, farther);
  }
  double const top = m_3dHorizonY < 1.0 ? std::max(0.0, 0.5 * (1.0 - m_3dHorizonY + margin) * viewport.SizeY()) : 0.0;
  auto const toGround = [this, margin](double x, double y)
  {
    return PtoG(P3dtoPOverPlane(m2::PointD(x, y), 0.0 /* z */, margin));
  };
  return {toGround(viewport.minX(), viewport.maxY()), toGround(viewport.maxX(), viewport.maxY()),
          toGround(viewport.maxX(), top), toGround(viewport.minX(), top)};
}

m2::RectD ScreenBase::ClipBySky(m2::RectD const & pixelRect) const
{
  double const sky = GetSkyHeight();
  if (sky == 0.0 || !pixelRect.IsValid())
    return pixelRect;
  // The map fades into the sky over its end.
  double const top = sky + kSkyFade * PixelRectIn3d().SizeY();
  if (top <= pixelRect.minY())
    return pixelRect;
  // A rect in the sky becomes its lower side, which is the nearest to the map.
  return m2::RectD(pixelRect.minX(), std::min(top, pixelRect.maxY()), pixelRect.maxX(), pixelRect.maxY());
}

m2::PointD ScreenBase::PtoP3d(m2::PointD const & pt) const
{
  return PtoP3d(pt, 0.0);
}

double ScreenBase::GetZScale() const
{
  double averageScale3d = m_isPerspective ? 2.7 : 1.0;
  // From as close as the chase view the heights are kChaseHeights of the real ones against the ground: a building
  // of one storey stands over a car there, and lower than that it looks like a kerb.
  if (m_isPerspective && m_isAutoPerspective && m_autoTilt.m_chase > 0.0 && m_Scale < kChaseStartTiltScale)
  {
    double const k = m_Scale <= kChaseFullTiltScale ? 1.0
                                                     : std::log(kChaseStartTiltScale / m_Scale) /
                                                           std::log(kChaseStartTiltScale / kChaseFullTiltScale);
    // A hand tilt takes a part of the share and gives it back: the heights do not follow that.
    double const share = std::min(1.0, m_autoTilt.m_chase / kChaseHeightsShare);
    averageScale3d += (1.0 / kChaseHeights - averageScale3d) * k * share;
  }
  return m_buildingsScale * 2.0 / (m_Scale * m_ViewportRect.SizeY() * averageScale3d);
}

m2::PointD ScreenBase::PtoP3d(m2::PointD const & pt, double ptZ) const
{
  if (!m_isPerspective)
    return pt;
  double z = ptZ * GetZScale();
  if (m_heightToZ != 0.0)
    z += GetGroundZ(PtoG(pt));
  Vector3dT const normalizedPoint{float(2.0 * pt.x / m_PixelRect.SizeX() - 1.0),
                                  -float(2.0 * pt.y / m_PixelRect.SizeY() - 1.0), float(z), 1.0};

  Vector3dT const perspectivePoint = normalizedPoint * m_Pto3d;

  m2::RectD const viewport = PixelRectIn3d();
  m2::PointD const pixelPointPerspective(
      (perspectivePoint(0, 0) / perspectivePoint(0, 3) + 1.0) * viewport.SizeX() / 2.0,
      (-perspectivePoint(0, 1) / perspectivePoint(0, 3) + 1.0) * viewport.SizeY() / 2.0);

  return pixelPointPerspective;
}

m2::PointD ScreenBase::P3dtoP(m2::PointD const & pt) const
{
  return P3dtoP(pt, 0.0 /* ptZ */);
}

m2::PointD ScreenBase::P3dtoP(m2::PointD const & pt, double ptZ) const
{
  return P3dtoPOverPlane(pt, ptZ * GetZScale());
}

m2::PointD ScreenBase::P3dtoPOverPlane(m2::PointD const & pt, double z) const
{
  return P3dtoPOverPlane(pt, z, kHorizonMargin);
}

m2::PointD ScreenBase::P3dtoPOverPlane(m2::PointD const & pt, double z, double horizonMargin) const
{
  if (!m_isPerspective)
    return pt;

  double const normalizedX = 2.0 * pt.x / PixelRectIn3d().SizeX() - 1.0;
  // A point of the sky is taken as the end of the map under it.
  double const normalizedY = std::min(-2.0 * pt.y / PixelRectIn3d().SizeY() + 1.0, m_3dHorizonY - horizonMargin);

  double normalizedZ = 0.0;

  if (m_3dAngleX != 0.0)
  {
    double const halfFOV = m_3dFOV / 2.0;
    double const cameraZ = 1.0 / tan(halfFOV);

    double const tanX = tan(m_3dAngleX);
    double cameraDistanceZ = cameraZ * (1.0 + (normalizedY + 1.0) * tanX / (cameraZ - normalizedY * tanX));

    if (z != 0.0)
    {
      double const t = sqrt(cameraZ * cameraZ + normalizedY * normalizedY);
      double const cosBeta = cameraZ / t;
      double const sinBeta = normalizedY / t;
      double const dz = z * cosBeta / (cos(m_3dAngleX) * cosBeta - sin(m_3dAngleX) * sinBeta);

      cameraDistanceZ -= dz;
    }

    double const a = (m_3dFarZ + m_3dNearZ) / (m_3dFarZ - m_3dNearZ);
    double const b = -2.0 * m_3dFarZ * m_3dNearZ / (m_3dFarZ - m_3dNearZ);
    normalizedZ = a + b / cameraDistanceZ;
  }

  Vector3dT const normalizedPoint{normalizedX, normalizedY, normalizedZ, 1.0};

  Vector3dT const originalPoint = normalizedPoint * m_3dtoP;

  m2::PointD const pixelPointOriginal =
      m2::PointD((originalPoint(0, 0) / originalPoint(0, 3) + 1.0) * PixelRect().SizeX() / 2.0,
                 (-originalPoint(0, 1) / originalPoint(0, 3) + 1.0) * PixelRect().SizeY() / 2.0);

  return pixelPointOriginal;
}

bool ScreenBase::IsReverseProjection3d(m2::PointD const & pt) const
{
  if (!m_isPerspective)
    return false;

  Vector3dT const normalizedPoint{float(2.0 * pt.x / m_PixelRect.SizeX() - 1.0),
                                  -float(2.0 * pt.y / m_PixelRect.SizeY() - 1.0), 0.0, 1.0};

  Vector3dT const perspectivePoint = normalizedPoint * m_Pto3d;
  return perspectivePoint(0, 3) < 0.0;
}

ScreenBase::Matrix3dT ScreenBase::GetModelView() const
{
  return ScreenBase::Matrix3dT{
      m_GtoP(0, 0), m_GtoP(1, 0), 0, m_GtoP(2, 0), m_GtoP(0, 1), m_GtoP(1, 1), 0, m_GtoP(2, 1), 0, 0, 1, 0, 0, 0, 0, 1};
}

ScreenBase::Matrix3dT ScreenBase::GetModelView(m2::PointD const & pivot, double scalar) const
{
  MatrixT const & m = m_GtoP;
  double const s = 1.0 / scalar;
  return ScreenBase::Matrix3dT{s * m(0, 0), s * m(1, 0), 0, m(2, 0) + pivot.x * m(0, 0) + pivot.y * m(1, 0),
                               s * m(0, 1), s * m(1, 1), 0, m(2, 1) + pivot.x * m(0, 1) + pivot.y * m(1, 1),
                               0,           0,           1, 0,
                               0,           0,           0, 1};
}
