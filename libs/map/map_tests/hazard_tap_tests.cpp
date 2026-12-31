#include "testing/testing.hpp"

#include "map/hazard_mark.hpp"
#include "map/hazard_tap.hpp"

#include "geometry/any_rect2d.hpp"

#include <optional>
#include <string>

namespace hazard_tap_tests
{
using Type = HazardMark::Type;

m2::AnyRectD Around(m2::PointD const & pt, double half)
{
  return m2::AnyRectD(pt, ang::AngleD(0.0), m2::RectD(-half, -half, half, half));
}

// The finger is at (0, 0), the touch rect reaches 20 from it and a camera tile 12.
hazard_tap::CameraFinder Tap(std::optional<m2::PointD> const & place = {})
{
  m2::PointD const tap(0.0, 0.0);
  return {tap, Around(tap, 20.0), Around(tap, 12.0), place};
}

// Marks can be neither copied nor moved, so this is a class and not a function.
struct Mark : HazardMark
{
  explicit Mark(m2::PointD const & pt, Type type = Type::FixedCamera, std::string const & id = "osm-test-1")
    : HazardMark(pt)
  {
    SetHazardId(id);
    SetHazardType(type);
  }
};

UNIT_TEST(HazardTap_OnlyCamerasOpenACard)
{
  for (int t = 0; t < static_cast<int>(Type::Count); ++t)
  {
    auto const type = static_cast<Type>(t);
    auto const mark = Mark({5.0, 5.0}, type);
    auto finder = Tap();
    finder(mark);
    bool const isCamera = type == Type::FixedCamera || type == Type::MobileCamera || type == Type::RedLightCamera ||
                          type == Type::WatchedStretch || type == Type::MotorwayCamera;
    TEST_EQUAL(finder.GetBest() != nullptr, isCamera, (t));
  }
}

UNIT_TEST(HazardTap_DriversOwnMarkIsNotACamera)
{
  auto const own = Mark({0.0, 0.0}, Type::FixedCamera, "local-here-test");
  auto finder = Tap();
  finder(own);
  TEST(finder.GetBest() == nullptr, ());
}

UNIT_TEST(HazardTap_NearestCameraInReach)
{
  auto const far = Mark({21.0, 0.0});
  auto const near = Mark({15.0, 0.0});
  auto const nearest = Mark({0.0, 6.0});
  auto finder = Tap();
  finder(far);
  TEST(finder.GetBest() == nullptr, ("Empty map stays empty map"));
  finder(near);
  TEST(finder.GetBest() == &near, ());
  finder(nearest);
  TEST(finder.GetBest() == &nearest, ());
  finder(near);
  TEST(finder.GetBest() == &nearest, ());
}

// Marks are looped over newest first: the oldest is the first one the app sent.
UNIT_TEST(HazardTap_OfCamerasAtOnePointTheFirstOneSent)
{
  auto const second = Mark({5.0, 0.0}, Type::FixedCamera, "osm-test-2");
  auto const first = Mark({5.0, 0.0}, Type::FixedCamera, "osm-test-1");
  auto finder = Tap();
  finder(second);
  finder(first);
  TEST(finder.GetBest() == &first, ());
}

UNIT_TEST(HazardTap_APlaceKeepsItsTap)
{
  auto const beside = Mark({15.0, 0.0});
  auto onPlace = Tap(m2::PointD(1.0, 0.0));
  onPlace(beside);
  TEST(onPlace.GetBest() == nullptr, ("The finger is not on the camera's tile"));

  auto const onTile = Mark({8.0, 0.0});
  auto nearerPlace = Tap(m2::PointD(3.0, 0.0));
  nearerPlace(onTile);
  TEST(nearerPlace.GetBest() == nullptr, ("The place is nearer to the finger"));
}

// OpenStreetMap's own speed camera or traffic light lies under the mark, at the same point.
UNIT_TEST(HazardTap_CameraDrawnOverAPlaceTakesTheTap)
{
  auto const camera = Mark({4.0, 0.0}, Type::RedLightCamera);
  auto same = Tap(m2::PointD(4.0, 0.0));
  same(camera);
  TEST(same.GetBest() == &camera, ());

  auto farther = Tap(m2::PointD(9.0, 0.0));
  farther(camera);
  TEST(farther.GetBest() == &camera, ());
}

UNIT_TEST(HazardTap_WhenCamerasTakeTaps)
{
  hazard_tap::State const phone{.m_hasCameraCards = true};
  TEST(hazard_tap::DoCamerasTakeTaps(phone), ());
  TEST(!hazard_tap::DoCamerasTakeTaps({}), ("Android Auto, iOS and desktop have no card"));

  auto state = phone;
  state.m_isNavigating = true;
  TEST(!hazard_tap::DoCamerasTakeTaps(state), ());
  state = phone;
  state.m_isRuler = true;
  TEST(!hazard_tap::DoCamerasTakeTaps(state), ());
  state = phone;
  state.m_isMyPositionTapped = true;
  TEST(!hazard_tap::DoCamerasTakeTaps(state), ());
}
}  // namespace hazard_tap_tests
