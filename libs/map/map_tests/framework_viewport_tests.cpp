#include "testing/testing.hpp"

#include "map/framework.hpp"

#include "geometry/any_rect2d.hpp"
#include "geometry/mercator.hpp"

#include "base/math.hpp"

namespace framework_viewport_tests
{
namespace
{
class TestFramework final : public Framework
{
public:
  TestFramework() : Framework({}, false /* loadMaps */) {}

  void SetViewport(ScreenBase const & screen, m2::RectD const & visibleViewport)
  {
    m_currentModelView = screen;
    m_visibleViewport = visibleViewport;
  }
};
}  // namespace

UNIT_TEST(Framework_GetViewportCenter)
{
  m2::RectD const pixelRect(0.0, 0.0, 1000.0, 1000.0);
  m2::RectD const visibleViewport(0.0, 0.0, 1000.0, 700.0);
  m2::PointD const target(185.0, 5.0);
  double constexpr kEps = 1e-7;

  TestFramework framework;
  for (bool const perspective : {false, true})
  {
    ScreenBase screen;
    screen.SetFromRects(m2::AnyRectD(m2::RectD(170.0, -10.0, 190.0, 10.0)), pixelRect);
    if (perspective)
      screen.ApplyPerspective(math::pi4, math::pi4, math::pi / 3.0);
    screen.MatchGandP3d(target, visibleViewport.Center());

    framework.SetViewport(screen, visibleViewport);
    auto const actual = framework.GetViewportCenter();
    TEST_ALMOST_EQUAL_ABS(actual.x, mercator::WrapX(target.x), kEps, (perspective));
    TEST_ALMOST_EQUAL_ABS(actual.y, target.y, kEps, (perspective));
  }
}

UNIT_TEST(Framework_GetVisibleGlobalRect)
{
  // A search sheet covers the lower half.
  m2::RectD const visibleViewport(0.0, 0.0, 1080.0, 1170.0);
  m2::PointD const target(-3.7, 45.0);
  double constexpr kScale = 1.0e-5;

  TestFramework framework;
  for (double const tilt : {0.0, 20.0, 40.0})
  {
    ScreenBase screen;
    screen.OnSize(0, 0, 1080, 2340);
    screen.SetFromParams(target, 0.0 /* angle */, kScale);
    screen.SetManualTilt(math::DegToRad(tilt));
    TEST_ALMOST_EQUAL_ABS(math::RadToDeg(screen.GetRotationAngle()), tilt, 1e-6, ());
    screen.MatchGandP3d(target, visibleViewport.Center());

    framework.SetViewport(screen, visibleViewport);
    auto const rect = framework.GetVisibleGlobalRect();
    TEST(rect.GlobalCenter().EqualDxDy(target, 1e-7), (tilt, rect.GlobalCenter()));
    TEST_ALMOST_EQUAL_ABS(rect.GetLocalRect().SizeX(), 1080.0 * kScale, 1e-7, (tilt));
    TEST_ALMOST_EQUAL_ABS(rect.GetLocalRect().SizeY(), 1170.0 * kScale, 1e-7, (tilt));
  }
}
}  // namespace framework_viewport_tests
