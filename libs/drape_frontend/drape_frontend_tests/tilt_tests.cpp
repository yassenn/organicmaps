#include "testing/testing.hpp"

#include "drape_frontend/animation_system.hpp"
#include "drape_frontend/drape_frontend_tests/visual_params_fixture.hpp"
#include "drape_frontend/navigator.hpp"
#include "drape_frontend/screen_operations.hpp"
#include "drape_frontend/tile_utils.hpp"
#include "drape_frontend/user_event_stream.hpp"

#include "geometry/any_rect2d.hpp"
#include "geometry/screenbase.hpp"

#include "base/math.hpp"

#include <algorithm>
#include <cmath>
#include <initializer_list>
#include <optional>
#include <utility>
#include <vector>

namespace tilt_tests
{
using df::AutoTilt;
using df::ManualTiltEvent;
using df::TouchEvent;
using df::test_support::VisualParamsFixture;

uint32_t constexpr kWidth = 1080;
uint32_t constexpr kHeight = 2340;
double constexpr kStreetScale = 1.0e-5;
double constexpr kTownScale = 5.0e-5;
double constexpr kDistrictScale = 2.0e-4;
double constexpr kRegionScale = 1.0e-3;
m2::PointD const kCenter(-3.7, 45.0);
m2::PointD const kScreenCenter(kWidth / 2.0, kHeight / 2.0);

m2::PointD GeoAt(ScreenBase const & screen, m2::PointD const & px)
{
  return screen.PtoG(screen.P3dtoP(px));
}

m2::PointD PixelOf(ScreenBase const & screen, m2::PointD const & geo)
{
  return screen.PtoP3d(screen.GtoP(geo));
}

class Map : public df::UserEventStream::Listener
{
public:
  explicit Map(double scale = kTownScale)
  {
    ClearAnimations();
    m_stream.SetListener(this);
    m_stream.AddEvent(make_unique_dp<df::ResizeEvent>(kWidth, kHeight));
    m_stream.AddEvent(make_unique_dp<df::SetVisibleViewportEvent>(m2::RectD(0, 0, kWidth, kHeight)));
    SetScale(scale);
  }

  ~Map() override { ClearAnimations(); }

  void SetScale(double scale)
  {
    m2::RectD const rect(kCenter - m2::PointD(kWidth, kHeight) * (0.5 * scale),
                         kCenter + m2::PointD(kWidth, kHeight) * (0.5 * scale));
    m_stream.AddEvent(make_unique_dp<df::SetAnyRectEvent>(m2::AnyRectD(rect), false /* isAnim */,
                                                          true /* fitInViewport */, false /* useVisibleViewport */));
    Process();
    TEST_ALMOST_EQUAL_ABS(Screen().GetScale() / scale, 1.0, 1e-6, ());
  }

  void Process()
  {
    bool modelViewChanged, viewportChanged, activeFrame;
    m_stream.ProcessEvents(modelViewChanged, viewportChanged, activeFrame);
  }

  template <class Event, class... Args>
  void Send(Args &&... args)
  {
    m_stream.AddEvent(make_unique_dp<Event>(std::forward<Args>(args)...));
    Process();
  }

  void Touch(TouchEvent::ETouchType type, std::initializer_list<m2::PointD> points)
  {
    TouchEvent e;
    e.SetTouchType(type);
    int64_t id = 0;
    for (auto const & pt : points)
    {
      df::Touch t;
      t.m_location = m2::PointF(pt);
      t.m_id = id++;
      if (t.m_id == 0)
        e.SetFirstTouch(t);
      else
        e.SetSecondTouch(t);
    }
    e.SetFirstMaskedPointer(0);
    m_stream.AddEvent(make_unique_dp<TouchEvent>(e));
    Process();
  }

  void Down(std::initializer_list<m2::PointD> points)
  {
    Touch(TouchEvent::TOUCH_DOWN, points);
    if (points.size() == 2)
    {
      m_f1 = *points.begin();
      m_f2 = *(points.begin() + 1);
    }
  }

  /// Moves both fingers in steps.
  void Move(m2::PointD const & way1, m2::PointD const & way2, int steps = 20)
  {
    for (int i = 0; i < steps; ++i)
    {
      m_f1 += way1 / steps;
      m_f2 += way2 / steps;
      Touch(TouchEvent::TOUCH_MOVE, {m_f1, m_f2});
    }
  }

  void Up() { Touch(TouchEvent::TOUCH_UP, {m_f1, m_f2}); }

  void Swipe(double dy)
  {
    Down({{400, 1200}, {700, 1230}});
    Move({0, dy}, {0, dy});
    Up();
  }

  /// Without waiting for its end, see Frame().
  void SetAutoTilt(df::AutoTilt tilt) { Send<df::SetAutoPerspectiveEvent>(tilt); }
  void FinishAutoTilt(df::AutoTilt tilt)
  {
    SetAutoTilt(tilt);
    FinishAnimations();
  }

  void Frame()
  {
    double constexpr kFrameSec = 1.0 / 30.0;
    Advance(kFrameSec);
    m_stream.AdvanceAutoTilt(kFrameSec);
    Process();
  }

  bool IsAutoTiltChanging() const { return m_stream.IsAutoTiltChanging(); }

