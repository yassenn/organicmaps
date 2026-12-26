#include "testing/testing.hpp"

#include "routing/routing_integration_tests/routing_test_tools.hpp"

#include "platform/location.hpp"
#include "platform/platform_tests_support/async_gui_thread.hpp"

#include "routing/index_router.hpp"
#include "routing/route.hpp"
#include "routing/routing_session.hpp"

#include "geometry/mercator.hpp"

#include "base/stl_helpers.hpp"

#include <algorithm>
#include <chrono>
#include <condition_variable>
#include <map>
#include <memory>
#include <mutex>
#include <set>
#include <string>
#include <thread>
#include <vector>

// What the driver gets after picking one of the offered routes, starting and leaving it: the real session,
// AsyncRouter and IndexRouter on the real maps.
namespace route_style_tests
{
using namespace routing;

// Lends the shared IndexRouter to a session, which owns its router.
class BorrowedRouter : public IRouter
{
public:
  explicit BorrowedRouter(IRouter & router) : m_router(router) {}

  std::string GetName() const override { return m_router.GetName(); }
  void ClearState() override { m_router.ClearState(); }
  void SetGuides(GuidesTracks && guides) override { m_router.SetGuides(std::move(guides)); }
  RouterResultCode CalculateRoute(Checkpoints const & checkpoints, m2::PointD const & startDirection, bool adjust,
                                  bool needAlternatives, RouterDelegate const & delegate,
                                  RoutesResult & result) override
  {
    return m_router.CalculateRoute(checkpoints, startDirection, adjust, needAlternatives, delegate, result);
  }
  bool FindClosestProjectionToRoad(m2::PointD const & point, m2::PointD const & direction, double radius,
                                   EdgeProj & proj) override
  {
    return m_router.FindClosestProjectionToRoad(point, direction, radius, proj);
  }
  void SetRouteStyle(RouteStyle style) override { m_router.SetRouteStyle(style); }

private:
  IRouter & m_router;
};

class RouteStyleTest : public platform::tests_support::AsyncGuiThread
{
public:
  RouteStyleTest()
  {
    // The components must be created on the main thread.
    auto & router = integration::GetVehicleComponents(VehicleType::Car).GetRouter();
    OnGui([this, &router]
    {
      m_session = std::make_unique<RoutingSession>();
      m_session->Init(nullptr /* pointCheckCallback */);
      m_session->SetRouter(std::make_unique<BorrowedRouter>(router), nullptr);
      auto const ready = [this](RoutesResult const &, RouterResultCode code)
      {
        TEST_EQUAL(code, RouterResultCode::NoError, ());
        ++m_ready;
      };
      m_session->SetRoutingCallbacks(ready, ready, nullptr, nullptr);
    });
  }

  ~RouteStyleTest()
  {
    OnGui([this] { m_session.reset(); });
    integration::GetVehicleComponents(VehicleType::Car).GetRouter().ClearState();
  }

  template <class Fn>
  void OnGui(Fn && fn)
  {
    std::mutex mutex;
    std::condition_variable cv;
    bool done = false;
    GetPlatform().RunTask(Platform::Thread::Gui, [&]
    {
      fn();
      std::lock_guard lock(mutex);
      done = true;
      cv.notify_one();
    });
    std::unique_lock lock(mutex);
    cv.wait(lock, [&] { return done; });
  }

  template <class Fn>
  void WaitFor(Fn && pred)
  {
    auto const deadline = std::chrono::steady_clock::now() + std::chrono::minutes(10);
    for (bool done = false; !done;)
    {
      TEST(std::chrono::steady_clock::now() < deadline, ("Timeout."));
      OnGui([&] { done = pred(); });
      if (!done)
        std::this_thread::sleep_for(std::chrono::milliseconds(20));
    }
  }

  std::unique_ptr<RoutingSession> m_session;
  int m_ready = 0;
};

std::vector<Segment> GetRealSegments(RouteBase const & route)
{
  std::vector<Segment> res;
  for (auto const & s : route.GetRouteSegments())
    if (s.GetSegment().IsRealSegment())
      res.push_back(s.GetSegment());
  return res;
}

// The offered choices differ from each other enough on these trips to tell which one a rebuild follows.
Checkpoints const kTrips[] = {
    {mercator::FromLatLon(41.2372, 1.8110), mercator::FromLatLon(41.3463, 1.6980)},  // Sitges - Vilafranca
    {mercator::FromLatLon(41.5610, 2.0089), mercator::FromLatLon(41.7282, 1.8240)},  // Terrassa - Manresa
};
size_t constexpr kChoices = base::Underlying(RouteStyle::Count);

// Real segments of the route of every style.
using Choices = std::map<RouteStyle, std::vector<Segment>>;

class RebuildStyleTest : public RouteStyleTest
{
public:
  // Builds the route, waits for all the choices and returns them. The main and the alternative ones are not offered
  // if they are almost the same as the route of |style|.
  Choices Build(Checkpoints const & checkpoints, RouteStyle style = RouteStyle::Main)
  {
    // It is looked for last and is always offered.
    auto const lastStyle = style == RouteStyle::Relaxing ? RouteStyle::Fun : RouteStyle::Relaxing;
    OnGui([&]
    {
      m_ready = 0;
      m_session->BuildRoute(checkpoints, RouterDelegate::kNoTimeout, style);
    });
    WaitFor([&]
    {
      bool found = false;
      m_session->RouteCall([&](RoutesResult const & result)
      { found = !result.m_routes.empty() && result.m_routes.back().GetStyle() == lastStyle; });
      return m_ready == 1 && found;
    });

    Choices choices;
    OnGui([&]
    {
      TEST_EQUAL(m_session->GetRoute()->GetStyle(), style, ());
      m_session->RouteCall([&](RoutesResult const & result)
      {
        for (auto const & route : result.m_routes)
          choices[route.GetStyle()] = GetRealSegments(route);
      });
    });
    return choices;
  }

