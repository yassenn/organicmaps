#pragma once

#include "drape_frontend/animation/animation.hpp"
#include "drape_frontend/auto_tilt.hpp"
#include "drape_frontend/drape_hints.hpp"
#include "drape_frontend/frame_values.hpp"
#include "drape_frontend/my_position.hpp"

#include "drape/pointers.hpp"

#include "shaders/program_manager.hpp"

#include "platform/location.hpp"

#include "geometry/screenbase.hpp"

#include "base/timer.hpp"

#include <cstdint>
#include <functional>
#include <optional>

namespace df
{
using TAnimationCreator = std::function<drape_ptr<Animation>(ref_ptr<Animation>)>;

class DrapeNotifier;

class MyPositionController
{
public:
  class Listener
  {
  public:
    virtual ~Listener() = default;
    virtual void PositionChanged(m2::PointD const & position, bool hasPosition) = 0;
    // Show map with center in "center" point and current zoom.
    virtual void ChangeModelView(m2::PointD const & center, int zoomLevel,
                                 TAnimationCreator const & parallelAnimCreator) = 0;
    // Change azimuth of current ModelView.
    virtual void ChangeModelView(double azimuth, TAnimationCreator const & parallelAnimCreator) = 0;
    // Somehow show map that "rect" will see.
    virtual void ChangeModelView(m2::RectD const & rect, TAnimationCreator const & parallelAnimCreator) = 0;
    // Show map where "usePos" (mercator) placed in "pxZero" on screen and map rotated around "userPos".
    virtual void ChangeModelView(m2::PointD const & userPos, double azimuth, m2::PointD const & pxZero, int zoomLevel,
                                 Animation::TAction const & onFinishAction,
                                 TAnimationCreator const & parallelAnimCreator) = 0;
    virtual void ChangeModelView(double autoScale, m2::PointD const & userPos, double azimuth,
                                 m2::PointD const & pxZero, TAnimationCreator const & parallelAnimCreator) = 0;
  };

  /// The zoom chosen by hand while a route is followed, in metres across the screen, not positive when there is none.
  /// The chase view is many times closer than the driving view, so each has its own.
  struct ChosenWidths
  {
    double m_driving = 0.0;
    double m_chase = 0.0;
  };

  struct Params
  {
    Params(location::EMyPositionMode initMode, double timeInBackground, Hints const & hints, bool isRoutingActive,
           bool isAutozoomEnabled, location::TMyPositionModeChanged && fn)
      : m_initMode(initMode)
      , m_timeInBackground(timeInBackground)
      , m_hints(hints)
      , m_isRoutingActive(isRoutingActive)
      , m_isAutozoomEnabled(isAutozoomEnabled)
      , m_myPositionModeCallback(std::move(fn))
    {}

    location::EMyPositionMode m_initMode;
    double m_timeInBackground;
    Hints m_hints;
    bool m_isRoutingActive;
    bool m_isAutozoomEnabled;
    location::TMyPositionModeChanged m_myPositionModeCallback;
    /// The distances the user chose by hand before, see OnScaleChosen(), and who saves the new ones.
    ChosenWidths m_chosenWidths;
    std::function<void(ChosenWidths const &)> m_chosenWidthsCallback;
  };

  MyPositionController(Params && params, ref_ptr<DrapeNotifier> notifier);
  ~MyPositionController();

  void UpdatePosition();
  void OnUpdateScreen(ScreenBase const & screen);
  void SetVisibleViewport(m2::RectD const & rect);

  void SetListener(ref_ptr<Listener> listener);

  m2::PointD const & Position() const;
  double GetErrorRadius() const;
  double GetHorizontalAccuracy() const;

  bool IsModeHasPosition() const;

  void DragStarted();
  void DragEnded(m2::PointD const & distance);

  void ScaleStarted();
  /// The user zoomed by hand to the |scale|. While a route is followed with the automatic zoom, it is kept from now on
  /// instead of the automatic one, until the user zooms again or changes the settings of the zoom.
  void OnScaleChosen(double scale);
  void ScaleEnded();

  void TiltStarted();
  void TiltEnded();

  void Rotated();

  void Scrolled(m2::PointD const & distance);

  void ResetRoutingNotFollowTimer(bool blockTimer = false);
  void ResetBlockAutoZoomTimer();

  void CorrectScalePoint(m2::PointD & pt) const;
  void CorrectScalePoint(m2::PointD & pt1, m2::PointD & pt2) const;
  void CorrectGlobalScalePoint(m2::PointD & pt) const;

  void SetRenderShape(ref_ptr<dp::GraphicsContext> context, ref_ptr<dp::TextureManager> texMng,
                      drape_ptr<MyPosition> && shape, Arrow3d::PreloadedData && preloadedData);
  void ResetRenderShape();

  void ActivateRouting(int zoomLevel, bool enableAutoZoom, bool isArrowGlued);
  void DeactivateRouting();

