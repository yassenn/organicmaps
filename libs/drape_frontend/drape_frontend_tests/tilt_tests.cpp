#include "testing/testing.hpp"

#include "drape_frontend/animation_system.hpp"
#include "drape_frontend/detail_level.hpp"
#include "drape_frontend/drape_frontend_tests/visual_params_fixture.hpp"
#include "drape_frontend/my_position_controller.hpp"
#include "drape_frontend/navigator.hpp"
#include "drape_frontend/screen_operations.hpp"
#include "drape_frontend/tile_utils.hpp"
#include "drape_frontend/user_event_stream.hpp"

#include "geometry/any_rect2d.hpp"
#include "geometry/mercator.hpp"
#include "geometry/screenbase.hpp"

#include "base/logging.hpp"
#include "base/math.hpp"

#include <algorithm>
#include <cmath>
#include <initializer_list>
#include <optional>
#include <string>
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
double constexpr kCountryScale = 3.0e-2;
double constexpr kWorldScale = 6.0e-2;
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
  void Add(Args &&... args)
  {
    m_stream.AddEvent(make_unique_dp<Event>(std::forward<Args>(args)...));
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
      m_stream.AdvanceTwoFingers(1.0 / 60.0);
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

  void AdvanceTime(double seconds)
  {
    Advance(seconds);
    m_stream.AdvanceAutoTilt(seconds);
    m_stream.AdvanceTwoFingers(seconds);
  }

  void Frame(double seconds = 1.0 / 30.0)
  {
    AdvanceTime(seconds);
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
  double const limit = math::RadToDeg(ScreenBase::GetMaxManualTilt());
  TEST_ALMOST_EQUAL_ABS(map.Degrees(), limit, 1e-6, ());
  map.Move({0, 50}, {0, 50});
  TEST_LESS(map.Degrees(), limit - 2.0, ());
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
  // When one finger passes the threshold, 10 pixels here: a pinch and a rotation.
  for (auto const & [way1, way2] : {std::pair{m2::PointD(0, 0), m2::PointD(9, 0)}, {{-9, 0}, {9, 0}},
                                    {{0, 0}, {-9, 0}}, {{0, 9}, {0, -9}}, {{0, -9}, {0, 9}}})
  {
    Map map;
    map.Down({{400, 1200}, {700, 1200}});
    map.Move(way1, way2, 1);
    TEST_EQUAL(map.m_scales, 0, (way1, way2));
    map.Move(way1 * 0.2, way2 * 0.2, 1);
    TEST_EQUAL(map.m_scales, 1, (way1, way2));
  }

  // A rotation around a finger at rest may be a tilt with a late finger, but not for longer than 8 frames.
  Map map;
  map.Down({{400, 1200}, {700, 1200}});
  map.Move({0, 0}, {0, -11}, 1);
  TEST_EQUAL(map.m_scales, 0, ());
  map.Move({0, 0}, {0, -9}, 9);
  TEST_EQUAL(map.m_scales, 1, ());
  TEST_EQUAL(map.m_tilts, 0, ());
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
  map.SetScale(kCountryScale);
  double const reduced = map.Degrees();
  TEST_LESS(reduced, tilt, ());
  TEST_GREATER(reduced, 0.0, ());
  // A way up at the limit does not forget the larger tilt.
  map.Swipe(-300);
  map.SetScale(kWorldScale);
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
        TEST_GREATER(map.Degrees(), 40.0, ());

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
          // Under the sky of the lower views.
          TEST(m2::Inflate(map.Screen().ClipBySky(viewport), 1.0, 1.0).IsPointInside(px),
               (useVisible, azimuth, size, px, map.Degrees(), map.Screen().GetSkyHeight()));
        }
      }
    }
  }
}

