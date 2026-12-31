#include "drape_frontend/my_position_controller.hpp"

#include "drape_frontend/animation/arrow_animation.hpp"
#include "drape_frontend/animation/follow_animation.hpp"
#include "drape_frontend/animation_system.hpp"
#include "drape_frontend/animation_utils.hpp"
#include "drape_frontend/drape_notifier.hpp"
#include "drape_frontend/user_event_stream.hpp"
#include "drape_frontend/visual_params.hpp"

#include "geometry/mercator.hpp"

#include "platform/measurement_utils.hpp"

#include "base/math.hpp"

#include <algorithm>
#include <array>
#include <chrono>
#include <cmath>
#include <utility>

namespace df
{
namespace
{
int const kPositionRoutingOffsetY = 104;

// https://t.me/OrganicMapsRu/88317
double const kMinSpeedThresholdMps = 0.7;  // for the pedestrian mode 2.5 km/h

// Below this speed the device stands and its position only wanders with the errors of the receiver.
double const kStandingSpeedMps = 0.5;
// Wandering up to this far from where the marker is held is not shown.
double const kStandingRadiusM = 3.0;
// The marker follows the first fixes after a stop: they still come closer to the place where the device stands.
double const kStandingSettleSec = 2.0;
/// @todo Should depend on the _previous_ avg speed (say for the last 5 minutes).
/// Bigger for cars (up to 30 seconds is ok, IMO) and lower for pedestrians.
double const kGpsBearingLifetimeSec = 3.0;

// A move to a new position lasts longer than the 0.2 s after which the next one comes (extrapolation::Extrapolator),
// so the marker is still moving when it gets its next target. With a shorter move it stops and starts every time, on a
// busy phone that draws few frames too: there the next one may come after 0.4 s.
double const kPositionUpdateDurationSec = 0.5;
// The marker is never so far behind just because it is moving: at 250 km/h it is about 40 m.
double const kMaxDistanceBehindM = 100.0;

// In this time the marker does two thirds of its way to the pitch of the road.
double const kPitchSmoothingSec = 0.5;
double const kPitchEps = math::DegToRad(0.05);

double const kMaxTimeInBackgroundSec = 60.0 * 60 * 30;  // 30 hours before starting detecting position again
double const kMaxNotFollowRoutingTimeSec = 20.0;
double const kMaxUpdateLocationInvervalSec = 30.0;
double const kMaxBlockAutoZoomTimeSec = 10.0;
// A pinch on a car screen comes as scrolls and scales together, and the scroll ends the following first.
double const kPinchAfterScrollSec = 1.0;
double const kMinSaveIntervalSec = 1.0;

int const kZoomThreshold = 10;
int const kMaxScaleZoomLevel = 16;
// The marker of the chase view keeps its size against the roads: about as wide as a lane of a street is drawn.
// Chosen by eye: the meshes are not of a unit length and the roads are not drawn in their real widths.
double constexpr kChaseCarLengthMeters = 1.7;
// Where the position is in the chase view, from the lower side of the visible viewport, in its height.
double constexpr kChasePositionShare = 0.2;
// Where the map is left when the chase view ends with nothing else setting its scale.
int constexpr kAfterChaseZoom = 17;
int const kDefaultAutoZoom = 16;
double const kUnknownAutoZoom = -1.0;

inline int GetZoomLevel(ScreenBase const & screen)
{
  return static_cast<int>(df::GetZoomLevel(screen.GetScale()));
}

int GetZoomLevel(ScreenBase const & screen, m2::PointD const & position, double errorRadius)
{
  ScreenBase s = screen;
  m2::PointD const size(errorRadius, errorRadius);
  s.SetFromRect(
      m2::AnyRectD(position, ang::Angle<double>(screen.GetAngle()), m2::RectD(position - size, position + size)));
  return GetZoomLevel(s);
}

inline double GetVisualScale()
{
  return df::VisualParams::Instance().GetVisualScale();
}

// Calculate zoom value in meters per pixel
double CalculateZoomBySpeed(double speedMpS, bool isPerspectiveAllowed)
{
  using TSpeedScale = std::pair<double, double>;
  static std::array<TSpeedScale, 6> const scales3d = {{
      {20.0, 0.25},
      {40.0, 0.75},
      {60.0, 1.50},
      {75.0, 2.50},
      {85.0, 3.75},
      {95.0, 6.00},
  }};

  static std::array<TSpeedScale, 6> const scales2d = {{
      {20.0, 0.70},
      {40.0, 1.25},
      {60.0, 2.25},
      {75.0, 3.00},
      {85.0, 3.75},
      {95.0, 6.00},
  }};

  std::array<TSpeedScale, 6> const & scales = isPerspectiveAllowed ? scales3d : scales2d;

  double constexpr kDefaultSpeedKmpH = 80.0;
  double const speedKmpH = speedMpS >= 0 ? measurement_utils::MpsToKmph(speedMpS) : kDefaultSpeedKmpH;

  size_t i = 0;
  for (size_t sz = scales.size(); i < sz; ++i)
    if (scales[i].first >= speedKmpH)
      break;

  double const vs = GetVisualScale();

  if (i == 0)
    return scales.front().second / vs;
  if (i == scales.size())
    return scales.back().second / vs;

  double const minSpeed = scales[i - 1].first;
  double const maxSpeed = scales[i].first;
  double const k = (speedKmpH - minSpeed) / (maxSpeed - minSpeed);

  double const minScale = scales[i - 1].second;
  double const maxScale = scales[i].second;
  double const zoom = minScale + k * (maxScale - minScale);

  return zoom / vs;
}

void ResetNotification(uint64_t & notifyId)
{
  notifyId = DrapeNotifier::kInvalidId;
}

bool IsModeChangeViewport(location::EMyPositionMode mode)
{
  return mode == location::Follow || mode == location::FollowAndRotate;
}
}  // namespace

MyPositionController::MyPositionController(Params && params, ref_ptr<DrapeNotifier> notifier)
  : m_notifier(notifier)
  , m_modeChangeCallback(std::move(params.m_myPositionModeCallback))
  , m_hints(params.m_hints)
  , m_isInRouting(params.m_isRoutingActive)
  , m_needBlockAnimation(false)
  , m_wasRotationInScaling(false)
  , m_errorRadius(0.0)
  , m_horizontalAccuracy(0.0)
  , m_position(m2::PointD::Zero())
  , m_fixPosition(m2::PointD::Zero())
  , m_drawDirection(0.0)
  , m_oldPosition(m2::PointD::Zero())
  , m_oldDrawDirection(0.0)
  , m_enablePerspectiveInRouting(false)
  , m_chosenWidths(params.m_chosenWidths)
  , m_chosenWidthsCallback(std::move(params.m_chosenWidthsCallback))
  , m_enableAutoZoomInRouting(params.m_isAutozoomEnabled)
  , m_autoScale2d(GetScreenScale(kDefaultAutoZoom))
  , m_autoScale3d(m_autoScale2d)
  , m_lastGPSBearingTimer(false)
  , m_lastLocationTimestamp(0.0)
  , m_positionRoutingOffsetY(kPositionRoutingOffsetY * GetVisualScale())
  , m_isDirtyViewport(false)
  , m_isDirtyAutoZoom(false)
  , m_isPositionAssigned(false)
  , m_isDirectionAssigned(false)
  , m_isCompassAvailable(false)
  , m_positionIsObsolete(false)
  , m_needBlockAutoZoom(false)
  , m_routingNotFollowNotifyId(DrapeNotifier::kInvalidId)
  , m_blockAutoZoomNotifyId(DrapeNotifier::kInvalidId)
  , m_updateLocationNotifyId(DrapeNotifier::kInvalidId)
{
  using namespace location;

  m_mode = PendingPosition;
  if (m_hints.m_isLaunchByDeepLink)
  {
    m_desiredInitMode = NotFollow;
  }
  else if (m_hints.m_isFirstLaunch)
  {
    m_desiredInitMode = Follow;
  }
  else if (params.m_timeInBackground >= kMaxTimeInBackgroundSec)
  {
    m_desiredInitMode = Follow;
  }
  else
  {
    m_desiredInitMode = params.m_initMode;

    // Do not start position if we ended previous session without it.
    if (!m_isInRouting && m_desiredInitMode == NotFollowNoPosition)
      m_mode = NotFollowNoPosition;
  }

  if (m_modeChangeCallback)
    m_modeChangeCallback(m_mode, m_isInRouting);
}

MyPositionController::~MyPositionController()
{
  if (m_isChosenWidthUnsaved)
    SaveChosenWidths();
}

void MyPositionController::UpdatePosition()
{
  UpdateViewport(kDoNotChangeZoom);
}

void MyPositionController::OnUpdateScreen(ScreenBase const & screen)
{
  m_pixelRect = screen.PixelRectIn3d();
  m_screenScale = screen.GetScale();
  if (m_visiblePixelRect.IsEmptyInterior())
    SetVisibleViewport(m_pixelRect);
}

void MyPositionController::SetVisibleViewport(m2::RectD const & rect)
{
  m_visiblePixelRect = rect;
}

void MyPositionController::SetListener(ref_ptr<MyPositionController::Listener> listener)
{
  m_listener = listener;
}

m2::PointD const & MyPositionController::Position() const
{
  return m_position;
}

double MyPositionController::GetErrorRadius() const
{
  return m_errorRadius;
}

double MyPositionController::GetHorizontalAccuracy() const
{
  return m_horizontalAccuracy;
}

bool MyPositionController::IsModeChangeViewport() const
{
  return df::IsModeChangeViewport(m_mode);
}

bool MyPositionController::IsModeHasPosition() const
{
  return m_mode != location::PendingPosition && m_mode != location::NotFollowNoPosition;
}

void MyPositionController::DragStarted()
{
  m_needBlockAnimation = true;
}

void MyPositionController::DragEnded(m2::PointD const & distance)
{
  float const kBindingDistance = 0.1f;
  m_needBlockAnimation = false;
  if (distance.Length() > kBindingDistance * std::min(m_pixelRect.SizeX(), m_pixelRect.SizeY()))
    StopLocationFollow();

  UpdateViewport(kDoNotChangeZoom);
}

void MyPositionController::ScaleStarted()
{
  m_needBlockAnimation = true;
  ResetBlockAutoZoomTimer();
}

void MyPositionController::OnScaleChosen(double scale)
{
  bool const isPinchAfterScroll = m_mode == location::NotFollow && m_scrolledAwayTimer &&
                                  m_scrolledAwayTimer->ElapsedSeconds() < kPinchAfterScrollSec;
  // A look around or at the whole route does not change how the driving is seen.
  if (!m_isInRouting || !m_enableAutoZoomInRouting || m_isRouteOverview ||
      (m_mode != location::FollowAndRotate && !isPinchAfterScroll))
  {
    return;
  }

  double const scaleOfMeter = GetScaleOfMeter();
  if (scaleOfMeter <= 0.0)
    return;
  if (isPinchAfterScroll)
    m_scrolledAwayTimer->Reset();
  // The map may be on its way there: the slow automatic zoom must not take over.
  ResetBlockAutoZoomTimer();
  m_isReturnToChosen = false;
  ChosenWidth() = scale / scaleOfMeter;
  m_isChosenWidthUnsaved = true;
  // It writes a file, so not at every step of a pinch: the last one is saved when the zoom is not touched any more.
  if (!m_savedTimer || m_savedTimer->ElapsedSeconds() > kMinSaveIntervalSec)
    SaveChosenWidths();
}

void MyPositionController::SaveChosenWidths()
{
  m_isChosenWidthUnsaved = false;
  m_savedTimer.emplace();
  if (m_chosenWidthsCallback)
    m_chosenWidthsCallback(m_chosenWidths);
}

void MyPositionController::ScaleEnded()
{
  m_needBlockAnimation = false;
  ResetBlockAutoZoomTimer();
  if (m_wasRotationInScaling)
  {
    m_wasRotationInScaling = false;
    StopLocationFollow();
  }

  UpdateViewport(kDoNotChangeZoom);
}

void MyPositionController::TiltStarted()
{
  // Following with rotation goes on under any tilt. In the other mode the map is moved to a center calculated for the
  // tilt of that moment, so wait for the end of the gesture.
  m_needBlockAnimation = m_mode == location::Follow;
}

void MyPositionController::TiltEnded()
{
  if (!m_needBlockAnimation)
    return;

  m_needBlockAnimation = false;
  UpdateViewport(kDoNotChangeZoom);
}

void MyPositionController::Rotated()
{
  if (m_mode == location::FollowAndRotate)
    m_wasRotationInScaling = true;
}

void MyPositionController::Scrolled(m2::PointD const & distance)
{
  if (m_mode == location::PendingPosition)
    return;

  if (distance.Length() > 0)
  {
    if (m_isInRouting && m_mode == location::FollowAndRotate)
      m_scrolledAwayTimer.emplace();
    StopLocationFollow();
  }

  UpdateViewport(kDoNotChangeZoom);
}

void MyPositionController::ResetRoutingNotFollowTimer(bool blockTimer)
{
  if (m_isInRouting)
  {
    m_routingNotFollowTimer.Reset();
    m_blockRoutingNotFollowTimer = blockTimer;
    ResetNotification(m_routingNotFollowNotifyId);
  }
}

void MyPositionController::ResetBlockAutoZoomTimer()
{
  if (m_isInRouting && m_enableAutoZoomInRouting)
  {
    m_needBlockAutoZoom = true;
    m_blockAutoZoomTimer.Reset();
    ResetNotification(m_blockAutoZoomNotifyId);
  }
}

void MyPositionController::CorrectScalePoint(m2::PointD & pt) const
{
  if (IsModeChangeViewport())
    pt = GetRotationPixelCenter();
}

void MyPositionController::CorrectScalePoint(m2::PointD & pt1, m2::PointD & pt2) const
{
  if (IsModeChangeViewport())
  {
    m2::PointD const oldPt1(pt1);
    pt1 = GetRotationPixelCenter();
    pt2 = pt2 - oldPt1 + pt1;
  }
}

void MyPositionController::CorrectGlobalScalePoint(m2::PointD & pt) const
{
  if (IsModeChangeViewport())
    pt = m_position;
}

void MyPositionController::SetRenderShape(ref_ptr<dp::GraphicsContext> context, ref_ptr<dp::TextureManager> texMng,
                                          drape_ptr<MyPosition> && shape, Arrow3d::PreloadedData && preloadedData)
{
  m_shape = std::move(shape);
  if (!m_shape->InitArrow(context, texMng, std::move(preloadedData)))
  {
    m_shape.reset();
    LOG(LERROR, ("Invalid Arrow3D mesh."));
  }
}

void MyPositionController::ResetRenderShape()
{
  m_shape.reset();
}

void MyPositionController::NextMode(ScreenBase const & screen)
{
  // When the app is awaiting location (indicator is active) and the user presses on the indicator, location updates
  // will be stopped and goes into NotFollowNoPosition state. The next press on the indicator will start location
  // updates again.
  if (IsWaitingForLocation())
  {
    m_desiredInitMode = location::Follow;
    ChangeMode(location::NotFollowNoPosition);
    return;
  }

  // Start looking for location.
  if (m_mode == location::NotFollowNoPosition)
  {
    ChangeMode(location::PendingPosition);

    if (!m_isPositionAssigned)
    {
      // This is the first user location request (button touch) after controller's initialization
      // with some previous not Follow state. The new mode will be Follow to center on the position.
      m_desiredInitMode = location::Follow;
    }
    return;
  }

  // Calculate preferred zoom level.
  int const currentZoom = GetZoomLevel(screen);
  int preferredZoomLevel = kDoNotChangeZoom;
  if (currentZoom < kZoomThreshold)
    preferredZoomLevel = std::min(GetZoomLevel(screen, m_position, m_errorRadius), kMaxScaleZoomLevel);

  // In routing not-follow -> follow-and-rotate, otherwise not-follow -> follow.
  if (m_mode == location::NotFollow)
  {
    ChangeMode(m_isInRouting ? location::FollowAndRotate : location::Follow);
    ReturnToPosition(preferredZoomLevel);
    return;
  }

  // From follow mode we transit to follow-and-rotate if compass is available or
  // routing is enabled.
  if (m_mode == location::Follow)
  {
    if (IsRotationAvailable() || m_isInRouting)
    {
      ChangeMode(location::FollowAndRotate);
      ReturnToPosition(preferredZoomLevel);
    }
    return;
  }

  // From follow-and-rotate mode we can transit to follow mode.
  if (m_mode == location::FollowAndRotate)
  {
    // Zoom out to where the overview is flat. A tilt made by the user stays.
    if (m_isInRouting && screen.isPerspective() && !screen.HasManualTilt() &&
        screen.GetScale() < ScreenBase::GetStartPerspectiveScale())
    {
      preferredZoomLevel = static_cast<int>(GetZoomLevel(ScreenBase::GetStartPerspectiveScale() * 1.1));
    }
    ChangeMode(location::Follow);
    m_isRouteOverview = m_isInRouting;
    ChangeModelView(m_position, 0.0, m_visiblePixelRect.Center(), preferredZoomLevel);
  }
}

// static
bool MyPositionController::IsStanding(location::GpsInfo const & info)
{
  return info.HasSpeed() && info.m_speed < kStandingSpeedMps;
}

m2::PointD MyPositionController::HoldWhileStanding(location::GpsInfo const & info, bool isNavigable)
{
  // On a route the fix is moved onto the road: a position from before that is of no use.
  if (isNavigable != m_isStandingNavigable || info.m_timestamp < m_standingSince)
    m_heldPosition.reset();
  m_isStandingNavigable = isNavigable;

  if (!IsStanding(info))
  {
    m_standingSince = kNotStanding;
    m_isHeld = false;
    return m_fixPosition;
  }

  if (m_standingSince == kNotStanding || info.m_timestamp < m_standingSince)
    m_standingSince = info.m_timestamp;

  bool const isNearHeld =
      m_heldPosition && mercator::DistanceOnEarth(*m_heldPosition, m_fixPosition) <= kStandingRadiusM;
  if (m_isHeld && isNearHeld)
    return *m_heldPosition;

  // Near the last place, only the speed was wrong for a moment and there is nothing to settle.
  m_isHeld = m_isHeld || isNearHeld || info.m_timestamp - m_standingSince >= kStandingSettleSec;
  if (m_isHeld)
    m_heldPosition = m_fixPosition;
  return m_fixPosition;
}

void MyPositionController::OnLocationUpdate(location::GpsInfo const & info, bool isNavigable, ScreenBase const & screen)
{
  m2::PointD const oldPos = GetDrawablePosition();
  double const oldAzimut = GetDrawableAzimut();
  m2::PointD const oldTargetPos = m_position;
  double const oldTargetAzimut = m_drawDirection;

  m2::RectD const rect = mercator::MetersToXY(info.m_longitude, info.m_latitude, info.m_horizontalAccuracy);
  // Use FromLatLon instead of rect.Center() since in case of large info.m_horizontalAccuracy
  // there is significant difference between the real location and the estimated one.
  m_fixPosition = mercator::FromLatLon(info.m_latitude, info.m_longitude);
  m_position = HoldWhileStanding(info, isNavigable);
  m_errorRadius = rect.SizeX() * 0.5;
  m_horizontalAccuracy = info.m_horizontalAccuracy;

  if (info.m_speed > 0.0)
  {
    double const mercatorPerMeter = m_errorRadius / info.m_horizontalAccuracy;
    m_autoScale2d = mercatorPerMeter * CalculateZoomBySpeed(info.m_speed, false /* isPerspectiveAllowed */);
    m_autoScale3d = mercatorPerMeter * CalculateZoomBySpeed(info.m_speed, true /* isPerspectiveAllowed */);
  }
  else
  {
    m_autoScale2d = m_autoScale3d = kUnknownAutoZoom;
  }

  // Sets direction based on GPS if:
  // 1. Compass is not available.
  // 2. Direction must be glued to the route during routing (route-corrected angle is set only in
  // OnLocationUpdate(): in OnCompassUpdate() the angle always has the original value.
  // 3. Device is moving faster then pedestrian.
  bool const isMovingFast = info.HasSpeed() && info.m_speed > kMinSpeedThresholdMps;
  bool const glueArrowInRouting = isNavigable && m_isArrowGluedInRouting;

  // The bearing of a receiver that hardly moves is noise. The direction of the road is not, but it stays with the held
  // position.
  bool const isBearingNoise = m_isDirectionAssigned && (glueArrowInRouting ? m_position != m_fixPosition
                                                                           : info.HasSpeed() && !isMovingFast);

  if ((!m_isCompassAvailable || glueArrowInRouting || isMovingFast) && info.HasBearing() && !isBearingNoise)
  {
    SetDirection(math::DegToRad(info.m_bearing));
    m_lastGPSBearingTimer.Reset();
  }

  // The same fix comes again until there is a newer one: the marker is on its way already.
  bool const isOnTheWay = AlmostCurrentPosition(oldTargetPos) && AlmostCurrentAzimut(oldTargetAzimut) &&
                          AnimationSystem::Instance().AnimationExists(Animation::Object::MyPositionArrow);
  if (m_isPositionAssigned && !isOnTheWay && (!AlmostCurrentPosition(oldPos) || !AlmostCurrentAzimut(oldAzimut)))
  {
    CreateAnim(oldPos, oldAzimut, screen, kPositionUpdateDurationSec);
    m_isDirtyViewport = true;
  }

  // Assume that every new position is fresh enough. We can't make some straightforward filtering here
  // like comparing system_clock::now().time_since_epoch() and info.m_timestamp, because can't rely
  // on valid time settings on endpoint device.
  m_positionIsObsolete = false;

  if (!m_isPositionAssigned)
  {
    location::EMyPositionMode newMode = m_desiredInitMode;
    ChangeMode(newMode);

    if (!m_hints.m_isFirstLaunch || !AnimationSystem::Instance().AnimationExists(Animation::Object::MapPlane))
    {
      if (m_mode == location::Follow)
      {
        ChangeModelView(m_position, kDoNotChangeZoom);
      }
      else if (m_mode == location::FollowAndRotate)
      {
        ChangeModelView(m_position, m_drawDirection,
                        m_isInRouting ? GetRoutingRotationPixelCenter() : m_visiblePixelRect.Center(),
                        kDoNotChangeZoom);
      }
    }
  }
  else if (m_mode == location::PendingPosition)
  {
    if (m_isInRouting)
    {
      ChangeMode(location::FollowAndRotate);
      UpdateViewport(kMaxScaleZoomLevel);
    }
    else
    {
      ChangeMode(location::Follow);
      if (m_hints.m_isFirstLaunch)
      {
        if (!AnimationSystem::Instance().AnimationExists(Animation::Object::MapPlane))
          ChangeModelView(m_position, kDoNotChangeZoom);
      }
      else if (GetZoomLevel(screen, m_position, m_errorRadius) <= kMaxScaleZoomLevel)
      {
        m2::PointD const size(m_errorRadius, m_errorRadius);
        ChangeModelView(m2::RectD(m_position - size, m_position + size));
      }
      else
      {
        ChangeModelView(m_position, kMaxScaleZoomLevel);
      }
    }
  }
  else if (m_mode == location::NotFollowNoPosition)
  {
    if (m_isInRouting)
    {
      ChangeMode(location::FollowAndRotate);
      UpdateViewport(kMaxScaleZoomLevel);
    }
    else
    {
      // Here we silently get the position and go to NotFollow mode.
      ChangeMode(location::NotFollow);
    }
  }

  m_isPositionAssigned = true;

  if (m_listener != nullptr)
    m_listener->PositionChanged(m_fixPosition, IsModeHasPosition());

  if (fabs(m_lastLocationTimestamp - info.m_timestamp) > 1.0E-5)
  {
    m_lastLocationTimestamp = info.m_timestamp;
    m_updateLocationTimer.Reset();
    ResetNotification(m_updateLocationNotifyId);
  }
}

void MyPositionController::LoseLocation()
{
  if (m_mode == location::NotFollowNoPosition)
    return;
  else if (m_mode == location::Follow || m_mode == location::FollowAndRotate)
    ChangeMode(location::PendingPosition);
  else
    ChangeMode(location::NotFollowNoPosition);

  if (m_listener != nullptr)
    m_listener->PositionChanged(m_fixPosition, false /* hasPosition */);
}

void MyPositionController::OnCompassUpdate(location::CompassInfo const & info, ScreenBase const & screen)
{
  m_isCompassAvailable = true;

  if (m_isArrowGluedInRouting && IsInRouting())
    return;

  if (m_lastGPSBearingTimer.ElapsedSeconds() < kGpsBearingLifetimeSec)
    return;

  double const oldAzimut = GetDrawableAzimut();

  SetDirection(info.m_bearing);

  if (m_isPositionAssigned && m_mode == location::FollowAndRotate && !AlmostCurrentAzimut(oldAzimut))
  {
    CreateAnim(GetDrawablePosition(), oldAzimut, screen, 0.0 /* minDuration */);
    m_isDirtyViewport = true;
  }
}

void MyPositionController::SetRoadGrade(std::optional<double> grade)
{
  m_targetPitch = grade ? Arrow3d::GetPitchForGrade(*grade) : 0.0;
}

void MyPositionController::AdvancePitch(double elapsedSeconds)
{
  double const left = (m_targetPitch - m_pitch) * std::exp(-elapsedSeconds / kPitchSmoothingSec);
  m_pitch = std::fabs(left) < kPitchEps ? m_targetPitch : m_targetPitch - left;
}

bool MyPositionController::UpdateViewportWithAutoZoom()
{
  // The chase view and a zoom chosen by hand keep their distance at every speed, standing too.
  bool const isChosen = HasChosenWidth();
  bool const isBlocked = m_needBlockAutoZoom && !(isChosen && m_isReturnToChosen);
  double autoScale = m_enablePerspectiveInRouting ? m_autoScale3d : m_autoScale2d;
  if (isChosen)
    autoScale = GetScaleOfWidth(ChosenWidth());
  else if (IsChaseView())
    autoScale = GetChaseScale();
  if (autoScale > 0.0 && m_mode == location::FollowAndRotate && m_isInRouting && m_enableAutoZoomInRouting &&
      !isBlocked)
  {
    ChangeModelView(autoScale, m_position, m_drawDirection, GetRoutingRotationPixelCenter());
    return true;
  }
  return false;
}

void MyPositionController::FollowPosition()
{
  if (m_isChosenWidthUnsaved && m_savedTimer->ElapsedSeconds() > kMinSaveIntervalSec)
    SaveChosenWidths();

  bool const isBlocked = m_needBlockAnimation || (m_isTiltChanging && m_mode == location::Follow);
  if ((m_isDirtyViewport || m_isDirtyAutoZoom) && !isBlocked)
  {
    if (!UpdateViewportWithAutoZoom() && m_isDirtyViewport)
      UpdateViewport(kDoNotChangeZoom);
    m_isDirtyViewport = false;
    m_isDirtyAutoZoom = false;
  }

  if (!IsModeChangeViewport())
    m_isPendingPosition = m_isPendingDirection = false;
}

void MyPositionController::Render(ref_ptr<dp::GraphicsContext> context, ref_ptr<gpu::ProgramManager> mng,
                                  ScreenBase const & screen, int zoomLevel, FrameValues const & frameValues)
{
  CheckNotFollowRouting();

  if (m_shape != nullptr && IsModeHasPosition())
  {
    CheckBlockAutoZoom();
    CheckUpdateLocation();

    FollowPosition();

    /// @todo Put under !m_hints.m_screenshotMode?
    /// Why do we have 6 modifiers (and 6 variables inside), if better to make 1 function m_shape->Render(Params)?
    m_shape->SetPositionObsolete(m_positionIsObsolete);
    m_shape->SetPosition(GetDrawablePosition());
    m_shape->SetAzimuth(static_cast<float>(GetDrawableAzimut()));
    m_shape->SetPitch(m_pitch);
    m_shape->SetIsValidAzimuth(IsRotationAvailable());
    // From low behind the position the circle of the accuracy would cover the road.
    m_shape->SetAccuracy(IsChaseScale() ? 0.0f : static_cast<float>(m_errorRadius));
    m_shape->SetRoutingMode(IsInRouting());
    m_shape->SetRealLength(IsChaseView() && m_horizontalAccuracy > 0.0
                               ? kChaseCarLengthMeters * m_errorRadius / m_horizontalAccuracy
                               : 0.0);

    if (!m_hints.m_screenshotMode)
    {
      m_shape->RenderAccuracy(context, mng, screen, zoomLevel, frameValues);
      m_shape->RenderMyPosition(context, mng, screen, zoomLevel, frameValues);
    }
  }
}

bool MyPositionController::IsRouteFollowingActive() const
{
  return IsInRouting() && m_mode == location::FollowAndRotate;
}

bool MyPositionController::AlmostCurrentPosition(m2::PointD const & pos) const
{
  // About 1 mm, less than a pixel in the chase view. Up to 20 km/h the position moves less than a metre between two updates, and each of these moves counts:
  // what is left out here is drawn as a jump, without the map.
  double constexpr kPositionEqualityDelta = 1e-8;
  return pos.EqualDxDy(m_position, kPositionEqualityDelta);
}

bool MyPositionController::AlmostCurrentAzimut(double azimut) const
{
  double constexpr kDirectionEqualityDelta = 1e-3;
  return AlmostEqualAbs(azimut, m_drawDirection, kDirectionEqualityDelta);
}

void MyPositionController::SetDirection(double bearing)
{
  m_drawDirection = bearing;
  m_isDirectionAssigned = true;
}

void MyPositionController::ChangeMode(location::EMyPositionMode newMode)
{
  if (m_isInRouting && (m_mode != newMode) && (newMode == location::FollowAndRotate))
    ResetBlockAutoZoomTimer();

  if (newMode == location::FollowAndRotate)
  {
    m_isRouteOverview = false;
    // Back to the zoom chosen by hand, standing too.
    if (m_mode != newMode && HasChosenWidth())
      m_isDirtyAutoZoom = m_isReturnToChosen = true;
  }

  m_mode = newMode;
  // The map does not go there any more.
  if (!IsModeChangeViewport())
  {
    m_animCreator = nullptr;
    m_isPendingPosition = m_isPendingDirection = false;
  }
  if (m_modeChangeCallback)
    m_modeChangeCallback(m_mode, m_isInRouting);
}

bool MyPositionController::IsWaitingForLocation() const
{
  if (m_mode == location::NotFollowNoPosition)
    return false;

  if (!m_isPositionAssigned)
    return true;

  return m_mode == location::PendingPosition;
}

void MyPositionController::StopLocationFollow()
{
  if (m_mode == location::Follow || m_mode == location::FollowAndRotate)
    ChangeMode(location::NotFollow);
  m_desiredInitMode = location::NotFollow;

  ResetRoutingNotFollowTimer();
}

void MyPositionController::OnEnterForeground(double backgroundTime)
{
  // Handle the case when the app was in the background for a long time and the user is opening the app.
  if (backgroundTime >= kMaxTimeInBackgroundSec)
  {
    // When location was active during previous session the app will try to follow the user.
    if (m_mode == location::NotFollow)
    {
      ChangeMode(m_isInRouting ? location::FollowAndRotate : location::Follow);
      ReturnToPosition(kDoNotChangeZoom);
    }

    // When location was stopped by the user manually app will try to find position but without following.
    else if (m_mode == location::NotFollowNoPosition)
    {
      ChangeMode(location::PendingPosition);
    }
  }
}

void MyPositionController::OnEnterBackground() {}

void MyPositionController::OnCompassTapped()
{
  if (m_mode == location::FollowAndRotate)
  {
    ChangeMode(location::Follow);
    ChangeModelView(m_position, 0.0, m_visiblePixelRect.Center(), kDoNotChangeZoom);
  }
  else
  {
    ChangeModelView(0.0);
  }
}

TAnimationCreator MyPositionController::TakeAnimCreator()
{
  if (!m_animCreator)
    return {};
  // To where the map goes with it: a newer update may come before the animation is made, and has a map move of its own.
  return [creator = std::exchange(m_animCreator, nullptr), position = m_position,
          direction = m_drawDirection](ref_ptr<Animation> syncAnim) { return creator(syncAnim, position, direction); };
}

void MyPositionController::ChangeModelView(m2::PointD const & center, int zoomLevel)
{
  if (m_listener)
    m_listener->ChangeModelView(center, zoomLevel, TakeAnimCreator());
}

void MyPositionController::ChangeModelView(double azimuth)
{
  if (m_listener)
    m_listener->ChangeModelView(azimuth, TakeAnimCreator());
}

void MyPositionController::ChangeModelView(m2::RectD const & rect)
{
  if (m_listener)
    m_listener->ChangeModelView(rect, TakeAnimCreator());
}

void MyPositionController::ChangeModelView(m2::PointD const & userPos, double azimuth, m2::PointD const & pxZero,
                                           int zoomLevel, Animation::TAction const & onFinishAction)
{
  if (m_listener)
    m_listener->ChangeModelView(userPos, azimuth, pxZero, zoomLevel, onFinishAction, TakeAnimCreator());
}

void MyPositionController::ChangeModelView(double autoScale, m2::PointD const & userPos, double azimuth,
                                           m2::PointD const & pxZero)
{
  if (m_listener)
    m_listener->ChangeModelView(autoScale, userPos, azimuth, pxZero, TakeAnimCreator());
}

void MyPositionController::UpdateViewport(int zoomLevel)
{
  if (IsWaitingForLocation())
    return;

  if (m_mode == location::Follow)
  {
    ChangeModelView(m_position, zoomLevel);
  }
  else if (m_mode == location::FollowAndRotate)
  {
    ChangeModelView(m_position, m_drawDirection,
                    m_isInRouting ? GetRoutingRotationPixelCenter() : m_visiblePixelRect.Center(), zoomLevel);
  }
}

m2::PointD MyPositionController::GetRotationPixelCenter() const
{
  if (m_mode == location::Follow)
    return m_visiblePixelRect.Center();

  if (m_mode == location::FollowAndRotate)
    return m_isInRouting ? GetRoutingRotationPixelCenter() : m_visiblePixelRect.Center();

  return m2::PointD::Zero();
}

m2::PointD MyPositionController::GetRoutingRotationPixelCenter() const
{
  double offsetY = m_positionRoutingOffsetY;
  if (IsChaseView())
    offsetY = std::max(offsetY, kChasePositionShare * m_visiblePixelRect.SizeY());
  return {m_visiblePixelRect.Center().x, m_visiblePixelRect.maxY() - offsetY};
}

void MyPositionController::UpdateRoutingOffsetY(bool useDefault, int offsetY)
{
  double const vs = GetVisualScale();
  m_positionRoutingOffsetY = useDefault ? kPositionRoutingOffsetY * vs : offsetY + Arrow3d::GetMaxBottomSize() * vs;
}

m2::PointD MyPositionController::GetDrawablePosition()
{
  m2::PointD position;
  if (AnimationSystem::Instance().GetArrowPosition(position))
  {
    m_isPendingPosition = false;
    return position;
  }

  if (m_isPendingPosition)
    return m_oldPosition;

  return m_position;
}

double MyPositionController::GetDrawableAzimut()
{
  double angle;
  if (AnimationSystem::Instance().GetArrowAngle(angle))
  {
    m_isPendingDirection = false;
    return angle;
  }

  if (m_isPendingDirection)
    return m_oldDrawDirection;

  return m_drawDirection;
}

double MyPositionController::GetDistanceBehindUpdate()
{
  m2::PointD const drawn = GetDrawablePosition();
  if (!m_isPositionAssigned || mercator::DistanceOnEarth(drawn, m_fixPosition) > kMaxDistanceBehindM)
    return 0.0;

  m2::PointD const way = m_fixPosition - drawn;
  // In a sharp turn the drawn direction is not the one of the update yet.
  auto const isAlong = [&way](double azimuth) { return way.x * std::sin(azimuth) + way.y * std::cos(azimuth) >= 0.0; };
  bool const isBehind = isAlong(GetDrawableAzimut()) || isAlong(m_drawDirection);
  return isBehind ? way.Length() : -way.Length();
}

void MyPositionController::CreateAnim(m2::PointD const & oldPos, double oldAzimut, ScreenBase const & screen,
                                      double minDuration)
{
  double moveDuration = PositionInterpolator::GetMoveDuration(oldPos, m_position, screen);
  double const rotateDuration = AngleInterpolator::GetRotateDuration(oldAzimut, m_drawDirection);
  if (df::IsAnimationAllowed(std::max(moveDuration, rotateDuration), screen))
  {
    moveDuration = std::max(moveDuration, minDuration);
    if (IsModeChangeViewport())
    {
      m_animCreator = [this, moveDuration, minDuration](ref_ptr<Animation> syncAnim, m2::PointD const & position,
                                                        double direction) -> drape_ptr<Animation>
      {
        if (syncAnim != nullptr && minDuration > 0.0)
          syncAnim->SetMinDuration(minDuration);
        m2::PointD const start = GetDrawablePosition();
        if (syncAnim != nullptr && syncAnim->GetType() == Animation::Type::MapFollow)
          static_cast<MapFollowAnimation *>(syncAnim.get())->SetMarkerMove(start, position);
        drape_ptr<Animation> anim = make_unique_dp<ArrowAnimation>(
            start, position, syncAnim == nullptr ? moveDuration : syncAnim->GetDuration(),
            GetDrawableAzimut(), direction);
        if (syncAnim != nullptr)
        {
          anim->SetMaxDuration(syncAnim->GetMaxDuration());
          anim->SetMinDuration(minDuration > 0.0 ? minDuration : syncAnim->GetMinDuration());
        }
        // The animation starts from what was drawn last and takes over from here.
        m_isPendingPosition = m_isPendingDirection = false;
        return anim;
      };
      m_oldPosition = oldPos;
      m_oldDrawDirection = oldAzimut;
      m_isPendingPosition = m_isPendingDirection = true;
    }
    else
    {
      auto anim = make_unique_dp<ArrowAnimation>(oldPos, m_position, moveDuration, oldAzimut, m_drawDirection);
      if (minDuration > 0.0)
        anim->SetMinDuration(minDuration);
      AnimationSystem::Instance().CombineAnimation(std::move(anim));
    }
  }
}

void MyPositionController::EnablePerspectiveInRouting(bool enablePerspective)
{
  bool const wasChaseView = IsChaseView();
  m_enablePerspectiveInRouting = enablePerspective;
  m_isReturnToChosen = m_isReturnToChosen || IsChaseView() != wasChaseView;
}

void MyPositionController::SetThirdPersonView(bool isEnabled, double viewWidthMeters)
{
  bool const wasChaseView = IsChaseView();
  // Another distance in the settings replaces the one chosen by hand. The first call only brings the saved settings.
  if (m_isThirdPersonViewSet && viewWidthMeters != m_chaseViewWidthMeters)
  {
    m_chosenWidths.m_chase = 0.0;
    SaveChosenWidths();
  }
  m_isThirdPersonViewSet = true;
  m_isThirdPersonView = isEnabled;
  m_chaseViewWidthMeters = viewWidthMeters;
  m_isReturnToChosen = m_isReturnToChosen || IsChaseView() != wasChaseView;
  if (IsChaseView())
    UpdateViewportWithAutoZoom();
  else if (wasChaseView && HasChosenWidth() && m_mode == location::FollowAndRotate)
    m_isDirtyAutoZoom = true;
  else if (wasChaseView)
    LeaveChaseScale();
}

bool MyPositionController::IsChaseScale() const
{
  return IsChaseView() && m_screenScale > 0.0 && m_screenScale < GetScreenScale(kAfterChaseZoom);
}

bool MyPositionController::IsChaseView() const
{
  // With the automatic zoom only, which brings the map so close: not on foot, where it is off.
  return m_isThirdPersonView && m_enablePerspectiveInRouting && m_isInRouting && !m_isRouteOverview &&
         m_enableAutoZoomInRouting;
}

void MyPositionController::LeaveChaseScale()
{
  // Only a map closer than that: the user may have brought it farther.
  if (m_screenScale <= 0.0 || m_screenScale >= GetScreenScale(kAfterChaseZoom))
    return;
  if (m_mode == location::Follow || m_mode == location::FollowAndRotate)
    UpdateViewport(kAfterChaseZoom);
  else
    m_isChaseScaleLeft = true;
}

int MyPositionController::TakeZoomAfterChase(int zoomLevel)
{
  // Only a map that is still that close: the user may have brought it farther meanwhile.
  bool const isLeft = m_isChaseScaleLeft && !IsChaseView() && m_screenScale > 0.0 &&
                      m_screenScale < GetScreenScale(kAfterChaseZoom);
  m_isChaseScaleLeft = false;
  return isLeft && zoomLevel == kDoNotChangeZoom ? kAfterChaseZoom : zoomLevel;
}

void MyPositionController::ReturnToPosition(int zoomLevel)
{
  double const scale =
      m_mode == location::FollowAndRotate && HasChosenWidth() ? GetScaleOfWidth(ChosenWidth()) : kUnknownAutoZoom;
  if (scale <= 0.0 || m_screenScale <= 0.0)
  {
    UpdateViewport(TakeZoomAfterChase(zoomLevel));
    return;
  }

  m_isChaseScaleLeft = false;
  // The automatic zoom is slow over a far way: a quick one to about the chosen scale first.
  double constexpr kFarRatio = 1.5;
  bool const isFar = std::max(scale / m_screenScale, m_screenScale / scale) > kFarRatio;
  ChangeModelView(m_position, m_drawDirection, GetRoutingRotationPixelCenter(),
                  isFar ? static_cast<int>(std::lround(df::GetZoomLevel(scale))) : kDoNotChangeZoom,
                  [this](ref_ptr<Animation>) { UpdateViewportWithAutoZoom(); });
}

double MyPositionController::GetScaleOfMeter() const
{
  if (m_horizontalAccuracy <= 0.0 || m_pixelRect.SizeX() <= 0.0)
    return kUnknownAutoZoom;
  double const mercatorPerMeter = m_errorRadius / m_horizontalAccuracy;
  return mercatorPerMeter / m_pixelRect.SizeX();
}

double MyPositionController::GetScaleOfWidth(double widthMeters) const
{
  double const scaleOfMeter = GetScaleOfMeter();
  if (scaleOfMeter <= 0.0)
    return kUnknownAutoZoom;
  // Not closer than the map can be brought, or the view would not change at all.
  return std::max(scaleOfMeter * widthMeters, GetScreenScale(scales::GetUpperStyleScale() + kMagnifiedScales - 0.5));
}

AutoTilt MyPositionController::GetAutoTilt() const
{
  if (!m_enablePerspectiveInRouting)
    return AutoTilt::Flat;
  if (m_isInRouting)
    return m_isRouteOverview ? AutoTilt::Overview : (IsChaseView() ? AutoTilt::Chase : AutoTilt::Driving);
  return m_enableTiltInFreeDrive && m_mode == location::FollowAndRotate ? AutoTilt::Driving : AutoTilt::Flat;
}

void MyPositionController::EnableAutoZoomInRouting(bool enableAutoZoom)
{
  bool const wasChaseView = IsChaseView();
  m_enableAutoZoomInRouting = enableAutoZoom;
  // The way back to the automatic zoom.
  m_chosenWidths = {};
  SaveChosenWidths();
  ResetBlockAutoZoomTimer();
  if (wasChaseView && !IsChaseView())
    LeaveChaseScale();
}

void MyPositionController::ActivateRouting(int zoomLevel, bool enableAutoZoom, bool isArrowGlued)
{
  if (!m_isInRouting)
  {
    m_isInRouting = true;
    m_isArrowGluedInRouting = isArrowGlued;
    m_enableAutoZoomInRouting = enableAutoZoom;
    // It was held beside the road with the direction of the compass. The next fix is on the road and turned along it.
    m_heldPosition.reset();

    ChangeMode(location::FollowAndRotate);
    ChangeModelView(m_position, m_isDirectionAssigned ? m_drawDirection : 0.0, GetRoutingRotationPixelCenter(),
                    zoomLevel, [this](ref_ptr<Animation> anim)
    {
      // Into the chase view or to the chosen zoom from there, standing too, when nothing else would ask for it.
      if (!((IsChaseView() || HasChosenWidth()) && UpdateViewportWithAutoZoom()))
        UpdateViewport(kDoNotChangeZoom);
    });
    ResetRoutingNotFollowTimer();
    // The chase view does not wait for the block of the automatic zoom that the change of the mode started.
    if (IsChaseView())
      m_needBlockAutoZoom = false;
  }
}

void MyPositionController::DeactivateRouting()
{
  if (m_isInRouting)
  {
    bool const wasChaseView = IsChaseView();
    if (m_isChosenWidthUnsaved)
      SaveChosenWidths();
    m_isInRouting = false;
    m_isArrowGluedInRouting = false;
    m_targetPitch = 0.0;

    m_isDirectionAssigned = m_isCompassAvailable && m_isDirectionAssigned;

    ChangeMode(location::Follow);
    // Not left as close as the chase view was.
    bool const isClose = (wasChaseView || m_isChaseScaleLeft) && m_screenScale > 0.0 &&
                         m_screenScale < GetScreenScale(kAfterChaseZoom);
    m_isChaseScaleLeft = false;
    ChangeModelView(m_position, 0.0, m_visiblePixelRect.Center(), isClose ? kAfterChaseZoom : kDoNotChangeZoom);
  }
}

// This code schedules the execution of checkFunction on FR after timeout. Additionally
// there is the protection from multiple scheduling.
#define CHECK_ON_TIMEOUT(id, timeout, checkFunction)                                                               \
  if (id == DrapeNotifier::kInvalidId)                                                                             \
  {                                                                                                                \
    id = m_notifier->Notify(ThreadsCommutator::RenderThread, std::chrono::seconds(static_cast<uint32_t>(timeout)), \
                            false /* repeating */, [this](uint64_t notifyId)                                       \
    {                                                                                                              \
      if (notifyId != id)                                                                                          \
        return;                                                                                                    \
      checkFunction();                                                                                             \
      id = DrapeNotifier::kInvalidId;                                                                              \
    });                                                                                                            \
  }

void MyPositionController::CheckNotFollowRouting()
{
  if (!m_blockRoutingNotFollowTimer && IsInRouting() && m_mode == location::NotFollow)
  {
    CHECK_ON_TIMEOUT(m_routingNotFollowNotifyId, kMaxNotFollowRoutingTimeSec, CheckNotFollowRouting);
    if (m_routingNotFollowTimer.ElapsedSeconds() >= kMaxNotFollowRoutingTimeSec)
    {
      ChangeMode(location::FollowAndRotate);
      ReturnToPosition(kDoNotChangeZoom);
    }
  }
}

void MyPositionController::CheckBlockAutoZoom()
{
  if (m_needBlockAutoZoom)
  {
    CHECK_ON_TIMEOUT(m_blockAutoZoomNotifyId, kMaxBlockAutoZoomTimeSec, CheckBlockAutoZoom);
    if (m_blockAutoZoomTimer.ElapsedSeconds() >= kMaxBlockAutoZoomTimeSec)
    {
      m_needBlockAutoZoom = false;
      // The chosen zoom did not wait for it.
      m_isDirtyAutoZoom = m_isDirtyAutoZoom || !HasChosenWidth();
    }
  }
}

void MyPositionController::CheckUpdateLocation()
{
  if (!m_positionIsObsolete)
  {
    CHECK_ON_TIMEOUT(m_updateLocationNotifyId, kMaxUpdateLocationInvervalSec, CheckUpdateLocation);
    if (m_updateLocationTimer.ElapsedSeconds() >= kMaxUpdateLocationInvervalSec)
    {
      m_positionIsObsolete = true;
      m_autoScale2d = m_autoScale3d = kUnknownAutoZoom;
    }
  }
}

#undef CHECK_ON_TIMEOUT
}  // namespace df