  void EnablePerspectiveInRouting(bool enablePerspective);
  /// Tilts the map also without a route, while it follows the position and turns with it.
  void EnableTiltInFreeDrive(bool enableTilt) { m_enableTiltInFreeDrive = enableTilt; }
  AutoTilt GetAutoTilt() const;
  /// In the Follow mode the map is moved to a center calculated for the tilt of that moment, so it waits.
  void SetTiltChanging(bool isChanging) { m_isTiltChanging = isChanging; }
  void EnableAutoZoomInRouting(bool enableAutoZoom);
  /// The third person: while a route is followed with the automatic zoom, the camera is low behind the position and
  /// looks along the road.
  /// @param viewWidthMeters How much of the road is across the lower side of the screen: the distance of the camera.
  void SetThirdPersonView(bool isEnabled, double viewWidthMeters);
  /// Whether the map is seen in the chase view of the third person now.
  bool IsChaseView() const;
  /// Whether the map is also as close as the chase view brings it: a pinch or a block of the automatic zoom may
  /// keep it farther for a while, and it is the driving view then.
  bool IsChaseScale() const;
  /// The scale of the chase view, not positive while unknown.
  double GetChaseScale() const { return GetScaleOfWidth(m_chaseViewWidthMeters); }

  void StopLocationFollow();
  void NextMode(ScreenBase const & screen);
  void LoseLocation();
  location::EMyPositionMode GetCurrentMode() const { return m_mode; }

  void OnEnterForeground(double backgroundTime);
  void OnEnterBackground();

  void OnCompassTapped();
  void OnLocationUpdate(location::GpsInfo const & info, bool isNavigable, ScreenBase const & screen);
  void OnCompassUpdate(location::CompassInfo const & info, ScreenBase const & screen);

  /// The marker is level when the |grade| of the road is not known, see location::RouteMatchingInfo.
  void SetRoadGrade(std::optional<double> grade);
  double GetPitch() const { return m_pitch; }
  bool IsPitchChanging() const { return m_pitch != m_targetPitch; }
  void AdvancePitch(double elapsedSeconds);

  /// Asks the map to follow the newest position, if it changed. The part of Render() that needs no graphics context.
  void FollowPosition();
  void Render(ref_ptr<dp::GraphicsContext> context, ref_ptr<gpu::ProgramManager> mng, ScreenBase const & screen,
              int zoomLevel, FrameValues const & frameValues);

  bool IsRotationAvailable() const { return m_isDirectionAssigned; }
  bool IsInRouting() const { return m_isInRouting; }
  bool IsRouteFollowingActive() const;
  /// Where the position is kept on the screen while a route is followed, in pixels of the viewport.
  m2::PointD GetRoutingRotationPixelCenter() const;
  bool IsModeChangeViewport() const;

  bool IsWaitingForLocation() const;
  m2::PointD GetDrawablePosition();
  double GetDrawableAzimut();
  /// \returns how far in mercator the marker is still drawn behind the position of the last update, along its direction;
  /// negative when it is ahead of it. 0 after a jump: such a way is not along the road.
  double GetDistanceBehindUpdate();
  void UpdateRoutingOffsetY(bool useDefault, int offsetY);

private:
  void ChangeMode(location::EMyPositionMode newMode);
  void SetDirection(double bearing);

  /// The animation of the marker that waits for the map, to where the map is sent now.
  TAnimationCreator TakeAnimCreator();
  void ChangeModelView(m2::PointD const & center, int zoomLevel);
  void ChangeModelView(double azimuth);
  void ChangeModelView(m2::RectD const & rect);
  void ChangeModelView(m2::PointD const & userPos, double azimuth, m2::PointD const & pxZero, int zoomLevel,
                       Animation::TAction const & onFinishAction = nullptr);
  void ChangeModelView(double autoScale, m2::PointD const & userPos, double azimuth, m2::PointD const & pxZero);

  void UpdateViewport(int zoomLevel);
  bool UpdateViewportWithAutoZoom();
  /// The scale with a metre across the screen, not positive while unknown.
  double GetScaleOfMeter() const;
  /// The scale with so many metres across the screen, not positive while unknown.
  double GetScaleOfWidth(double widthMeters) const;
  double & ChosenWidth() { return IsChaseView() ? m_chosenWidths.m_chase : m_chosenWidths.m_driving; }
  /// Whether a zoom chosen by hand replaces the automatic one now.
  bool HasChosenWidth() const
  {
    return m_isInRouting && m_enableAutoZoomInRouting &&
           (IsChaseView() ? m_chosenWidths.m_chase : m_chosenWidths.m_driving) > 0.0;
  }
  void SaveChosenWidths();
  m2::PointD GetRotationPixelCenter() const;