  ScreenBase const & Screen() const { return m_stream.GetCurrentScreen(); }
  double Degrees() const { return math::RadToDeg(Screen().GetRotationAngle()); }
  bool InAction() const { return m_stream.IsInUserAction(); }

  static void Advance(double seconds) { df::AnimationSystem::Instance().Advance(seconds); }

  void FinishAnimations()
  {
    for (int i = 0; i < 100; ++i)
    {
      Process();
      Advance(0.05);
      m_stream.AdvanceAutoTilt(0.05);
    }
    Process();
  }

  // UserEventStream::Listener.
  void OnTap(m2::PointD const &, bool) override {}
  void OnForceTap(m2::PointD const &) override {}
  void OnDoubleTap(m2::PointD const &) override {}
  void OnTwoFingersTap() override { ++m_taps; }
  bool OnSingleTouchFiltrate(m2::PointD const &, TouchEvent::ETouchType type) override
  {
    return m_filter && type == TouchEvent::TOUCH_DOWN;
  }
  void OnDragStarted() override { ++m_drags; }
  void OnDragEnded(m2::PointD const &) override {}
  void OnScaleStarted() override { ++m_scales; }
  void OnRotated() override { ++m_rotations; }
  void OnScrolled(m2::PointD const &) override {}
  void CorrectScalePoint(m2::PointD & pt) const override
  {
    if (m_followed)
      pt = *m_followed;
  }
  void CorrectGlobalScalePoint(m2::PointD &) const override {}
  void CorrectScalePoint(m2::PointD &, m2::PointD &) const override {}
  void OnScaleEnded() override {}
  void OnAnimatedScaleEnded() override {}
  void OnTiltStarted() override { ++m_tilts; }
  void OnTiltEnded() override { ++m_tiltEnds; }
  void OnTouchMapAction(TouchEvent::ETouchType, bool) override {}
  bool OnNewVisibleViewport(m2::RectD const &, m2::RectD const &, bool, m2::PointD &) override { return false; }

  int m_taps = 0;
  int m_drags = 0;
  int m_scales = 0;
  int m_rotations = 0;
  int m_tilts = 0;
  int m_tiltEnds = 0;
  bool m_filter = false;
  std::optional<m2::PointD> m_followed;

private:
  static void ClearAnimations()
  {
    auto & system = df::AnimationSystem::Instance();
    system.FinishObjectAnimations(df::Animation::Object::MapPlane, false /* rewind */, true /* finishAll */);
    // Takes the saved results of the finished ones.
    ScreenBase screen;
    system.GetScreen(ScreenBase(), screen);
  }

