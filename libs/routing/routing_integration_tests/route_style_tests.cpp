#include "testing/testing.hpp"

#include "routing/routing_integration_tests/routing_test_tools.hpp"

#include "platform/platform_tests_support/async_gui_thread.hpp"

#include "routing/index_router.hpp"
#include "routing/route.hpp"
#include "routing/routing_session.hpp"

#include "geometry/mercator.hpp"

#include <chrono>
#include <condition_variable>
#include <memory>
#include <mutex>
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
  void SwapAltRouteToActive() override { m_router.SwapAltRouteToActive(); }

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

struct Choice
{
  double m_distanceM = 0.0;
  std::vector<Segment> m_segments;
};

// The offered choices differ from each other enough on these trips to tell which one a reroute follows.
UNIT_CLASS_TEST(RouteStyleTest, RouteStyle_KeptAfterLeavingRoute)
{
  Checkpoints const trips[] = {
      {mercator::FromLatLon(41.2372, 1.8110), mercator::FromLatLon(41.3463, 1.6980)},  // Sitges - Vilafranca
      {mercator::FromLatLon(41.5610, 2.0089), mercator::FromLatLon(41.7282, 1.8240)},  // Terrassa - Manresa
  };

  for (auto const & checkpoints : trips)
  {
    size_t constexpr kChoices = 5;
    for (size_t picked = 0; picked < kChoices; ++picked)
    {
      size_t found = 0;
      OnGui([&]
      {
        m_ready = 0;
        m_session->BuildRoute(checkpoints, RouterDelegate::kNoTimeout);
      });
      WaitFor([&]
      {
        m_session->RouteCall([&](RoutesResult const & result) { found = result.m_routes.size(); });
        return m_ready == 1 && found == kChoices;
      });

      Choice choice;
      OnGui([&]
      {
        if (picked != 0)
          TEST(m_session->SwapActiveAlternative(picked), ());
        choice = {m_session->GetRoute()->GetTotalDistanceMeters(), GetRealSegments(*m_session->GetRoute())};

        TEST(m_session->EnableFollowMode(), ());
        m_session->RebuildRoute(checkpoints.GetStart(),
                                [this](RoutesResult const &, RouterResultCode code)
        {
          TEST_EQUAL(code, RouterResultCode::NoError, ());
          ++m_ready;
        }, nullptr /* needMoreMapsCallback */, nullptr /* removeRouteCallback */, RouterDelegate::kNoTimeout,
                                SessionState::RouteRebuilding, false /* adjustToPrevRoute */);
      });
      WaitFor([&] { return m_ready == 2; });
      OnGui([&]
      {
        TEST(choice.m_segments == GetRealSegments(*m_session->GetRoute()),
             ("Choice", picked, "of", choice.m_distanceM, "m is rebuilt as another route of",
              m_session->GetRoute()->GetTotalDistanceMeters(), "m"));
        m_session->Reset();
      });
    }
  }
}
}  // namespace route_style_tests
