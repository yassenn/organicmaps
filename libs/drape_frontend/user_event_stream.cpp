#include "drape_frontend/user_event_stream.hpp"
#include "drape_frontend/animation/follow_animation.hpp"
#include "drape_frontend/animation/linear_animation.hpp"
#include "drape_frontend/animation/parallel_animation.hpp"
#include "drape_frontend/animation/scale_animation.hpp"
#include "drape_frontend/animation/sequence_animation.hpp"
#include "drape_frontend/animation_constants.hpp"
#include "drape_frontend/animation_system.hpp"
#include "drape_frontend/animation_utils.hpp"
#include "drape_frontend/screen_animations.hpp"
#include "drape_frontend/screen_operations.hpp"
#include "drape_frontend/visual_params.hpp"

#include "geometry/mercator.hpp"

#include "platform/platform.hpp"

#include "base/macros.hpp"
#include "base/math.hpp"

#include <algorithm>
#include <cmath>
#include <utility>

#ifdef DEBUG
#define TEST_CALL(action) \
  if (m_testFn)           \
  m_testFn(action)
#else
#define TEST_CALL(action)
#endif

namespace df
{
namespace
{
uint64_t constexpr kDoubleTapPauseMs = 250;
uint64_t constexpr kLongTouchMs = 500;
uint64_t constexpr kKineticDelayMs = 500;

float constexpr kForceTapThreshold = 0.75;

// How long the map goes from one automatic tilt to another.
double constexpr kAutoTiltDurationSec = 0.6;
// The whole range of the tilt takes this part of the screen height.
double constexpr kTiltRangeInScreenHeights = 0.45;
// The tilt that way gives, as when 54 degrees was the lowest view: the lower ones of now take a longer way.
double constexpr kTiltOfRange = math::pi * 54.45 / 180.0;
// The least height a rect is fit into under the sky, in the height of the viewport.
double constexpr kMinFitHeight = 0.1;
// A smaller tilt is made flat at the end of the gesture.
double constexpr kFlatTilt = math::DegToRad(3.0);
// The line between the fingers may be up to 70 degrees off the horizontal: so are the thumb and the index finger.
double constexpr kTiltFingersSlope = 2.75;
// The way of the fingers may be up to 40 degrees off the vertical.
double constexpr kTiltDirectionRatio = 1.19;
// And up to 45 degrees between the ways of the two.
double constexpr kTiltFingersCos = 0.707;
// A part of the drag threshold.
double constexpr kRestingFingerWay = 0.35;
// How long one finger waits for the other to start, and the least part of its way that is not a rest.
double constexpr kLateFingerSec = 0.1;
double constexpr kSlowFingerRatio = 0.25;

double GetMiddleY(Touch const & t1, Touch const & t2)
{
  return (static_cast<double>(t1.m_location.y) + t2.m_location.y) / 2.0;
}

size_t GetValidTouchesCount(std::array<Touch, 2> const & touches)
{
  size_t result = 0;
  if (touches[0].m_id != -1)
    ++result;
  if (touches[1].m_id != -1)
    ++result;

  return result;
}
}  // namespace

#ifdef DEBUG
char const * UserEventStream::BEGIN_DRAG = "BeginDrag";
char const * UserEventStream::DRAG = "Drag";
char const * UserEventStream::END_DRAG = "EndDrag";
char const * UserEventStream::BEGIN_SCALE = "BeginScale";
char const * UserEventStream::SCALE = "Scale";
char const * UserEventStream::END_SCALE = "EndScale";
char const * UserEventStream::BEGIN_TAP_DETECTOR = "BeginTap";
char const * UserEventStream::LONG_TAP_DETECTED = "LongTap";
char const * UserEventStream::SHORT_TAP_DETECTED = "ShortTap";
char const * UserEventStream::CANCEL_TAP_DETECTOR = "CancelTap";
char const * UserEventStream::TRY_FILTER = "TryFilter";
char const * UserEventStream::END_FILTER = "EndFilter";
char const * UserEventStream::CANCEL_FILTER = "CancelFilter";
char const * UserEventStream::TWO_FINGERS_TAP = "TwoFingersTap";
char const * UserEventStream::BEGIN_DOUBLE_TAP_AND_HOLD = "BeginDoubleTapAndHold";
char const * UserEventStream::DOUBLE_TAP_AND_HOLD = "DoubleTapAndHold";
char const * UserEventStream::END_DOUBLE_TAP_AND_HOLD = "EndDoubleTapAndHold";
char const * UserEventStream::BEGIN_TILT = "BeginTilt";
char const * UserEventStream::TILT = "Tilt";
char const * UserEventStream::END_TILT = "EndTilt";
#endif

void TouchEvent::SetFirstTouch(Touch const & touch)
{
  m_touches[0] = touch;
}

void TouchEvent::SetSecondTouch(Touch const & touch)
{
  m_touches[1] = touch;
}

void TouchEvent::PrepareTouches(std::array<Touch, 2> const & previousTouches)
{
  if (GetValidTouchesCount(m_touches) == 2 && GetValidTouchesCount(previousTouches) > 0)
  {
    if (previousTouches[0].m_id == m_touches[1].m_id)
      Swap();
  }
}

void TouchEvent::SetFirstMaskedPointer(uint8_t firstMask)
{
  m_pointersMask = (m_pointersMask & 0xFF00) | static_cast<uint16_t>(firstMask);
}

uint8_t TouchEvent::GetFirstMaskedPointer() const
{
  return static_cast<uint8_t>(m_pointersMask & 0xFF);
}

void TouchEvent::SetSecondMaskedPointer(uint8_t secondMask)
{
  ASSERT(secondMask == INVALID_MASKED_POINTER || GetFirstMaskedPointer() != INVALID_MASKED_POINTER, ());
  m_pointersMask = (static_cast<uint16_t>(secondMask) << 8) | (m_pointersMask & 0xFF);
}

uint8_t TouchEvent::GetSecondMaskedPointer() const
{
  return static_cast<uint8_t>((m_pointersMask & 0xFF00) >> 8);
}

size_t TouchEvent::GetMaskedCount()
{
  return static_cast<size_t>(GetFirstMaskedPointer() != INVALID_MASKED_POINTER) +
         static_cast<size_t>(GetSecondMaskedPointer() != INVALID_MASKED_POINTER);
}

void TouchEvent::Swap()
{
  auto swapIndex = [](uint8_t index) -> uint8_t
  {
    if (index == INVALID_MASKED_POINTER)
      return index;

    return index ^ 0x1;
  };

  std::swap(m_touches[0], m_touches[1]);
  SetFirstMaskedPointer(swapIndex(GetFirstMaskedPointer()));
  SetSecondMaskedPointer(swapIndex(GetSecondMaskedPointer()));
}

std::string DebugPrint(Touch const & t)
{
  return DebugPrint(t.m_location) + "; " + std::to_string(t.m_id) + "; " + std::to_string(t.m_force);
}

std::string DebugPrint(TouchEvent const & e)
{
  return std::to_string(e.m_type) + "; { " + DebugPrint(e.m_touches[0]) + " }";
}

UserEventStream::UserEventStream()
  : m_state(STATE_EMPTY)
  , m_animationSystem(AnimationSystem::Instance())
  , m_startDragOrg(m2::PointD::Zero())
  , m_startDoubleTapAndHold(m2::PointD::Zero())
  , m_dragThreshold(math::Pow2(VisualParams::Instance().GetDragThreshold()))
{}

void UserEventStream::AddEvent(drape_ptr<UserEvent> && event)
{
  std::lock_guard guard(m_lock);
  m_events.emplace_back(std::move(event));
}

ScreenBase const & UserEventStream::ProcessEvents(bool & modelViewChanged, bool & viewportChanged, bool & activeFrame)
{
  TEventsList events;
  {
    std::lock_guard guard(m_lock);
    std::swap(m_events, events);
  }

  m2::RectD const prevPixelRect = GetCurrentScreen().PixelRect();

  activeFrame = false;
  viewportChanged = false;
  m_modelViewChanged = !events.empty() || m_state == STATE_SCALE || m_state == STATE_DRAG;

  bool isScaled = false;
  for (auto const & e : events)
  {
    bool breakAnim = false;

    switch (e->GetType())
    {
    case UserEvent::EventType::Scale:
    {
      ref_ptr<ScaleEvent> scaleEvent = make_ref(e);
      breakAnim = OnSetScale(scaleEvent);
      isScaled = true;
      TouchCancel(m_touches);
    }
    break;
    case UserEvent::EventType::Move:
    {
      ref_ptr<MoveEvent> moveEvent = make_ref(e);
      breakAnim = OnMove(moveEvent);
      TouchCancel(m_touches);
    }
    break;
    case UserEvent::EventType::Resize:
    {
      ref_ptr<ResizeEvent> resizeEvent = make_ref(e);
      m_navigator.OnSize(resizeEvent->GetWidth(), resizeEvent->GetHeight());
      if (!m_visibleViewport.IsValid())
        m_visibleViewport = m2::RectD(0, 0, resizeEvent->GetWidth(), resizeEvent->GetHeight());
      viewportChanged = true;
      breakAnim = true;
      TouchCancel(m_touches);
      if (m_state == STATE_DOUBLE_TAP_HOLD)
        EndDoubleTapAndHold(m_touches[0]);
    }
    break;
    case UserEvent::EventType::SetAnyRect:
    {
      m_needTrackCenter = false;
      ref_ptr<SetAnyRectEvent> anyRectEvent = make_ref(e);
      breakAnim = OnSetAnyRect(anyRectEvent);
      TouchCancel(m_touches);
    }
    break;
    case UserEvent::EventType::SetRect:
    {
      m_needTrackCenter = false;
      ref_ptr<SetRectEvent> rectEvent = make_ref(e);
      breakAnim = OnSetRect(rectEvent);
      TouchCancel(m_touches);
    }
    break;
    case UserEvent::EventType::SetCenter:
    {
      m_needTrackCenter = false;
      ref_ptr<SetCenterEvent> centerEvent = make_ref(e);
      breakAnim = OnSetCenter(centerEvent);
      TouchCancel(m_touches);
    }
    break;
    case UserEvent::EventType::Touch:
    {
      m_needTrackCenter = false;
      ref_ptr<TouchEvent> touchEvent = make_ref(e);
      breakAnim = ProcessTouch(*touchEvent);
    }
    break;
    case UserEvent::EventType::Rotate:
    {
      m_needTrackCenter = false;
      ref_ptr<RotateEvent> rotateEvent = make_ref(e);
      breakAnim = OnRotate(rotateEvent);
    }
    break;
    case UserEvent::EventType::FollowAndRotate:
    {
      m_needTrackCenter = false;
      ref_ptr<FollowAndRotateEvent> followEvent = make_ref(e);
      // Its automatic scale was calculated before the user zoomed.
      bool const isAutoScale = followEvent->IsAutoScale() && !isScaled;
      breakAnim = SetFollowAndRotate(followEvent->GetUserPos(), followEvent->GetPixelZero(), followEvent->GetAzimuth(),
                                     followEvent->GetPreferredZoomLelel(), followEvent->GetAutoScale(),
                                     followEvent->IsAnim(), isAutoScale,
                                     followEvent->GetOnFinishAction(), followEvent->GetParallelAnimCreator());
    }
    break;
    case UserEvent::EventType::AutoPerspective:
    {
      ref_ptr<SetAutoPerspectiveEvent> perspectiveEvent = make_ref(e);
      // The map flattens around its center, where the tracked point stays: a position is chosen this way.
      if (perspectiveEvent->GetTilt() != AutoTilt::Flat)
        m_needTrackCenter = false;
      SetAutoPerspective(perspectiveEvent->GetTilt());
    }
    break;
    case UserEvent::EventType::ManualTilt:
    {
      ref_ptr<ManualTiltEvent> tiltEvent = make_ref(e);
      breakAnim = OnManualTilt(tiltEvent);
    }
    break;
    case UserEvent::EventType::VisibleViewport:
    {
      ref_ptr<SetVisibleViewportEvent> viewportEvent = make_ref(e);
      breakAnim = OnNewVisibleViewport(viewportEvent);
    }
    break;
    case UserEvent::EventType::Scroll:
    {
      ref_ptr<ScrollEvent> scrollEvent = make_ref(e);
      breakAnim = OnScroll(scrollEvent);
      TouchCancel(m_touches);
    }
    break;
    case UserEvent::EventType::ActiveFrame:
    {
      activeFrame = true;
    }
    break;
    default: ASSERT(false, ()); break;
    }

    if (breakAnim)
      m_modelViewChanged = true;
  }

  if (IsAutoTiltChanging())
  {
    ApplyAutoTilt();
    activeFrame = true;
  }
  ApplyAnimations();

  if (GetValidTouchesCount(m_touches) == 1)
  {
    if (m_state == STATE_WAIT_DOUBLE_TAP)
      DetectShortTap(m_touches[0]);
    else if (m_state == STATE_TAP_DETECTION)
      DetectLongTap(m_touches[0]);
  }

  if (m_modelViewChanged)
    m_animationSystem.UpdateLastScreen(GetCurrentScreen());

  modelViewChanged = m_modelViewChanged;
  m_modelViewChanged = false;

  if (!viewportChanged)
  {
    double constexpr kEps = 1e-5;
    viewportChanged = !m2::IsEqualSize(prevPixelRect, GetCurrentScreen().PixelRect(), kEps, kEps);
  }

  m_navigator.SetHeights(m_heights, m_heightExaggeration, m_heightAnchor, m_isHeightAnchorOnRoad);
  m_navigator.SetBuildingsScale(m_buildingsScale);
  return m_navigator.Screen();
}

void UserEventStream::SetHeights(std::shared_ptr<m2::HeightField const> heights, double exaggeration)
{
  m_heights = std::move(heights);
  m_heightExaggeration = exaggeration;
}

void UserEventStream::SetHeightAnchor(std::optional<m2::PointD> const & viewportPixel, bool isOnRoad)
{
  m_heightAnchor = viewportPixel;
  m_isHeightAnchorOnRoad = isOnRoad;
}

void UserEventStream::ApplyAnimations()
{
  if (m_animationSystem.AnimationExists(Animation::Object::MapPlane))
  {
    ScreenBase const & current = GetCurrentScreen();
    ScreenBase screen;
    if (m_animationSystem.GetScreen(current, screen) && screen != current)
    {
      m_navigator.SetFromScreen(screen);
      m_modelViewChanged = true;
    }
  }

  /// @todo (By VNG): NormalizeScreenOriginX is disabled — it causes full tile invalidation because
  /// the origin jump changes all tile X keys at once. Double precision is sufficient for
  /// any practical amount of horizontal scrolling. Revisit if precision issues arise.
  // ScreenBase screen = m_navigator.Screen();
  // NormalizeScreenOriginX(screen);
  // if (screen != m_navigator.Screen())
  //{
  //   m_navigator.SetFromScreen(screen);
  //   m_modelViewChanged = true;
  // }
}

ScreenBase const & UserEventStream::GetCurrentScreen() const
{
  return m_navigator.Screen();
}

m2::RectD const & UserEventStream::GetVisibleViewport() const
{
  return m_visibleViewport;
}

bool UserEventStream::OnSetScale(ref_ptr<ScaleEvent> scaleEvent)
{
  double factor = scaleEvent->GetFactor();

  m2::PointD scaleCenter = scaleEvent->GetPxPoint();
  if (m_listener)
    m_listener->CorrectScalePoint(scaleCenter);

  if (scaleEvent->IsAnim())
  {
    auto followAnim = m_animationSystem.FindAnimation<MapFollowAnimation>(Animation::Type::MapFollow);
    if (followAnim == nullptr)
    {
      auto const parallelAnim =
          m_animationSystem.FindAnimation<ParallelAnimation>(Animation::Type::Parallel, kParallelFollowAnim.c_str());
      if (parallelAnim != nullptr)
        followAnim = parallelAnim->FindAnimation<MapFollowAnimation>(Animation::Type::MapFollow);
    }
    if (followAnim != nullptr && followAnim->HasScale())
    {
      if (followAnim->HasPixelOffset() && !followAnim->IsAutoZoom())
      {
        // Such an animation brings the map to the position from elsewhere, scaling is not possible.
        if (!followAnim->CouldBeInterrupted())
          return false;
        // The map follows the position and is still on its way to the last scale: it goes on from that one, moving and
        // turning with the marker as before.
        ScreenBase target;
        m_animationSystem.GetTargetScreen(GetCurrentScreen(), target);
        ApplyScale(scaleCenter, factor, target);
        const_cast<MapFollowAnimation *>(followAnim)->RetargetScale(target.GetScale());
        if (m_listener)
        {
          m_listener->OnScaleChosen(target.GetScale());
          m_listener->OnAnimatedScaleEnded();
        }
        return false;
      }

      // Reset follow animation with scaling if we apply scale explicitly.
      ResetAnimations(Animation::Type::MapFollow);
      ResetAnimations(Animation::Type::Parallel, kParallelFollowAnim);
    }

    m2::PointD glbScaleCenter = m_navigator.PtoG(m_navigator.P3dtoP(scaleCenter));
    if (m_listener)
      m_listener->CorrectGlobalScalePoint(glbScaleCenter);

    ScreenBase const & startScreen = GetCurrentScreen();

    auto anim = GetScaleAnimation(startScreen, scaleCenter, glbScaleCenter, factor);
    anim->SetOnFinishAction([this](ref_ptr<Animation> animation)
    {
      if (m_listener)
        m_listener->OnAnimatedScaleEnded();
    });
    Animation::PropertyValue target;
    if (m_listener && anim->GetTargetProperty(Animation::Object::MapPlane, Animation::ObjectProperty::Scale, target))
      m_listener->OnScaleChosen(target.m_valueD);

    m_animationSystem.CombineAnimation(std::move(anim));
    return false;
  }

  ResetMapPlaneAnimations();

  m_navigator.Scale(scaleCenter, factor);
  if (m_listener)
  {
    m_listener->OnScaleChosen(GetCurrentScreen().GetScale());
    m_listener->OnAnimatedScaleEnded();
  }

  return true;
}

bool UserEventStream::OnMove(ref_ptr<MoveEvent> moveEvent)
{
  double const factorX = moveEvent->GetFactorX();
  double const factorY = moveEvent->GetFactorY();

  ScreenBase screen;
  GetTargetScreen(screen);
  auto const & rect = screen.PixelRectIn3d();
  screen.Move(factorX * rect.SizeX(), -factorY * rect.SizeY());

  return SetScreen(screen, moveEvent->IsAnim());
}

bool UserEventStream::OnSetAnyRect(ref_ptr<SetAnyRectEvent> anyRectEvent)
{
  return SetRect(anyRectEvent->GetRect(), anyRectEvent->IsAnim(), anyRectEvent->FitInViewport(),
                 anyRectEvent->UseVisibleViewport());
}

bool UserEventStream::OnSetRect(ref_ptr<SetRectEvent> rectEvent)
{
  return SetRect(rectEvent->GetRect(), rectEvent->GetZoom(), rectEvent->GetApplyRotation(), rectEvent->IsAnim(),
                 rectEvent->UseVisibleViewport(), rectEvent->GetParallelAnimCreator());
}

bool UserEventStream::OnSetCenter(ref_ptr<SetCenterEvent> centerEvent)
{
  m2::PointD center = centerEvent->GetCenter();
  auto const zoom = centerEvent->GetZoom();
  auto const scaleFactor = centerEvent->GetScaleFactor();

  center.x = mercator::NearestWrapX(center.x, GetCurrentScreen().GetOrg().x);

  if (centerEvent->TrackVisibleViewport())
  {
    m_needTrackCenter = true;
    m_trackedCenter = center;
  }

  ScreenBase screen = GetCurrentScreen();

  if (zoom != kDoNotChangeZoom)
  {
    screen.SetFromParams(center, screen.GetAngle(), GetScreenScale(zoom));
    screen.MatchGandP3d(center, screen.ClipBySky(m_visibleViewport).Center());
  }
  else if (scaleFactor > 0.0)
  {
    screen.SetOrg(center);
    // The sky is of the tilt of the new scale.
    ScreenBase scaled = screen;
    ApplyScale(m_visibleViewport.Center(), scaleFactor, scaled);
    ApplyScale(scaled.ClipBySky(m_visibleViewport).Center(), scaleFactor, screen);
  }
  else
  {
    GetTargetScreen(screen);
    screen.MatchGandP3d(center, screen.ClipBySky(m_visibleViewport).Center());
  }

  return SetScreen(screen, centerEvent->IsAnim(), centerEvent->GetParallelAnimCreator());
}

bool UserEventStream::OnRotate(ref_ptr<RotateEvent> rotateEvent)
{
  return SetAngle(rotateEvent->GetTargetAzimuth(), rotateEvent->IsAnim(), rotateEvent->GetParallelAnimCreator());
}

bool UserEventStream::OnNewVisibleViewport(ref_ptr<SetVisibleViewportEvent> viewportEvent)
{
  m2::RectD const prevVisibleViewport = m_visibleViewport;
  m_visibleViewport = viewportEvent->GetRect();
  m2::PointD gOffset;
  ScreenBase screen;

  auto const hasOffset = m_listener && m_listener->OnNewVisibleViewport(prevVisibleViewport, m_visibleViewport,
                                                                        !m_needTrackCenter, gOffset);

  if (m_needTrackCenter)
  {
    GetTargetScreen(screen);
    screen.MatchGandP3d(m_trackedCenter, screen.ClipBySky(m_visibleViewport).Center());
    return SetScreen(screen, true /* isAnim */);
  }
  else if (hasOffset)
  {
    screen = GetCurrentScreen();
    screen.MoveG(gOffset);
    return SetScreen(screen, true /* isAnim */);
  }
  return false;
}

bool UserEventStream::OnScroll(ref_ptr<ScrollEvent> scrollEvent)
{
  double const distanceX = scrollEvent->GetDistanceX();
  double const distanceY = scrollEvent->GetDistanceY();

  ScreenBase screen;
  GetTargetScreen(screen);
  screen.Move(-distanceX, -distanceY);

  if (m_listener)
    m_listener->OnScrolled({-distanceX, -distanceY});

  return SetScreen(screen, false);
}

bool UserEventStream::SetAngle(double azimuth, bool isAnim, TAnimationCreator const & parallelAnimCreator)
{
  ScreenBase screen;
  GetTargetScreen(screen);
  m2::PointD pt = screen.ClipBySky(m_visibleViewport).Center();
  m2::PointD gPt = screen.PtoG(screen.P3dtoP(pt));

  if (screen.isPerspective())
  {
    return SetFollowAndRotate(gPt, pt, azimuth, kDoNotChangeZoom, kDoNotAutoZoom, isAnim, false /* isAutoScale */,
                              nullptr /* onFinishAction */, parallelAnimCreator);
  }

  screen.SetAngle(azimuth);
  screen.MatchGandP3d(gPt, pt);
  return SetScreen(screen, isAnim, parallelAnimCreator);
}

bool UserEventStream::SetRect(m2::RectD rect, int zoom, bool applyRotation, bool isAnim, bool useVisibleViewport,
                              TAnimationCreator const & parallelAnimCreator)
{
  // For animated transitions, choose the shortest horizontal path across the antimeridian.
  if (isAnim)
  {
    double const offset = mercator::NearestWrapX(rect.Center().x, GetCurrentScreen().GetOrg().x) - rect.Center().x;
    if (offset != 0.0)
      rect.Offset(offset, 0.0);
  }

  CheckMinGlobalRect(rect, kDefault3dScale);
  CheckMinMaxVisibleScale(rect, zoom, kDefault3dScale);
  m2::AnyRectD targetRect = applyRotation ? ToRotated(m_navigator, rect) : m2::AnyRectD(rect);
  return SetRect(targetRect, isAnim, true /* fitInViewport */, useVisibleViewport, parallelAnimCreator);
}

bool UserEventStream::SetRect(m2::AnyRectD const & rect, bool isAnim, bool fitInViewport, bool useVisibleViewport,
                              TAnimationCreator const & parallelAnimCreator)
{
  ScreenBase tmp = GetCurrentScreen();
  if (fitInViewport)
  {
    auto viewportRect = tmp.PixelRectIn3d();
    if (useVisibleViewport && m_visibleViewport.IsValid())
      viewportRect = m_visibleViewport;
    // The closest fit has the lowest view and the most of the sky, under which the rect is then fit. Only the
    // automatic perspective gets 0.5 degrees lower in a narrow range of scales, which the soft edge of the sky takes.
    tmp.SetFromRects(rect, viewportRect);
    m2::RectD underSky = tmp.ClipBySky(viewportRect);
    // There is always something to fit into.
    double const minHeight = std::min(viewportRect.SizeY(), kMinFitHeight * tmp.PixelRectIn3d().SizeY());
    underSky.setMinY(std::min(underSky.minY(), underSky.maxY() - minHeight));
    tmp.SetFromRects(rect, underSky);
    tmp.MatchGandP3d(rect.GlobalCenter(), underSky.Center());
  }
  else
  {
    tmp.SetFromRects(rect, tmp.PixelRect());
  }
  return SetScreen(tmp, isAnim, parallelAnimCreator);
}

bool UserEventStream::SetScreen(ScreenBase const & endScreen, bool isAnim,
                                TAnimationCreator const & parallelAnimCreator)
{
  if (isAnim)
  {
    ScreenBase const & screen = GetCurrentScreen();

    drape_ptr<Animation> anim = GetRectAnimation(screen, endScreen);
    if (!df::IsAnimationAllowed(anim->GetDuration(), screen))
    {
      anim.reset();
      double const moveDuration = PositionInterpolator::GetMoveDuration(screen.GetOrg(), endScreen.GetOrg(), screen);
      if (moveDuration > kMaxAnimationTimeSec)
        anim = GetPrettyMoveAnimation(screen, endScreen);
    }
    else
    {
      anim->SetMaxDuration(kMaxAnimationTimeSec);
    }

    if (anim != nullptr)
    {
      if (parallelAnimCreator != nullptr)
      {
        drape_ptr<ParallelAnimation> parallelAnim = make_unique_dp<ParallelAnimation>();
        parallelAnim->SetCustomType(kParallelLinearAnim);
        // The marker and the map move together, otherwise the marker sways on the screen.
        parallelAnim->AddAnimation(
            parallelAnimCreator(anim->GetType() == Animation::Type::MapLinear ? make_ref(anim) : nullptr));
        parallelAnim->AddAnimation(std::move(anim));
        m_animationSystem.CombineAnimation(std::move(parallelAnim));
      }
      else
      {
        m_animationSystem.CombineAnimation(std::move(anim));
      }
      return false;
    }
  }

  ResetMapPlaneAnimations();
  m_navigator.SetFromScreen(endScreen);
  return true;
}

bool UserEventStream::InterruptFollowAnimations(bool force)
{
  Animation const * followAnim = m_animationSystem.FindAnimation<MapFollowAnimation>(Animation::Type::MapFollow);

  if (followAnim == nullptr)
    followAnim =
        m_animationSystem.FindAnimation<SequenceAnimation>(Animation::Type::Sequence, kPrettyFollowAnim.c_str());

  if (followAnim == nullptr)
    followAnim =
        m_animationSystem.FindAnimation<ParallelAnimation>(Animation::Type::Parallel, kParallelFollowAnim.c_str());

  if (followAnim == nullptr)
    followAnim =
        m_animationSystem.FindAnimation<ParallelAnimation>(Animation::Type::Parallel, kParallelLinearAnim.c_str());

  if (followAnim != nullptr)
  {
    if (force || followAnim->CouldBeInterrupted())
      ResetAnimations(followAnim->GetType(), followAnim->GetCustomType(), !followAnim->CouldBeInterrupted());
    else
      return false;
  }
  return true;
}

bool UserEventStream::SetFollowAndRotate(m2::PointD const & userPos, m2::PointD const & pixelPos, double azimuth,
                                         int preferredZoomLevel, double autoScale, bool isAnim, bool isAutoScale,
                                         Animation::TAction const & onFinishAction,
                                         TAnimationCreator const & parallelAnimCreator)
{
  // The scale the map is on its way to: the interrupted animation leaves it halfway.
  ScreenBase target;
  m_animationSystem.GetTargetScreen(GetCurrentScreen(), target);

  // Reset current follow-and-rotate animation if possible.
  if (isAnim && !InterruptFollowAnimations(false /* force */))
    return false;
  // The new one brings the map to its scale too. Blended together they would throw the map back.
  ResetAnimations(Animation::Type::MapScale, false /* rewind */);

  m2::PointD const adjustedUserPos = AdjustPointForViewport(userPos, GetCurrentScreen());

  ScreenBase const & currentScreen = GetCurrentScreen();
  ScreenBase screen = currentScreen;

  if (preferredZoomLevel == kDoNotChangeZoom && !isAutoScale)
  {
    GetTargetScreen(screen);
    screen.SetScale(target.GetScale());
    screen.SetAngle(-azimuth);
  }
  else
  {
    screen.SetFromParams(adjustedUserPos, -azimuth, isAutoScale ? autoScale : GetScreenScale(preferredZoomLevel));
  }
  screen.MatchGandP3d(adjustedUserPos, pixelPos);

  if (isAnim)
  {
    drape_ptr<Animation> anim;
    double const moveDuration =
        PositionInterpolator::GetMoveDuration(currentScreen.GetOrg(), screen.GetOrg(), currentScreen.PixelRectIn3d(),
                                              (currentScreen.GetScale() + screen.GetScale()) / 2.0);
    if (moveDuration > kMaxAnimationTimeSec)
    {
      // Run pretty move animation if we are far from adjustedUserPos.
      anim = GetPrettyFollowAnimation(currentScreen, adjustedUserPos, screen.GetScale(), -azimuth, pixelPos);
    }
    else
    {
      // Run follow-and-rotate animation.
      anim = GetFollowAnimation(currentScreen, adjustedUserPos, screen.GetScale(), -azimuth, pixelPos, isAutoScale);
    }

    if (preferredZoomLevel != kDoNotChangeZoom)
    {
      anim->SetCouldBeInterrupted(false);
      anim->SetCouldBeBlended(false);
    }

    anim->SetOnFinishAction(onFinishAction);

    if (parallelAnimCreator != nullptr)
    {
      drape_ptr<ParallelAnimation> parallelAnim = make_unique_dp<ParallelAnimation>();
      parallelAnim->SetCustomType(kParallelFollowAnim);
      parallelAnim->AddAnimation(
          parallelAnimCreator(anim->GetType() == Animation::Type::MapFollow ? make_ref(anim) : nullptr));
      parallelAnim->AddAnimation(std::move(anim));
      m_animationSystem.CombineAnimation(std::move(parallelAnim));
    }
    else
    {
      m_animationSystem.CombineAnimation(std::move(anim));
    }
    return false;
  }

  ResetMapPlaneAnimations();
  m_navigator.SetFromScreen(screen);
  return true;
}

void UserEventStream::SetAutoPerspective(AutoTilt tilt)
{
  ScreenBase const & screen = GetCurrentScreen();
  // The manual tilt stays, the new mode is used after it. But a map flattened by hand is flat without the automatic tilt
  // anyway, and must not stay flat when it is on again.
  if (tilt == AutoTilt::Flat && screen.HasManualTilt() && screen.GetManualTilt() == 0.0 && m_state != STATE_TILT)
  {
    m_navigator.SetAutoTilt({}, GetTiltAnchor());
    m_navigator.ResetManualTilt(GetTiltAnchor());
  }

  StartAutoTilt(
      {.m_close = tilt == AutoTilt::Overview ? 1.0 : 0.0,
       .m_driving = tilt == AutoTilt::Driving ? 1.0 : 0.0,
       .m_chase = tilt == AutoTilt::Chase ? 1.0 : 0.0});
}

void UserEventStream::StartAutoTilt(ScreenBase::TiltShares const & to)
{
  m_autoTiltFrom = GetCurrentScreen().GetAutoTilt();
  m_autoTiltTo = to;
  m_autoTiltProgress = m_autoTiltFrom == m_autoTiltTo ? 1.0 : 0.0;
  m_autoTiltElapsed = 0.0;
}

void UserEventStream::AdvanceAutoTilt(double elapsedSeconds)
{
  if (IsAutoTiltChanging())
    m_autoTiltElapsed += elapsedSeconds;
}

void UserEventStream::AdvanceTwoFingers(double elapsedSeconds)
{
  // From the first move over the threshold. The first frame after a pause must not take the whole time.
  if (m_state == STATE_TAP_TWO_FINGERS && m_isTwoFingersMoved)
    m_twoFingersWaitSec += std::min(elapsedSeconds, 0.25 * kLateFingerSec);
}

void UserEventStream::ApplyAutoTilt()
{
  double const elapsed = std::exchange(m_autoTiltElapsed, 0.0);

  // The map must not slip from under the fingers. Animations go to a center calculated for the tilt of their beginning,
  // apart from those that follow the position.
  if (IsInUserAction() ||
      (m_animationSystem.AnimationExists(Animation::Object::MapPlane) &&
       !m_animationSystem.FindAnimation<MapFollowAnimation>(Animation::Type::MapFollow) &&
       !m_animationSystem.FindAnimation<ParallelAnimation>(Animation::Type::Parallel, kParallelFollowAnim.c_str())))
  {
    return;
  }

  m_autoTiltProgress = std::min(m_autoTiltProgress + elapsed / kAutoTiltDurationSec, 1.0);
  ScreenBase::TiltShares tilt = m_autoTiltTo;
  if (IsAutoTiltChanging())
  {
    double const t = m_autoTiltProgress * m_autoTiltProgress * (3.0 - 2.0 * m_autoTiltProgress);
    tilt.m_close = std::lerp(m_autoTiltFrom.m_close, m_autoTiltTo.m_close, t);
    tilt.m_driving = std::lerp(m_autoTiltFrom.m_driving, m_autoTiltTo.m_driving, t);
    tilt.m_chase = std::lerp(m_autoTiltFrom.m_chase, m_autoTiltTo.m_chase, t);
  }
  if (m_navigator.SetAutoTilt(tilt, GetTiltAnchor()))
    m_modelViewChanged = true;
}

bool UserEventStream::ReleaseManualTilt()
{
  ScreenBase const & screen = GetCurrentScreen();
  double const limit = ScreenBase::CalculateDrivingTiltLimit(screen.GetScale());
  // The same angle, but as a share of the automatic one, which does not go as low as the hand does.
  // The chase view keeps as much of its share as the angle holds, and with it the heights of the buildings.
  double const angle = screen.GetRotationAngle();
  double const chaseTilt = ScreenBase::CalculateChaseTilt(screen.GetScale());
  double const chase = std::min(screen.GetAutoTilt().m_chase, angle / chaseTilt);
  double const share = limit > 0.0 ? std::clamp((angle - chase * chaseTilt) / limit, 0.0, 1.0 - chase) : 0.0;
  // Either may change the screen: the first one the lens only.
  bool isChanged = m_navigator.SetAutoTilt({.m_driving = share, .m_chase = chase}, GetTiltAnchor());
  isChanged = m_navigator.ResetManualTilt(GetTiltAnchor()) || isChanged;
  StartAutoTilt(m_autoTiltTo);
  return isChanged;
}

bool UserEventStream::OnManualTilt(ref_ptr<ManualTiltEvent> tiltEvent)
{
  if (m_state == STATE_TILT)
    EndTilt();

  bool const hasTilt = GetCurrentScreen().HasManualTilt();
  switch (tiltEvent->GetAction())
  {
  case ManualTiltEvent::Action::Reset:
    m_suspendedTilt.reset();
    if (!hasTilt)
      return false;
    // The ends of the animations are calculated for the current tilt.
    ResetMapPlaneAnimations();
    return ReleaseManualTilt();

  case ManualTiltEvent::Action::Suspend:
    m_isTiltAllowed = false;
    if (!hasTilt)
      return false;
    m_suspendedTilt = GetCurrentScreen().GetManualTilt();
    ResetMapPlaneAnimations();
    // Without the automatic tilt the map is flat at once, as before.
    if (m_autoTiltTo == ScreenBase::TiltShares() && GetCurrentScreen().GetAutoTilt() == ScreenBase::TiltShares())
      return m_navigator.ResetManualTilt(GetTiltAnchor());
    return ReleaseManualTilt();

  case ManualTiltEvent::Action::Resume:
  {
    m_isTiltAllowed = true;
    if (!m_suspendedTilt)
      return false;
    ResetMapPlaneAnimations();
    bool const isChanged = m_navigator.SetManualTilt(*m_suspendedTilt, GetTiltAnchor(*m_suspendedTilt));
    m_suspendedTilt.reset();
    return isChanged;
  }

  case ManualTiltEvent::Action::Set:
    if (!m_isTiltAllowed)
      return false;
    ResetMapPlaneAnimations();
    return m_navigator.SetManualTilt(tiltEvent->GetAngle(), GetTiltAnchor(tiltEvent->GetAngle()));
  }
  UNREACHABLE();
}

void UserEventStream::ResetAnimations(Animation::Type animType, bool rewind, bool finishAll)
{
  bool const hasAnimations = m_animationSystem.HasAnimations();
  m_animationSystem.FinishAnimations(animType, rewind, finishAll);
  if (hasAnimations)
    ApplyAnimations();
}

void UserEventStream::ResetAnimations(Animation::Type animType, std::string const & customType, bool rewind,
                                      bool finishAll)
{
  bool const hasAnimations = m_animationSystem.HasAnimations();
  m_animationSystem.FinishAnimations(animType, customType, rewind, finishAll);
  if (hasAnimations)
    ApplyAnimations();
}

void UserEventStream::ResetMapPlaneAnimations()
{
  bool const hasAnimations = m_animationSystem.HasAnimations();
  m_animationSystem.FinishObjectAnimations(Animation::Object::MapPlane, false /* rewind */, false /* finishAll */);
  if (hasAnimations)
    ApplyAnimations();
}

m2::AnyRectD UserEventStream::GetCurrentRect() const
{
  return m_navigator.Screen().GlobalRect();
}

void UserEventStream::GetTargetScreen(ScreenBase & screen)
{
  m_animationSystem.FinishAnimations(Animation::Type::KineticScroll, false /* rewind */, false /* finishAll */);
  ApplyAnimations();

  m_animationSystem.GetTargetScreen(m_navigator.Screen(), screen);
}

m2::AnyRectD UserEventStream::GetTargetRect()
{
  ScreenBase targetScreen;
  GetTargetScreen(targetScreen);
  return targetScreen.GlobalRect();
}

bool UserEventStream::ProcessTouch(TouchEvent const & touch)
{
  ASSERT(touch.GetFirstTouch().m_id != -1, ());

  TouchEvent touchEvent = touch;
  touchEvent.PrepareTouches(m_touches);
  bool isMapTouch = false;

  switch (touchEvent.GetTouchType())
  {
  case TouchEvent::TOUCH_DOWN: isMapTouch = TouchDown(touchEvent.GetTouches()); break;
  case TouchEvent::TOUCH_MOVE: isMapTouch = TouchMove(touchEvent.GetTouches()); break;
  case TouchEvent::TOUCH_CANCEL: isMapTouch = TouchCancel(touchEvent.GetTouches()); break;
  case TouchEvent::TOUCH_UP: isMapTouch = TouchUp(touchEvent.GetTouches()); break;
  default: ASSERT(false, ()); break;
  }

  if (m_listener)
    m_listener->OnTouchMapAction(touchEvent.GetTouchType(), isMapTouch);

  return isMapTouch;
}

bool UserEventStream::TouchDown(std::array<Touch, 2> const & touches)
{
  size_t touchCount = GetValidTouchesCount(touches);
  bool isMapTouch = true;

  // Interrupt kinetic scroll on touch down.
  m_animationSystem.FinishAnimations(Animation::Type::KineticScroll, false /* rewind */, true /* finishAll */);

  m_ignoreMoveUntilTouchDown = false;
  if (m_state != STATE_SCALE && m_state != STATE_TILT)
    m_twoFingersGesture = TwoFingersGesture::Unknown;

  if (touchCount == 1)
  {
    // The end of the previous two fingers touch was lost.
    if (m_state == STATE_TAP_TWO_FINGERS)
      m_state = STATE_EMPTY;

    if (!DetectDoubleTap(touches[0]))
    {
      if (m_state == STATE_EMPTY)
      {
        if (!TryBeginFilter(touches[0]))
        {
          BeginTapDetector();
          m_startDragOrg = touches[0].m_location;
        }
        else
        {
          isMapTouch = false;
        }
      }
    }
  }
  else if (touchCount == 2)
  {
    switch (m_state)
    {
    case STATE_EMPTY: BeginTwoFingers(touches[0], touches[1], true /* isTapPossible */); break;
    case STATE_TAP_TWO_FINGERS:
      m_state = STATE_EMPTY;
      BeginTwoFingers(touches[0], touches[1], m_isTwoFingersTapPossible);
      break;
    case STATE_FILTER:
      CancelFilter(touches[0]);
      BeginTwoFingers(touches[0], touches[1], false /* isTapPossible */);
      break;
    case STATE_TAP_DETECTION:
    case STATE_WAIT_DOUBLE_TAP:
    case STATE_WAIT_DOUBLE_TAP_HOLD:
      CancelTapDetector();
      BeginTwoFingers(touches[0], touches[1], true /* isTapPossible */);
      break;
    case STATE_DOUBLE_TAP_HOLD:
      EndDoubleTapAndHold(touches[0]);
      BeginTwoFingers(touches[0], touches[1], false /* isTapPossible */);
      break;
    case STATE_DRAG:
      isMapTouch = EndDrag(touches[0], true /* cancelled */);
      BeginTwoFingers(touches[0], touches[1], false /* isTapPossible */);
      break;
    default: break;
    }
  }

  UpdateTouches(touches);
  return isMapTouch;
}

bool UserEventStream::CheckDrag(std::array<Touch, 2> const & touches, double threshold) const
{
  return m_startDragOrg.SquaredLength(m2::PointD(touches[0].m_location)) > threshold;
}

bool UserEventStream::TouchMove(std::array<Touch, 2> const & touches)
{
  size_t const touchCount = GetValidTouchesCount(touches);
  bool isMapTouch = true;

  switch (m_state)
  {
  case STATE_EMPTY:
    if (touchCount == 1)
    {
      if (!m_ignoreMoveUntilTouchDown && CheckDrag(touches, m_dragThreshold))
        BeginDrag(touches[0]);
      else
        isMapTouch = false;
    }
    else if (m_twoFingersGesture != TwoFingersGesture::Unknown)
    {
      // Something else interrupted the gesture, but the fingers are still down.
      BeginTwoFingersGesture(m_twoFingersGesture, touches[0], touches[1]);
    }
    else
    {
      BeginTwoFingers(touches[0], touches[1], false /* isTapPossible */);
    }
    break;
  case STATE_TAP_TWO_FINGERS:
    if (touchCount == 2)
    {
      float const threshold = static_cast<float>(m_dragThreshold);
      if (m_twoFingersTouches[0].SquaredLength(touches[0].m_location) > threshold ||
          m_twoFingersTouches[1].SquaredLength(touches[1].m_location) > threshold)
      {
        m_isTwoFingersTapPossible = false;
        m_isTwoFingersMoved = true;
        auto const gesture = RecognizeTwoFingers(touches[0], touches[1]);
        if (gesture != TwoFingersGesture::Unknown)
          BeginTwoFingersGesture(gesture, touches[0], touches[1]);
      }
      else
        isMapTouch = false;
    }
    else
    {
      // A finger was lifted without a notice.
      m_state = STATE_EMPTY;
      m_ignoreMoveUntilTouchDown = true;
      isMapTouch = false;
    }
    break;
  case STATE_FILTER:
    ASSERT_EQUAL(touchCount, 1, ());
    isMapTouch = false;
    break;
  case STATE_TAP_DETECTION:
  case STATE_WAIT_DOUBLE_TAP:
    if (CheckDrag(touches, m_dragThreshold))
      CancelTapDetector();
    else
      isMapTouch = false;
    break;
  case STATE_WAIT_DOUBLE_TAP_HOLD:
    if (CheckDrag(touches, m_dragThreshold))
      StartDoubleTapAndHold(touches[0]);
    break;
  case STATE_DOUBLE_TAP_HOLD: UpdateDoubleTapAndHold(touches[0]); break;
  case STATE_DRAG:
    if (touchCount > 1)
    {
      ASSERT_EQUAL(GetValidTouchesCount(m_touches), 1, ());
      EndDrag(m_touches[0], true /* cancelled */);
      BeginTwoFingers(touches[0], touches[1], false /* isTapPossible */);
    }
    else
    {
      Drag(touches[0]);
    }
    break;
  case STATE_SCALE:
    if (touchCount < 2)
    {
      ASSERT_EQUAL(GetValidTouchesCount(m_touches), 2, ());
      EndScale(m_touches[0], m_touches[1]);
    }
    else
    {
      Scale(touches[0], touches[1]);
    }
    break;
  case STATE_TILT:
    if (touchCount < 2)
      EndTilt();
    else
      Tilt(touches[0], touches[1]);
    break;
  default: ASSERT(false, ()); break;
  }

  UpdateTouches(touches);
  return isMapTouch;
}

bool UserEventStream::TouchCancel(std::array<Touch, 2> const & touches)
{
  size_t touchCount = GetValidTouchesCount(touches);
  UNUSED_VALUE(touchCount);
  bool isMapTouch = true;
  switch (m_state)
  {
  case STATE_EMPTY:
  case STATE_WAIT_DOUBLE_TAP:
  case STATE_TAP_TWO_FINGERS: isMapTouch = false; break;
  case STATE_WAIT_DOUBLE_TAP_HOLD:
  case STATE_DOUBLE_TAP_HOLD:
    // Do nothing here.
    break;
  case STATE_FILTER:
    ASSERT_EQUAL(touchCount, 1, ());
    CancelFilter(touches[0]);
    break;
  case STATE_TAP_DETECTION:
    ASSERT_EQUAL(touchCount, 1, ());
    CancelTapDetector();
    isMapTouch = false;
    break;
  case STATE_DRAG:
    ASSERT_EQUAL(touchCount, 1, ());
    isMapTouch = EndDrag(touches[0], true /* cancelled */);
    break;
  case STATE_SCALE:
    ASSERT_EQUAL(touchCount, 2, ());
    EndScale(touches[0], touches[1]);
    break;
  case STATE_TILT: EndTilt(); break;
  default: ASSERT(false, ()); break;
  }
  UpdateTouches(touches);
  return isMapTouch;
}

bool UserEventStream::TouchUp(std::array<Touch, 2> const & touches)
{
  size_t touchCount = GetValidTouchesCount(touches);
  bool isMapTouch = true;
  switch (m_state)
  {
  case STATE_EMPTY:
  case STATE_WAIT_DOUBLE_TAP:
    isMapTouch = false;
    // Can be if long tap or double tap detected.
    break;
  case STATE_FILTER:
    ASSERT_EQUAL(touchCount, 1, ());
    EndFilter(touches[0]);
    isMapTouch = false;
    break;
  case STATE_TAP_DETECTION:
    if (touchCount == 1)
      EndTapDetector(touches[0]);
    else
      CancelTapDetector();
    break;
  case STATE_TAP_TWO_FINGERS:
    if (touchCount == 2 && m_isTwoFingersTapPossible)
      EndTwoFingersTap();
    else
      m_state = STATE_EMPTY;
    break;
  case STATE_WAIT_DOUBLE_TAP_HOLD:
    ASSERT_EQUAL(touchCount, 1, ());
    PerformDoubleTap(touches[0]);
    break;
  case STATE_DOUBLE_TAP_HOLD: EndDoubleTapAndHold(touches[0]); break;
  case STATE_DRAG:
    ASSERT_EQUAL(touchCount, 1, ());
    isMapTouch = EndDrag(touches[0], false /* cancelled */);
    break;
  case STATE_SCALE:
    if (touchCount < 2)
    {
      ASSERT_EQUAL(GetValidTouchesCount(m_touches), 2, ());
      EndScale(m_touches[0], m_touches[1]);
    }
    else
    {
      EndScale(touches[0], touches[1]);
    }
    break;
  case STATE_TILT: EndTilt(); break;
  default: ASSERT(false, ()); break;
  }

  m_twoFingersGesture = TwoFingersGesture::Unknown;
  UpdateTouches(touches);
  return isMapTouch;
}

void UserEventStream::UpdateTouches(std::array<Touch, 2> const & touches)
{
  m_touches = touches;
}

void UserEventStream::BeginTwoFingers(Touch const & t1, Touch const & t2, bool isTapPossible)
{
  if (isTapPossible)
  {
    TEST_CALL(TWO_FINGERS_TAP);
  }
  ASSERT_EQUAL(m_state, STATE_EMPTY, ());
  m_state = STATE_TAP_TWO_FINGERS;
  m_isTwoFingersTapPossible = isTapPossible;
  m_isTwoFingersMoved = false;
  m_twoFingersTouches[0] = t1.m_location;
  m_twoFingersTouches[1] = t2.m_location;
  m_twoFingersWaitSec = 0.0;
}

// It is a tilt when both fingers go up or both go down, however uneven the hand is. Anything else is a scale, which is
// also a rotation and a move. A pinch, a rotation with both fingers and a way to the side are clear at once. One finger
// that goes up while the other rests is either a rotation around it or the beginning of a tilt, see the wait below.
UserEventStream::TwoFingersGesture UserEventStream::RecognizeTwoFingers(Touch const & t1, Touch const & t2) const
{
  m2::PointD const start1(m_twoFingersTouches[0]);
  m2::PointD const start2(m_twoFingersTouches[1]);
  m2::PointD const between = start2 - start1;
  if (!m_isTiltAllowed || std::fabs(between.y) > kTiltFingersSlope * std::fabs(between.x))
    return TwoFingersGesture::Scale;

  // Nothing to tilt when the map is zoomed out.
  if (ScreenBase::CalculateManualTiltLimit(GetCurrentScreen().GetScale()) <= 0.0)
    return TwoFingersGesture::Scale;

  m2::PointD const way1 = m2::PointD(t1.m_location) - start1;
  m2::PointD const way2 = m2::PointD(t2.m_location) - start2;
  m2::PointD const way = way1 + way2;
  if (std::fabs(way.y) < kTiltDirectionRatio * std::fabs(way.x))
    return TwoFingersGesture::Scale;

  double const threshold = std::sqrt(m_dragThreshold);
  double const minWay = std::min(way1.Length(), way2.Length());
  double const maxWay = std::max(way1.Length(), way2.Length());

  // Less than this is a tremor of a finger at rest, it has no direction.
  if (minWay > kRestingFingerWay * threshold &&
      m2::DotProduct(way1, way2) < kTiltFingersCos * way1.Length() * way2.Length())
  {
    return TwoFingersGesture::Scale;
  }

  if (minWay > threshold)
    return TwoFingersGesture::Tilt;

  // A pinch with one finger at rest goes along the line between the fingers, rather than across it.
  double const along = std::fabs(m2::DotProduct(way2 - way1, between)) / between.Length();
  if (along > std::max(threshold, 0.5 * (way2 - way1).Length()))
    return TwoFingersGesture::Scale;

  // The other finger is late or slow.
  if (m_twoFingersWaitSec > kLateFingerSec && minWay < kSlowFingerRatio * maxWay)
    return TwoFingersGesture::Scale;
  return TwoFingersGesture::Unknown;
}

void UserEventStream::BeginTwoFingersGesture(TwoFingersGesture gesture, Touch const & t1, Touch const & t2)
{
  m_twoFingersGesture = gesture;
  if (gesture == TwoFingersGesture::Tilt && m_isTiltAllowed)
    BeginTilt(t1, t2);
  else
    BeginScale(t1, t2);
}

void UserEventStream::EndTwoFingersTap()
{
  ASSERT_EQUAL(m_state, STATE_TAP_TWO_FINGERS, ());
  m_state = STATE_EMPTY;

  if (m_listener)
    m_listener->OnTwoFingersTap();
}

void UserEventStream::BeginDrag(Touch const & t)
{
  TEST_CALL(BEGIN_DRAG);
  ASSERT_EQUAL(m_state, STATE_EMPTY, ());
  m_state = STATE_DRAG;
  m_startDragOrg = m_navigator.Screen().GetOrg();
  if (m_listener)
    m_listener->OnDragStarted();
  m_navigator.StartDrag(m2::PointD(t.m_location));

  if (m_kineticScrollEnabled && !m_scroller.IsActive())
  {
    ResetMapPlaneAnimations();
    m_scroller.Init(m_navigator.Screen());
  }
}

void UserEventStream::Drag(Touch const & t)
{
  TEST_CALL(DRAG);
  ASSERT_EQUAL(m_state, STATE_DRAG, ());
  m_navigator.DoDrag(m2::PointD(t.m_location));

  if (m_kineticScrollEnabled && m_scroller.IsActive())
    m_scroller.Update(m_navigator.Screen());
}

bool UserEventStream::EndDrag(Touch const & t, bool cancelled)
{
  TEST_CALL(END_DRAG);
  ASSERT_EQUAL(m_state, STATE_DRAG, ());
  m_state = STATE_EMPTY;
  if (m_listener)
    m_listener->OnDragEnded(m_navigator.GtoP(m_navigator.Screen().GetOrg()) - m_navigator.GtoP(m_startDragOrg));

  m_startDragOrg = m2::PointD::Zero();
  m_navigator.StopDrag(m2::PointD(t.m_location));

  if (!cancelled && m_kineticScrollEnabled && m_scroller.IsActive() &&
      m_kineticTimer.ElapsedMilliseconds() >= kKineticDelayMs)
  {
    drape_ptr<Animation> anim = m_scroller.CreateKineticAnimation(m_navigator.Screen());
    if (anim != nullptr)
      m_animationSystem.CombineAnimation(std::move(anim));
    return false;
  }

  m_scroller.Cancel();
  return true;
}

void UserEventStream::BeginScale(Touch const & t1, Touch const & t2)
{
  TEST_CALL(BEGIN_SCALE);

  if (m_state == STATE_SCALE)
  {
    Scale(t1, t2);
    return;
  }

  ASSERT(m_state == STATE_EMPTY || m_state == STATE_TAP_TWO_FINGERS, ());
  m_state = STATE_SCALE;
  m2::PointD touch1(t1.m_location);
  m2::PointD touch2(t2.m_location);

  if (m_listener)
  {
    m_listener->OnScaleStarted();
    m_listener->CorrectScalePoint(touch1, touch2);
  }

  m_navigator.StartScale(touch1, touch2);
  m_scaleAtStart = GetCurrentScreen().GetScale();
}

void UserEventStream::Scale(Touch const & t1, Touch const & t2)
{
  TEST_CALL(SCALE);
  ASSERT_EQUAL(m_state, STATE_SCALE, ());

  m2::PointD touch1(t1.m_location);
  m2::PointD touch2(t2.m_location);

  if (m_listener)
  {
    if (m_navigator.IsRotatingDuringScale())
      m_listener->OnRotated();

    m_listener->CorrectScalePoint(touch1, touch2);
  }

  m_navigator.DoScale(touch1, touch2);
}

void UserEventStream::NotifyScaleChosen()
{
  // Fingers that turn the map change its scale a bit too.
  double constexpr kMinRatio = 1.05;
  double constexpr kMinRatioInRotation = 1.2;
  double const minRatio =
      m_state == STATE_SCALE && m_navigator.IsRotatingDuringScale() ? kMinRatioInRotation : kMinRatio;
  double const scale = GetCurrentScreen().GetScale();
  if (std::max(scale / m_scaleAtStart, m_scaleAtStart / scale) >= minRatio)
    m_listener->OnScaleChosen(scale);
}

void UserEventStream::EndScale(Touch const & t1, Touch const & t2)
{
  TEST_CALL(END_SCALE);
  ASSERT_EQUAL(m_state, STATE_SCALE, ());

  m2::PointD touch1(t1.m_location);
  m2::PointD touch2(t2.m_location);

  if (m_listener)
  {
    m_listener->CorrectScalePoint(touch1, touch2);
    NotifyScaleChosen();
    m_listener->OnScaleEnded();
  }

  m_state = STATE_EMPTY;
  m_navigator.StopScale(touch1, touch2);

  m_kineticTimer.Reset();
}

m2::PointD UserEventStream::GetTiltAnchor(std::optional<double> manualTilt) const
{
  auto const & screen = GetCurrentScreen();
  m2::RectD const viewport = m_visibleViewport.IsValid() ? m_visibleViewport : screen.PixelRectIn3d();
  // Under the sky of this view and of the one the tilt ends in.
  m2::PointD anchor = screen.ClipBySky(viewport).Center();
  if (manualTilt)
  {
    ScreenBase tilted = screen;
    tilted.SetManualTilt(*manualTilt);
    anchor.y = std::max(anchor.y, tilted.ClipBySky(viewport).Center().y);
  }
  return CorrectTiltAnchor(anchor);
}

m2::PointD UserEventStream::GetGestureTiltAnchor() const
{
  m2::PointD const center = GetCurrentScreen().PixelRectIn3d().Center();
  m2::PointD anchor = m_visibleViewport.IsValid() ? m_visibleViewport.Center() : center;
  // The same during the whole gesture and under the sky of the lowest view, which never reaches the middle.
  anchor.y = std::max(anchor.y, center.y);
  return CorrectTiltAnchor(anchor);
}

m2::PointD UserEventStream::CorrectTiltAnchor(m2::PointD anchor) const
{
  // It is the place of the position mark when the map follows it.
  if (m_listener)
    m_listener->CorrectScalePoint(anchor);
  return anchor;
}

void UserEventStream::BeginTilt(Touch const & t1, Touch const & t2)
{
  TEST_CALL(BEGIN_TILT);
  ASSERT(m_state == STATE_EMPTY || m_state == STATE_TAP_TWO_FINGERS, ());
  m_state = STATE_TILT;

  // The animations that follow the position calculate the map from it in every frame, so they go on with any tilt.
  // The others move the center of the plane to a place calculated for the current tilt.
  bool const isFollowing =
      m_animationSystem.FindAnimation<MapFollowAnimation>(Animation::Type::MapFollow) != nullptr ||
      m_animationSystem.FindAnimation<ParallelAnimation>(Animation::Type::Parallel, kParallelFollowAnim.c_str()) !=
          nullptr;
  if (!isFollowing)
    ResetMapPlaneAnimations();

  m_tiltAngle = GetCurrentScreen().GetRotationAngle();
  m_lastTiltY = GetMiddleY(t1, t2);

  if (m_listener)
    m_listener->OnTiltStarted();
}

void UserEventStream::Tilt(Touch const & t1, Touch const & t2)
{
  TEST_CALL(TILT);
  ASSERT_EQUAL(m_state, STATE_TILT, ());

  double const y = GetMiddleY(t1, t2);
  double const wayUp = m_lastTiltY - y;
  m_lastTiltY = y;
  if (wayUp == 0.0)
    return;

  // Results of the finished animations are calculated for the current tilt, take them before it changes.
  ApplyAnimations();

  ScreenBase const & screen = GetCurrentScreen();
  double const limit = ScreenBase::CalculateManualTiltLimit(screen.GetScale());
  if (limit <= 0.0)
    return;

  double const range = kTiltRangeInScreenHeights * screen.PixelRectIn3d().SizeY();
  m_tiltAngle = math::Clamp(m_tiltAngle + wayUp / range * kTiltOfRange, 0.0, limit);

  // At the limit of this zoom keep the larger angle that was set at another one.
  double const angle = m_tiltAngle < limit ? m_tiltAngle : std::max(limit, screen.GetManualTilt());
  if (m_navigator.SetManualTilt(angle, GetGestureTiltAnchor()))
    m_modelViewChanged = true;
}

void UserEventStream::EndTilt()
{
  TEST_CALL(END_TILT);
  ASSERT_EQUAL(m_state, STATE_TILT, ());
  m_state = STATE_EMPTY;
  m_ignoreMoveUntilTouchDown = true;
  m_kineticTimer.Reset();

  ScreenBase const & screen = GetCurrentScreen();
  if (screen.HasManualTilt() && screen.GetManualTilt() < kFlatTilt)
  {
    ApplyAnimations();
    // The flat map has to be kept only if there is an automatic tilt.
    bool const isChanged = screen.isAutoPerspective() ? m_navigator.SetManualTilt(0.0, GetGestureTiltAnchor())
                                                      : m_navigator.ResetManualTilt(GetGestureTiltAnchor());
    if (isChanged)
      m_modelViewChanged = true;
  }

  if (m_listener)
    m_listener->OnTiltEnded();
}

void UserEventStream::BeginTapDetector()
{
  TEST_CALL(BEGIN_TAP_DETECTOR);
  ASSERT_EQUAL(m_state, STATE_EMPTY, ());
  m_state = STATE_TAP_DETECTION;
  m_touchTimer.Reset();
}

void UserEventStream::DetectShortTap(Touch const & touch)
{
  if (DetectForceTap(touch))
    return;

  if (m_touchTimer.ElapsedMilliseconds() > kDoubleTapPauseMs)
  {
    m_state = STATE_EMPTY;
    if (m_listener)
      m_listener->OnTap(m2::PointD(touch.m_location), false /* isLongTap */);
  }
}

void UserEventStream::DetectLongTap(Touch const & touch)
{
  ASSERT_EQUAL(m_state, STATE_TAP_DETECTION, ());

  if (DetectForceTap(touch))
    return;

  if (m_touchTimer.ElapsedMilliseconds() > kLongTouchMs)
  {
    TEST_CALL(LONG_TAP_DETECTED);
    m_state = STATE_EMPTY;
    if (m_listener)
      m_listener->OnTap(m2::PointD(touch.m_location), true /* isLongTap */);
  }
}

bool UserEventStream::DetectDoubleTap(Touch const & touch)
{
  if (m_state != STATE_WAIT_DOUBLE_TAP || m_touchTimer.ElapsedMilliseconds() > kDoubleTapPauseMs)
    return false;

  m_state = STATE_WAIT_DOUBLE_TAP_HOLD;
  return true;
}

void UserEventStream::PerformDoubleTap(Touch const & touch)
{
  ASSERT_EQUAL(m_state, STATE_WAIT_DOUBLE_TAP_HOLD, ());
  m_state = STATE_EMPTY;
  if (m_listener)
    m_listener->OnDoubleTap(m2::PointD(touch.m_location));
}

bool UserEventStream::DetectForceTap(Touch const & touch)
{
  if (touch.m_force >= kForceTapThreshold)
  {
    m_state = STATE_EMPTY;
    if (m_listener)
      m_listener->OnForceTap(m2::PointD(touch.m_location));
    return true;
  }

  return false;
}

void UserEventStream::EndTapDetector(Touch const & touch)
{
  TEST_CALL(SHORT_TAP_DETECTED);
  ASSERT_EQUAL(m_state, STATE_TAP_DETECTION, ());
  m_state = STATE_WAIT_DOUBLE_TAP;
}

void UserEventStream::CancelTapDetector()
{
  TEST_CALL(CANCEL_TAP_DETECTOR);
  ASSERT(m_state == STATE_TAP_DETECTION || m_state == STATE_WAIT_DOUBLE_TAP || m_state == STATE_WAIT_DOUBLE_TAP_HOLD,
         ());
  m_state = STATE_EMPTY;
}

bool UserEventStream::TryBeginFilter(Touch const & t)
{
  TEST_CALL(TRY_FILTER);
  ASSERT_EQUAL(m_state, STATE_EMPTY, ());
  if (m_listener && m_listener->OnSingleTouchFiltrate(m2::PointD(t.m_location), TouchEvent::TOUCH_DOWN))
  {
    m_state = STATE_FILTER;
    return true;
  }

  return false;
}

void UserEventStream::EndFilter(Touch const & t)
{
  TEST_CALL(END_FILTER);
  ASSERT_EQUAL(m_state, STATE_FILTER, ());
  m_state = STATE_EMPTY;
  if (m_listener)
    m_listener->OnSingleTouchFiltrate(m2::PointD(t.m_location), TouchEvent::TOUCH_UP);
}

void UserEventStream::CancelFilter(Touch const & t)
{
  TEST_CALL(CANCEL_FILTER);
  ASSERT_EQUAL(m_state, STATE_FILTER, ());
  m_state = STATE_EMPTY;
  if (m_listener)
    m_listener->OnSingleTouchFiltrate(m2::PointD(t.m_location), TouchEvent::TOUCH_CANCEL);
}

void UserEventStream::StartDoubleTapAndHold(Touch const & touch)
{
  TEST_CALL(BEGIN_DOUBLE_TAP_AND_HOLD);
  ASSERT_EQUAL(m_state, STATE_WAIT_DOUBLE_TAP_HOLD, ());
  m_state = STATE_DOUBLE_TAP_HOLD;
  m_startDoubleTapAndHold = m_startDragOrg;
  m_scaleAtStart = GetCurrentScreen().GetScale();
  if (m_listener)
    m_listener->OnScaleStarted();
}

void UserEventStream::UpdateDoubleTapAndHold(Touch const & touch)
{
  TEST_CALL(DOUBLE_TAP_AND_HOLD);
  ASSERT_EQUAL(m_state, STATE_DOUBLE_TAP_HOLD, ());
  float const kPowerModifier = 10.0f;
  double const scaleFactor = exp(kPowerModifier * (touch.m_location.y - m_startDoubleTapAndHold.y) /
                                 GetCurrentScreen().PixelRectIn3d().SizeY());
  m_startDoubleTapAndHold = touch.m_location;

  m2::PointD scaleCenter = m_startDragOrg;
  if (m_listener)
    m_listener->CorrectScalePoint(scaleCenter);
  m_navigator.Scale(scaleCenter, scaleFactor);
}

void UserEventStream::EndDoubleTapAndHold(Touch const & touch)
{
  TEST_CALL(END_DOUBLE_TAP_AND_HOLD);
  ASSERT_EQUAL(m_state, STATE_DOUBLE_TAP_HOLD, ());
  m_state = STATE_EMPTY;
  if (m_listener)
  {
    NotifyScaleChosen();
    m_listener->OnScaleEnded();
  }
}

bool UserEventStream::IsInUserAction() const
{
  return m_state == STATE_DRAG || m_state == STATE_SCALE || m_state == STATE_TILT;
}

bool UserEventStream::IsWaitingForActionCompletion() const
{
  return m_state != STATE_EMPTY;
}

void UserEventStream::SetKineticScrollEnabled(bool enabled)
{
  m_kineticScrollEnabled = enabled;
  m_kineticTimer.Reset();
  if (!m_kineticScrollEnabled)
    m_scroller.Cancel();
}
}  // namespace df