  df::UserEventStream m_stream;
  m2::PointD m_f1, m_f2;
};

UNIT_CLASS_TEST(VisualParamsFixture, Tilt_UpAndDown)
{
  Map map;
  map.Down({{400, 1200}, {700, 1230}});
  map.Move({0, -300}, {0, -300});
  TEST(map.InAction(), ());
  double const tilt = map.Degrees();
  // 300 pixels less the recognition.
  TEST_GREATER(tilt, 12.0, ());
  TEST_LESS(tilt, 300.0 / (0.45 * kHeight) * 54.45, ());

  // More of the same way gives more of the tilt.
  map.Move({0, -100}, {0, -100});
  TEST_ALMOST_EQUAL_ABS(map.Degrees() - tilt, 100.0 / (0.45 * kHeight) * 54.45, 0.01, ());

  map.Move({0, 100}, {0, 100});
  TEST_ALMOST_EQUAL_ABS(map.Degrees(), tilt, 0.01, ());
  map.Up();
  TEST(!map.InAction(), ());
  TEST_ALMOST_EQUAL_ABS(map.Degrees(), tilt, 0.01, ());

  map.Swipe(700);
  TEST_EQUAL(map.Degrees(), 0.0, ());
  TEST(!map.Screen().HasManualTilt(), ());

  TEST_EQUAL(map.m_tilts, 2, ());
  TEST_EQUAL(map.m_tiltEnds, 2, ());
  TEST_EQUAL(map.m_scales + map.m_drags + map.m_taps, 0, ());
}

UNIT_CLASS_TEST(VisualParamsFixture, Tilt_LimitHasNoDeadZone)
{
  Map map;
  map.Down({{400, 2000}, {700, 2000}});
  map.Move({0, -1800}, {0, -1800});
  TEST_ALMOST_EQUAL_ABS(map.Degrees(), 40.0, 1e-6, ());
  map.Move({0, 50}, {0, 50});
  TEST_LESS(map.Degrees(), 38.0, ());
}

UNIT_CLASS_TEST(VisualParamsFixture, Tilt_SmallBecomesFlat)
{
  Map map;
  map.Down({{400, 1200}, {700, 1200}});
  map.Move({0, -50}, {0, -50});
  TEST_GREATER(map.Degrees(), 0.0, ());
  TEST_LESS(map.Degrees(), 3.0, ());
  map.Up();
  TEST_EQUAL(map.Degrees(), 0.0, ());
}

UNIT_CLASS_TEST(VisualParamsFixture, Tilt_SecondFingerIsLate)
{
  Map map;
  map.Down({{400, 1200}, {700, 1200}});
  map.Move({0, -12}, {0, -4}, 1);
  TEST_EQUAL(map.m_tilts + map.m_scales, 0, ());
  map.Move({0, -40}, {0, -44});
  TEST_EQUAL(map.m_tilts, 1, ());
  TEST_EQUAL(map.m_scales, 0, ());
  map.Up();

  // The second one does not move at all in the beginning.
  map.Down({{400, 1200}, {700, 1200}});
  for (int i = 0; i < 3; ++i)
    map.Move({0, -3}, {0, 0}, 1);
  TEST_EQUAL(map.m_tilts, 1, ());
  map.Move({0, -200}, {0, -200});
  TEST_EQUAL(map.m_tilts, 2, ());
  TEST_EQUAL(map.m_scales, 0, ());
}

UNIT_CLASS_TEST(VisualParamsFixture, Tilt_NotForOtherGestures)
{
  struct Gesture
  {
    char const * m_name;
    m2::PointD m_start1, m_start2, m_way1, m_way2;
  };
  Gesture const gestures[] = {
      {"spread", {400, 1200}, {700, 1200}, {-200, 0}, {200, 0}},
      {"pinch", {300, 1200}, {800, 1200}, {150, 0}, {-150, 0}},
      {"spread and up", {400, 1200}, {700, 1200}, {-200, -200}, {200, -200}},
      {"rotate", {400, 1200}, {700, 1200}, {0, -150}, {0, 150}},
      {"sideways", {400, 1200}, {700, 1200}, {200, 20}, {200, 20}},
      {"diagonal", {400, 1200}, {700, 1200}, {200, -200}, {200, -200}},
      {"the first rests", {400, 1200}, {700, 1200}, {0, 0}, {0, -200}},
      {"the second rests", {400, 1200}, {700, 1200}, {0, 200}, {0, 0}},
      {"one above the other", {500, 1000}, {520, 1300}, {0, -200}, {0, -200}},
  };
  for (auto const & g : gestures)
  {
    Map map;
    map.Down({g.m_start1, g.m_start2});
    map.Move(g.m_way1, g.m_way2);
    TEST_EQUAL(map.m_scales, 1, (g.m_name));
    TEST_EQUAL(map.m_tilts, 0, (g.m_name));
    TEST_EQUAL(map.Degrees(), 0.0, (g.m_name));
    map.Up();
    TEST_EQUAL(map.m_taps, 0, (g.m_name));
  }
}

UNIT_CLASS_TEST(VisualParamsFixture, Tilt_ScaleBeginsAtOnce)
{
  // As before: when one finger passes the threshold, 10 pixels here.
  Map map;
  map.Down({{400, 1200}, {700, 1200}});
  map.Move({0, 0}, {0, -9}, 1);
  TEST_EQUAL(map.m_scales, 0, ());
  map.Move({0, 0}, {0, -2}, 1);
  TEST_EQUAL(map.m_scales, 1, ());
}

UNIT_CLASS_TEST(VisualParamsFixture, Tilt_GestureKeepsItsType)
{
  Map map;
  map.Down({{400, 1200}, {700, 1200}});
  map.Move({0, -200}, {0, -200});
  double const scale = map.Screen().GetScale();
  map.Move({-150, 0}, {150, 0});
  TEST_EQUAL(map.m_scales, 0, ());
  TEST_EQUAL(map.Screen().GetScale(), scale, ());
  map.Up();

  map.Down({{400, 1200}, {700, 1200}});
  map.Move({-100, 0}, {100, 0});
  double const tilt = map.Degrees();
  map.Move({0, -300}, {0, -300});
  TEST_EQUAL(map.m_tilts, 1, ());
  TEST_EQUAL(map.m_scales, 1, ());
  TEST_ALMOST_EQUAL_ABS(map.Degrees(), tilt, 1e-6, ());
  map.Up();
}

UNIT_CLASS_TEST(VisualParamsFixture, Tilt_InterruptedGestureGoesOn)
{
  Map map;
  map.Down({{400, 1500}, {700, 1500}});
  map.Move({0, -200}, {0, -200});
  double const tilt = map.Degrees();
  map.Send<df::SetCenterEvent>(kCenter, df::kDoNotChangeZoom, false /* isAnim */, false /* trackVisibleViewport */,
                               nullptr);
  TEST(!map.InAction(), ());
  map.Move({0, -100}, {0, -100});
  TEST_GREATER(map.Degrees(), tilt + 3.0, ());
  TEST_EQUAL(map.m_scales, 0, ());
}

UNIT_CLASS_TEST(VisualParamsFixture, Tilt_TwoFingersTap)
{
  Map map;
  map.Down({{400, 1200}, {700, 1200}});
  map.Move({0, -5}, {0, -5});
  map.Up();
  TEST_EQUAL(map.m_taps, 1, ());
  TEST_EQUAL(map.m_tilts + map.m_scales, 0, ());

  // Too much for a tap, not enough for a gesture.
  map.Down({{400, 1200}, {700, 1200}});
  map.Move({0, -12}, {0, -4}, 1);
  map.Up();
  TEST_EQUAL(map.m_taps, 1, ());

  map.Down({{400, 1200}, {700, 1200}});
  map.Up();
  TEST_EQUAL(map.m_taps, 2, ());
}

UNIT_CLASS_TEST(VisualParamsFixture, Tilt_AfterOneFingerDrag)
{
  Map map;
  map.Down({{400, 1200}});
  for (int i = 1; i <= 4; ++i)
    map.Touch(TouchEvent::TOUCH_MOVE, {{400.0, 1200.0 - 10 * i}});
  TEST_EQUAL(map.m_drags, 1, ());

  map.Down({{400, 1160}, {700, 1180}});
  m2::PointD const center = GeoAt(map.Screen(), kScreenCenter);
  map.Move({0, -300}, {0, -300});
  map.Up();
  TEST_EQUAL(map.m_tilts, 1, ());
  TEST_EQUAL(map.m_scales + map.m_taps, 0, ());
  TEST_GREATER(map.Degrees(), 12.0, ());
  TEST_LESS(PixelOf(map.Screen(), center).Length(kScreenCenter), 1.0, ());
}

UNIT_CLASS_TEST(VisualParamsFixture, Tilt_AfterFilter)
{
  Map map;
  map.m_filter = true;
  map.Down({{400, 1200}});
  map.Down({{400, 1200}, {700, 1180}});
  map.Move({0, -300}, {0, -300});
  map.Up();
  TEST_EQUAL(map.m_tilts, 1, ());
  TEST_EQUAL(map.m_scales + map.m_taps, 0, ());
}

UNIT_CLASS_TEST(VisualParamsFixture, Tilt_LastFingerDoesNotMoveMap)
{
  Map map;
  map.Down({{400, 1500}, {700, 1500}});
  map.Move({0, -300}, {0, -300});
  ScreenBase const before = map.Screen();
  map.Up();
  for (int i = 0; i < 5; ++i)
    map.Touch(TouchEvent::TOUCH_MOVE, {{400.0, 1200.0 - 50 * i}});
  map.Touch(TouchEvent::TOUCH_UP, {{400, 1000}});
  map.FinishAnimations();
  TEST(map.Screen() == before, ());
  TEST_EQUAL(map.m_drags, 0, ());

  // The next touch drags again.
  map.Down({{400, 1200}});
  for (int i = 1; i <= 4; ++i)
    map.Touch(TouchEvent::TOUCH_MOVE, {{400.0, 1200.0 - 20 * i}});
  TEST_EQUAL(map.m_drags, 1, ());
  TEST(map.Screen() != before, ());
}

UNIT_CLASS_TEST(VisualParamsFixture, Tilt_LostFingerAndCancel)
{
  for (bool const isCancel : {false, true})
  {
    Map map;
    map.Down({{400, 1500}, {700, 1500}});
    map.Move({0, -300}, {0, -300});
    ScreenBase const before = map.Screen();
    if (isCancel)
      map.Touch(TouchEvent::TOUCH_CANCEL, {{400, 1200}, {700, 1200}});
    else
      map.Touch(TouchEvent::TOUCH_MOVE, {{400, 1100}});
    TEST(!map.InAction(), (isCancel));
    TEST_EQUAL(map.m_tiltEnds, 1, (isCancel));
    map.FinishAnimations();
    TEST(map.Screen() == before, (isCancel));
  }
}

UNIT_CLASS_TEST(VisualParamsFixture, Tilt_KeepsCenterOrPosition)
{
  for (bool const isFollowing : {false, true})
  {
    Map map(kStreetScale);
    m2::PointD const anchor = isFollowing ? m2::PointD(540, 2000) : kScreenCenter;
    if (isFollowing)
      map.m_followed = anchor;
    m2::PointD const geo = GeoAt(map.Screen(), anchor);

    map.Down({{400, 1500}, {700, 1500}});
    for (int i = 0; i < 10; ++i)
    {
      map.Move({0, -120}, {0, -120});
      TEST_LESS(PixelOf(map.Screen(), geo).Length(anchor), 1.0, (isFollowing, i));
    }
    for (int i = 0; i < 10; ++i)
    {
      map.Move({0, 120}, {0, 120});
      TEST_LESS(PixelOf(map.Screen(), geo).Length(anchor), 1.0, (isFollowing, i));
    }
    map.Up();
    TEST_EQUAL(map.Degrees(), 0.0, ());
    TEST_LESS(PixelOf(map.Screen(), geo).Length(anchor), 1.0, (isFollowing));
  }
}

UNIT_CLASS_TEST(VisualParamsFixture, Tilt_DuringFollowAnimation)
{
  Map map(kStreetScale);
  m2::PointD const pixel(540, 2000);
  map.m_followed = pixel;
  m2::PointD position = GeoAt(map.Screen(), pixel);
  position += m2::PointD(200 * kStreetScale, 100 * kStreetScale);
  map.Send<df::FollowAndRotateEvent>(position, pixel, 0.5 /* azimuth */, df::kDoNotChangeZoom, true /* isAnim */,
                                     nullptr, nullptr);

  // The animation goes on under the tilt, comes to its end in the middle of it and leaves the position in its place.
  map.Down({{400, 1500}, {700, 1500}});
  double previous = PixelOf(map.Screen(), position).Length(pixel);
  for (int i = 0; i < 60; ++i)
  {
    map.Move({0, -8}, {0, -8}, 1);
    double const distance = PixelOf(map.Screen(), position).Length(pixel);
    TEST_LESS(distance, previous + 1.0, (i));
    previous = distance;
    Map::Advance(1.0 / 30.0);
  }
  map.Up();
  map.FinishAnimations();
  TEST_GREATER(map.Degrees(), 15.0, ());
  TEST_LESS(PixelOf(map.Screen(), position).Length(pixel), 1.0, ());
}

UNIT_CLASS_TEST(VisualParamsFixture, Tilt_KeptByAnimationsAndResize)
{
  Map map;
  map.Swipe(-500);
  double const tilt = map.Degrees();
  TEST_GREATER(tilt, 20.0, ());

  m2::PointD const target = kCenter + m2::PointD(0.02, 0.01);
  map.Send<df::SetCenterEvent>(target, df::kDoNotChangeZoom, true /* isAnim */, false, nullptr);
  map.FinishAnimations();
  TEST_ALMOST_EQUAL_ABS(map.Degrees(), tilt, 1e-6, ());
  TEST_LESS(PixelOf(map.Screen(), target).Length(kScreenCenter), 1.0, ());

  map.Send<df::ScaleEvent>(2.0, kScreenCenter, true /* isAnim */);
  map.FinishAnimations();
  TEST_ALMOST_EQUAL_ABS(map.Degrees(), tilt, 1e-6, ());

  map.Send<df::RotateEvent>(1.0, true /* isAnim */, nullptr);
  map.FinishAnimations();
  TEST_ALMOST_EQUAL_ABS(map.Degrees(), tilt, 1e-6, ());
  TEST_LESS(PixelOf(map.Screen(), target).Length(kScreenCenter), 2.0, ());

  map.Send<df::ResizeEvent>(kHeight, kWidth);
  TEST_ALMOST_EQUAL_ABS(map.Degrees(), tilt, 1e-6, ());
  TEST_LESS(PixelOf(map.Screen(), target).Length({kHeight / 2.0, kWidth / 2.0}), 2.0, ());
}

UNIT_CLASS_TEST(VisualParamsFixture, Tilt_ReducedByZoomOut)
{
  Map map;
  map.Swipe(-600);
  double const tilt = map.Degrees();
  map.SetScale(kDistrictScale);
  double const reduced = map.Degrees();
  TEST_LESS(reduced, tilt, ());
  TEST_GREATER(reduced, 0.0, ());
  // A way up at the limit does not forget the larger tilt.
  map.Swipe(-300);
  map.SetScale(kRegionScale);
  TEST_EQUAL(map.Degrees(), 0.0, ());

  // There is nothing to tilt here, the gesture moves the map.
  int const scales = map.m_scales;
  map.Swipe(-300);
  TEST_EQUAL(map.m_scales, scales + 1, ());

  map.SetScale(kTownScale);
  TEST_ALMOST_EQUAL_ABS(map.Degrees(), tilt, 1e-6, ());
}

UNIT_CLASS_TEST(VisualParamsFixture, Tilt_InNavigation)
{
  for (bool const isAutoPerspective : {false, true})
  {
    Map map(kStreetScale);
    map.FinishAutoTilt(isAutoPerspective ? AutoTilt::Overview : AutoTilt::Flat);
    double const automatic = map.Degrees();
    TEST_EQUAL(automatic > 0.0, isAutoPerspective, ());

    // It begins from the automatic angle.
    map.Down({{400, 1500}, {700, 1500}});
    map.Move({0, -14}, {0, -14});
    TEST_LESS(std::fabs(map.Degrees() - automatic), 1.0, ());
    map.Move({0, -250}, {0, -250});
    map.Up();
    double const tilt = map.Degrees();
    TEST_GREATER(tilt, automatic + 10.0, ());

    // The automatic zoom does not change it, neither does the setting.
    map.SetScale(0.7 * kStreetScale);
    TEST_ALMOST_EQUAL_ABS(map.Degrees(), tilt, 1e-6, ());
    map.FinishAutoTilt(isAutoPerspective ? AutoTilt::Flat : AutoTilt::Overview);
    map.FinishAutoTilt(isAutoPerspective ? AutoTilt::Overview : AutoTilt::Flat);
    TEST_ALMOST_EQUAL_ABS(map.Degrees(), tilt, 1e-6, ());

    // A flat map made by the user stays flat too.
    map.Swipe(900);
    TEST_EQUAL(map.Degrees(), 0.0, ());
    map.SetScale(0.5 * kStreetScale);
    TEST_EQUAL(map.Degrees(), 0.0, ());
    map.Swipe(-300);

    // The end of the navigation.
    double const last = map.Degrees();
    map.Send<ManualTiltEvent>(ManualTiltEvent::Action::Reset);
    TEST(!map.Screen().HasManualTilt(), ());
    TEST_ALMOST_EQUAL_ABS(map.Degrees(), last, 1e-6, ());
    map.FinishAnimations();
    TEST_ALMOST_EQUAL_ABS(
        map.Screen().GetRotationAngle(),
        isAutoPerspective ? ScreenBase::CalculateAutoPerspectiveAngle(map.Screen().GetScale()) : 0.0, 1e-6, ());
    map.FinishAutoTilt(AutoTilt::Flat);
    TEST_EQUAL(map.Degrees(), 0.0, ());
  }
}

UNIT_CLASS_TEST(VisualParamsFixture, Tilt_SuspendedForChoosingPosition)
{
  Map map;
  map.Swipe(-400);
  double const tilt = map.Degrees();
  m2::PointD const center = GeoAt(map.Screen(), kScreenCenter);

  map.Send<ManualTiltEvent>(ManualTiltEvent::Action::Suspend);
  TEST_EQUAL(map.Degrees(), 0.0, ());
  TEST_LESS(PixelOf(map.Screen(), center).Length(kScreenCenter), 1.0, ());
  int const scales = map.m_scales;
  map.Down({{400, 1500}, {700, 1500}});
  map.Move({0, -300}, {0, -300});
  map.Move({0, 300}, {0, 300});
  map.Up();
  TEST_EQUAL(map.Degrees(), 0.0, ());
  TEST_EQUAL(map.m_scales, scales + 1, ());

  m2::PointD const newCenter = GeoAt(map.Screen(), kScreenCenter);
  map.Send<ManualTiltEvent>(ManualTiltEvent::Action::Resume);
  TEST_ALMOST_EQUAL_ABS(map.Degrees(), tilt, 1e-6, ());
  TEST_LESS(PixelOf(map.Screen(), newCenter).Length(kScreenCenter), 2.0, ());

  // Nothing comes back after a reset.
  map.Send<ManualTiltEvent>(ManualTiltEvent::Action::Suspend);
  map.Send<ManualTiltEvent>(ManualTiltEvent::Action::Reset);
  map.Send<ManualTiltEvent>(ManualTiltEvent::Action::Resume);
  TEST_EQUAL(map.Degrees(), 0.0, ());
}

UNIT_CLASS_TEST(VisualParamsFixture, Tilt_ChangesDuringOtherGestures)
{
  enum class Change
  {
    Reset,
    Suspend,
    AutoPerspectiveOff,
    AutoPerspectiveOn
  };
  for (Change const change :
       {Change::Reset, Change::Suspend, Change::AutoPerspectiveOff, Change::AutoPerspectiveOn})
  {
    for (bool const isScale : {false, true})
    {
      auto const info = std::make_pair(static_cast<int>(change), isScale);
      Map map(kStreetScale);
      if (change == Change::AutoPerspectiveOff)
        map.FinishAutoTilt(AutoTilt::Overview);
      else if (change != Change::AutoPerspectiveOn)
        map.Swipe(-400);
      TEST_EQUAL(map.Degrees() > 0.0, change != Change::AutoPerspectiveOn, (info));

      double y = 1200.0;
      auto const move = [&]
      {
        for (int i = 0; i < 5; ++i)
        {
          y -= 20.0;
          if (isScale)
            map.Move({-10, 0}, {10, 0}, 1);
          else
            map.Touch(TouchEvent::TOUCH_MOVE, {{400.0, y}});
        }
      };
      if (isScale)
        map.Down({{400, 1200}, {700, 1200}});
      else
        map.Down({{400, y}});
      move();
      TEST_EQUAL(isScale ? map.m_scales : map.m_drags, 1, (info));

      switch (change)
      {
      case Change::Reset: map.Send<ManualTiltEvent>(ManualTiltEvent::Action::Reset); break;
      case Change::Suspend: map.Send<ManualTiltEvent>(ManualTiltEvent::Action::Suspend); break;
      case Change::AutoPerspectiveOff: map.SetAutoTilt(AutoTilt::Flat); break;
      case Change::AutoPerspectiveOn: map.SetAutoTilt(AutoTilt::Overview); break;
      }
      TEST(map.InAction(), (info));
      bool const isTilted = change == Change::AutoPerspectiveOn;
      // The automatic tilt waits for the end of the gesture.
      bool const isTiltedNow = change == Change::AutoPerspectiveOff || change == Change::Reset;
      TEST_EQUAL(map.Degrees() > 0.0, isTiltedNow, (info));

      // The gesture goes on and does not bring the old tilt back.
      m2::PointD const finger(400, y);
      m2::PointD const geo = GeoAt(map.Screen(), finger);
      move();
      map.Frame();
      TEST_EQUAL(map.Degrees() > 0.0, isTiltedNow, (info));
      if (!isScale)
        TEST_LESS(PixelOf(map.Screen(), geo).Length({400, y}), 1.0, (info));
      if (isScale)
        map.Up();
      else
        map.Touch(TouchEvent::TOUCH_UP, {{400, y}});
      map.FinishAnimations();
      TEST_EQUAL(map.Degrees() > 0.0, isTilted, (info));
    }
  }
}

UNIT_CLASS_TEST(VisualParamsFixture, Tilt_RectFitsInViewport)
{
  m2::RectD const visible(0, 200, kWidth, 1300);
  for (bool const useVisible : {false, true})
  {
    m2::RectD const viewport = useVisible ? visible : m2::RectD(0, 0, kWidth, kHeight);
    for (double const azimuth : {0.0, 0.7, 2.5})
    {
      for (auto const & size : {m2::PointD(0.02, 0.02), m2::PointD(0.05, 0.005), m2::PointD(0.005, 0.05)})
      {
        Map map;
        map.Send<df::SetVisibleViewportEvent>(visible);
        map.Swipe(-1000);
        map.Send<df::RotateEvent>(azimuth, false /* isAnim */, nullptr);
        TEST_ALMOST_EQUAL_ABS(map.Degrees(), 40.0, 1e-6, ());

        m2::RectD const rect(kCenter - size * 0.5, kCenter + size * 0.5);
        map.Send<df::SetRectEvent>(rect, true /* rotate */, df::kDoNotChangeZoom, false /* isAnim */, useVisible,
                                   nullptr);
        TEST_GREATER(map.Degrees(), 39.0, ());
        // The rect is turned together with the map.
        auto const turned = m2::AnyRectD(rect.Center(), ang::Angle<double>(map.Screen().GetAngle()),
                                         m2::RectD(size * -0.5, size * 0.5));
        m2::AnyRectD::Corners corners;
        turned.GetGlobalPoints(corners);
        for (auto const & corner : corners)
        {
          m2::PointD const px = PixelOf(map.Screen(), corner);
          TEST(m2::Inflate(viewport, 1.0, 1.0).IsPointInside(px), (useVisible, azimuth, size, px));
        }
      }
    }
  }
}

UNIT_CLASS_TEST(VisualParamsFixture, Tilt_NavigatorRedrawsOnlyChanges)
{
  df::Navigator navigator;
  navigator.OnSize(kWidth, kHeight);
  navigator.SetFromRect(m2::AnyRectD(m2::RectD(-3.7, 45.0, -3.65, 45.05)));

  double const tilt = math::DegToRad(20.0);
  TEST(navigator.SetManualTilt(tilt, kScreenCenter), ());
  ScreenBase const before = navigator.Screen();
  TEST(!navigator.SetManualTilt(tilt, kScreenCenter), ());
  TEST(navigator.Screen() == before, ());
  TEST(navigator.ResetManualTilt(kScreenCenter), ());
  TEST(!navigator.ResetManualTilt(kScreenCenter), ());
}

UNIT_CLASS_TEST(VisualParamsFixture, Tilt_AtTheEdgeOfTheWorld)
{
  df::Navigator navigator;
  navigator.OnSize(kWidth, kHeight);
  navigator.SetFromRect(m2::AnyRectD(m2::RectD(-0.05, 179.85, 0.05, 179.95)));
  navigator.SetManualTilt(ScreenBase::GetMaxManualTilt(), kScreenCenter);
  TEST(navigator.Screen().isPerspective(), ());
  TEST_LESS_OR_EQUAL(navigator.Screen().ClipRect().maxY(), df::GetWorldRect().maxY() + 1e-6, ());
}

UNIT_CLASS_TEST(VisualParamsFixture, AutoTilt_SmoothAndKeepsPosition)
{
  m2::PointD const pixel(540, 2000);
  for (bool const isAnimated : {false, true})
  {
    Map map(kTownScale);
    map.m_followed = pixel;
    m2::PointD position = GeoAt(map.Screen(), pixel);
    TEST_EQUAL(map.Degrees(), 0.0, ());

    // To and fro between all the looks, the last ones before the former one is reached.
    double previous = 0.0;
    int step = 0;
    for (auto const [tilt, frames] : {std::make_pair(AutoTilt::Driving, 30), {AutoTilt::Overview, 30},
                                      {AutoTilt::Driving, 10}, {AutoTilt::Flat, 5}, {AutoTilt::Driving, 30},
                                      {AutoTilt::Flat, 30}})
    {
      map.SetAutoTilt(tilt);
      TEST_ALMOST_EQUAL_ABS(map.Degrees(), previous, 1e-6, (step));
      for (int i = 0; i < frames; ++i)
      {
        if (isAnimated && i % 6 == 0)
        {
          position += m2::PointD(20 * kTownScale, 10 * kTownScale);
          map.Send<df::FollowAndRotateEvent>(position, pixel, 0.1 * i, df::kDoNotChangeZoom, true /* isAnim */, nullptr,
                                             nullptr);
        }
        map.Frame();
        TEST_LESS(std::fabs(map.Degrees() - previous), 3.5, (step, i));
        previous = map.Degrees();
        if (!isAnimated)
          TEST_LESS(PixelOf(map.Screen(), position).Length(pixel), 1.0, (step, i));
        else
          TEST_LESS(PixelOf(map.Screen(), position).Length(pixel), 60.0, (step, i));
      }
      if (frames == 30)
      {
        TEST(!map.IsAutoTiltChanging(), (step));
        TEST_ALMOST_EQUAL_ABS(map.Degrees(), tilt == AutoTilt::Driving ? 40.0 : 0.0, 1e-6, (step));
      }
      ++step;
    }
    map.FinishAnimations();
    TEST_LESS(PixelOf(map.Screen(), position).Length(pixel), 1.0, (isAnimated));
  }
}

UNIT_CLASS_TEST(VisualParamsFixture, AutoTilt_HandTiltWins)
{
  Map map(kTownScale);
  map.Swipe(-400);
  double const tilt = map.Degrees();
  map.FinishAutoTilt(AutoTilt::Driving);
  TEST_ALMOST_EQUAL_ABS(map.Degrees(), tilt, 1e-6, ());
  map.FinishAutoTilt(AutoTilt::Flat);
  TEST_ALMOST_EQUAL_ABS(map.Degrees(), tilt, 1e-6, ());

  // Flattened by hand it stays flat, until the end of the driving.
  map.FinishAutoTilt(AutoTilt::Driving);
  map.Swipe(900);
  map.FinishAnimations();
  TEST_EQUAL(map.Degrees(), 0.0, ());
  map.FinishAutoTilt(AutoTilt::Flat);
  TEST_EQUAL(map.Degrees(), 0.0, ());
  map.FinishAutoTilt(AutoTilt::Driving);
  TEST_ALMOST_EQUAL_ABS(map.Degrees(), 40.0, 1e-6, ());
}

UNIT_CLASS_TEST(VisualParamsFixture, AutoTilt_NoJumpAfterHandTilt)
{
  // In every frame a small step, and never away from the end.
  auto const checkWay = [](Map & map, double from, double to)
  {
    TEST_ALMOST_EQUAL_ABS(map.Degrees(), from, 1e-6, ());
    for (double prev = from; map.IsAutoTiltChanging(); prev = map.Degrees())
    {
      map.Frame();
      TEST_LESS(std::fabs(map.Degrees() - prev), 4.0, (from, to));
      TEST_LESS_OR_EQUAL(std::fabs(map.Degrees() - to), std::fabs(prev - to) + 1e-6, (from, to));
    }
    TEST_ALMOST_EQUAL_ABS(map.Degrees(), to, 1e-6, (from));
  };

  for (bool const isFlattened : {false, true})
  {
    for (auto const action : {ManualTiltEvent::Action::Reset, ManualTiltEvent::Action::Suspend})
    {
      // The end of the navigation, or choosing a position during it.
      Map map(kTownScale);
      map.FinishAutoTilt(AutoTilt::Driving);
      map.Swipe(isFlattened ? 900 : 200);
      map.FinishAnimations();
      TEST(map.Screen().HasManualTilt(), ());
      double const byHand = map.Degrees();
      TEST_EQUAL(byHand == 0.0, isFlattened, ());
      map.Send<ManualTiltEvent>(action);
      map.SetAutoTilt(AutoTilt::Flat);
      checkWay(map, byHand, 0.0);
    }
  }

  // The start of the navigation.
  Map map(kTownScale);
  map.Swipe(-300);
  double const byHand = map.Degrees();
  TEST_GREATER(byHand, 10.0, ());
  map.Send<ManualTiltEvent>(ManualTiltEvent::Action::Reset);
  map.SetAutoTilt(AutoTilt::Driving);
  checkWay(map, byHand, 40.0);
}

UNIT_CLASS_TEST(VisualParamsFixture, AutoTilt_ChosenPositionStaysInTheCenter)
{
  // A position is chosen during the navigation: the map flattens, then a panel covers a part of it.
  Map map(kTownScale);
  map.FinishAutoTilt(AutoTilt::Driving);
  m2::PointD const target = kCenter + m2::PointD(0.01, 0.01);
  map.Send<df::SetCenterEvent>(target, df::kDoNotChangeZoom, true /* isAnim */, true /* trackVisibleViewport */,
                               nullptr);
  map.SetAutoTilt(AutoTilt::Flat);
  map.Frame();
  m2::RectD const visible(0, 200, kWidth, 1300);
  map.Send<df::SetVisibleViewportEvent>(visible);
  map.FinishAnimations();
  TEST_EQUAL(map.Degrees(), 0.0, ());
  TEST_LESS(PixelOf(map.Screen(), target).Length(visible.Center()), 1.0, ());
}

UNIT_CLASS_TEST(VisualParamsFixture, AutoTilt_WaitsForAnimationToPlace)
{
  Map map(kTownScale);
  map.FinishAutoTilt(AutoTilt::Driving);
  m2::PointD const target = kCenter + m2::PointD(0.02, 0.01);
  map.Send<df::SetCenterEvent>(target, df::kDoNotChangeZoom, true /* isAnim */, false, nullptr);
  map.SetAutoTilt(AutoTilt::Flat);
  map.FinishAnimations();
  TEST_EQUAL(map.Degrees(), 0.0, ());
  TEST_LESS(PixelOf(map.Screen(), target).Length(kScreenCenter), 1.0, ());
}

UNIT_CLASS_TEST(VisualParamsFixture, AutoTilt_TilesWithinLimit)
{
  auto const countTiles = [](ScreenBase const & screen)
  {
    size_t count = 0;
    df::CalcTilesCoverage(screen.ClipRect(), df::GetDrawTileScale(screen), [&count](int, int) { ++count; });
    return count;
  };
  // As before: the most that the automatic perspective needed at any scale, and a tilt by hand at the same one.
  for (double const azimuth : {0.0, 0.4, math::pi4, 1.2})
  {
    ScreenBase screen;
    screen.OnSize(0, 0, kWidth, kHeight);
    size_t most = 0;
    screen.SetAutoTilt({.m_close = 1.0});
    for (double scale = 1.0e-6; scale < 1.0e-4; scale *= 1.03)
    {
      screen.SetFromParams(kCenter, azimuth, scale);
      most = std::max(most, countTiles(screen));
    }
    for (double scale = 1.0e-6; scale < 1.0e-3; scale *= 1.03)
    {
      screen.SetFromParams(kCenter, azimuth, scale);
      screen.SetAutoTilt({.m_driving = 1.0});
      size_t const driving = countTiles(screen);
      screen.SetManualTilt(ScreenBase::GetMaxManualTilt());
      TEST_LESS_OR_EQUAL(driving, countTiles(screen), (azimuth, scale));
      screen.ResetManualTilt();
      TEST_LESS_OR_EQUAL(driving, most, (azimuth, scale));
    }
  }
}
}  // namespace tilt_tests
