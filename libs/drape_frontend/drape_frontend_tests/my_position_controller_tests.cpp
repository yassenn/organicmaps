#include "testing/testing.hpp"

#include "drape_frontend/animation/follow_animation.hpp"
#include "drape_frontend/animation/interpolators.hpp"
#include "drape_frontend/animation_system.hpp"
#include "drape_frontend/drape_frontend_tests/visual_params_fixture.hpp"
#include "drape_frontend/my_position_controller.hpp"
#include "drape_frontend/screen_operations.hpp"
#include "drape_frontend/user_event_stream.hpp"
#include "drape_frontend/visual_params.hpp"

#include "indexer/scales.hpp"

#include "geometry/mercator.hpp"
#include "geometry/screenbase.hpp"

#include "base/logging.hpp"
#include "base/math.hpp"
#include "base/scope_guard.hpp"

#include <algorithm>
#include <cmath>
#include <memory>
#include <utility>

namespace my_position_controller_tests
{
using df::test_support::VisualParamsFixture;

UNIT_CLASS_TEST(VisualParamsFixture, StopFollowModesAndFirstFix)
{
  ScreenBase screen;
  screen.OnSize(0, 0, 800, 600);
  screen.SetFromRect(m2::AnyRectD(m2::RectD(-100, -100, 100, 100)));
  location::GpsInfo fix;
  fix.m_latitude = 47;
  fix.m_longitude = 8;
  fix.m_horizontalAccuracy = 5;
  fix.m_timestamp = 1;

  for (auto mode : {location::Follow, location::FollowAndRotate, location::NotFollow})
  {
    df::MyPositionController controller(
        {mode, 0.0 /* timeInBackground */, {}, false /* isRoutingActive */, false /* isAutozoomEnabled */, {}},
        nullptr);
    controller.OnUpdateScreen(screen);
    controller.OnLocationUpdate(fix, false /* isNavigable */, screen);
    TEST_EQUAL(controller.GetCurrentMode(), mode, ());
    controller.StopLocationFollow();
    TEST_EQUAL(controller.GetCurrentMode(), location::NotFollow, ());
  }

  df::MyPositionController pending({location::Follow,
                                    0.0 /* timeInBackground */,
                                    {},
                                    false /* isRoutingActive */,
                                    false /* isAutozoomEnabled */,
                                    {}},
                                   nullptr);
  pending.OnUpdateScreen(screen);
  TEST_EQUAL(pending.GetCurrentMode(), location::PendingPosition, ());
  pending.StopLocationFollow();
  pending.OnLocationUpdate(fix, false /* isNavigable */, screen);
  TEST_EQUAL(pending.GetCurrentMode(), location::NotFollow, ());
}

namespace
{
class ViewListener : public df::MyPositionController::Listener
{
public:
  void PositionChanged(m2::PointD const &, bool) override {}
  void ChangeModelView(m2::PointD const & center, int, df::TAnimationCreator const & creator) override
  {
    m_center = center;
    m_creator = creator;
  }
  void ChangeModelView(double, df::TAnimationCreator const &) override {}
  void ChangeModelView(m2::RectD const &, df::TAnimationCreator const &) override {}
  void ChangeModelView(m2::PointD const &, double azimuth, m2::PointD const &, int zoomLevel,
                       df::Animation::TAction const &, df::TAnimationCreator const &) override
  {
    m_azimuth = azimuth;
    m_zoomLevel = zoomLevel;
  }
  void ChangeModelView(double autoScale, m2::PointD const &, double azimuth, m2::PointD const &,
                       df::TAnimationCreator const &) override
  {
    m_azimuth = azimuth;
    m_autoScale = autoScale;
  }