  void CreateAnim(m2::PointD const & oldPos, double oldAzimut, ScreenBase const & screen, double minDuration);

  static bool IsStanding(location::GpsInfo const & info);
  /// \returns where to draw the marker for |m_fixPosition|: there, or where it already is while the device stands.
  m2::PointD HoldWhileStanding(location::GpsInfo const & info, bool isNavigable);
  bool AlmostCurrentPosition(m2::PointD const & pos) const;
  bool AlmostCurrentAzimut(double azimut) const;

  void CheckNotFollowRouting();
  void CheckBlockAutoZoom();
  /// Brings a map that is as close as the chase view was back to an ordinary scale, now or at the return to the
  /// position.
  void LeaveChaseScale();
  /// The zoom for a return to the position: the given one, or the one after the chase view when it is due.
  int TakeZoomAfterChase(int zoomLevel);
  /// Follows the position again, in the zoom chosen by hand if there is one, otherwise see TakeZoomAfterChase().
  void ReturnToPosition(int zoomLevel);
  void CheckUpdateLocation();

  ref_ptr<DrapeNotifier> m_notifier;

  location::EMyPositionMode m_mode;
  location::EMyPositionMode m_desiredInitMode;
  location::TMyPositionModeChanged m_modeChangeCallback;
  Hints m_hints;

  bool m_isInRouting = false;
  bool m_isArrowGluedInRouting = false;

  bool m_needBlockAnimation;
  bool m_wasRotationInScaling;

  drape_ptr<MyPosition> m_shape;
  ref_ptr<Listener> m_listener;

  double m_errorRadius;  // error radius in mercator.
  double m_horizontalAccuracy;
  m2::PointD m_position;  // position in mercator.
  m2::PointD m_fixPosition;  // Of the last update. |m_position| is where the marker is drawn, or on its way to.

  // Since when the updates say that the device stands, by their own time, and where the marker is held meanwhile.
  static double constexpr kNotStanding = -1.0;
  double m_standingSince = kNotStanding;
  std::optional<m2::PointD> m_heldPosition;
  bool m_isHeld = false;  // Otherwise |m_heldPosition| is where it was held last.
  bool m_isStandingNavigable = false;
  double m_drawDirection;
  double m_pitch = 0.0;
  double m_targetPitch = 0.0;
  m2::PointD m_oldPosition;  // position in mercator.
  double m_oldDrawDirection;

  bool m_enablePerspectiveInRouting;
  bool m_enableTiltInFreeDrive = false;
  bool m_isTiltChanging = false;
  // The user left following a route for a look at the map from above.
  bool m_isRouteOverview = false;
  bool m_isThirdPersonView = false;
  double m_chaseViewWidthMeters = 12.0;
  bool m_isThirdPersonViewSet = false;
  ChosenWidths m_chosenWidths;
  std::function<void(ChosenWidths const &)> m_chosenWidthsCallback;
  bool m_isChosenWidthUnsaved = false;
  std::optional<base::Timer> m_savedTimer;
  // The map was elsewhere and comes back to the chosen zoom without a wait. Otherwise it was brought there by hand.
  bool m_isReturnToChosen = false;
  double m_screenScale = 0.0;
  // The chase view ended while the map was not following: its scale is left at the next return to the position.
  bool m_isChaseScaleLeft = false;
  bool m_enableAutoZoomInRouting;
  double m_autoScale2d;
  double m_autoScale3d;

  base::Timer m_lastGPSBearingTimer;
  base::Timer m_routingNotFollowTimer;
  bool m_blockRoutingNotFollowTimer = false;
  // Since a scroll ended the following of a route.
  std::optional<base::Timer> m_scrolledAwayTimer;
  base::Timer m_blockAutoZoomTimer;
  base::Timer m_updateLocationTimer;
  double m_lastLocationTimestamp;

  m2::RectD m_pixelRect;
  m2::RectD m_visiblePixelRect;
  double m_positionRoutingOffsetY;

  bool m_isDirtyViewport;
  bool m_isDirtyAutoZoom;
  // The marker waits for an animation, which starts a frame later, and is drawn where it was. Apart for the position
  // and the direction: a running animation may have only one of them.
  bool m_isPendingPosition = false;
  bool m_isPendingDirection = false;

  /// Makes the animation of the marker to the position and the direction given, along with the one of the map.
  using TMarkerAnimationCreator = std::function<drape_ptr<Animation>(ref_ptr<Animation>, m2::PointD const &, double)>;
  TMarkerAnimationCreator m_animCreator;

  bool m_isPositionAssigned;
  bool m_isDirectionAssigned;
  bool m_isCompassAvailable;

  bool m_positionIsObsolete;
  bool m_needBlockAutoZoom;

  uint64_t m_routingNotFollowNotifyId;
  uint64_t m_blockAutoZoomNotifyId;
  uint64_t m_updateLocationNotifyId;
};
}  // namespace df