  // Call it on the gui thread.
  void Pick(RouteStyle style)
  {
    size_t idx = 0;
    m_session->RouteCall([&](RoutesResult const & result)
    {
      while (result.m_routes[idx].GetStyle() != style)
        ++idx;
    });
    if (idx != 0)
      TEST(m_session->SwapActiveAlternative(idx), ());
    TEST(m_session->EnableFollowMode(), ());
  }

  void Leave(m2::PointD const & position, bool adjust)
  {
    OnGui([&]
    {
      m_session->RebuildRoute(position,
                              [this](RoutesResult const &, RouterResultCode code)
      {
        TEST_EQUAL(code, RouterResultCode::NoError, ());
        ++m_ready;
      }, nullptr /* needMoreMapsCallback */, nullptr /* removeRouteCallback */, RouterDelegate::kNoTimeout,
                              SessionState::RouteRebuilding, adjust);
    });
    WaitFor([&] { return m_ready == 2; });
  }

  void TestFollowed(RouteStyle style, std::vector<Segment> const & segments)
  {
    OnGui([&]
    {
      auto const & route = *m_session->GetRoute();
      TEST_EQUAL(route.GetStyle(), style, ());
      TEST(segments == GetRealSegments(route),
           (style, "is rebuilt as another route of", route.GetTotalDistanceMeters()));
    });
  }

  template <class Fn>
  static void ForEachStyle(Fn && fn)
  {
    for (size_t i = 0; i < kChoices; ++i)
      fn(static_cast<RouteStyle>(i));
  }
};

UNIT_CLASS_TEST(RebuildStyleTest, RouteStyle_KeptAfterLeavingRoute)
{
  for (auto const & checkpoints : kTrips)
  {
    ForEachStyle([&](RouteStyle style)
    {
      auto const choices = Build(checkpoints);
      OnGui([&] { Pick(style); });
      Leave(checkpoints.GetStart(), false /* adjust */);
      TestFollowed(style, choices.at(style));
    });
  }
}

UNIT_CLASS_TEST(RebuildStyleTest, RouteStyle_KeptAfterClosure)
{
  ForEachStyle([&](RouteStyle style)
  {
    auto const choices = Build(kTrips[0]);
    OnGui([&]
    {
      Pick(style);
      // The car is at the start of the route.
      location::GpsInfo info;
      auto const start = mercator::ToLatLon(m_session->GetRoute()->GetPoly().Front());
      info.m_latitude = start.m_lat;
      info.m_longitude = start.m_lon;
      info.m_horizontalAccuracy = 5.0;
      m_session->SetUserCurrentPosition(m_session->GetRoute()->GetPoly().Front());
      m_session->OnLocationPositionChanged(info);
      m_session->SetRoadBlocks({}, true /* rebuild */);
    });
    WaitFor([&] { return m_ready == 2; });
    TestFollowed(style, choices.at(style));
  });
}

// The route is adjusted to the followed one, not to the main one. That's much faster than a full search.
UNIT_CLASS_TEST(RebuildStyleTest, RouteStyle_AdjustedToFollowedRoute)
{
  ForEachStyle([&](RouteStyle style)
  {
    auto const choices = Build(kTrips[1]);
    m2::PointD position;
    OnGui([&]
    {
      Pick(style);
      for (auto const & segment : m_session->GetRoute()->GetRouteSegments())
      {
        position = segment.GetJunction().GetPoint();
        if (segment.GetDistFromBeginningMeters() > 5000.0)
          break;
      }
    });
    Leave(position, true /* adjust */);

    OnGui([&]
    {
      auto const & route = *m_session->GetRoute();
      TEST_EQUAL(route.GetStyle(), style, ());
      auto const segments = GetRealSegments(route);
      auto const & followed = choices.at(style);
      // Except for the way back to the route.
      size_t constexpr kSkip = 20;
      TEST_GREATER(segments.size(), 2 * kSkip, ());
      size_t const count = segments.size() - kSkip;
      TEST_GREATER(followed.size(), count, ());
      TEST(std::equal(segments.end() - count, segments.end(), followed.end() - count), (style));
    });
  });
}

// Whichever style comes first, the offered routes are the same.
UNIT_CLASS_TEST(RebuildStyleTest, RouteStyle_AddedStop)
{
  auto const & trip = kTrips[0];
  Checkpoints const withStop({trip.GetStart(), mercator::FromLatLon(41.2870, 1.7640), trip.GetFinish()});
  auto const expected = Build(withStop);
  TEST_EQUAL(expected.size(), kChoices, ());
  ForEachStyle([&](RouteStyle style)
  {
    Build(trip);
    OnGui([&]
    {
      Pick(style);
      TEST_EQUAL(m_session->GetStyleFor(withStop.GetFinish()), style, ());
    });
    auto const offered = Build(withStop, style);
    for (auto const & [other, segments] : expected)
    {
      if (auto const it = offered.find(other); it != offered.end())
      {
        TEST(it->second == segments, (style, other));
        continue;
      }
      TEST(other == RouteStyle::Main || other == RouteStyle::Alternative, (style, other));
      std::set<Segment> const followed(expected.at(style).begin(), expected.at(style).end());
      size_t const common = std::ranges::count_if(segments, [&](Segment const & s) { return followed.contains(s); });
      TEST_GREATER(common * 10, segments.size() * 9, (style, other, "is not offered."));
    }
  });
}
}  // namespace route_style_tests