  m2::PointD m_center{0.0, 0.0};
  df::TAnimationCreator m_creator;
  double m_autoScale = 0.0;
  double m_azimuth = 0.0;
  int m_zoomLevel = 0;
};

location::GpsInfo MakeFix(double timestamp, double speedKmPH)
{
  location::GpsInfo fix;
  fix.m_latitude = 36.1;  // Algeciras.
  fix.m_longitude = -5.45;
  fix.m_horizontalAccuracy = 5;
  fix.m_timestamp = timestamp;
  fix.m_speed = speedKmPH / 3.6;
  fix.m_bearing = timestamp;
  return fix;
}

ScreenBase MakeScreen(double scale, df::AutoTilt tilt)
{
  ScreenBase screen;
  screen.OnSize(0, 0, 1080, 2340);
  screen.SetFromParams(mercator::FromLatLon(36.1, -5.45), 0.0 /* angle */, scale);
  screen.SetAutoTilt({.m_close = tilt == df::AutoTilt::Overview ? 1.0 : 0.0,
                      .m_driving = tilt == df::AutoTilt::Driving ? 1.0 : 0.0});
  return screen;
}
}  // namespace

UNIT_CLASS_TEST(VisualParamsFixture, AutoTilt_AtSpeed)
{
  ViewListener listener;
  df::MyPositionController controller(
      {location::FollowAndRotate, 0.0 /* timeInBackground */, {}, false /* isRoutingActive */, true, {}}, nullptr);
  controller.SetListener(make_ref(&listener));
  controller.EnablePerspectiveInRouting(true);
  auto const start = MakeScreen(1.0e-5, df::AutoTilt::Flat);
  controller.OnUpdateScreen(start);
  controller.OnLocationUpdate(MakeFix(1.0, 20.0), true /* isNavigable */, start);
  controller.ActivateRouting(17 /* zoomLevel */, true /* enableAutoZoom */, true /* isArrowGlued */);
  TEST(controller.GetAutoTilt() == df::AutoTilt::Driving, ());
  double previous = 0.0;
  bool isFirst = true;
  bool wasFlatBefore = false;
  for (double speed = 20.0; speed <= 130.0; speed += 1.0)
  {
    listener.m_autoScale = 0.0;
    controller.OnLocationUpdate(MakeFix(speed, speed), true /* isNavigable */, start);
    controller.FollowPosition();
    TEST_GREATER(listener.m_autoScale, 0.0, (speed));

    double const angle = math::RadToDeg(MakeScreen(listener.m_autoScale, df::AutoTilt::Driving).GetRotationAngle());
    double const before = math::RadToDeg(ScreenBase::CalculateAutoPerspectiveAngle(listener.m_autoScale));
    LOG(LDEBUG, (speed, "km/h, scale", listener.m_autoScale, "angle", angle, "before", before));
    TEST_GREATER_OR_EQUAL(angle, 40.0 - 1e-6, (speed));
    TEST_LESS(angle, 55.0, (speed));
    TEST_GREATER_OR_EQUAL(angle, before - 1e-6, (speed));
    if (!isFirst)
      TEST_LESS(std::fabs(angle - previous), 1.5, (speed));
    previous = angle;
    isFirst = false;
    wasFlatBefore = wasFlatBefore || before == 0.0;
  }
  TEST(wasFlatBefore, ("The speeds must include those where the map was flat"));
}

UNIT_CLASS_TEST(VisualParamsFixture, AutoTilt_ByMode)
{
  using df::AutoTilt;
  ViewListener listener;
  df::MyPositionController controller(
      {location::Follow, 0.0 /* timeInBackground */, {}, false /* isRoutingActive */, false, {}}, nullptr);
  controller.SetListener(make_ref(&listener));
  auto const flat = MakeScreen(1.0e-5, AutoTilt::Flat);
  controller.OnUpdateScreen(flat);
  controller.OnLocationUpdate(MakeFix(1.0, 50.0), false /* isNavigable */, flat);
  TEST_EQUAL(controller.GetCurrentMode(), location::Follow, ());

  // Without the look, and without the permission: flat in every mode out of a route.
  for (bool const perspective : {false, true})
  {
    controller.EnablePerspectiveInRouting(perspective);
    controller.EnableTiltInFreeDrive(!perspective);
    controller.NextMode(flat);
    TEST_EQUAL(controller.GetCurrentMode(), location::FollowAndRotate, ());
    TEST(controller.GetAutoTilt() == AutoTilt::Flat, (perspective));
    controller.NextMode(flat);
    TEST_EQUAL(controller.GetCurrentMode(), location::Follow, ());
  }

  // With the look: only while the map turns with the position.
  controller.EnableTiltInFreeDrive(true);
  TEST(controller.GetAutoTilt() == AutoTilt::Flat, ());
  controller.NextMode(flat);
  TEST(controller.GetAutoTilt() == AutoTilt::Driving, ());
  controller.StopLocationFollow();
  TEST(controller.GetAutoTilt() == AutoTilt::Flat, ());

  // A route, with and without the look.
  for (bool const look : {false, true})
  {
    controller.EnableTiltInFreeDrive(look);
    controller.ActivateRouting(17 /* zoomLevel */, false /* enableAutoZoom */, true /* isArrowGlued */);
    TEST(controller.GetAutoTilt() == AutoTilt::Driving, ());
    // Dragging the map does not change its tilt.
    controller.StopLocationFollow();
    TEST(controller.GetAutoTilt() == AutoTilt::Driving, ());
    controller.NextMode(flat);
    TEST_EQUAL(controller.GetCurrentMode(), location::FollowAndRotate, ());

    // The overview: zoomed out from the streets to where it is flat, and flat where it already was zoomed out.
    for (double const scale : {0.5e-5, 4.0e-5})
    {
      controller.NextMode(MakeScreen(scale, AutoTilt::Driving));
      TEST_EQUAL(controller.GetCurrentMode(), location::Follow, ());
      TEST(controller.GetAutoTilt() == AutoTilt::Overview, ());
      if (scale < 1.0e-5)
        TEST_GREATER(df::GetScreenScale(listener.m_zoomLevel), ScreenBase::GetStartPerspectiveScale(), ());
      else
        TEST_EQUAL(listener.m_zoomLevel, df::kDoNotChangeZoom, ());
      controller.StopLocationFollow();
      TEST(controller.GetAutoTilt() == AutoTilt::Overview, ());
      controller.NextMode(flat);
      TEST(controller.GetAutoTilt() == AutoTilt::Driving, ());
    }

    controller.EnablePerspectiveInRouting(false);
    TEST(controller.GetAutoTilt() == AutoTilt::Flat, ("Turned off or power saving"));
    controller.EnablePerspectiveInRouting(true);
    controller.DeactivateRouting();
    TEST(controller.GetAutoTilt() == AutoTilt::Flat, ());
  }
}

// Standing beside the road before the start: the route then puts the marker on the road, which may be less than
// kStandingRadiusM away, and turns it along the road.
UNIT_CLASS_TEST(VisualParamsFixture, StandingMarkerTurnsAlongTheRouteAtItsStart)
{
  auto const screen = MakeScreen(1.0e-5, df::AutoTilt::Flat);
  auto const makeFix = [](double timestamp, double bearing, double offsetM)
  {
    auto fix = MakeFix(timestamp, 0.0 /* speedKmPH */);
    fix.m_latitude += offsetM / 111000.0;
    fix.m_bearing = bearing;
    return fix;
  };
  ViewListener listener;
  df::MyPositionController controller(
      {location::FollowAndRotate, 0.0 /* timeInBackground */, {}, false /* isRoutingActive */, true, {}}, nullptr);
  controller.SetListener(make_ref(&listener));
  controller.OnUpdateScreen(screen);
  double time = 1.0;
  for (; time < 10.0; time += 1.0)
    controller.OnLocationUpdate(makeFix(time, 20.0, 0.0), true /* isNavigable */, screen);
  location::CompassInfo compass;
  compass.m_bearing = math::DegToRad(20.0);
  controller.OnCompassUpdate(compass, screen);

  controller.ActivateRouting(17 /* zoomLevel */, true /* enableAutoZoom */, true /* isArrowGlued */);
  controller.OnLocationUpdate(makeFix(time, 340.0, 1.5), true /* isNavigable */, screen);
  controller.FollowPosition();
  TEST_ALMOST_EQUAL_ABS(listener.m_azimuth, math::DegToRad(340.0), 1e-9, ());

  // Then it is held: another direction of the road beside it does not turn it.
  controller.OnLocationUpdate(makeFix(time + 1.0, 70.0, 2.5), true /* isNavigable */, screen);
  controller.FollowPosition();
  TEST_ALMOST_EQUAL_ABS(listener.m_azimuth, math::DegToRad(340.0), 1e-9, ());
}

UNIT_CLASS_TEST(VisualParamsFixture, RoadGrade_TurnsTheMarkerSmoothly)
{
  // 6% is 3.4 degrees, shown 2.5 times larger, and up is up.
  TEST_ALMOST_EQUAL_ABS(df::Arrow3d::GetPitchForGrade(0.06), math::DegToRad(8.6), 0.002, ());
  TEST_ALMOST_EQUAL_ABS(df::Arrow3d::GetPitchForGrade(-0.06), -math::DegToRad(8.6), 0.002, ());
  TEST_EQUAL(df::Arrow3d::GetPitchForGrade(0.0), 0.0, ());
  TEST_ALMOST_EQUAL_ABS(df::Arrow3d::GetPitchForGrade(0.3), math::DegToRad(15.0), 1e-9, ());
  TEST_ALMOST_EQUAL_ABS(df::Arrow3d::GetPitchForGrade(-10.0), -math::DegToRad(15.0), 1e-9, ());

  df::MyPositionController controller({location::FollowAndRotate,
                                       0.0 /* timeInBackground */,
                                       {},
                                       true /* isRoutingActive */,
                                       false /* isAutozoomEnabled */,
                                       {}},
                                      nullptr);
  TEST(!controller.IsPitchChanging(), ());
  double constexpr kFrame = 1.0 / 30.0;
  auto const advanceTo = [&](std::optional<double> grade, double expected)
  {
    controller.SetRoadGrade(grade);
    double last = controller.GetPitch();
    for (int i = 0; i < 150 && controller.IsPitchChanging(); ++i)
    {
      controller.AdvancePitch(kFrame);
      TEST_LESS(std::fabs(controller.GetPitch() - last), math::DegToRad(2.5), (i));
      last = controller.GetPitch();
    }
    // It ends, so the map may stop drawing.
    TEST(!controller.IsPitchChanging(), ());
    TEST_ALMOST_EQUAL_ABS(controller.GetPitch(), expected, 1e-9, ());
  };
  advanceTo(0.2, math::DegToRad(15.0));
  advanceTo(-0.2, -math::DegToRad(15.0));
  // Off the route or no heights.
  advanceTo({}, 0.0);
}

// The third-person view while a route is followed: from low behind the position and so close that the chosen
// metres of the road cross the screen, at every speed, and not closer than the map can be brought.
UNIT_CLASS_TEST(VisualParamsFixture, ChaseView_DistanceAndTilt)
{
  ViewListener listener;
  df::MyPositionController controller(
      {location::FollowAndRotate, 0.0 /* timeInBackground */, {}, false /* isRoutingActive */, true, {}}, nullptr);
  controller.SetListener(make_ref(&listener));
  controller.EnablePerspectiveInRouting(true);
  auto const screen = MakeScreen(1.0e-5, df::AutoTilt::Flat);
  controller.OnUpdateScreen(screen);
  controller.OnLocationUpdate(MakeFix(1.0, 20.0), true /* isNavigable */, screen);

  // Not without a route.
  controller.SetThirdPersonView(true, 12.0);
  TEST(!controller.IsChaseView(), ());
  TEST(controller.GetAutoTilt() != df::AutoTilt::Chase, ());

  controller.ActivateRouting(17 /* zoomLevel */, true /* enableAutoZoom */, true /* isArrowGlued */);
  TEST(controller.IsChaseView(), ());
  TEST(controller.GetAutoTilt() == df::AutoTilt::Chase, ());

  double const mercatorInMetre = mercator::MetersToXY(-5.45, 36.1, 1.0).SizeX() * 0.5;
  double const closest = df::GetScreenScale(scales::GetUpperStyleScale() + df::kMagnifiedScales);
  double scaleAt12 = 0.0;
  for (double const metres : {12.0, 35.0, 1.0})
  {
    controller.SetThirdPersonView(true, metres);
    for (double const speed : {5.0, 50.0, 120.0})
    {
      listener.m_autoScale = 0.0;
      controller.OnLocationUpdate(MakeFix(10.0 + speed, speed), true /* isNavigable */, screen);
      controller.FollowPosition();
      if (metres > 1.0)
        TEST_ALMOST_EQUAL_ABS(listener.m_autoScale * 1080.0 / mercatorInMetre, metres, 0.01 * metres, (speed));
      else
        TEST_GREATER(listener.m_autoScale, closest, ("Within the limit of the zoom", speed));
    }
    if (metres == 12.0)
      scaleAt12 = listener.m_autoScale;
  }
  // The map lets it come so close.
  ScreenBase chase = MakeScreen(scaleAt12, df::AutoTilt::Flat);
  TEST(df::CheckMaxScale(chase), ());
  chase.SetAutoTilt({.m_chase = 1.0});
  TEST_ALMOST_EQUAL_ABS(chase.GetRotationAngle(), ScreenBase::GetChaseTilt(), 1e-9, ());

  // A standing position keeps the distance too, and the width of the screen of that moment counts.
  controller.SetThirdPersonView(true, 12.0);
  listener.m_autoScale = 0.0;
  controller.OnLocationUpdate(MakeFix(150.0, 0.0), true /* isNavigable */, screen);
  controller.FollowPosition();
  TEST_ALMOST_EQUAL_ABS(listener.m_autoScale, scaleAt12, 1e-3 * scaleAt12, ());
  TEST_ALMOST_EQUAL_ABS(controller.GetChaseScale(), scaleAt12, 1e-3 * scaleAt12, ());

  // Off again: the driving view, and the map, as close as the view had it, is not left there.
  auto const close = MakeScreen(scaleAt12, df::AutoTilt::Flat);
  controller.OnUpdateScreen(close);
  TEST(controller.IsChaseScale(), ());
  listener.m_zoomLevel = 0;
  controller.SetThirdPersonView(false, 12.0);
  TEST_EQUAL(listener.m_zoomLevel, 17, ());
  TEST(!controller.IsChaseScale(), ());
  TEST(!controller.IsChaseView(), ());
  TEST(controller.GetAutoTilt() == df::AutoTilt::Driving, ());
  listener.m_autoScale = 0.0;
  controller.OnLocationUpdate(MakeFix(200.0, 50.0), true /* isNavigable */, screen);
  controller.FollowPosition();
  TEST_GREATER(listener.m_autoScale, 4.0 * scaleAt12, ());

  controller.SetThirdPersonView(true, 12.0);
  // Without the automatic zoom, as on foot, it is the driving view, and the map is not left so close.
  listener.m_zoomLevel = 0;
  controller.EnableAutoZoomInRouting(false);
  TEST(!controller.IsChaseView(), ());
  TEST(controller.GetAutoTilt() == df::AutoTilt::Driving, ());
  TEST_EQUAL(listener.m_zoomLevel, 17, ());
  controller.EnableAutoZoomInRouting(true);
  TEST(controller.IsChaseView(), ());

  // The end of the route does not leave the map in the scale of the chase view.
  listener.m_zoomLevel = 0;
  controller.DeactivateRouting();
  TEST(!controller.IsChaseView(), ());
  TEST_EQUAL(listener.m_zoomLevel, 17, ());

  // A map the user brought farther is left where it is.
  controller.ActivateRouting(17 /* zoomLevel */, true /* enableAutoZoom */, true /* isArrowGlued */);
  TEST(controller.IsChaseView(), ());
  controller.OnUpdateScreen(MakeScreen(1.0e-4, df::AutoTilt::Flat));
  TEST(!controller.IsChaseScale(), ());
  listener.m_zoomLevel = 0;
  controller.DeactivateRouting();
  TEST_EQUAL(listener.m_zoomLevel, df::kDoNotChangeZoom, ());
}

// A route started while the map follows without turning: the chase view does not wait for the block of the
// automatic zoom. A dragged map takes the ordinary scale at its return when the view ended meanwhile.
UNIT_CLASS_TEST(VisualParamsFixture, ChaseView_StartAndReturn)
{
  ViewListener listener;
  df::MyPositionController controller(
      {location::Follow, 0.0 /* timeInBackground */, {}, false /* isRoutingActive */, true, {}}, nullptr);
  controller.SetListener(make_ref(&listener));
  controller.EnablePerspectiveInRouting(true);
  controller.SetThirdPersonView(true, 12.0);
  auto const screen = MakeScreen(1.0e-5, df::AutoTilt::Flat);
  controller.OnUpdateScreen(screen);
  controller.OnLocationUpdate(MakeFix(1.0, 0.0), true /* isNavigable */, screen);
  TEST_EQUAL(controller.GetCurrentMode(), location::Follow, ());

  controller.ActivateRouting(17 /* zoomLevel */, true /* enableAutoZoom */, true /* isArrowGlued */);
  TEST(controller.IsChaseView(), ());
  listener.m_autoScale = 0.0;
  controller.OnLocationUpdate(MakeFix(2.0, 0.0), true /* isNavigable */, screen);
  controller.FollowPosition();
  TEST_ALMOST_EQUAL_ABS(listener.m_autoScale, controller.GetChaseScale(), 1e-12, ());
  TEST_GREATER(listener.m_autoScale, 0.0, ());

  // Dragged away in the chase view, which is then turned off.
  auto const close = MakeScreen(listener.m_autoScale, df::AutoTilt::Flat);
  controller.OnUpdateScreen(close);
  controller.StopLocationFollow();
  TEST_EQUAL(controller.GetCurrentMode(), location::NotFollow, ());
  listener.m_zoomLevel = 0;
  controller.SetThirdPersonView(false, 12.0);
  TEST_EQUAL(listener.m_zoomLevel, 0, ("Nothing moves a dragged map"));
  controller.NextMode(close);
  TEST_EQUAL(controller.GetCurrentMode(), location::FollowAndRotate, ());
  TEST_EQUAL(listener.m_zoomLevel, 17, ());

  // The same, but the user brings the map farther before the return: it stays there.
  controller.SetThirdPersonView(true, 12.0);
  controller.OnUpdateScreen(close);
  controller.StopLocationFollow();
  controller.SetThirdPersonView(false, 12.0);
  auto const far = MakeScreen(1.0e-4, df::AutoTilt::Flat);
  controller.OnUpdateScreen(far);
  listener.m_zoomLevel = 0;
  controller.NextMode(far);
  TEST_EQUAL(controller.GetCurrentMode(), location::FollowAndRotate, ());
  TEST_NOT_EQUAL(listener.m_zoomLevel, 17, ());

  // Dragged, turned off, and the route ends: not left as close as the view was.
  controller.SetThirdPersonView(true, 12.0);
  controller.OnUpdateScreen(close);
  controller.StopLocationFollow();
  controller.SetThirdPersonView(false, 12.0);
  listener.m_zoomLevel = 0;
  controller.DeactivateRouting();
  TEST_EQUAL(listener.m_zoomLevel, 17, ());
}

// The zoom chosen by hand replaces the automatic one, which comes back only by the settings.
UNIT_CLASS_TEST(VisualParamsFixture, ChosenZoom_KeptUntilTheUserChangesIt)
{
  using Widths = df::MyPositionController::ChosenWidths;
  double constexpr kChosen = 0.7e-5;
  auto const screen = MakeScreen(1.0e-5, df::AutoTilt::Flat);
  Widths saved;
  ViewListener listener;
  auto const makeController = [&](Widths const & widths)
  {
    df::MyPositionController::Params params(location::FollowAndRotate, 0.0 /* timeInBackground */, {},
                                            false /* isRoutingActive */, true /* isAutozoomEnabled */, {});
    params.m_chosenWidths = widths;
    params.m_chosenWidthsCallback = [&saved](Widths const & w) { saved = w; };
    auto controller = std::make_unique<df::MyPositionController>(std::move(params), nullptr);
    controller->SetListener(make_ref(&listener));
    controller->EnablePerspectiveInRouting(true);
    controller->SetThirdPersonView(false, 12.0);
    controller->OnUpdateScreen(screen);
    controller->OnLocationUpdate(MakeFix(1.0, 20.0), true /* isNavigable */, screen);
    return controller;
  };
  double time = 1.0;
  auto const scaleAt = [&](df::MyPositionController & controller, double speed)
  {
    listener.m_autoScale = 0.0;
    controller.OnLocationUpdate(MakeFix(++time, speed), true /* isNavigable */, screen);
    controller.FollowPosition();
    return listener.m_autoScale;
  };
  auto const activate = [](df::MyPositionController & controller)
  { controller.ActivateRouting(17 /* zoomLevel */, true /* enableAutoZoom */, true /* isArrowGlued */); };

  auto controller = makeController({});
  // Not without a route.
  controller->OnScaleChosen(kChosen);
  activate(*controller);
  double const slow = scaleAt(*controller, 20.0);
  TEST_GREATER(scaleAt(*controller, 120.0), 2.0 * slow, ());

  controller->OnScaleChosen(kChosen);
  // The user has just brought the map there, only the position is followed.
  for (double const speed : {0.0, 20.0, 120.0})
    TEST_EQUAL(scaleAt(*controller, speed), 0.0, (speed));
  // A look at the whole route and back.
  controller->NextMode(screen);
  TEST_EQUAL(controller->GetCurrentMode(), location::Follow, ());
  controller->NextMode(screen);
  for (double const speed : {0.0, 20.0, 120.0})
    TEST_ALMOST_EQUAL_ABS(scaleAt(*controller, speed), kChosen, 1e-9, (speed));

  // The route is built again.
  activate(*controller);
  TEST_ALMOST_EQUAL_ABS(scaleAt(*controller, 60.0), kChosen, 1e-9, ());

  // A zoom of a map dragged away long ago is a look around.
  controller->StopLocationFollow();
  controller->OnScaleChosen(10.0 * kChosen);
  controller->NextMode(screen);
  listener.m_autoScale = 0.0;
  controller->FollowPosition();
  TEST_ALMOST_EQUAL_ABS(listener.m_autoScale, kChosen, 1e-9, ("At once, standing too"));

  // But a pinch that comes as a scroll first is one of the driving view.
  controller->Scrolled({5.0, 5.0});
  TEST_EQUAL(controller->GetCurrentMode(), location::NotFollow, ());
  controller->OnScaleChosen(2.0 * kChosen);
  controller->NextMode(screen);
  TEST_ALMOST_EQUAL_ABS(scaleAt(*controller, 60.0), 2.0 * kChosen, 1e-9, ());

  // The chase view has its own.
  controller->SetThirdPersonView(true, 12.0);
  TEST(controller->IsChaseView(), ());
  double const closeUp = 2.0 * controller->GetChaseScale();
  controller->OnScaleChosen(closeUp);
  listener.m_autoScale = 0.0;
  listener.m_zoomLevel = 0;
  controller->OnUpdateScreen(MakeScreen(closeUp, df::AutoTilt::Flat));
  controller->SetThirdPersonView(false, 12.0);
  controller->FollowPosition();
  TEST_ALMOST_EQUAL_ABS(listener.m_autoScale, 2.0 * kChosen, 1e-9, ("Standing too"));
  TEST_EQUAL(listener.m_zoomLevel, 0, ("Nothing to interrupt"));
  controller->OnUpdateScreen(screen);

  // From an overview of a whole country, standing.
  controller->NextMode(screen);
  listener.m_autoScale = 0.0;
  auto const country = MakeScreen(1.0e-2, df::AutoTilt::Flat);
  controller->OnUpdateScreen(country);
  controller->NextMode(country);
  controller->OnUpdateScreen(screen);
  TEST_EQUAL(listener.m_zoomLevel, std::lround(df::GetZoomLevel(2.0 * kChosen)), ("Quickly"));
  controller->FollowPosition();
  TEST_ALMOST_EQUAL_ABS(listener.m_autoScale, 2.0 * kChosen, 1e-9, ());

  double const firstSaved = saved.m_driving;
  TEST_GREATER(firstSaved, 0.0, ("At once"));

  // Turned off while the map is dragged away and the route ends: not left as close as the view was.
  controller->SetThirdPersonView(true, 12.0);
  controller->OnUpdateScreen(MakeScreen(closeUp, df::AutoTilt::Flat));
  controller->StopLocationFollow();
  controller->SetThirdPersonView(false, 12.0);
  controller->DeactivateRouting();
  TEST_EQUAL(listener.m_zoomLevel, 17, ());
  controller->OnUpdateScreen(screen);
  activate(*controller);

  // The next route, and after the start of the app.
  controller->DeactivateRouting();
  TEST_ALMOST_EQUAL_ABS(saved.m_driving, 2.0 * firstSaved, 1e-3 * firstSaved, ("The last one of quick changes too"));
  TEST_GREATER(saved.m_chase, 0.0, ());
  activate(*controller);
  TEST_ALMOST_EQUAL_ABS(scaleAt(*controller, 60.0), 2.0 * kChosen, 1e-9, ());

  controller = makeController(saved);
  activate(*controller);
  TEST_ALMOST_EQUAL_ABS(scaleAt(*controller, 60.0), 2.0 * kChosen, 1e-9, ());
  // Another distance in the settings of the chase view.
  controller->SetThirdPersonView(true, 12.0);
  TEST_ALMOST_EQUAL_ABS(scaleAt(*controller, 60.0), closeUp, 1e-3 * closeUp, ());
  controller->SetThirdPersonView(true, 20.0);
  TEST_EQUAL(saved.m_chase, 0.0, ());
  TEST_GREATER(saved.m_driving, 0.0, ());
  scaleAt(*controller, 60.0);
  TEST_GREATER(controller->GetChaseScale(), 0.0, ());

  // The setting of the automatic zoom, off and on.
  controller->SetThirdPersonView(false, 20.0);
  controller->EnableAutoZoomInRouting(false);
  controller->EnableAutoZoomInRouting(true);
  TEST_EQUAL(saved.m_driving, 0.0, ());
  TEST_EQUAL(scaleAt(*controller, 60.0), 0.0, ("Waits after a change of the settings"));
}

// The automatic zoom gets into the chase view, a hundred times closer, in seconds, and small steps take as before.
UNIT_TEST(ChaseView_ZoomDuration)
{
  using df::ScaleInterpolator;
  TEST_ALMOST_EQUAL_ABS(ScaleInterpolator::GetScaleDuration(1.0, 2.0, true /* isAutoZoom */), 1.2, 1e-9, ());
  TEST_ALMOST_EQUAL_ABS(ScaleInterpolator::GetScaleDuration(1.5, 1.0, true), 0.9, 1e-9, ());
  double const far = ScaleInterpolator::GetScaleDuration(100.0, 1.0, true);
  TEST_GREATER(far, 1.2, ());
  TEST_LESS(far, 5.0, ());
  // No jump where the long way starts.
  TEST_ALMOST_EQUAL_ABS(ScaleInterpolator::GetScaleDuration(1.0, 2.001, true), 1.2, 1e-2, ());
  TEST_ALMOST_EQUAL_ABS(ScaleInterpolator::GetScaleDuration(1.0, 100.0, false), 10.0, 1e-9, ());
}

// The line of the route starts at the marker, which is still on its way to the last position.
UNIT_CLASS_TEST(VisualParamsFixture, DistanceBehindUpdate_IsWhereTheMarkerIsDrawn)
{
  SCOPE_GUARD(finish, [] { df::AnimationSystem::Instance().Advance(100.0); });
  auto const screen = MakeScreen(1.0e-6, df::AutoTilt::Flat);
  double constexpr kFrame = 1.0 / 30.0;
  double constexpr kSpeedMps = 40.0 / 3.6;
  // North and south-west.
  for (double const azimuth : {0.0, 225.0})
  {
    df::MyPositionController controller(
        {location::NotFollow, 0.0 /* timeInBackground */, {}, true /* isRoutingActive */, false, {}}, nullptr);
    controller.OnUpdateScreen(screen);
    TEST_EQUAL(controller.GetDistanceBehindUpdate(), 0.0, ());
    m2::PointD const start = mercator::FromLatLon(36.1, -5.45);
    double const mercatorInMetre = mercator::MetersToXY(-5.45, 36.1, 1.0).SizeX() * 0.5;
    m2::PointD const direction(std::sin(math::DegToRad(azimuth)), std::cos(math::DegToRad(azimuth)));
    double maxBehindM = 0.0;
    for (int frame = 0; frame < 150; ++frame)
    {
      df::AnimationSystem::Instance().Advance(kFrame);
      double const metres = (frame / 6) * 0.2 * kSpeedMps;
      m2::PointD const position = start + direction * (metres * mercatorInMetre);
      if (frame % 6 == 0)
      {
        auto fix = MakeFix(1.0 + frame * kFrame, 40.0);
        fix.m_latitude = mercator::YToLat(position.y);
        fix.m_longitude = mercator::XToLon(position.x);
        fix.m_bearing = azimuth;
        controller.OnLocationUpdate(fix, true /* isNavigable */, screen);
      }
      double const behind = controller.GetDistanceBehindUpdate();
      TEST_LESS(controller.GetDrawablePosition().Length(position - direction * behind), 0.05 * mercatorInMetre,
                (azimuth, frame));
      maxBehindM = std::max(maxBehindM, behind / mercatorInMetre);
    }
    LOG(LINFO, ("The marker is up to", maxBehindM, "m behind"));
    TEST_GREATER(maxBehindM, 1.0, ());
    TEST_LESS(maxBehindM, 0.6 * kSpeedMps, ());

    // Another place: the line does not go back there.
    auto fix = MakeFix(100.0, 40.0);
    fix.m_latitude = 36.2;
    controller.OnLocationUpdate(fix, true /* isNavigable */, screen);
    TEST_EQUAL(controller.GetDistanceBehindUpdate(), 0.0, ());
    df::AnimationSystem::Instance().Advance(100.0);
  }
}

// An update that came while the map was dragged away waits for the map. By the time the user goes back to the position,
// that is somewhere else.
UNIT_CLASS_TEST(VisualParamsFixture, MarkerGoesWhereTheMapGoes)
{
  SCOPE_GUARD(finish, [] { df::AnimationSystem::Instance().Advance(100.0); });
  ViewListener listener;
  df::MyPositionController controller({location::Follow, 0.0 /* timeInBackground */, {}, false, false, {}}, nullptr);
  controller.SetListener(make_ref(&listener));
  auto const screen = MakeScreen(1.0e-6, df::AutoTilt::Flat);
  controller.OnUpdateScreen(screen);
  auto const update = [&](double timestamp, double metresNorth)
  {
    auto fix = MakeFix(timestamp, 40.0);
    fix.m_latitude += metresNorth / 111194.9;
    controller.OnLocationUpdate(fix, false /* isNavigable */, screen);
    return mercator::FromLatLon(fix.m_latitude, fix.m_longitude);
  };
  auto const getTarget = [&listener]
  {
    TEST(listener.m_creator != nullptr, ());
    df::Animation::PropertyValue value;
    TEST(listener.m_creator(nullptr)->GetTargetProperty(df::Animation::Object::MyPositionArrow,
                                                       df::Animation::ObjectProperty::Position, value), ());
    return value.m_valuePointD;
  };

  update(1.0, 0.0);
  controller.FollowPosition();
  controller.DragStarted();
  update(1.2, 2.0);
  controller.FollowPosition();
  controller.DragEnded({500.0, 0.0});
  TEST_EQUAL(controller.GetCurrentMode(), location::NotFollow, ());
  auto const now = update(1.4, 40.0);
  controller.NextMode(screen);
  TEST_EQUAL(controller.GetCurrentMode(), location::Follow, ());
  TEST(listener.m_center.EqualDxDy(now, 1e-9), ());
  TEST(listener.m_creator == nullptr, ());

  // And the other way round: a newer update before the animation of the last one is made.
  auto const first = update(1.6, 42.0);
  controller.FollowPosition();
  update(1.8, 44.0);
  TEST(listener.m_center.EqualDxDy(first, 1e-9), ());
  TEST(getTarget().EqualDxDy(first, 1e-9), ());
}

UNIT_CLASS_TEST(VisualParamsFixture, FollowAnimation_GoesWithTheMarker)
{
  auto const screen = MakeScreen(1.0e-7, df::AutoTilt::Flat);
  m2::PointD const pixel(540.0, 1600.0);
  m2::PointD const start = screen.PtoG(pixel);
  // The marker's pixel while the map turns by 90 degrees and is brought twice as close.
  auto const getPixel = [&](df::MapFollowAnimation & animation, m2::PointD const & marker)
  {
    df::Animation::PropertyValue org, angle, scale;
    using Property = df::Animation::ObjectProperty;
    auto const plane = df::Animation::Object::MapPlane;
    df::AnimationSystem::Instance().UpdateLastScreen(screen);
    TEST(animation.GetProperty(plane, Property::Position, org), ());
    TEST(animation.GetProperty(plane, Property::Angle, angle), ());
    TEST(animation.GetProperty(plane, Property::Scale, scale), ());
    ScreenBase res = screen;
    res.SetFromParams(org.m_valuePointD, angle.m_valueD, scale.m_valueD);
    return res.PtoP3d(res.GtoP(marker));
  };

  m2::PointD const end = start + m2::PointD(2.0e-5, 5.0e-5);
  df::MapFollowAnimation driving(screen, end, pixel, 0.5e-7, math::pi / 2.0, false /* isAutoZoom */);
  driving.SetMarkerMove(start, end);
  double const duration = driving.GetDuration();
  // It stands: the map brings it to its place in a straight line on the screen.
  df::MapFollowAnimation standing(screen, end, pixel, 0.5e-7, math::pi / 2.0, false /* isAutoZoom */);
  m2::PointD const from = screen.GtoP(end) - pixel;
  for (int i = 0; i < 10; ++i)
  {
    TEST_LESS(getPixel(driving, start + (end - start) * (i / 10.0)).Length(pixel), 0.01, (i));
    m2::PointD const way = getPixel(standing, end) - pixel;
    TEST_LESS(std::fabs(m2::CrossProduct(way, from)) / from.Length(), 0.01, (i));
    driving.Advance(duration / 10.0);
    standing.Advance(standing.GetDuration() / 10.0);
  }
}
}  // namespace my_position_controller_tests