UNIT_CLASS_TEST(VisualParamsFixture, Tilt_LowViewKeepsPlacesUnderTheSky)
{
  // The lower part of the screen is covered, as by a place page.
  m2::RectD const visible(0, 0, kWidth, 1300);
  Map map;
  map.Send<df::SetVisibleViewportEvent>(visible);
  map.Swipe(-3000);
  TEST_ALMOST_EQUAL_ABS(map.Screen().GetRotationAngle(), ScreenBase::GetMaxManualTilt(), 1e-6, ());
  double const sky = map.Screen().GetSkyHeight();
  // The middle of the visible part is in the sky.
  TEST_GREATER(sky, visible.Center().y, ());
  TEST_LESS(sky, visible.maxY(), ());

  m2::PointD const place = kCenter + m2::PointD(0.003, 0.002);
  map.Send<df::SetCenterEvent>(place, df::kDoNotChangeZoom, false /* isAnim */, true /* trackVisibleViewport */,
                               nullptr);
  m2::PointD const px = PixelOf(map.Screen(), place);
  TEST_GREATER(px.y, sky + ScreenBase::kSkyFade * kHeight - 1.0, (px, sky));
  TEST_LESS(px.y, visible.maxY(), (px));
  TEST_ALMOST_EQUAL_ABS(px.x, visible.Center().x, 1.0, ());
  // It is under the finger there.
  TEST(GeoAt(map.Screen(), px).EqualDxDy(place, 1e-7), ());

  // A rect is fit under the sky too, also when the scale of the fit changes how low the view is.
  for (double const scale : {kStreetScale, 4.0e-3, 2.0e-2})
  {
    for (double const side : {0.004, 2.0, 5.0, 9.0})
    {
      Map far(scale);
      far.Send<df::SetVisibleViewportEvent>(visible);
      far.Swipe(-3000);
      m2::PointD const size(side, side);
      m2::RectD const rect(kCenter - size * 0.5, kCenter + size * 0.5);
      far.Send<df::SetRectEvent>(rect, true /* rotate */, df::kDoNotChangeZoom, false /* isAnim */,
                                 true /* useVisibleViewport */, nullptr);
      m2::RectD const under = far.Screen().ClipBySky(visible);
      for (auto const & corner : {rect.LeftTop(), rect.RightTop(), rect.LeftBottom(), rect.RightBottom()})
      {
        m2::PointD const cornerPx = PixelOf(far.Screen(), corner);
        TEST(m2::Inflate(under, 1.0, 1.0).IsPointInside(cornerPx),
             (scale, side, cornerPx, under, far.Degrees(), far.Screen().GetScale()));
      }
    }
  }

  // A panel over the lower half leaves only sky: the rect is still in what is visible, at its lower side.
  {
    m2::RectD const upperHalf(0, 0, kWidth, 1000);
    Map covered;
    covered.Send<df::SetVisibleViewportEvent>(upperHalf);
    covered.Swipe(-3000);
    double const underSky = covered.Screen().GetSkyHeight() + ScreenBase::kSkyFade * kHeight;
    TEST_GREATER(underSky, upperHalf.maxY() - 0.1 * kHeight, ());
    m2::PointD const size(0.004, 0.004);
    m2::RectD const rect(kCenter - size * 0.5, kCenter + size * 0.5);
    covered.Send<df::SetRectEvent>(rect, true /* rotate */, df::kDoNotChangeZoom, false /* isAnim */,
                                   true /* useVisibleViewport */, nullptr);
    for (auto const & corner : {rect.LeftTop(), rect.RightTop(), rect.LeftBottom(), rect.RightBottom()})
    {
      m2::PointD const cornerPx = PixelOf(covered.Screen(), corner);
      // The nearer side is a little larger in so low a view.
      TEST(m2::Inflate(upperHalf, 4.0, 4.0).IsPointInside(cornerPx), (cornerPx));
      TEST_GREATER(cornerPx.y, upperHalf.maxY() - 0.1 * kHeight - 1.0, (cornerPx));
    }
  }

  // The tilt is taken away and given back: the place stays where it is seen.
  map.Send<ManualTiltEvent>(ManualTiltEvent::Action::Suspend);
  map.FinishAnimations();
  TEST_EQUAL(map.Degrees(), 0.0, ());
  TEST_LESS(PixelOf(map.Screen(), place).Length(px), 1.0, ());
  map.Send<ManualTiltEvent>(ManualTiltEvent::Action::Resume);
  map.FinishAnimations();
  TEST_ALMOST_EQUAL_ABS(map.Screen().GetRotationAngle(), ScreenBase::GetMaxManualTilt(), 1e-6, ());
  // Back where it was.
  TEST_LESS(PixelOf(map.Screen(), place).Length(px), 1.0, ());

  // The tilt back keeps the map in its place.
  m2::PointD const anchorGeo = GeoAt(map.Screen(), kScreenCenter);
  map.Swipe(3000);
  TEST_EQUAL(map.Degrees(), 0.0, ());
  TEST_LESS(PixelOf(map.Screen(), anchorGeo).Length(kScreenCenter), 1.0, ());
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
    for (double scale = 1.0e-6; scale < kWorldScale; scale *= 1.03)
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

/// A phone with a dense screen: the fingers go 30 pixels before a gesture is recognized.
class PhoneFixture
{
public:
  PhoneFixture() { df::VisualParams::Init(3.0 /* visualScale */, 1024 /* tileSize */); }
};

/// The way of two real fingers: they are not level, not equally fast, not parallel and never still.
struct Hand
{
  char const * m_name;
  m2::PointD m_between;       // From the first finger to the second one.
  double m_direction;         // Of the way up, degrees off the vertical.
  double m_ratio = 1.0;       // The way of the second finger to that of the first one.
  double m_late = 0.0;        // Seconds from the start of the first finger to that of the second one.
  double m_spread = 0.0;      // Degrees between the ways.
  double m_arc = 0.0;         // Degrees of the turn of the way until its end.
  bool m_isDragFirst = false; // One finger drags the map before the other comes.
};

m2::PointD Turned(double way, double degrees)
{
  double const a = math::DegToRad(degrees);
  return {way * std::sin(a), -way * std::cos(a)};
}

/// @return true if it was a tilt.
template <class AnyMap>
bool Swipe(AnyMap & map, Hand const & hand, double way = 700.0, double duration = 0.35)
{
  double constexpr kFrame = 1.0 / 60.0;
  m2::PointD start1 = m2::PointD(540, 1500) - hand.m_between * 0.5;
  m2::PointD const start2 = m2::PointD(540, 1500) + hand.m_between * 0.5;
  int const tilts = map.m_tilts;
  int const scales = map.m_scales;

  map.Down({start1});
  if (hand.m_isDragFirst)
  {
    for (int i = 0; i < 4; ++i)
    {
      start1.y -= 15.0;
      map.Touch(TouchEvent::TOUCH_MOVE, {start1});
      map.Frame(1.0 / 60.0);
    }
  }
  map.Down({start1, start2});

  m2::PointD last1 = start1, last2 = start2;
  int frame = 0;
  for (double t = kFrame; t < duration + hand.m_late + kFrame; t += kFrame, ++frame)
  {
    auto const eased = [&](double time)
    {
      double const x = math::Clamp(time / duration, 0.0, 1.0);
      return x * x * (3.0 - 2.0 * x);
    };
    m2::PointD const jitter(1.5 * std::sin(frame * 2.1), 1.5 * std::cos(frame * 1.7));
    double const k1 = eased(t);
    double const k2 = eased(t - hand.m_late);
    last1 = start1 + Turned(way * k1, hand.m_direction - 0.5 * hand.m_spread + hand.m_arc * k1) + jitter;
    last2 = start2 + Turned(way * hand.m_ratio * k2, hand.m_direction + 0.5 * hand.m_spread + hand.m_arc * k2) - jitter;
    map.Touch(TouchEvent::TOUCH_MOVE, {last1, last2});
    map.Frame(1.0 / 60.0);
  }
  map.Touch(TouchEvent::TOUCH_UP, {last1, last2});
  map.Touch(TouchEvent::TOUCH_UP, {last1});
  map.Frame(1.0 / 60.0);
  TEST_EQUAL(map.m_tilts - tilts + map.m_scales - scales, 1, (hand.m_name));
  return map.m_tilts > tilts;
}

Hand const kTiltHands[] = {
    {"level, straight", {300, 0}, 0},
    {"index and middle finger", {220, -100}, 12, 0.9},
    {"left hand", {220, 100}, -15, 0.85},
    {"close fingers", {160, -60}, 5, 0.9},
    {"thumbs of both hands", {650, 40}, 0, 0.8, 0.03, 10},
    {"thumb and index finger", {200, -330}, 10, 0.8},
    {"the second is slower", {260, -60}, 10, 0.6},
    {"the first is slower", {260, -60}, 10, 1.6},
    {"the second is late", {260, -60}, 5, 1.0, 0.06},
    {"the second is later", {260, -60}, 5, 1.0, 0.08},
    {"the first drags before", {260, -60}, 5, 0.9, 0.0, 0.0, 0.0, true},
    {"slanting way", {260, -60}, 28, 0.9},
    {"more slanting way", {260, -60}, 38, 0.9},
    {"arc of the wrist", {260, -80}, 0, 0.85, 0.0, 0.0, 35},
    {"not parallel", {260, -60}, 5, 0.9, 0.0, 20},
};

UNIT_CLASS_TEST(PhoneFixture, Tilt_RealFingers)
{
  std::vector<std::string> failed;
  for (auto const & hand : kTiltHands)
  {
    for (double const way : {250.0, 500.0, 900.0})
    {
      for (double const duration : {0.12, 0.35, 0.9})
      {
        Map map(kStreetScale);
        bool const isTilt = Swipe(map, hand, way, duration);
        LOG(LINFO, (hand.m_name, "way", way, "in", duration, "s:", isTilt ? "tilt" : "scale", map.Degrees()));
        if (!isTilt || map.Degrees() < 3.0)
          failed.push_back(hand.m_name + std::string(", ") + std::to_string(static_cast<int>(way)) + " px in " +
                           std::to_string(static_cast<int>(duration * 1000)) + " ms");
      }
    }
  }
  TEST(failed.empty(), (failed.size(), failed));
}

UNIT_CLASS_TEST(PhoneFixture, Tilt_RealFingersNotForOtherGestures)
{
  // The ways of the fingers, with a line between them of any slope.
  struct Gesture
  {
    char const * m_name;
    double m_direction1, m_direction2;  // Degrees, relative to the line between the fingers if it is a pinch or a turn.
    double m_ratio;
    bool m_isRelative;
  };
  Gesture const gestures[] = {
      {"spread", 180, 0, 1.0, true},
      {"spread, uneven", 180, 0, 0.4, true},
      {"spread, the second rests", 180, 0, 0.0, true},
      {"spread, not straight", 160, -25, 0.8, true},
      {"pinch", 0, 180, 1.0, true},
      {"pinch, uneven", 0, 180, 0.4, true},
      {"pinch, the second rests", 0, 180, 0.0, true},
      {"turn", 90, -90, 1.0, true},
      {"turn back", -90, 90, 1.0, true},
      {"turn, uneven", 90, -90, 0.4, true},
      {"turn around the second", 90, -90, 0.0, true},
      {"turn and spread", 135, -45, 0.8, true},
      {"to the right", 0, 0, 1.0, false},
      {"to the left", 180, 175, 0.8, false},
      {"to the right and up", 40, 40, 0.9, false},
      {"to the left and down", 220, 215, 0.9, false},
  };
  for (auto const & g : gestures)
  {
    for (double slope = -80.0; slope <= 80.0; slope += 10.0)
    {
      for (double const way : {150.0, 400.0})
      {
        for (double const duration : {0.15, 0.35, 0.9})
        {
          auto const at = [](double degrees, double length)
          {
            double const a = math::DegToRad(degrees);
            return m2::PointD(length * std::cos(a), -length * std::sin(a));
          };
          Map map(kStreetScale);
          double const base = g.m_isRelative ? slope : 0.0;
          m2::PointD const start1 = m2::PointD(540, 1200) - at(slope, 250);
          m2::PointD const start2 = m2::PointD(540, 1200) + at(slope, 250);
          map.Down({start1});
          map.Down({start1, start2});
          for (int i = 1; i <= duration * 60.0; ++i)
          {
            double const k = i / (duration * 60.0);
            m2::PointD const jitter(1.5 * std::sin(i * 2.1), 1.5 * std::cos(i * 1.7));
            map.Touch(TouchEvent::TOUCH_MOVE, {start1 + at(base + g.m_direction1, way * k) + jitter,
                                               start2 + at(base + g.m_direction2, way * g.m_ratio * k) - jitter});
            map.Frame(1.0 / 60.0);
          }
          TEST_EQUAL(map.m_tilts, 0, (g.m_name, "slope", slope, "way", way, "in", duration));
          TEST_EQUAL(map.m_scales, 1, (g.m_name, "slope", slope, "way", way, "in", duration));
        }
      }
    }
  }
}

UNIT_CLASS_TEST(PhoneFixture, Tilt_ZoomsOfFreeMap)
{
  // Width of the map on the screen, km near Barcelona.
  double const metersPerUnit = 111320.0 * std::cos(math::DegToRad(41.4));
  for (double const width : {0.3, 1.0, 3.0, 8.0, 15.0, 30.0, 50.0, 70.0, 150.0, 300.0, 1000.0})
  {
    Map map(width * 1000.0 / metersPerUnit / kWidth);
    bool const isTilt = Swipe(map, kTiltHands[0], 1400.0);
    LOG(LINFO, (width, "km:", isTilt ? "tilt" : "scale", map.Degrees()));
    TEST(isTilt, (width));
    TEST_GREATER(map.Degrees(), 40.0 - 1e-6, (width));
  }
}

UNIT_CLASS_TEST(PhoneFixture, Tilt_TilesOfWideZooms)
{
  // Everywhere no more tiles than the same tilt needs from a street to a town.
  auto const maxTiles = [](double from, double to, bool isManual, double coarserDepth = 2.0)
  {
    size_t most = 0;
    for (double scale = from; scale < to; scale *= 1.07)
    {
      for (double const lat : {41.4, 41.9, 55.3, 63.0})
      {
        for (int i = 0; i < 48; ++i)
        {
          ScreenBase screen;
          screen.OnSize(0, 0, kWidth, kHeight);
          m2::PointD const center(2.2, mercator::LatToY(lat));
          screen.SetFromParams(center, i * math::pi / 24.0, scale);
          if (isManual)
            screen.SetManualTilt(ScreenBase::GetMaxManualTilt());
          else
            screen.SetAutoTilt({.m_close = 1.0});
          screen.MatchGandP3d(center, kScreenCenter);
          df::TTilesCollection tiles;
          df::CalcTilesCoverageByDistance(screen, df::GetDrawTileScale(screen), tiles, coarserDepth);
          most = std::max(most, tiles.size());
        }
      }
    }
    return most;
  };
  size_t const automatic = maxTiles(0.3e-5, 0.8e-4, false);
  size_t const town = maxTiles(1.0e-5, 0.8e-4, true);
  size_t const wide = maxTiles(0.8e-4, kWorldScale, true);
  LOG(LINFO, ("Tiles: automatic", automatic, "streets to town", town, "town to world", wide));
  for (auto const level : {df::DetailLevel::Medium, df::DetailLevel::Low})
  {
    double const depth = df::GetDetailParams(level).m_coarserTilesDepth;
    size_t const fewer = maxTiles(1.0e-5, 0.8e-4, true, depth);
    LOG(LINFO, ("Tiles with the detail", level, ": automatic", maxTiles(0.3e-5, 0.8e-4, false, depth),
                "streets to town", fewer));
    TEST_LESS(fewer, town, (level));
  }
  // The lowest view takes more tiles than the 64 of the 40 degrees it was limited to, and the latitude adds some.
  TEST_LESS_OR_EQUAL(town, 110, ());
  TEST_LESS_OR_EQUAL(wide, town + town / 8, ());
}

void TestFarTiles(double coarserDepth)
{
  // From the closest zoom levels, which have the tiles of level 17, to a view of a continent.
  for (double const scale : {0.4e-6, 0.3e-5, 1.0e-5, 4.0e-5, 3.0e-4, 2.5e-3, 6.0e-3, 1.0e-2})
  {
    for (double const degrees : {10.0, 30.0, 45.0, 54.0, 65.0, 76.0})
    {
      for (double const azimuth : {0.0, 0.5, 2.0, 4.1})
      {
        ScreenBase screen;
        screen.OnSize(0, 0, kWidth, kHeight);
        m2::PointD const center(2.2, mercator::LatToY(41.4));
        screen.SetFromParams(center, azimuth, scale);
        screen.SetManualTilt(math::DegToRad(degrees));
        screen.MatchGandP3d(center, kScreenCenter);
        int const zoom = df::GetDrawTileScale(screen);
        df::TTilesCollection tiles;
        df::CalcTilesCoverageByDistance(screen, zoom, tiles, coarserDepth);

        TEST_LESS(tiles.size(), 130, (scale, degrees, azimuth));

        // No tile covers a part of another one.
        std::vector<m2::RectD> rects;
        for (auto const & tile : tiles)
        {
          TEST_LESS_OR_EQUAL(tile.m_zoomLevel, zoom, ());
          // One coarser level for every doubling of the depth of the view but the first, see ScreenBase::GetFarDepth().
          int const levels =
              std::max(df::kMaxCoarserLevels, static_cast<int>(std::ceil(std::log2(screen.GetFarDepth()))) - 1);
          TEST_GREATER_OR_EQUAL(tile.m_zoomLevel, std::min(zoom, 17) - levels, ());
          TEST(tile.m_zoomLevel == zoom || tile.m_zoomLevel < std::min(zoom, 17), (tile.m_zoomLevel, zoom));
          rects.push_back(tile.GetGlobalRect());
        }
        for (size_t i = 0; i < rects.size(); ++i)
        {
          for (size_t j = i + 1; j < rects.size(); ++j)
          {
            m2::RectD common = rects[i];
            bool const isOverlap = common.Intersect(rects[j]) && common.SizeX() > 1e-9 && common.SizeY() > 1e-9;
            TEST(!isOverlap, (scale, degrees, azimuth, rects[i], rects[j]));
          }
        }

        // Every pixel of the map has its tile, whose features are at most of the size they have in a tile of the
        // zoom level at the lower side of the viewport, or a little larger with fewer tiles, and not many times
        // smaller.
        double const sky = screen.GetSkyHeight();
        for (double y = sky + 0.012 * kHeight; y <= kHeight; y += kHeight / 97.0)
        {
          for (double x = 0.0; x <= kWidth; x += kWidth / 23.0)
          {
            m2::PointD const pt = screen.PtoG(screen.P3dtoP(m2::PointD(x, y)));
            // A wide view looks over the pole, where nothing is.
            if (pt.y >= mercator::Bounds::kMaxY || pt.y <= mercator::Bounds::kMinY)
              continue;
            int found = 0;
            for (auto const & tile : tiles)
            {
              if (!tile.GetGlobalRect().IsPointInside(pt))
                continue;
              ++found;
              double const size = std::exp2(std::min(zoom, 17) - std::min<int>(tile.m_zoomLevel, 17)) /
                                  screen.GetDepth(pt);
              TEST_LESS_OR_EQUAL(size, 2.0 / coarserDepth + 1e-6, (coarserDepth, scale, degrees, azimuth, x, y));
              // Where there are no tiles coarse enough, the features are as small as the distance makes them. So
              // are they in the large tiles of level 17 that the closer zoom levels are drawn with.
              if (tile.m_zoomLevel > 3 && zoom <= 17)
                TEST_GREATER(size, 0.12, (scale, degrees, azimuth, x, y, screen.GetDepth(pt), tile.m_zoomLevel, zoom));
            }
            TEST_GREATER_OR_EQUAL(found, 1, (scale, degrees, azimuth, x, y));
          }
        }
      }
    }
  }
}

UNIT_CLASS_TEST(PhoneFixture, Tilt_FarTilesAreCoarserAndFillTheView)
{
  TestFarTiles(df::GetDetailParams(df::DetailLevel::High).m_coarserTilesDepth);
}

UNIT_CLASS_TEST(PhoneFixture, Tilt_FewerFarTilesFillTheView)
{
  TestFarTiles(df::GetDetailParams(df::DetailLevel::Medium).m_coarserTilesDepth);
  TestFarTiles(df::GetDetailParams(df::DetailLevel::Low).m_coarserTilesDepth);
}

UNIT_CLASS_TEST(PhoneFixture, Tilt_StaysInTheWorld)
{
  // The enlarged plane stays between the poles by itself, otherwise the map is moved while it is tilted.
  for (double const lat : {-55.0, 0.0, 41.4, 65.0})
  {
    for (double const azimuth : {0.0, 0.8, 1.6, 3.14, 4.0})
    {
      for (double scale = 1.0e-4; scale < kWorldScale; scale *= 1.1)
      {
        ScreenBase screen;
        screen.OnSize(0, 0, kWidth, kHeight);
        screen.SetFromParams(m2::PointD(2.2, mercator::LatToY(lat)), azimuth, scale);
        // The flat map itself reaches the pole.
        if (screen.ClipRect().maxY() > df::GetWorldRect().maxY() || screen.ClipRect().minY() < df::GetWorldRect().minY())
          continue;
        df::Navigator navigator;
        navigator.OnSize(kWidth, kHeight);
        navigator.SetFromScreen(screen);
        m2::PointD const center = navigator.Screen().GetViewportCenter();
        navigator.SetManualTilt(ScreenBase::GetMaxManualTilt(), kScreenCenter);
        TEST_LESS(PixelOf(navigator.Screen(), center).Length(kScreenCenter), 1.0, (lat, azimuth, scale));
      }
    }
  }
}

/// The map without a route, with the real controller of the position and fixes that come during the gestures.
class FreeMap
  : public Map
  , public df::MyPositionController::Listener
{
public:
  FreeMap(location::EMyPositionMode mode, double scale)
    : Map(scale)
    , m_controller(MakeParams(mode), nullptr)
  {
    m_controller.SetListener(ref_ptr<df::MyPositionController::Listener>(this));
    m_controller.OnUpdateScreen(Screen());
    Fix();
    Wait(3.0);
    SetScale(scale);
    Wait(1.0);
  }

  void Fix()
  {
    location::GpsInfo fix;
    fix.m_latitude = mercator::YToLat(kCenter.y) + 1.0e-4 * m_time;
    fix.m_longitude = kCenter.x;
    fix.m_horizontalAccuracy = 5;
    fix.m_timestamp = 1.0 + m_time;
    fix.m_speed = 11.0;
    fix.m_bearing = 10.0;
    m_controller.OnLocationUpdate(fix, m_controller.IsInRouting(), Screen());
  }

  /// In the order of FrontendRenderer::RenderFrame.
  void Frame(double seconds = 1.0 / 60.0)
  {
    auto const tilt = m_controller.GetAutoTilt();
    if (tilt != m_autoTilt)
    {
      m_autoTilt = tilt;
      SetAutoTilt(tilt);
    }
    Process();
    m_controller.SetTiltChanging(IsAutoTiltChanging());
    m_controller.OnUpdateScreen(Screen());
    m_controller.FollowPosition();
    AdvanceTime(seconds);
    if (++m_frames % 12 == 0)
      Fix();
    m_time += seconds;
  }

  void Wait(double seconds)
  {
    for (double t = 0.0; t < seconds; t += 1.0 / 60.0)
      Frame();
  }

  void StartNavigation(bool enableAutoZoom = false)
  {
    if (!m_controller.IsInRouting())
      Send<ManualTiltEvent>(ManualTiltEvent::Action::Reset);
    m_controller.ActivateRouting(17, enableAutoZoom, true /* isArrowGlued */);
    Wait(2.0);
  }

  void EndNavigation()
  {
    Send<ManualTiltEvent>(ManualTiltEvent::Action::Reset);
    m_controller.DeactivateRouting();
    Wait(2.0);
  }

  // UserEventStream::Listener, as FrontendRenderer does it.
  void OnDragStarted() override
  {
    Map::OnDragStarted();
    m_controller.DragStarted();
  }
  void OnDragEnded(m2::PointD const & distance) override { m_controller.DragEnded(distance); }
  void OnScaleStarted() override
  {
    Map::OnScaleStarted();
    m_controller.ScaleStarted();
  }
  void OnScaleChosen(double scale) override { m_controller.OnScaleChosen(scale); }
  void OnScaleEnded() override { m_controller.ScaleEnded(); }
  void OnAnimatedScaleEnded() override { m_controller.ResetBlockAutoZoomTimer(); }
  void OnRotated() override { m_controller.Rotated(); }
  void OnTiltStarted() override
  {
    Map::OnTiltStarted();
    m_controller.TiltStarted();
  }
  void OnTiltEnded() override
  {
    Map::OnTiltEnded();
    m_controller.TiltEnded();
  }
  void CorrectScalePoint(m2::PointD & pt) const override { m_controller.CorrectScalePoint(pt); }
  void CorrectScalePoint(m2::PointD & pt1, m2::PointD & pt2) const override
  {
    m_controller.CorrectScalePoint(pt1, pt2);
  }
  void CorrectGlobalScalePoint(m2::PointD & pt) const override { m_controller.CorrectGlobalScalePoint(pt); }

  // MyPositionController::Listener.
  void PositionChanged(m2::PointD const &, bool) override {}
  void ChangeModelView(m2::PointD const & center, int zoomLevel, df::TAnimationCreator const & creator) override
  {
    Add<df::SetCenterEvent>(center, zoomLevel, true, false, creator);
  }
  void ChangeModelView(double azimuth, df::TAnimationCreator const & creator) override
  {
    Add<df::RotateEvent>(azimuth, true, creator);
  }
  void ChangeModelView(m2::RectD const & rect, df::TAnimationCreator const & creator) override
  {
    Add<df::SetRectEvent>(rect, true, df::kDoNotChangeZoom, true, false, creator);
  }
  void ChangeModelView(m2::PointD const & userPos, double azimuth, m2::PointD const & pxZero, int zoomLevel,
                       df::Animation::TAction const & onFinish, df::TAnimationCreator const & creator) override
  {
    Add<df::FollowAndRotateEvent>(userPos, pxZero, azimuth, zoomLevel, true, onFinish, creator);
  }
  void ChangeModelView(double autoScale, m2::PointD const & userPos, double azimuth, m2::PointD const & pxZero,
                       df::TAnimationCreator const & creator) override
  {
    Add<df::FollowAndRotateEvent>(userPos, pxZero, azimuth, autoScale, creator);
  }

  df::MyPositionController::ChosenWidths m_saved;
  df::MyPositionController m_controller;

private:
  df::MyPositionController::Params MakeParams(location::EMyPositionMode mode)
  {
    df::MyPositionController::Params params(
        mode, 0.0 /* timeInBackground */, {}, false /* isRoutingActive */, false, {});
    params.m_chosenWidthsCallback = [this](df::MyPositionController::ChosenWidths const & w) { m_saved = w; };
    return params;
  }

  AutoTilt m_autoTilt = AutoTilt::Flat;
  double m_time = 0.0;
  int m_frames = 0;
};

UNIT_CLASS_TEST(PhoneFixture, Tilt_StatesOfFreeMap)
{
  enum class Before
  {
    Nothing,
    ChosenPosition,
    ChosenPositionTilted,
    Navigation,
    NavigationTilted,
    FlattenedNavigation,
    Dragged
  };
  std::vector<std::string> failed;
  for (auto const mode : {location::NotFollow, location::Follow, location::FollowAndRotate})
  {
    for (bool const isLook : {false, true})
    {
      for (auto const before :
           {Before::Nothing, Before::ChosenPosition, Before::ChosenPositionTilted, Before::Navigation,
            Before::NavigationTilted, Before::FlattenedNavigation, Before::Dragged})
      {
        FreeMap map(mode, kStreetScale);
        map.m_controller.EnablePerspectiveInRouting(true);
        map.m_controller.EnableTiltInFreeDrive(isLook);
        map.Wait(1.0);
        switch (before)
        {
        case Before::Nothing: break;
        case Before::ChosenPositionTilted: Swipe(map, kTiltHands[0]); [[fallthrough]];
        case Before::ChosenPosition:
          map.Send<ManualTiltEvent>(ManualTiltEvent::Action::Suspend);
          map.Wait(1.0);
          map.Send<ManualTiltEvent>(ManualTiltEvent::Action::Resume);
          map.Wait(1.0);
          break;
        case Before::Navigation:
        case Before::NavigationTilted:
        case Before::FlattenedNavigation:
          map.StartNavigation();
          if (before != Before::Navigation)
            Swipe(map, kTiltHands[0], before == Before::NavigationTilted ? 700.0 : -900.0);
          map.Wait(1.0);
          map.EndNavigation();
          break;
        case Before::Dragged:
          map.Down({{500, 1200}});
          for (int i = 1; i < 20; ++i)
          {
            map.Touch(TouchEvent::TOUCH_MOVE, {{500.0, 1200.0 - 40 * i}});
            map.Frame();
          }
          map.Touch(TouchEvent::TOUCH_UP, {{500, 440}});
          map.Wait(1.0);
          break;
        }

        // To the flat map, then up.
        auto const current = map.m_controller.GetCurrentMode();
        double const start = map.Degrees();
        // Long enough from the lowest view too.
        if (start > 0.0)
          Swipe(map, kTiltHands[0], -1800.0);
        map.Wait(0.5);
        double const flat = map.Degrees();
        bool const isTilt = Swipe(map, kTiltHands[0], 600.0);
        double const atEnd = map.Degrees();
        map.Wait(3.0);
        double const later = map.Degrees();
        LOG(LINFO, ("mode", current, "3D look", isLook, "before", static_cast<int>(before), ":", start, "->", flat,
                    "->", isTilt ? "tilt" : "scale", atEnd, "later", later));
        if (!isTilt || flat != 0.0 || atEnd < 15.0 || std::fabs(later - atEnd) > 0.01)
          failed.push_back(DebugPrint(current) + (isLook ? ", 3D look, " : ", ") +
                           std::to_string(static_cast<int>(before)));
      }
    }
  }
  TEST(failed.empty(), (failed));
}

// The buttons and the fingers while a route is followed: the map stays at the scale they brought it to.
UNIT_CLASS_TEST(PhoneFixture, ChosenZoom_StaysWhileDriving)
{
  for (bool const isChaseView : {false, true})
  {
    FreeMap map(location::FollowAndRotate, kStreetScale);
    map.m_controller.EnablePerspectiveInRouting(true);
    map.m_controller.SetThirdPersonView(isChaseView, 12.0);
    map.StartNavigation(true /* enableAutoZoom */);
    map.Wait(12.0);
    double const automatic = map.Screen().GetScale();
    if (isChaseView)
      TEST_ALMOST_EQUAL_ABS(automatic / map.m_controller.GetChaseScale(), 1.0, 0.01, ());

    // Presses of the button, also while the map is still on its way after the last one. It never goes back meanwhile.
    double expected = automatic;
    for (double const seconds : {1.75, 0.3, 0.45, 1.75})
    {
      map.Add<df::ScaleEvent>(0.7, kScreenCenter, true /* isAnim */);
      expected /= 0.7;
      double last = map.Screen().GetScale();
      for (double t = 0.0; t < seconds; t += 1.0 / 60.0)
      {
        map.Frame();
        TEST_GREATER(map.Screen().GetScale(), 0.999 * last, (isChaseView, seconds, t));
        last = map.Screen().GetScale();
      }
    }
    map.Wait(20.0);
    TEST_ALMOST_EQUAL_ABS(map.Screen().GetScale() / expected, 1.0, 0.02, (isChaseView));

    // A pinch.
    map.Down({{400, 1200}, {700, 1200}});
    for (int i = 0; i < 60; ++i)
    {
      map.Move({-3, 0}, {3, 0}, 1);
      map.Frame();
    }
    double const pinched = map.Screen().GetScale();
    TEST_LESS(pinched, 0.9 * expected, ());
    map.Up();
    map.Wait(20.0);
    TEST_EQUAL(map.m_controller.GetCurrentMode(), location::FollowAndRotate, ());
    TEST_ALMOST_EQUAL_ABS(map.Screen().GetScale() / pinched, 1.0, 0.02, (isChaseView));

    // A look at the whole route and back.
    map.m_controller.NextMode(map.Screen());
    TEST_EQUAL(map.m_controller.GetCurrentMode(), location::Follow, ());
    map.Wait(2.0);
    map.Add<df::ScaleEvent>(0.1, kScreenCenter, true /* isAnim */);
    map.Wait(2.0);
    TEST_GREATER(map.Screen().GetScale(), 2.0 * pinched, ());
    map.m_controller.NextMode(map.Screen());
    map.Wait(40.0);
    TEST_ALMOST_EQUAL_ABS(map.Screen().GetScale() / pinched, 1.0, 0.02, (isChaseView));

    // The next route.
    map.EndNavigation();
    map.StartNavigation(true /* enableAutoZoom */);
    map.Wait(8.0);
    TEST_ALMOST_EQUAL_ABS(map.Screen().GetScale() / pinched, 1.0, 0.02, (isChaseView));
    map.EndNavigation();
  }
}

UNIT_CLASS_TEST(PhoneFixture, ChosenZoom_NotByOtherGesturesNorLateEvents)
{
  FreeMap map(location::FollowAndRotate, kStreetScale);
  map.m_controller.EnablePerspectiveInRouting(true);
  map.m_controller.SetThirdPersonView(true, 12.0);
  map.StartNavigation(true /* enableAutoZoom */);
  map.Wait(12.0);

  // The fingers turn the map.
  map.Down({{400, 1200}, {700, 1200}});
  for (int i = 0; i < 40; ++i)
  {
    map.Move({0, -4}, {0, 4}, 1);
    map.Frame();
  }
  map.Up();
  TEST_EQUAL(map.m_controller.GetCurrentMode(), location::NotFollow, ("It was a rotation"));
  TEST_EQUAL(map.m_saved.m_chase, 0.0, ());
  map.EndNavigation();

  // The map is asked to follow with the automatic scale in the same frame, after the press.
  map.StartNavigation(true /* enableAutoZoom */);
  map.Wait(12.0);
  double const before = map.Screen().GetScale();
  map.Fix();
  map.Add<df::ScaleEvent>(0.5, kScreenCenter, true /* isAnim */);
  map.m_controller.FollowPosition();
  map.Wait(3.0);
  TEST_ALMOST_EQUAL_ABS(map.Screen().GetScale() / before, 2.0, 0.04, ());
  map.EndNavigation();
}

UNIT_TEST(ScaleInterpolator_Retarget)
{
  df::ScaleInterpolator scale(1.0, 2.0, false /* isAutoZoom */);
  double const duration = scale.GetDuration();
  scale.Advance(0.5 * duration);
  TEST_ALMOST_EQUAL_ABS(scale.GetScale(), 1.5, 1e-9, ());
  scale.Retarget(4.0, 0.5 /* minLeftSeconds */);
  TEST_ALMOST_EQUAL_ABS(scale.GetScale(), 1.5, 1e-9, ());
  TEST_EQUAL(scale.GetStartScale(), 1.0, ());
  TEST_EQUAL(scale.GetTargetScale(), 4.0, ());
  scale.Advance(0.001);
  TEST_ALMOST_EQUAL_ABS(scale.GetScale(), 1.505, 1e-6, ("No jump"));
  scale.Advance(0.249);
  TEST_ALMOST_EQUAL_ABS(scale.GetScale(), 2.75, 1e-6, ());
  scale.Advance(0.3);
  TEST(scale.IsFinished(), ());
  TEST_ALMOST_EQUAL_ABS(scale.GetScale(), 4.0, 1e-9, ());
}
}  // namespace tilt_tests
