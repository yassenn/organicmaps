#include "geometry/geometry_tests/equality.hpp"

#include "base/math.hpp"
#include "geometry/screenbase.hpp"
#include "geometry/transformations.hpp"
#include "testing/testing.hpp"

namespace screen_test
{
using test::is_equal;

static void check_set_from_rect(ScreenBase & screen, int width, int height)
{
  screen.OnSize(0, 0, width, height);

  m2::PointD b1(0.0, 0.0);
  m2::PointD b2(300.0, 300.0);
  screen.SetFromRect(m2::AnyRectD(m2::RectD(b1, b2)));

  b1 = screen.GtoP(b1);
  b2 = screen.GtoP(b2);

  // check that we are in boundaries.
  TEST(math::Between(0, width, math::iround(b1.x)), ());
  TEST(math::Between(0, width, math::iround(b2.x)), ());
  TEST(math::Between(0, height, math::iround(b1.y)), ());
  TEST(math::Between(0, height, math::iround(b2.y)), ());
}

UNIT_TEST(ScreenBase_P2G2P)
{
  ScreenBase screen;

  check_set_from_rect(screen, 1000, 500);
  check_set_from_rect(screen, 500, 1000);

  screen.OnSize(0, 0, 640, 480);
  screen.SetFromRect(m2::AnyRectD(m2::RectD(-100, -200, 500, 680)));

  // checking that PtoG(GtoP(p)) == p

  m2::PointD pp(10.0, 20.0);
  m2::PointD pg = screen.PtoG(pp);
  TEST(is_equal(pp, screen.GtoP(pg)), ());

  pg = m2::PointD(550, 440);
  pp = screen.GtoP(pg);
  TEST(is_equal(pg, screen.PtoG(pp)), ());
}

UNIT_TEST(ScreenBase_3dTransform)
{
  ScreenBase screen;

  double const rotationAngle = math::pi4;

  screen.SetFromRects(m2::AnyRectD(m2::RectD(50, 25, 55, 30)), m2::RectD(0, 0, 200, 400));
  screen.ApplyPerspective(rotationAngle, rotationAngle, math::pi / 3.0);

  TEST(screen.PixelRectIn3d().SizeX() < screen.PixelRect().SizeX(), ());
  TEST(screen.PixelRectIn3d().SizeY() < screen.PixelRect().SizeY(), ());

  double const kEps = 1.0e-3;

  m2::PointD pp(screen.PixelRect().SizeX() / 2.0, screen.PixelRect().SizeY());
  m2::PointD p3d = screen.PtoP3d(pp);
  TEST(p3d.EqualDxDy(m2::PointD(screen.PixelRectIn3d().SizeX() / 2.0, screen.PixelRectIn3d().SizeY()), kEps), ());

  p3d = m2::PointD(screen.PixelRectIn3d().SizeX() / 2.0, screen.PixelRectIn3d().SizeY() / 2.0);
  pp = screen.P3dtoP(p3d);
  TEST(
      pp.EqualDxDy(m2::PointD(screen.PixelRect().SizeX() / 2.0,
                              screen.PixelRect().SizeY() - screen.PixelRectIn3d().SizeY() / (2.0 * cos(rotationAngle))),
                   kEps),
      ());

  p3d = m2::PointD(0, 0);
  pp = screen.P3dtoP(p3d);
  TEST(pp.x < kEps, ());

  p3d = m2::PointD(screen.PixelRectIn3d().SizeX(), 0);
  pp = screen.P3dtoP(p3d);
  TEST(fabs(pp.x - screen.PixelRect().maxX()) < kEps, ());
}

UNIT_TEST(ScreenBase_P2P3d2P)
{
  ScreenBase screen;

  screen.SetFromRects(m2::AnyRectD(m2::RectD(50, 25, 55, 30)), m2::RectD(0, 0, 600, 400));
  screen.ApplyPerspective(math::pi4, math::pi4, math::pi / 3.0);

  double const kEps = 1.0e-3;

  // checking that P3dtoP(PtoP3d(p)) == p
  m2::PointD pp(500, 300);
  m2::PointD p3d = screen.PtoP3d(pp);
  TEST(pp.EqualDxDy(screen.P3dtoP(p3d), kEps), ());

  // checking that PtoP3(P3dtoP(p)) == p
  p3d = m2::PointD(400, 300);
  pp = screen.P3dtoP(p3d);
  TEST(p3d.EqualDxDy(screen.PtoP3d(pp), kEps), ());
}

namespace
{
double constexpr kStreetScale = 1.0e-5;
double constexpr kTownScale = 5.0e-5;
double constexpr kCountryScale = 3.0e-2;
double constexpr kWorldScale = 6.0e-2;

ScreenBase MakePhoneScreen(double scale)
{
  ScreenBase screen;
  screen.OnSize(0, 0, 1080, 2340);
  screen.SetFromParams(m2::PointD(-3.7, 45.0), 0.3 /* angle */, scale);
  return screen;
}
}  // namespace

UNIT_TEST(ScreenBase_ManualTiltLimit)
{
  double const max = ScreenBase::GetMaxManualTilt();
  // Close to level, and the middle of the viewport is still on the map.
  TEST_LESS(max, math::DegToRad(80.0), ());
  TEST_GREATER(max, math::DegToRad(70.0), ());

  // The lowest view up to a region of 250 km.
  TEST_ALMOST_EQUAL_ABS(ScreenBase::CalculateManualTiltLimit(kTownScale), max, 1e-9, ());
  TEST_ALMOST_EQUAL_ABS(ScreenBase::CalculateManualTiltLimit(3.0e-3), max, 1e-9, ());
  // A country of a thousand km.
  TEST_ALMOST_EQUAL_ABS(ScreenBase::CalculateManualTiltLimit(1.28e-2), math::DegToRad(40.0), 1e-9, ());
  TEST_ALMOST_EQUAL_ABS(ScreenBase::CalculateManualTiltLimit(1.0e-6), max, 1e-9, ());
  // The driving view stays as high as it was.
  TEST_ALMOST_EQUAL_ABS(ScreenBase::CalculateDrivingTiltLimit(kTownScale), math::DegToRad(40.0), 1e-9, ());
  TEST_ALMOST_EQUAL_ABS(ScreenBase::CalculateDrivingTiltLimit(1.2e-2), math::DegToRad(40.0), 1e-9, ());
  TEST_LESS(ScreenBase::CalculateDrivingTiltLimit(1.0e-6), math::DegToRad(55.0), ());
  TEST_GREATER(ScreenBase::CalculateDrivingTiltLimit(1.0e-6), math::DegToRad(54.0), ());
  TEST_EQUAL(ScreenBase::CalculateManualTiltLimit(kWorldScale), 0.0, ());

  // Never less than the automatic angle, never grows or jumps on the way out.
  double prev = max;
  for (double scale = 1.0e-6; scale < 1.0; scale *= 1.01)
  {
    double const limit = ScreenBase::CalculateManualTiltLimit(scale);
    TEST_GREATER_OR_EQUAL(limit, std::min(max, ScreenBase::CalculateAutoPerspectiveAngle(scale)), (scale));
    TEST_LESS_OR_EQUAL(limit, prev + 1e-12, (scale));
    TEST_LESS(prev - limit, math::DegToRad(1.0), (scale));
    prev = limit;
  }
}

UNIT_TEST(ScreenBase_ManualTilt)
{
  auto screen = MakePhoneScreen(kTownScale);
  TEST(!screen.HasManualTilt(), ());
  m2::RectD const flatRect = screen.PixelRect();

  double const tilt = math::DegToRad(30.0);
  screen.SetManualTilt(tilt);
  TEST(screen.isPerspective(), ());
  TEST_ALMOST_EQUAL_ABS(screen.GetRotationAngle(), tilt, 1e-9, ());
  TEST_ALMOST_EQUAL_ABS(screen.PixelRect().SizeX(), flatRect.SizeX() * screen.GetScale3d(), 1e-6, ());

  // It flattens on the way out and comes back on the way in.
  screen.SetScale(kCountryScale);
  double const reduced = screen.GetRotationAngle();
  TEST_LESS(reduced, tilt, ());
  TEST_GREATER(reduced, 0.0, ());
  screen.SetScale(kWorldScale);
  TEST(!screen.isPerspective(), ());
  TEST_EQUAL(screen.GetRotationAngle(), 0.0, ());
  TEST_EQUAL(screen.PixelRect(), flatRect, ());
  screen.SetScale(kTownScale);
  TEST_ALMOST_EQUAL_ABS(screen.GetRotationAngle(), tilt, 1e-9, ());

  // Everything that recalculates a screen keeps it.
  screen.SetFromParams(m2::PointD(2.0, 48.0), 1.0, kTownScale);
  screen.SetFromRects(m2::AnyRectD(m2::RectD(2.0, 48.0, 2.05, 48.05)), m2::RectD(0, 0, 1080, 2340));
  screen.OnSize(0, 0, 2340, 1080);
  screen.SetGtoPMatrix(screen.GtoPMatrix());
  screen = ScreenBase(screen, m2::PointD(1.0, 1.0), kTownScale, 0.0);
  TEST_ALMOST_EQUAL_ABS(screen.GetRotationAngle(), tilt, 1e-9, ());

  screen.SetManualTilt(10.0);
  TEST_EQUAL(screen.GetManualTilt(), ScreenBase::GetMaxManualTilt(), ());
  screen.SetManualTilt(-1.0);
  TEST(screen.HasManualTilt(), ());
  TEST(!screen.isPerspective(), ());

  screen.SetManualTilt(tilt);
  screen.ResetManualTilt();
  TEST(!screen.HasManualTilt(), ());
  TEST(!screen.isPerspective(), ());
  TEST_EQUAL(screen.GetScale3d(), 1.0, ());
}

UNIT_TEST(ScreenBase_ManualTiltOverAutoPerspective)
{
  auto screen = MakePhoneScreen(kStreetScale);
  screen.SetAutoPerspective(true);
  double const automatic = screen.GetRotationAngle();
  TEST_ALMOST_EQUAL_ABS(automatic, ScreenBase::CalculateAutoPerspectiveAngle(kStreetScale), 1e-9, ());

  screen.SetManualTilt(0.0);
  TEST(!screen.isPerspective(), ());
  screen.SetScale(0.5 * kStreetScale);
  TEST(!screen.isPerspective(), ());

  screen.SetManualTilt(math::DegToRad(35.0));
  screen.SetAutoPerspective(false);
  screen.SetAutoPerspective(true);
  screen.SetScale(kStreetScale);
  TEST_ALMOST_EQUAL_ABS(screen.GetRotationAngle(), math::DegToRad(35.0), 1e-9, ());

  screen.ResetManualTilt();
  TEST(screen.isAutoPerspective(), ());
  TEST_ALMOST_EQUAL_ABS(screen.GetRotationAngle(), automatic, 1e-9, ());
}

UNIT_TEST(ScreenBase_AutoTilt)
{
  auto screen = MakePhoneScreen(kTownScale);
  m2::RectD const flatRect = screen.PixelRect();
  double previous = screen.GetRotationAngle();
  TEST_EQUAL(previous, 0.0, ());

  // Every scale: no jumps on the way from one look to another, and no flat map for driving.
  for (double scale = 1.0e-6; scale < 0.1; scale *= 1.05)
  {
    screen.SetAutoTilt({});
    screen.SetScale(scale);
    TEST(!screen.isPerspective(), (scale));
    previous = 0.0;
    for (int i = 1; i <= 100; ++i)
    {
      screen.SetAutoTilt({.m_driving = i / 100.0});
      TEST_GREATER_OR_EQUAL(screen.GetRotationAngle(), previous, (scale, i));
      TEST_LESS(screen.GetRotationAngle() - previous, math::DegToRad(0.6), (scale, i));
      previous = screen.GetRotationAngle();
    }
    TEST_ALMOST_EQUAL_ABS(previous, ScreenBase::CalculateDrivingTiltLimit(scale), 1e-9, (scale));
    if (scale <= 1.2e-2)
      TEST_GREATER_OR_EQUAL(previous, math::DegToRad(40.0) - 1e-9, (scale));

    screen.SetAutoTilt({.m_close = 1.0});
    double const close = ScreenBase::CalculateAutoPerspectiveAngle(scale);
    TEST_ALMOST_EQUAL_ABS(screen.GetRotationAngle(), close < 1.0e-3 ? 0.0 : close, 1e-9, (scale));
  }

  screen.SetScale(kTownScale);
  screen.SetAutoTilt({.m_driving = 1.0});
  screen.SetManualTilt(math::DegToRad(20.0));
  screen.SetAutoTilt({});
  TEST_ALMOST_EQUAL_ABS(screen.GetRotationAngle(), math::DegToRad(20.0), 1e-9, ());
  screen.ResetManualTilt();
  TEST(!screen.isPerspective() && !screen.isAutoPerspective(), ());
  TEST_EQUAL(screen.PixelRect(), flatRect, ());
}

UNIT_TEST(ScreenBase_ManualTiltRoundTrip)
{
  for (double const scale : {1.0e-6, kStreetScale, kTownScale, kCountryScale})
  {
    for (double const degrees : {0.5, 5.0, 20.0, 40.0, 54.0, 65.0, 76.0})
    {
      auto screen = MakePhoneScreen(scale);
      screen.SetManualTilt(math::DegToRad(degrees));
      for (double const x : {0.0, 300.0, 1080.0})
      {
        for (double const y : {0.0, 700.0, 1170.0, 2340.0})
        {
          // A low view has the sky in its upper part, and nothing of the map is there.
          if (y < screen.GetSkyHeight() + 0.01 * 2340.0)
            continue;
          m2::PointD const pt(x, y);
          m2::PointD const onPlane = screen.P3dtoP(pt);
          TEST(screen.PtoP3d(onPlane).EqualDxDy(pt, 0.05), (scale, degrees, pt, screen.PtoP3d(onPlane)));
          // All that is seen is not farther than the map is drawn.
          double const depth = screen.GetDepth(screen.PtoG(onPlane));
          TEST_GREATER_OR_EQUAL(depth, 1.0 - 1e-6, (scale, degrees, pt));
          TEST_LESS_OR_EQUAL(depth, ScreenBase::kFarDepth, (scale, degrees, pt));
        }
      }
    }
  }
}

UNIT_TEST(ScreenBase_ViewportCenter)
{
  auto screen = MakePhoneScreen(kTownScale);
  TEST(screen.GetViewportCenter().EqualDxDy(screen.GlobalRect().Center(), 1e-7), ());

  screen.SetManualTilt(math::DegToRad(40.0));
  m2::PointD const target(-3.7, 45.0);
  screen.MatchGandP3d(target, screen.PixelRectIn3d().Center());
  TEST(screen.GetViewportCenter().EqualDxDy(target, 1e-7), (screen.GetViewportCenter()));
  // The center of the plane is far from it.
  TEST_GREATER(screen.GtoP(screen.GlobalRect().Center()).Length(screen.GtoP(target)), 100.0, ());
}

UNIT_TEST(ScreenBase_FlatGlobalRect)
{
  auto screen = MakePhoneScreen(kTownScale);
  auto const flat = screen.GlobalRect();
  m2::PointD const center = screen.PixelRectIn3d().Center();
  m2::PointD const g = screen.PtoG(center);
  screen.SetManualTilt(math::DegToRad(40.0));
  screen.MatchGandP3d(g, center);

  auto const rect = screen.GetFlatGlobalRect();
  TEST(rect.GlobalCenter().EqualDxDy(flat.GlobalCenter(), 1e-7), (rect.GlobalCenter(), flat.GlobalCenter()));
  TEST_ALMOST_EQUAL_ABS(rect.GetLocalRect().SizeX(), flat.GetLocalRect().SizeX(), 1e-9, ());
  TEST_ALMOST_EQUAL_ABS(rect.GetLocalRect().SizeY(), flat.GetLocalRect().SizeY(), 1e-9, ());
}

UNIT_TEST(ScreenBase_AxisOrientation)
{
  ScreenBase screen;

  screen.OnSize(0, 0, 300, 200);
  screen.SetFromRect(m2::AnyRectD(m2::RectD(0, 0, 300, 200)));

  TEST(is_equal(m2::PointD(150, 100), screen.GtoP(m2::PointD(150, 100))), ());
  TEST(is_equal(m2::PointD(0, 0), screen.GtoP(m2::PointD(0, 200))), ());
  TEST(is_equal(m2::PointD(300, 0), screen.GtoP(m2::PointD(300, 200))), ());
  TEST(is_equal(m2::PointD(300, 200), screen.GtoP(m2::PointD(300, 0))), ());
  TEST(is_equal(m2::PointD(0, 200), screen.GtoP(m2::PointD(0, 0))), ());
}

UNIT_TEST(ScreenBase_X0Y0)
{
  ScreenBase screen;
  screen.OnSize(10, 10, 300, 200);
  screen.SetFromRect(m2::AnyRectD(m2::RectD(0, 0, 300, 200)));

  TEST(is_equal(m2::PointD(10, 210), screen.GtoP(m2::PointD(0, 0))), ());
}

UNIT_TEST(ScreenBase_ChoosingMaxScale)
{
  ScreenBase screen;
  screen.OnSize(10, 10, 300, 200);
  screen.SetFromRect(m2::AnyRectD(m2::RectD(0, 0, 200, 400)));

  TEST(is_equal(screen.GtoP(m2::PointD(100, 200)), m2::PointD(160, 110)), ());
  TEST(is_equal(screen.GtoP(m2::PointD(0, 0)), m2::PointD(110, 210)), ());
  TEST(is_equal(screen.GtoP(m2::PointD(200, 0)), m2::PointD(210, 210)), ());
  TEST(is_equal(screen.GtoP(m2::PointD(0, 400)), m2::PointD(110, 10)), ());
  TEST(is_equal(screen.GtoP(m2::PointD(200, 400)), m2::PointD(210, 10)), ());

  TEST(is_equal(screen.GtoP(m2::PointD(-200, 0)), m2::PointD(10, 210)), ());
}

UNIT_TEST(ScreenBase_CalcTransform)
{
  double s = 2;
  double a = sqrt(3.) / 2.0;
  double dx = 1;
  double dy = 2;
  double s1, a1, dx1, dy1;
  math::Matrix<double, 3, 3> m =
      ScreenBase::CalcTransform(m2::PointD(0, 1), m2::PointD(1, 1), m2::PointD(s * sin(a) + dx, s * cos(a) + dy),
                                m2::PointD(s * cos(a) + s * sin(a) + dx, -s * sin(a) + s * cos(a) + dy),
                                true /* allow rotate */, true /* allow scale*/);

  ScreenBase::ExtractGtoPParams(m, a1, s1, dx1, dy1);

  TEST(fabs(s - s1) < 0.00001, (s, s1));
  TEST(fabs(a - a1) < 0.00001, (a, a1));
  TEST(fabs(dx - dx1) < 0.00001, (dx, dx1));
  TEST(fabs(dy - dy1) < 0.00001, (dy, dy1));
}

UNIT_TEST(ScreenBase_Rotate)
{
  ScreenBase s;
  s.OnSize(0, 0, 100, 200);
  s.SetFromRect(m2::AnyRectD(m2::RectD(0, 0, 100, 200)));
  s.Rotate(math::pi / 4);

  TEST_EQUAL(s.PixelRect(), m2::RectD(0, 0, 100, 200), ());
}

UNIT_TEST(ScreenBase_CombineTransforms)
{
  ScreenBase s;
  s.OnSize(0, 0, 640, 480);
  s.SetFromRect(m2::AnyRectD(m2::RectD(50, 25, 55, 30)));
  s.SetAngle(1.0);

  m2::PointD g1(40, 50);
  m2::PointD g2(60, 70);

  m2::PointD p1 = s.GtoP(g1);
  m2::PointD p2 = s.GtoP(g2);

  m2::PointD const org = s.GtoP(m2::PointD(0, 0));
  double const angle = s.GetAngle();
  double const scale = s.GetScale();
  double const fixedScale = 666.666;

  ScreenBase sCopy(s, m2::PointD(0, 0), fixedScale, 0.0);

  {
    // GtoP matrix for scale only.
    math::Matrix<double, 3, 3> m = math::Shift(
        math::Scale(math::Identity<double, 3>(), 1.0 / fixedScale, -1.0 / fixedScale), sCopy.PixelRect().Center());

    TEST(is_equal(sCopy.GtoP(g1), g1 * m), ());
    TEST(is_equal(sCopy.GtoP(g2), g2 * m), ());
  }

  // GtoP matrix to make full final transformation.
  math::Matrix<double, 3, 3> m = math::Shift(
      math::Scale(math::Rotate(math::Shift(math::Identity<double, 3>(), -sCopy.PixelRect().Center()), angle),
                  fixedScale / scale, fixedScale / scale),
      org);

  m2::PointD pp1 = sCopy.GtoP(g1) * m;
  m2::PointD pp2 = sCopy.GtoP(g2) * m;

  TEST(is_equal(p1, pp1), (p1, pp1));
  TEST(is_equal(p2, pp2), (p2, pp2));
}

UNIT_TEST(ScreenBase_LowViewHasSky)
{
  // Up to about 47 degrees the map fills the viewport, lower views look over its end.
  for (double const scale : {1.0e-6, kStreetScale, kTownScale})
  {
    double previous = 0.0;
    for (double degrees = 1.0; degrees <= 76.0; degrees += 1.0)
    {
      auto screen = MakePhoneScreen(scale);
      screen.SetManualTilt(math::DegToRad(degrees));
      double const sky = screen.GetSkyHeight();
      // Not in the automatic views, which are of 55 degrees at most.
      if (degrees <= 56.0)
        TEST_EQUAL(sky, 0.0, (degrees));
      if (degrees >= 60.0)
        TEST_GREATER(sky, 0.0, (degrees));
      // It comes gradually, and the middle of the viewport, around which the map is turned, stays on the map.
      TEST_GREATER_OR_EQUAL(sky, previous, (degrees));
      TEST_LESS(sky - previous, 0.08 * 2340.0, (degrees));
      TEST_LESS(sky, 0.48 * 2340.0, (degrees));
      previous = sky;

      // The plane, which is for what is near, is never more than 4 viewports wide and high.
      TEST_LESS_OR_EQUAL(screen.PixelRect().SizeX(), 4.0 * 1080.0 + 1e-6, (degrees));
      TEST_LESS_OR_EQUAL(screen.PixelRect().SizeY(), 4.0 * 2340.0 + 1e-6, (degrees));

      // The map is seen up to the upper side of the viewport or to where it is not drawn any farther, which is
      // where the sky begins. Its lower side is the nearest.
      auto const ground = screen.GetVisibleGround();
      TEST_ALMOST_EQUAL_ABS(screen.GetDepth(ground[0]), 1.0, 1e-6, (degrees));
      TEST_ALMOST_EQUAL_ABS(screen.GetDepth(ground[1]), 1.0, 1e-6, (degrees));
      TEST_ALMOST_EQUAL_ABS(screen.GetDepth(ground[2]), screen.GetDepth(ground[3]), 1e-6, (degrees));
      double const farDepth = screen.GetDepth(ground[2]);
      if (sky > 0.0)
      {
        // With a margin for the soft edge of the sky.
        TEST_GREATER_OR_EQUAL(farDepth, ScreenBase::kFarDepth, (degrees));
        TEST_LESS(farDepth, 1.8 * ScreenBase::kFarDepth, (degrees));
        m2::PointD const end = screen.P3dtoP(m2::PointD(540.0, sky));
        TEST_LESS(screen.GetDepth(screen.PtoG(end)), ScreenBase::kFarDepth, (degrees));
        TEST_GREATER(screen.GetDepth(screen.PtoG(end)), 0.5 * ScreenBase::kFarDepth, (degrees));
      }
      else
      {
        TEST_LESS_OR_EQUAL(farDepth, ScreenBase::kFarDepth * (1.0 + 1e-6), (degrees));
        TEST(screen.PtoP3d(screen.GtoP(ground[2])).EqualDxDy(m2::PointD(1080.0, 0.0), 0.05), (degrees));
        TEST(screen.PtoP3d(screen.GtoP(ground[3])).EqualDxDy(m2::PointD(0.0, 0.0), 0.05), (degrees));
      }
      TEST(screen.PtoP3d(screen.GtoP(ground[0])).EqualDxDy(m2::PointD(0.0, 2340.0), 0.05), (degrees));
      TEST(screen.PtoP3d(screen.GtoP(ground[1])).EqualDxDy(m2::PointD(1080.0, 2340.0), 0.05), (degrees));

      // What is placed in a rect of the viewport is placed under the sky.
      m2::RectD const whole(0.0, 0.0, 1080.0, 2340.0);
      m2::RectD const clipped = screen.ClipBySky(whole);
      TEST_EQUAL(clipped.maxY(), whole.maxY(), ());
      if (sky == 0.0)
        TEST_EQUAL(clipped, whole, ());
      else
        TEST_ALMOST_EQUAL_ABS(clipped.minY(), sky + ScreenBase::kSkyFade * 2340.0, 1e-6, ());
      TEST_EQUAL(screen.ClipBySky(m2::RectD(0.0, 2000.0, 1080.0, 2340.0)).minY(), 2000.0, ());
      m2::RectD const inSkyRect = screen.ClipBySky(m2::RectD(0.0, 0.0, 1080.0, 10.0));
      TEST(inSkyRect.IsValid() && inSkyRect.maxY() == 10.0, (degrees));
      TEST(!screen.ClipBySky(m2::RectD()).IsValid(), ());

      // A touch in the sky is a touch of the end of the map under it.
      m2::PointD const inSky = screen.P3dtoP(m2::PointD(540.0, 0.0));
      m2::PointD const atEnd = screen.P3dtoP(m2::PointD(540.0, sky + 0.005 * 2340.0));
      if (sky > 0.0)
        TEST(inSky.EqualDxDy(atEnd, 1e-6), (degrees, inSky, atEnd));
    }
  }
}
UNIT_TEST(ScreenBase_BuildingsScale)
{
  // Taller buildings: the scale of their heights grows, in the flat view and in the tilted one, and what stands
  // on a roof is seen higher on the screen.
  ScreenBase screen;
  screen.OnSize(0, 0, 1080, 1920);
  screen.SetFromRect(m2::AnyRectD(m2::RectD(0.0, 0.0, 0.01, 0.01)));
  double const flatScale = screen.GetZScale();
  screen.SetBuildingsScale(2.0);
  TEST_ALMOST_EQUAL_ABS(screen.GetZScale(), 2.0 * flatScale, 1e-12 * flatScale, ());
  TEST_EQUAL(screen.GetBuildingsScale(), 2.0, ());

  screen.SetBuildingsScale(1.0);
  screen.ApplyPerspective(math::pi4, math::pi4, math::pi / 3.0);
  double const scale = screen.GetZScale();
  m2::PointD const pt = screen.PixelRect().Center();
  double constexpr kHeight = 1e-5;
  m2::PointD const roof = screen.PtoP3d(pt, kHeight);
  m2::PointD const ground = screen.PtoP3d(pt, 0.0);
  screen.SetBuildingsScale(3.0);
  TEST_ALMOST_EQUAL_ABS(screen.GetZScale(), 3.0 * scale, 1e-12 * scale, ());
  m2::PointD const tallerRoof = screen.PtoP3d(pt, kHeight);
  TEST(screen.PtoP3d(pt, 0.0).EqualDxDy(ground, 1e-9), ());
  double const rise = roof.Length(ground);
  TEST_GREATER(rise, 0.0, ());
  TEST_GREATER(tallerRoof.Length(ground), 2.0 * rise, (rise));
  // To the same side.
  TEST_GREATER(m2::DotProduct(tallerRoof - ground, roof - ground), 0.0, ());
  // A copy keeps it.
  ScreenBase const copy = screen;
  TEST_EQUAL(copy.GetBuildingsScale(), 3.0, ());
}

UNIT_TEST(ScreenBase_ChaseTilt)
{
  // As low as the chase view only on a map as close as it brings it; farther it is the view for driving.
  TEST_ALMOST_EQUAL_ABS(ScreenBase::CalculateChaseTilt(1.0e-7), ScreenBase::GetChaseTilt(), 1e-12, ());
  TEST_ALMOST_EQUAL_ABS(ScreenBase::CalculateChaseTilt(1.0e-6), ScreenBase::GetChaseTilt(), 1e-12, ());
  for (double const scale : {2.5e-6, 1.0e-5, 1.0e-3})
    TEST_ALMOST_EQUAL_ABS(ScreenBase::CalculateChaseTilt(scale), ScreenBase::CalculateDrivingTiltLimit(scale), 1e-12,
                          (scale));
  double previous = ScreenBase::GetChaseTilt();
  for (double scale = 1.0e-6; scale <= 2.5e-6; scale *= 1.02)
  {
    double const tilt = ScreenBase::CalculateChaseTilt(scale);
    double const driving = ScreenBase::CalculateDrivingTiltLimit(scale);
    TEST_GREATER_OR_EQUAL(tilt, std::min(driving, ScreenBase::GetChaseTilt()) - 1e-12, (scale));
    TEST_LESS_OR_EQUAL(tilt, std::max(driving, ScreenBase::GetChaseTilt()) + 1e-12, (scale));
    TEST_LESS(std::fabs(previous - tilt), math::DegToRad(2.0), (scale));
    previous = tilt;
  }

  // No sky in the chase view: the ground fills the screen, and all of it is nearer than the end of the map.
  for (double const scale : {5.0e-8, 2.4e-7, 7.0e-7, 1.05e-6})
  {
    for (auto const & size : {m2::PointD(1080.0, 2340.0), m2::PointD(1920.0, 1080.0), m2::PointD(1920.0, 720.0)})
    {
      ScreenBase chase;
      chase.OnSize(0, 0, static_cast<int>(size.x), static_cast<int>(size.y));
      chase.SetFromParams(m2::PointD(-3.69, 39.5), 0.8 /* angle */, scale);
      chase.SetAutoTilt({.m_chase = 1.0});
      TEST_ALMOST_EQUAL_ABS(chase.GetRotationAngle(), ScreenBase::GetChaseTilt(), 1e-9, ());
      for (auto const & pt : chase.GetVisibleGround())
        TEST_LESS(chase.GetDepth(pt), ScreenBase::kFarDepth, (scale, size));
      TEST_EQUAL(chase.GetSkyHeight(), 0.0, (scale, size));
    }
  }

  ScreenBase screen;
  screen.OnSize(0, 0, 1080, 1920);
  screen.SetFromParams(m2::PointD(0.0, 0.0), 0.0 /* angle */, 1.0e-5);
  screen.SetAutoTilt({.m_chase = 1.0});
  TEST_ALMOST_EQUAL_ABS(screen.GetRotationAngle(), ScreenBase::CalculateDrivingTiltLimit(1.0e-5), 1e-9, ());
  screen.SetScale(2.0e-7);
  TEST_ALMOST_EQUAL_ABS(screen.GetRotationAngle(), ScreenBase::GetChaseTilt(), 1e-9, ());
}

UNIT_TEST(ScreenBase_ChaseLens)
{
  double const kOrdinaryFOV = math::DegToRad(60.0);
  double const kLongFOV = math::DegToRad(24.0);
  ScreenBase screen;
  screen.OnSize(0, 0, 1080, 2340);
  screen.SetFromParams(m2::PointD(-3.69, 39.5), 0.8 /* angle */, 2.0e-7);
  TEST_ALMOST_EQUAL_ABS(screen.GetAngleFOV(), kOrdinaryFOV, 1e-9, ());
  screen.SetAutoTilt({.m_driving = 1.0});
  TEST_ALMOST_EQUAL_ABS(screen.GetAngleFOV(), kOrdinaryFOV, 1e-9, ());
  // The chase view looks through a long lens, from far behind and low: under the horizon up to the top.
  screen.SetAutoTilt({.m_chase = 1.0});
  TEST_ALMOST_EQUAL_ABS(screen.GetAngleFOV(), kLongFOV, 1e-9, ());
  TEST_LESS(screen.GetRotationAngle() + 0.5 * screen.GetAngleFOV(), math::DegToRad(88.5), ());
  TEST_GREATER(screen.GetRotationAngle(), math::DegToRad(70.0), ());
  // The scale is the one of the map still: about as much of the ground along the lower side, not a zoom of its own.
  ScreenBase driving = screen;
  driving.SetAutoTilt({.m_driving = 1.0});
  m2::RectD const & r = screen.PixelRectIn3d();
  double const width = screen.PtoG(screen.P3dtoP(r.LeftBottom())).Length(screen.PtoG(screen.P3dtoP(r.RightBottom())));
  double const drivingWidth =
      driving.PtoG(driving.P3dtoP(r.LeftBottom())).Length(driving.PtoG(driving.P3dtoP(r.RightBottom())));
  TEST_LESS(width, 3.0 * drivingWidth, ());
  TEST_GREATER(width, drivingWidth / 3.0, ());
  // By hand too, as low as the hand tilts.
  screen.SetManualTilt(ScreenBase::GetMaxManualTilt());
  TEST_ALMOST_EQUAL_ABS(screen.GetAngleFOV(), kLongFOV, 1e-9, ());
  TEST_EQUAL(screen.GetSkyHeight(), 0.0, ());
  // Released, the hand's tilt leaves the chase view a part of its share: the lens stays, and the sky away.
  for (double const share : {0.25, 0.5, 0.9})
  {
    screen.SetAutoTilt({.m_driving = 1.0 - share, .m_chase = share});
    TEST_ALMOST_EQUAL_ABS(screen.GetAngleFOV(), kLongFOV, 1e-9, (share));
    TEST_EQUAL(screen.GetSkyHeight(), 0.0, (share));
  }
  screen.ResetManualTilt();
  TEST_ALMOST_EQUAL_ABS(screen.GetAngleFOV(), kLongFOV, 1e-9, ());
  TEST_EQUAL(screen.GetSkyHeight(), 0.0, ());
  screen.SetAutoTilt({.m_chase = 1.0});

  // On the way into the view and out of it, by the share and by the scale: no sky, and no jump of the lens.
  for (auto const & size : {m2::PointD(1080.0, 2340.0), m2::PointD(1920.0, 1080.0), m2::PointD(1920.0, 720.0)})
  {
    for (double const scale : {5.0e-8, 7.0e-7, 1.05e-6, 1.4e-6, 2.0e-6, 2.5e-6, 1.0e-5})
    {
      double previous = kOrdinaryFOV;
      for (int i = 0; i <= 20; ++i)
      {
        double const share = i / 20.0;
        ScreenBase s;
        s.OnSize(0, 0, static_cast<int>(size.x), static_cast<int>(size.y));
        s.SetFromParams(m2::PointD(-3.69, 39.5), 0.8 /* angle */, scale);
        s.SetAutoTilt({.m_driving = 1.0 - share, .m_chase = share});
        TEST_EQUAL(s.GetSkyHeight(), 0.0, (scale, share, size));
        TEST_LESS_OR_EQUAL(s.GetAngleFOV(), previous + 1e-12, (scale, share));
        TEST_LESS(previous - s.GetAngleFOV(), math::DegToRad(8.0), (scale, share));
        TEST_GREATER_OR_EQUAL(s.GetAngleFOV(), kLongFOV - 1e-12, (scale, share));
        if (scale >= 2.5e-6)
          TEST_ALMOST_EQUAL_ABS(s.GetAngleFOV(), kOrdinaryFOV, 1e-12, (scale, share));
        previous = s.GetAngleFOV();
      }
    }
  }
}

UNIT_TEST(ScreenBase_FarDepthOfCloseViews)
{
  // A view from close over the ground draws the map farther in its own distances, or it would end after a couple of
  // hundred metres; what is seen of the ground stays under the horizon, a little beyond the end of the map.
  for (double const scale : {5.0e-8, 2.4e-7, 4.5e-7, 7.0e-7, 1.5e-6, 5.0e-6, 1.0e-4})
  {
    ScreenBase screen;
    screen.OnSize(0, 0, 1920, 1080);
    screen.SetFromParams(m2::PointD(-3.69, 39.5), 0.8 /* angle */, scale);
    screen.SetAutoTilt({.m_driving = 1.0});
    screen.SetManualTilt(math::DegToRad(76.0));
    double const farDepth = screen.GetFarDepth();
    TEST_GREATER_OR_EQUAL(farDepth, ScreenBase::kFarDepth, (scale));
    TEST_LESS_OR_EQUAL(farDepth, ScreenBase::kMaxFarDepth, (scale));
    if (scale < 1.0e-6)
      TEST_GREATER(farDepth, 2.0 * ScreenBase::kFarDepth, (scale));
    if (scale >= 5.0e-6)
      TEST_EQUAL(farDepth, ScreenBase::kFarDepth, (scale));

    auto const ground = screen.GetVisibleGround();
    for (size_t i = 0; i < ground.size(); ++i)
    {
      double const depth = screen.GetDepth(ground[i]);
      TEST_GREATER(depth, 0.99, (scale, i));
      TEST_LESS(depth, 1.3 * farDepth, (scale, i));
    }
    // Up to some kilometres, not to the end of the world.
    if (scale <= 5.0e-6)
      TEST_LESS(ground[0].Length(ground[3]), 1.0, (scale));
  }

  // Zooming in small steps: the depth stays the one of the projection, and the seen ground under the horizon.
  ScreenBase screen;
  screen.OnSize(0, 0, 1920, 1080);
  screen.SetFromParams(m2::PointD(-3.69, 39.5), 0.8 /* angle */, 9.0e-7);
  screen.SetAutoTilt({.m_driving = 1.0});
  screen.SetManualTilt(math::DegToRad(76.0));
  for (double scale = 9.0e-7; scale > 2.0e-7; scale *= 0.9995)
  {
    screen.SetScale(scale);
    auto const ground = screen.GetVisibleGround();
    double const depth = screen.GetDepth(ground[3]);
    TEST_GREATER(depth, 0.99 * screen.GetFarDepth(), (scale));
    TEST_LESS(depth, 1.3 * screen.GetFarDepth(), (scale));
  }
}

UNIT_TEST(ScreenBase_ChaseHeights)
{
  // In the chase view the heights are 1.5 times the real ones against the ground, 4.05 times those of the other
  // tilted views.
  ScreenBase screen;
  screen.OnSize(0, 0, 1080, 1920);
  screen.SetFromParams(m2::PointD(0.0, 0.0), 0.0 /* angle */, 2.0e-7);
  screen.SetAutoTilt({.m_driving = 1.0});
  double const driving = screen.GetZScale();
  screen.SetAutoTilt({.m_chase = 1.0});
  TEST_ALMOST_EQUAL_ABS(screen.GetZScale() / driving, 4.05, 1e-9, ());
  // A hand tilt and its release, which leaves the chase view a part of its share, do not change them.
  screen.SetManualTilt(math::DegToRad(40.0));
  TEST_ALMOST_EQUAL_ABS(screen.GetZScale() / driving, 4.05, 1e-9, ());
  screen.SetAutoTilt({.m_driving = 0.5, .m_chase = 0.4});
  screen.ResetManualTilt();
  TEST_ALMOST_EQUAL_ABS(screen.GetZScale() / driving, 4.05, 1e-9, ());
  // They come without a step when the view starts.
  screen.SetAutoTilt({.m_driving = 0.99, .m_chase = 0.01});
  TEST_LESS(screen.GetZScale() / driving, 1.1, ());
  // Not on a farther map, where the view is the one for driving.
  screen.SetAutoTilt({.m_chase = 1.0});
  screen.SetScale(1.0e-5);
  double const far = screen.GetZScale();
  screen.SetAutoTilt({.m_driving = 1.0});
  TEST_ALMOST_EQUAL_ABS(screen.GetZScale(), far, 1e-12 * far, ());
}

UNIT_TEST(ScreenBase_FarDepthBackToTheOrdinary)
{
  // Zooming out of a close view in small steps ends exactly at the depth of the ordinary views.
  ScreenBase screen;
  screen.OnSize(0, 0, 1920, 1080);
  screen.SetFromParams(m2::PointD(-3.69, 39.5), 0.0 /* angle */, 1.0e-6);
  screen.SetAutoTilt({.m_driving = 1.0});
  TEST_GREATER(screen.GetFarDepth(), ScreenBase::kFarDepth, ());
  for (double scale = 1.0e-6; scale < 4.0e-6; scale *= 1.0002)
    screen.SetScale(scale);
  TEST_EQUAL(screen.GetFarDepth(), ScreenBase::kFarDepth, ());
}
}  // namespace screen_test
