#include "testing/testing.hpp"

#include "routing/routing_tests/tools.hpp"

#include "routing/drive_history.hpp"
#include "routing/route.hpp"
#include "routing/router.hpp"
#include "routing/routing_callbacks.hpp"
#include "routing/routing_helpers.hpp"
#include "routing/routing_session.hpp"

#include "geometry/mercator.hpp"
#include "geometry/point2d.hpp"
#include "geometry/point_with_altitude.hpp"

#include "base/exception.hpp"
#include "base/logging.hpp"

#include <algorithm>
#include <atomic>
#include <chrono>
#include <initializer_list>
#include <memory>
#include <mutex>
#include <string>
#include <thread>
#include <vector>

namespace routing_session_test
{
using namespace routing;
using namespace std;

using chrono::seconds;
using chrono::steady_clock;

vector<m2::PointD> kTestRoute = {{0., 1.}, {0., 1.}, {0., 3.}, {0., 4.}};
vector<m2::PointD> const kTestAltRoute = {{0., 1.}, {0., 1.}, {1., 3.}, {0., 4.}};
vector<Segment> const kTestSegments = {{0, 0, 0, true}, {0, 0, 1, true}, {0, 0, 2, true}};
vector<turns::TurnItem> const kTestTurnsReachOnly = {turns::TurnItem(1, turns::CarDirection::None),
                                                     turns::TurnItem(2, turns::CarDirection::None),
                                                     turns::TurnItem(3, turns::CarDirection::ReachedYourDestination)};
vector<turns::TurnItem> const kTestTurns = {turns::TurnItem(1, turns::CarDirection::None),
                                            turns::TurnItem(2, turns::CarDirection::TurnLeft),
                                            turns::TurnItem(3, turns::CarDirection::ReachedYourDestination)};
vector<double> const kTestTimes = {5.0, 10.0, 15.0};
auto const kRouteBuildingMaxDuration = seconds(30);

void FillSubroutesInfo(Route & route, vector<turns::TurnItem> const & turns = kTestTurnsReachOnly);

// Simple router. It returns route given to him on creation.
class DummyRouter : public IRouter
{
private:
  Route m_route;
  size_t & m_buildCount;

public:
  DummyRouter(size_t & buildCounter, vector<turns::TurnItem> const & turns = kTestTurnsReachOnly)
    : m_buildCount(buildCounter)
  {
    m_route.SetGeometry(kTestRoute.begin(), kTestRoute.end());
    if (!turns.empty())
      FillSubroutesInfo(m_route, turns);
  }

  string GetName() const override { return "dummy"; }
  void ClearState() override {}
  void SetGuides(GuidesTracks && /* guides */) override {}

  RouterResultCode CalculateRoute(Checkpoints const & /* checkpoints */, m2::PointD const & /* startDirection */,
                                  bool /* adjust */, bool /* needAlternatives */, RouterDelegate const & /* delegate */,
                                  RoutesResult & result) override
  {
    ++m_buildCount;
    result.MakeFrom(GetName(), Route(m_route));
    return RouterResultCode::NoError;
  }

  bool FindClosestProjectionToRoad(m2::PointD const & point, m2::PointD const & direction, double radius,
                                   EdgeProj & proj) override
  {
    return false;
  }
};

// Router recording whether the session asked for alternative routes.
class AlternativesFlagRouter : public DummyRouter
{
public:
  AlternativesFlagRouter(size_t & buildCounter, vector<bool> & flags) : DummyRouter(buildCounter), m_flags(flags) {}

  RouterResultCode CalculateRoute(Checkpoints const & checkpoints, m2::PointD const & startDirection, bool adjust,
                                  bool needAlternatives, RouterDelegate const & delegate,
                                  RoutesResult & result) override
  {
    m_flags.push_back(needAlternatives);
    return DummyRouter::CalculateRoute(checkpoints, startDirection, adjust, needAlternatives, delegate, result);
  }

private:
  vector<bool> & m_flags;
};

RouteStyle constexpr kAllStyles[] = {RouteStyle::Main, RouteStyle::Alternative, RouteStyle::FuelEfficient,
                                     RouteStyle::Fun, RouteStyle::Relaxing};

// Router returning a route of every style, the requested one first, and recording the requests.
class AllStylesRouter : public IRouter
{
public:
  explicit AllStylesRouter(vector<RouteStyle> & requested) : m_requested(requested) {}

  string GetName() const override { return "all styles"; }
  void ClearState() override {}
  void SetGuides(GuidesTracks && /* guides */) override {}
  void SetRouteStyle(RouteStyle style) override { m_style = style; }

  RouterResultCode CalculateRoute(Checkpoints const & /* checkpoints */, m2::PointD const & /* startDirection */,
                                  bool /* adjust */, bool needAlternatives, RouterDelegate const & /* delegate */,
                                  RoutesResult & result) override
  {
    m_requested.push_back(m_style);
    auto const add = [&](RouteStyle style)
    {
      bool const isMain = style == RouteStyle::Main;
      auto const & points = isMain ? kTestRoute : kTestAltRoute;
      Route route;
      route.SetGeometry(points.begin(), points.end());
      FillSubroutesInfo(route);
      route.SetStyle(style);
      result.m_routes.emplace_back(std::move(static_cast<RouteBase &>(route)));
    };

    add(m_style);
    for (auto const style : kAllStyles)
      if (needAlternatives && style != m_style)
        add(style);
    return RouterResultCode::NoError;
  }

  bool FindClosestProjectionToRoad(m2::PointD const & point, m2::PointD const & direction, double radius,
                                   EdgeProj & proj) override
  {
    return false;
  }

private:
  vector<RouteStyle> & m_requested;
  RouteStyle m_style = RouteStyle::Main;
};

// Router which every next call of CalculateRoute() method return different return codes.
class ReturnCodesRouter : public IRouter
{
public:
  ReturnCodesRouter(initializer_list<RouterResultCode> const & returnCodes, vector<m2::PointD> const & route)
    : m_returnCodes(returnCodes)
    , m_route(route)
  {}

  // IRouter overrides:
  string GetName() const override { return "return codes router"; }
  void ClearState() override {}
  void SetGuides(GuidesTracks && /* guides */) override {}

  RouterResultCode CalculateRoute(Checkpoints const & /* checkpoints */, m2::PointD const & /* startDirection */,
                                  bool /* adjust */, bool /* needAlternatives */, RouterDelegate const & /* delegate */,
                                  RoutesResult & result) override
  {
    TEST_LESS(m_returnCodesIdx, m_returnCodes.size(), ());
    Route route;
    route.SetGeometry(m_route.begin(), m_route.end());
    FillSubroutesInfo(route);
    result.MakeFrom(GetName(), std::move(route));
    return m_returnCodes[m_returnCodesIdx++];
  }

  bool FindClosestProjectionToRoad(m2::PointD const & point, m2::PointD const & direction, double radius,
                                   EdgeProj & proj) override
  {
    return false;
  }

private:
  vector<RouterResultCode> m_returnCodes;
  vector<m2::PointD> m_route;
  size_t m_returnCodesIdx = 0;
};

class TimedSignal
{
public:
  TimedSignal() : m_flag(false) {}
  void Signal()
  {
    lock_guard<mutex> guard(m_waitingMutex);
    m_flag = true;
    m_cv.notify_one();
  }

  bool WaitUntil(steady_clock::time_point const & time)
  {
    unique_lock<mutex> lock(m_waitingMutex);
    m_cv.wait_until(lock, time, [this, &time] { return m_flag || steady_clock::now() > time; });
    return m_flag;
  }

private:
  mutex m_waitingMutex;
  condition_variable m_cv;
  bool m_flag;
};

/// \brief This class is developed to test callback on RoutingSession::m_state changing.
/// An new instance of the class should be constructed for every new test.
class SessionStateTest
{
public:
  SessionStateTest(initializer_list<SessionState> expectedStates, RoutingSession & routingSession)
    : m_expectedStates(expectedStates)
    , m_session(routingSession)
  {
    for (size_t i = 1; i < expectedStates.size(); ++i)
    {
      // Note. Change session state callback is called only if the state is change.
      if (m_expectedStates[i - 1] != m_expectedStates[i])
        ++m_expectedNumberOfStateChanging;
    }

    TimedSignal timedSignal;
    GetPlatform().RunTask(Platform::Thread::Gui, [this, &timedSignal]()
    {
      m_session.SetChangeSessionStateCallback([this](SessionState previous, SessionState current)
      { TestChangeSessionStateCallbackCall(previous, current); });
      timedSignal.Signal();
    });
    TEST(timedSignal.WaitUntil(steady_clock::now() + kRouteBuildingMaxDuration), ("Callback is not set."));
  }

  ~SessionStateTest()
  {
    TEST_EQUAL(m_numberOfTestCalls, m_expectedNumberOfStateChanging,
               ("Wrong number of calls of SetState() callback.", m_expectedStates));
    TimedSignal timedSignal;
    GetPlatform().RunTask(Platform::Thread::Gui, [this, &timedSignal]()
    {
      m_session.SetChangeSessionStateCallback(nullptr);
      timedSignal.Signal();
    });
    TEST(timedSignal.WaitUntil(steady_clock::now() + kRouteBuildingMaxDuration), ("Callback is not set."));
  }

private:
  void TestChangeSessionStateCallbackCall(SessionState previous, SessionState current)
  {
    TEST_LESS(m_numberOfTestCalls + 1, m_expectedStates.size(),
              ("Too many calls of the method. previous:", previous, ", current:", current));
    TEST_EQUAL(previous, m_expectedStates[m_numberOfTestCalls], (previous, current));
    TEST_EQUAL(current, m_expectedStates[m_numberOfTestCalls + 1], (previous, current));

    ++m_numberOfTestCalls;
  }

  size_t m_numberOfTestCalls = 0;
  vector<SessionState> const m_expectedStates;
  size_t m_expectedNumberOfStateChanging = 0;
  RoutingSession & m_session;
};

void FillSubroutesInfo(Route & route, vector<turns::TurnItem> const & turns /* = kTestTurnsReachOnly */)
{
  // Build segments from the route's actual polyline points (not the global kTestRoute) so segments
  // are consistent with the followed polyline. This matters because RouteBase no longer stores
  // the polyline: promoting a sliced RouteBase back to a Route reconstructs the FollowedPolyline
  // from segments (subroute.front().GetStart() + each segment's junction).
  auto const & polyPts = route.GetPoly().GetPoints();

  vector<geometry::PointWithAltitude> junctions;
  for (auto const & point : polyPts)
    junctions.emplace_back(point, geometry::kDefaultAltitudeMeters);

  vector<RouteSegment> segmentInfo;
  RouteSegmentsFrom(kTestSegments, polyPts, turns, {}, segmentInfo);
  FillSegmentInfo(kTestTimes, segmentInfo);
  route.SetRouteSegments(std::move(segmentInfo));
  route.SetSubroutes(vector<Route::SubrouteAttrs>(
      {Route::SubrouteAttrs(junctions.front(), junctions.back(), 0, kTestSegments.size())}));
}

void TestMovingByUpdatingLat(SessionStateTest const & sessionState, vector<double> const & lats,
                             location::GpsInfo const & info, RoutingSession & session)
{
  location::GpsInfo uptInfo(info);
  TimedSignal signal;
  GetPlatform().RunTask(Platform::Thread::Gui, [&session, &signal, &lats, &uptInfo]()
  {
    for (auto const lat : lats)
    {
      uptInfo.m_latitude = lat;
      session.OnLocationPositionChanged(uptInfo);
    }

    signal.Signal();
  });
  TEST(signal.WaitUntil(steady_clock::now() + kRouteBuildingMaxDuration), ("Along route moving timeout."));
}

void TestLeavingRoute(RoutingSession & session, location::GpsInfo const & info)
{
  vector<double> const latitudes = {0.0,    -0.001, -0.002, -0.003, -0.004, -0.005,
                                    -0.006, -0.007, -0.008, -0.009, -0.01,  -0.011};
  SessionStateTest sessionStateTest({SessionState::OnRoute, SessionState::RouteNeedRebuild}, session);
  TestMovingByUpdatingLat(sessionStateTest, latitudes, info, session);
}

UNIT_CLASS_TEST(AsyncGuiThreadTestWithRoutingSession, TestRouteBuilding)
{
  // Multithreading synchronization note. |counter| and |session| are constructed on the main thread,
  // then used on gui thread and then if timeout in timedSignal.WaitUntil() is not reached,
  // |counter| is used again.
  TimedSignal timedSignal;
  size_t counter = 0;

  GetPlatform().RunTask(Platform::Thread::Gui, [&timedSignal, &counter, this]()
  {
    InitRoutingSession();

    m_session->SetRouter(unique_ptr<DummyRouter>(new DummyRouter(counter, {})), nullptr);
    m_session->SetRoutingCallbacks([&timedSignal](RoutesResult const &, RouterResultCode)
    {
      LOG(LINFO, ("Ready"));
      timedSignal.Signal();
    }, nullptr /* rebuildReadyCallback */, nullptr /* needMoreMapsCallback */, nullptr /* removeRouteCallback */);
    m_session->BuildRoute(Checkpoints(kTestRoute.front(), kTestRoute.back()), RouterDelegate::kNoTimeout);
  });

  // Manual check of the routeBuilding mutex to avoid spurious results.
  TEST(timedSignal.WaitUntil(steady_clock::now() + kRouteBuildingMaxDuration), ("Route was not built."));
  TEST_EQUAL(counter, 1, ());
}

// Test on route rebuilding when current position moving from the route. Each next position
// is farther from the route then previous one.
UNIT_CLASS_TEST(AsyncGuiThreadTestWithRoutingSession, TestRouteRebuildingMovingAway)
{
  location::GpsInfo info;
  size_t counter = 0;

  TimedSignal alongTimedSignal;
  GetPlatform().RunTask(Platform::Thread::Gui, [&alongTimedSignal, this, &counter]()
  {
    InitRoutingSession();

    m_session->SetRouter(make_unique<DummyRouter>(counter), nullptr);

    // Go along the route.
    m_session->SetRoutingCallbacks([&alongTimedSignal](RoutesResult const &, RouterResultCode) {
      alongTimedSignal.Signal();
    }, nullptr /* rebuildReadyCallback */, nullptr /* needMoreMapsCallback */, nullptr /* removeRouteCallback */);
    m_session->BuildRoute(Checkpoints(kTestRoute.front(), kTestRoute.back()),
                          RouterDelegate::RouterDelegate::kNoTimeout);
  });
  TEST(alongTimedSignal.WaitUntil(steady_clock::now() + kRouteBuildingMaxDuration), ("Route was not built."));
  TEST_EQUAL(counter, 1, ());

  {
    SessionStateTest sessionStateTest({SessionState::RouteNotStarted, SessionState::OnRoute,
                                       SessionState::RouteBuilding, SessionState::RouteNotStarted},
                                      *m_session);
    TimedSignal oppositeTimedSignal;
    GetPlatform().RunTask(Platform::Thread::Gui, [&oppositeTimedSignal, &info, this]()
    {
      info.m_horizontalAccuracy = 0.01;
      info.m_verticalAccuracy = 0.01;
      info.m_longitude = 0.;
      info.m_latitude = 1.;
      SessionState code = SessionState::NoValidRoute;

      {
        while (info.m_latitude < kTestRoute.back().y)
        {
          code = m_session->OnLocationPositionChanged(info);
          TEST_EQUAL(code, SessionState::OnRoute, ());
          info.m_latitude += 0.01;
        }
      }

      // Rebuild route and go in opposite direction. So initiate a route rebuilding flag.
      m_session->SetRoutingCallbacks([&oppositeTimedSignal](RoutesResult const &, RouterResultCode) {
        oppositeTimedSignal.Signal();
      }, nullptr /* rebuildReadyCallback */, nullptr /* needMoreMapsCallback */, nullptr /* removeRouteCallback */);
      {
        m_session->BuildRoute(Checkpoints(kTestRoute.front(), kTestRoute.back()), RouterDelegate::kNoTimeout);
      }
    });
    TEST(oppositeTimedSignal.WaitUntil(steady_clock::now() + kRouteBuildingMaxDuration), ("Route was not built."));
  }

  // Going away from route to set rebuilding flag.
  TimedSignal checkTimedSignal;
  GetPlatform().RunTask(Platform::Thread::Gui, [&checkTimedSignal, &info, this]()
  {
    info.m_longitude = 0.;
    info.m_latitude = 1.;
    info.m_speed = measurement_utils::KmphToMps(60);
    SessionState code = SessionState::NoValidRoute;
    for (size_t i = 0; i < 10; ++i)
    {
      code = m_session->OnLocationPositionChanged(info);
      info.m_latitude -= 0.1;
    }
    TEST_EQUAL(code, SessionState::RouteNeedRebuild, ());
    checkTimedSignal.Signal();
  });
  TEST(checkTimedSignal.WaitUntil(steady_clock::now() + kRouteBuildingMaxDuration), ("Route was not rebuilt."));
}

// Test on route rebuilding when current position moving to the route starting far from the route.
// Each next position is closer to the route then previous one but is not covered by route matching passage.
UNIT_CLASS_TEST(AsyncGuiThreadTestWithRoutingSession, TestRouteRebuildingMovingToRoute)
{
  location::GpsInfo info;
  size_t counter = 0;

  TimedSignal alongTimedSignal;
  GetPlatform().RunTask(Platform::Thread::Gui, [&alongTimedSignal, this, &counter]()
  {
    InitRoutingSession();

    m_session->SetRouter(make_unique<DummyRouter>(counter), nullptr);

    m_session->SetRoutingCallbacks([&alongTimedSignal](RoutesResult const &, RouterResultCode) {
      alongTimedSignal.Signal();
    }, nullptr /* rebuildReadyCallback */, nullptr /* needMoreMapsCallback */, nullptr /* removeRouteCallback */);
    m_session->BuildRoute(Checkpoints(kTestRoute.front(), kTestRoute.back()), RouterDelegate::kNoTimeout);
  });
  TEST(alongTimedSignal.WaitUntil(steady_clock::now() + kRouteBuildingMaxDuration), ("Route was not built."));
  TEST_EQUAL(counter, 1, ());

  // Going starting far from the route and moving to the route but rebuild flag still is set.
  {
    SessionStateTest sessionStateTest({SessionState::RouteNotStarted, SessionState::RouteNeedRebuild}, *m_session);
    TimedSignal checkTimedSignalAway;
    GetPlatform().RunTask(Platform::Thread::Gui, [&checkTimedSignalAway, &info, this]()
    {
      info.m_longitude = 0.0;
      info.m_latitude = 0.0;
      info.m_speed = measurement_utils::KmphToMps(60);
      SessionState code = SessionState::NoValidRoute;
      {
        for (size_t i = 0; i < 8; ++i)
        {
          code = m_session->OnLocationPositionChanged(info);
          info.m_latitude += 0.1;
        }
      }
      TEST_EQUAL(code, SessionState::RouteNeedRebuild, ());
      checkTimedSignalAway.Signal();
    });
    TEST(checkTimedSignalAway.WaitUntil(steady_clock::now() + kRouteBuildingMaxDuration), ("Route was not rebuilt."));
  }
}

UNIT_CLASS_TEST(AsyncGuiThreadTestWithRoutingSession, TestFollowRouteFlagPersistence)
{
  location::GpsInfo info;
  size_t counter = 0;

  TimedSignal alongTimedSignal;
  GetPlatform().RunTask(Platform::Thread::Gui, [&alongTimedSignal, this, &counter]()
  {
    InitRoutingSession();

    m_session->SetRouter(make_unique<DummyRouter>(counter, kTestTurns), nullptr);

    // Go along the route.
    m_session->SetRoutingCallbacks([&alongTimedSignal](RoutesResult const &, RouterResultCode) {
      alongTimedSignal.Signal();
    }, nullptr /* rebuildReadyCallback */, nullptr /* needMoreMapsCallback */, nullptr /* removeRouteCallback */);
    m_session->BuildRoute(Checkpoints(kTestRoute.front(), kTestRoute.back()), RouterDelegate::kNoTimeout);
  });
  TEST(alongTimedSignal.WaitUntil(steady_clock::now() + kRouteBuildingMaxDuration), ("Route was not built."));
  TEST_EQUAL(m_onNewTurnCallbackCounter, 0, ());

  TimedSignal oppositeTimedSignal;
  GetPlatform().RunTask(Platform::Thread::Gui, [&oppositeTimedSignal, &info, this, &counter]()
  {
    TEST(!m_session->IsFollowing(), ());
    m_session->EnableFollowMode();
    TEST(m_session->IsFollowing(), ());

    info.m_horizontalAccuracy = 0.01;
    info.m_verticalAccuracy = 0.01;
    info.m_longitude = 0.;
    info.m_latitude = 1.;
    while (info.m_latitude < kTestRoute.back().y)
    {
      m_session->OnLocationPositionChanged(info);
      TEST(m_session->IsOnRoute(), ());
      TEST(m_session->IsFollowing(), ());
      info.m_latitude += 0.01;
    }
    TEST_EQUAL(counter, 1, ());

    // Rebuild route and go in opposite direction. So initiate a route rebuilding flag.
    m_session->SetRoutingCallbacks([&oppositeTimedSignal](RoutesResult const &, RouterResultCode) {
      oppositeTimedSignal.Signal();
    }, nullptr /* rebuildReadyCallback */, nullptr /* needMoreMapsCallback */, nullptr /* removeRouteCallback */);
    m_session->BuildRoute(Checkpoints(kTestRoute.front(), kTestRoute.back()), RouterDelegate::kNoTimeout);
  });
  TEST(oppositeTimedSignal.WaitUntil(steady_clock::now() + kRouteBuildingMaxDuration), ("Route was not built."));
  TEST_EQUAL(m_onNewTurnCallbackCounter, 1, ());

  TimedSignal rebuildTimedSignal;
  GetPlatform().RunTask(Platform::Thread::Gui, [&rebuildTimedSignal, &info, this]
  {
    // Manual route building resets the following flag.
    TEST(!m_session->IsFollowing(), ());
    m_session->EnableFollowMode();
    TEST(m_session->IsFollowing(), ());
    info.m_longitude = 0.;
    info.m_latitude = 1.;
    info.m_speed = measurement_utils::KmphToMps(60);
    SessionState code = SessionState::NoValidRoute;
    for (size_t i = 0; i < 10; ++i)
    {
      code = m_session->OnLocationPositionChanged(info);
      info.m_latitude -= 0.1;
    }
    TEST_EQUAL(code, SessionState::RouteNeedRebuild, ());
    TEST(m_session->IsFollowing(), ());

    m_session->RebuildRoute(kTestRoute.front(), [&rebuildTimedSignal](RoutesResult const &, RouterResultCode)
    { rebuildTimedSignal.Signal(); }, nullptr /* needMoreMapsCallback */, nullptr /* removeRouteCallback */,
                            RouterDelegate::kNoTimeout, SessionState::RouteBuilding, false /* adjust */);
  });
  TEST(rebuildTimedSignal.WaitUntil(steady_clock::now() + kRouteBuildingMaxDuration), ("Route was not built."));
  TEST_EQUAL(m_onNewTurnCallbackCounter, 1, ());

  TimedSignal checkTimedSignal;
  GetPlatform().RunTask(Platform::Thread::Gui, [&checkTimedSignal, this]
  {
    TEST(m_session->IsFollowing(), ());
    checkTimedSignal.Signal();
  });
  TEST(checkTimedSignal.WaitUntil(steady_clock::now() + kRouteBuildingMaxDuration), ("Route checking timeout."));
  TEST_EQUAL(m_onNewTurnCallbackCounter, 1, ());
}

UNIT_CLASS_TEST(AsyncGuiThreadTestWithRoutingSession, TestFollowRoutePercentTest)
{
  TimedSignal alongTimedSignal;
  size_t counter = 0;
  GetPlatform().RunTask(Platform::Thread::Gui, [&alongTimedSignal, &counter, this]()
  {
    InitRoutingSession();

    m_session->SetRouter(make_unique<DummyRouter>(counter), nullptr);

    // Get completion percent of unexisted route.
    TEST_EQUAL(m_session->GetCompletionPercent(), 0, (m_session->GetCompletionPercent()));
    // Go along the route.
    m_session->SetRoutingCallbacks([&alongTimedSignal](RoutesResult const &, RouterResultCode) {
      alongTimedSignal.Signal();
    }, nullptr /* rebuildReadyCallback */, nullptr /* needMoreMapsCallback */, nullptr /* removeRouteCallback */);
    m_session->BuildRoute(Checkpoints(kTestRoute.front(), kTestRoute.back()), RouterDelegate::kNoTimeout);
  });
  TEST(alongTimedSignal.WaitUntil(steady_clock::now() + kRouteBuildingMaxDuration), ("Route was not built."));

  TimedSignal checkTimedSignal;
  GetPlatform().RunTask(Platform::Thread::Gui, [&checkTimedSignal, this]
  {
    // Get completion percent of unstarted route.
    TEST_EQUAL(m_session->GetCompletionPercent(), 0, (m_session->GetCompletionPercent()));

    location::GpsInfo info;
    info.m_horizontalAccuracy = 0.01;
    info.m_verticalAccuracy = 0.01;

    // Go through the route.
    info.m_longitude = 0.;
    info.m_latitude = 1.;
    m_session->OnLocationPositionChanged(info);
    TEST(AlmostEqualAbs(m_session->GetCompletionPercent(), 0., 0.5), (m_session->GetCompletionPercent()));

    info.m_longitude = 0.;
    info.m_latitude = 2.;
    m_session->OnLocationPositionChanged(info);
    TEST(AlmostEqualAbs(m_session->GetCompletionPercent(), 33.3, 0.5), (m_session->GetCompletionPercent()));

    info.m_longitude = 0.;
    info.m_latitude = 3.;
    m_session->OnLocationPositionChanged(info);
    TEST(AlmostEqualAbs(m_session->GetCompletionPercent(), 66.6, 0.5), (m_session->GetCompletionPercent()));

    info.m_longitude = 0.;
    info.m_latitude = 3.99;
    m_session->OnLocationPositionChanged(info);
    TEST(AlmostEqualAbs(m_session->GetCompletionPercent(), 100., 0.5), (m_session->GetCompletionPercent()));
    checkTimedSignal.Signal();
  });
  TEST(checkTimedSignal.WaitUntil(steady_clock::now() + kRouteBuildingMaxDuration), ("Route checking timeout."));
}

// A route which doesn't start at the driver's position can still be shown as a drive.
UNIT_CLASS_TEST(AsyncGuiThreadTestWithRoutingSession, TestAllowFollowMode)
{
  TimedSignal builtSignal;
  size_t counter = 0;
  GetPlatform().RunTask(Platform::Thread::Gui, [&builtSignal, &counter, this]()
  {
    InitRoutingSession();
    TEST(!m_session->AllowFollowMode(), ("There is no route yet."));
    m_session->SetRouter(make_unique<DummyRouter>(counter), nullptr);
    m_session->SetRoutingCallbacks([&builtSignal](RoutesResult const &, RouterResultCode) { builtSignal.Signal(); },
                                   nullptr /* rebuildReadyCallback */, nullptr /* needMoreMapsCallback */,
                                   nullptr /* removeRouteCallback */);
    m_session->BuildRoute(Checkpoints(kTestRoute.front(), kTestRoute.back()), RouterDelegate::kNoTimeout);
  });
  TEST(builtSignal.WaitUntil(steady_clock::now() + kRouteBuildingMaxDuration), ("Route was not built."));

  TimedSignal checkedSignal;
  GetPlatform().RunTask(Platform::Thread::Gui, [&checkedSignal, this]
  {
    TEST(m_session->DisableFollowMode(), ());
    TEST(!m_session->EnableFollowMode(), ());
    TEST(m_session->AllowFollowMode(), ());
    TEST(!m_session->AllowFollowMode(), ("Only once."));
    TEST(m_session->EnableFollowMode(), ());
    TEST(m_session->IsFollowing(), ());
    checkedSignal.Signal();
  });
  TEST(checkedSignal.WaitUntil(steady_clock::now() + kRouteBuildingMaxDuration), ("Route checking timeout."));
}

UNIT_CLASS_TEST(AsyncGuiThreadTestWithRoutingSession, TestRouteRebuildingError)
{
  vector<m2::PointD> const kRoute = {{0.0, 0.001}, {0.0, 0.002}, {0.0, 0.003}, {0.0, 0.004}};
  // Creation RoutingSession.
  TimedSignal createTimedSignal;
  GetPlatform().RunTask(Platform::Thread::Gui, [this, &kRoute, &createTimedSignal]()
  {
    InitRoutingSession();
    unique_ptr<ReturnCodesRouter> router = make_unique<ReturnCodesRouter>(
        initializer_list<RouterResultCode>{RouterResultCode::NoError, RouterResultCode::InternalError}, kRoute);
    m_session->SetRouter(std::move(router), nullptr);
    createTimedSignal.Signal();
  });
  TEST(createTimedSignal.WaitUntil(steady_clock::now() + kRouteBuildingMaxDuration), ("RouteSession was not created."));

  // Building a route.
  {
    SessionStateTest sessionStateTest(
        {SessionState::NoValidRoute, SessionState::RouteBuilding, SessionState::RouteNotStarted}, *m_session);
    TimedSignal buildTimedSignal;
    GetPlatform().RunTask(Platform::Thread::Gui, [this, &kRoute, &buildTimedSignal]()
    {
      m_session->SetRoutingCallbacks([&buildTimedSignal](RoutesResult const &, RouterResultCode) {
        buildTimedSignal.Signal();
      }, nullptr /* rebuildReadyCallback */, nullptr /* needMoreMapsCallback */, nullptr /* removeRouteCallback */);

      m_session->BuildRoute(Checkpoints(kRoute.front(), kRoute.back()), RouterDelegate::kNoTimeout);
    });
    TEST(buildTimedSignal.WaitUntil(steady_clock::now() + kRouteBuildingMaxDuration), ("Route was not built."));
  }

  location::GpsInfo info;
  info.m_horizontalAccuracy = 5.0;  // meters
  info.m_verticalAccuracy = 5.0;    // meters
  info.m_longitude = 0.0;

  // Moving along route.
  {
    SessionStateTest sessionStateTest({SessionState::RouteNotStarted, SessionState::OnRoute}, *m_session);
    vector<double> const latitudes = {0.001, 0.0015, 0.002};
    TestMovingByUpdatingLat(sessionStateTest, latitudes, info, *m_session);
  }

  // Test 1. Leaving the route and returning to the route when state is |SessionState::RouteNeedRebuil|.
  TestLeavingRoute(*m_session, info);

  // Continue moving along the route. Stay short of lat=0.003 so the session stays in OnRoute —
  // reaching that point would trigger RouteFinished (segments[2] ends there for the 4-point kRoute)
  // and the subsequent TestLeavingRoute call would not transition out of RouteFinished.
  {
    SessionStateTest sessionStateTest({SessionState::RouteNeedRebuild, SessionState::OnRoute}, *m_session);
    vector<double> const latitudes = {0.002, 0.0025, 0.0028};
    TestMovingByUpdatingLat(sessionStateTest, latitudes, info, *m_session);
  }

  // Test 2. Leaving the route until, can not rebuilding it, and going along an old route.
  // It happens we the route is left and it's impossible to build a new route.
  // In this case the navigation is continued based on the former route.
  TestLeavingRoute(*m_session, info);
  {
    SessionStateTest sessionStateTest({SessionState::RouteNeedRebuild, SessionState::RouteRebuilding}, *m_session);
    TimedSignal signal;
    GetPlatform().RunTask(Platform::Thread::Gui, [this, &signal]()
    {
      m_session->SetState(SessionState::RouteRebuilding);
      signal.Signal();
    });
    TEST(signal.WaitUntil(steady_clock::now() + kRouteBuildingMaxDuration), ("State was not set."));
  }

  // Continue moving along the route until the destination is reached. The first GPS at lat=0.003
  // already triggers the route-finished check (segments[2] ends there for the 4-point kRoute), so
  // the state jumps directly RouteRebuilding -> RouteFinished without an intermediate OnRoute.
  {
    SessionStateTest sessionStateTest({SessionState::RouteRebuilding, SessionState::RouteFinished}, *m_session);
    vector<double> const latitudes = {0.003, 0.0035, 0.004};
    TestMovingByUpdatingLat(sessionStateTest, latitudes, info, *m_session);
  }
}

// Alternatives are drawn only outside navigation (RoutingManager::InsertRoute), so a rebuild in
// follow mode must not pay for computing them.
UNIT_CLASS_TEST(AsyncGuiThreadTestWithRoutingSession, TestAlternativesSkippedWhileFollowing)
{
  size_t counter = 0;
  vector<bool> flags;

  TimedSignal builtSignal;
  GetPlatform().RunTask(Platform::Thread::Gui, [&builtSignal, &counter, &flags, this]()
  {
    InitRoutingSession();
    m_session->SetRouter(make_unique<AlternativesFlagRouter>(counter, flags), nullptr);
    m_session->SetRoutingCallbacks([&builtSignal](RoutesResult const &, RouterResultCode) {
      builtSignal.Signal();
    }, nullptr /* rebuildReadyCallback */, nullptr /* needMoreMapsCallback */, nullptr /* removeRouteCallback */);
    m_session->BuildRoute(Checkpoints(kTestRoute.front(), kTestRoute.back()), RouterDelegate::kNoTimeout);
  });
  TEST(builtSignal.WaitUntil(steady_clock::now() + kRouteBuildingMaxDuration), ("Route was not built."));
  TEST_EQUAL(flags, vector<bool>({true}), ("The initial build computes alternatives."));

  TimedSignal rebuiltSignal;
  GetPlatform().RunTask(Platform::Thread::Gui, [&rebuiltSignal, this]()
  {
    TEST(m_session->EnableFollowMode(), ());
    m_session->RebuildRoute(kTestRoute.front(), [&rebuiltSignal](RoutesResult const &, RouterResultCode)
    { rebuiltSignal.Signal(); }, nullptr /* needMoreMapsCallback */, nullptr /* removeRouteCallback */,
                            RouterDelegate::kNoTimeout, SessionState::RouteRebuilding, true /* adjustToPrevRoute */);
  });
  TEST(rebuiltSignal.WaitUntil(steady_clock::now() + kRouteBuildingMaxDuration), ("Route was not rebuilt."));
  TEST_EQUAL(flags, vector<bool>({true, false}), ("A rebuild while navigating skips alternatives."));
}

// State of StepRouter shared with the test.
struct RouterSteps
{
  enum class End
  {
    Ok,
    ErrorCode,
    Exception
  };

  // Lets the router find |count| more variants or finish.
  void Allow(int count) { m_allowed += count; }

  atomic<int> m_allowed{0};
  // Variants handed over to the session, i.e. queued for the gui thread.
  atomic<int> m_queued{0};
  atomic<int> m_cancelled{0};
  atomic<int> m_finished{0};
  atomic<int> m_started{0};
  atomic<int> m_clears{0};
  // Style of the last request.
  atomic<RouteStyle> m_style{RouteStyle::Main};
  End m_end = End::Ok;
  // Fail to find even the main route. Waits for one Allow().
  atomic<bool> m_noRoute{false};
  // Of the last request. Read it when that is finished.
  m2::PointD m_start;
};

// Router which returns the main route at once and |extraCount| variants one by one, when the test allows.
class StepRouter : public IRouter
{
public:
  StepRouter(shared_ptr<RouterSteps> steps, int extraCount) : m_steps(std::move(steps)), m_extraCount(extraCount) {}

  string GetName() const override { return "steps"; }
  void ClearState() override { ++m_steps->m_clears; }
  void SetGuides(GuidesTracks && /* guides */) override {}
  void SetRouteStyle(RouteStyle style) override
  {
    TEST(!m_isCalculating, ("The router must not be changed while it is calculating."));
    m_steps->m_style = style;
  }

  RouterResultCode CalculateRoute(Checkpoints const & checkpoints, m2::PointD const & /* startDirection */,
                                  bool /* adjust */, bool /* needAlternatives */, RouterDelegate const & delegate,
                                  RoutesResult & result) override
  {
    m_isCalculating = true;
    m_steps->m_start = checkpoints.GetStart();
    ++m_steps->m_started;
    auto const code = Calculate(delegate, result);
    m_isCalculating = false;
    ++m_steps->m_finished;
    if (code == RouterResultCode::InternalError && m_steps->m_end == RouterSteps::End::Exception)
      MYTHROW(RootException, ("Test failure"));
    return code;
  }

  bool FindClosestProjectionToRoad(m2::PointD const &, m2::PointD const &, double, EdgeProj &) override
  {
    TEST(!m_isCalculating, ("The road graph must not be used while the router is calculating."));
    return false;
  }

private:
  RouterResultCode Calculate(RouterDelegate const & delegate, RoutesResult & result)
  {
    if (m_steps->m_noRoute)
    {
      while (m_steps->m_allowed == 0 && !delegate.IsCancelled())
        this_thread::sleep_for(chrono::milliseconds(1));
      if (!delegate.IsCancelled())
        --m_steps->m_allowed;
      return RouterResultCode::RouteNotFound;
    }

    // The main route is of the requested style, the first variant is the other one of the two.
    RouteStyle const style = m_steps->m_style;
    result.MakeFrom(GetName(), MakeRoute(kTestRoute, style));
    delegate.OnRouteAdded(result);

    for (int i = 0; i <= m_extraCount; ++i)
    {
      while (m_steps->m_allowed == 0)
      {
        if (delegate.IsCancelled())
        {
          ++m_steps->m_cancelled;
          return RouterResultCode::NoError;
        }
        this_thread::sleep_for(chrono::milliseconds(1));
      }
      --m_steps->m_allowed;

      if (i == m_extraCount)
        break;
      result.m_routes.emplace_back(
          MakeRoute(kTestAltRoute, style == RouteStyle::Alternative ? RouteStyle::Main : RouteStyle::Alternative));
      delegate.OnRouteAdded(result);
      ++m_steps->m_queued;
    }
    return m_steps->m_end == RouterSteps::End::Ok ? RouterResultCode::NoError : RouterResultCode::InternalError;
  }

  static Route MakeRoute(vector<m2::PointD> const & points, RouteStyle style)
  {
    Route route;
    route.SetStyle(style);
    route.SetGeometry(points.begin(), points.end());
    FillSubroutesInfo(route);
    return route;
  }

  shared_ptr<RouterSteps> m_steps;
  int const m_extraCount;
  atomic<bool> m_isCalculating{false};
};

class ExtraRoutesTest : public AsyncGuiThreadTestWithRoutingSession
{
public:
  // The router waits for a permission or a cancellation, so let it go before the session is destroyed.
  ~ExtraRoutesTest()
  {
    OnGui([this] { m_session->Reset(); });
  }

  void Init(int extraCount, RouterSteps::End end = RouterSteps::End::Ok)
  {
    m_steps->m_end = end;
    OnGui([&]
    {
      InitRoutingSession();
      m_session->SetRouter(make_unique<StepRouter>(m_steps, extraCount), nullptr);
      m_session->SetRoutingCallbacks(
          [this](RoutesResult const & result, RouterResultCode code)
      {
        TEST_EQUAL(code, RouterResultCode::NoError, ());
        TEST_EQUAL(result.m_routes.size(), 1, ("The main route comes alone."));
        ++m_ready;
      }, [this](RoutesResult const &, RouterResultCode) { ++m_rebuilt; }, nullptr /* needMoreMapsCallback */,
          [this](RouterResultCode) { ++m_removed; });
      m_session->SetExtraRouteCallback([this](RoutesResult const & result)
      {
        ++m_extra;
        m_routesCount = result.m_routes.size();
        m_activeIdx = result.m_activeIdx;
      });
    });
    Build();
    WaitFor([this] { return m_ready == 1; });
  }

  void Build()
  {
    OnGui([this]
    { m_session->BuildRoute(Checkpoints(kTestRoute.front(), kTestRoute.back()), RouterDelegate::kNoTimeout); });
  }

  // Call it on the gui thread.
  void Rebuild()
  {
    m_session->RebuildRoute(kTestRoute.front(), [this](RoutesResult const &, RouterResultCode) { ++m_rebuilt; },
                            nullptr /* needMoreMapsCallback */, nullptr /* removeRouteCallback */,
                            RouterDelegate::kNoTimeout, SessionState::RouteRebuilding, true /* adjustToPrevRoute */);
  }

  // Call it on the gui thread: the variant waits there until the current task ends.
  void QueueVariant()
  {
    int const queued = m_steps->m_queued;
    m_steps->Allow(1);
    auto const deadline = steady_clock::now() + kRouteBuildingMaxDuration;
    while (m_steps->m_queued == queued)
    {
      TEST(steady_clock::now() < deadline, ("Timeout."));
      this_thread::sleep_for(chrono::milliseconds(1));
    }
  }

  template <class Fn>
  void OnGui(Fn && fn)
  {
    TimedSignal signal;
    GetPlatform().RunTask(Platform::Thread::Gui, [&]
    {
      fn();
      signal.Signal();
    });
    TEST(signal.WaitUntil(steady_clock::now() + kRouteBuildingMaxDuration), ("Gui thread timeout."));
  }

  // |pred| is called on the gui thread.
  template <class Fn>
  void WaitFor(Fn && pred)
  {
    auto const deadline = steady_clock::now() + kRouteBuildingMaxDuration;
    for (bool done = false; !done;)
    {
      TEST(steady_clock::now() < deadline, ("Timeout."));
      OnGui([&] { done = pred(); });
      if (!done)
        this_thread::sleep_for(chrono::milliseconds(1));
    }
  }

  shared_ptr<RouterSteps> m_steps = make_shared<RouterSteps>();
  // Used on the gui thread.
  int m_ready = 0;
  int m_rebuilt = 0;
  int m_extra = 0;
  int m_removed = 0;
  size_t m_routesCount = 0;
  size_t m_activeIdx = 0;
};

UNIT_CLASS_TEST(ExtraRoutesTest, ExtraRoutes_ArriveAfterMainRoute)
{
  Init(2 /* extraCount */);

  Route const * route = nullptr;
  OnGui([&]
  {
    TEST_EQUAL(m_extra, 0, ());
    TEST(m_session->IsNavigable(), ("Navigation can be started without waiting for other variants."));
    route = m_session->GetRoute();
  });

  for (int i = 1; i <= 2; ++i)
  {
    m_steps->Allow(1);
    WaitFor([&] { return m_extra == i; });
    OnGui([&]
    {
      TEST_EQUAL(m_routesCount, static_cast<size_t>(i + 1), ());
      TEST_EQUAL(m_activeIdx, 0, ());
      TEST_EQUAL(m_session->GetRoute(), route, ("The followed route is not replaced."));
      TEST_EQUAL(m_ready, 1, ("A late variant is not a new build."));
      TEST(m_session->IsNavigable(), ());
    });
  }

  m_steps->Allow(1);
  WaitFor([&] { return m_steps->m_finished == 1; });
  OnGui([&]
  {
    TEST_EQUAL(m_ready, 1, ());
    TEST_EQUAL(m_removed, 0, ());
  });
}

UNIT_CLASS_TEST(ExtraRoutesTest, ExtraRoutes_KeepSelection)
{
  Init(2 /* extraCount */);
  m_steps->Allow(1);
  WaitFor([&] { return m_extra == 1; });

  Route const * route = nullptr;
  OnGui([&]
  {
    TEST(m_session->SwapActiveAlternative(1), ());
    route = m_session->GetRoute();
    location::GpsInfo info;
    // Two points about 55 m apart give a direction, which is needed to look for a road.
    m_session->PushPositionAccumulator({0., 1.});
    m_session->PushPositionAccumulator({0., 1.0005});
    m_session->MatchLocationToRoadGraph(info);
  });

  m_steps->Allow(1);
  WaitFor([&] { return m_extra == 2; });
  OnGui([&]
  {
    TEST_EQUAL(m_routesCount, 3, ());
    TEST_EQUAL(m_activeIdx, 1, ());
    TEST_EQUAL(m_session->GetRoute(), route, ());
  });

  m_steps->Allow(1);
  WaitFor([&] { return m_steps->m_finished == 1; });
  TEST_EQUAL(m_steps->m_style.load(), RouteStyle::Main, ("The router isn't touched by the choice."));
  OnGui([&] { Rebuild(); });
  WaitFor([&] { return m_rebuilt == 1; });
  TEST_EQUAL(m_steps->m_style.load(), RouteStyle::Alternative, ());
}

UNIT_CLASS_TEST(ExtraRoutesTest, ExtraRoutes_CancelledByNavigation)
{
  Init(2 /* extraCount */);
  OnGui([&] { TEST(m_session->EnableFollowMode(), ()); });
  WaitFor([&] { return m_steps->m_cancelled == 1; });
  OnGui([&]
  {
    TEST_EQUAL(m_extra, 0, ());
    TEST_EQUAL(m_removed, 0, ());
    TEST(m_session->IsFollowing(), ());
    TEST(m_session->IsRouteValid(), ());
  });
}

UNIT_CLASS_TEST(ExtraRoutesTest, ExtraRoutes_StaleRequestDropped)
{
  Init(2 /* extraCount */);

  // A variant is queued for the busy gui thread, then a new request comes.
  OnGui([&]
  {
    QueueVariant();
    m_session->BuildRoute(Checkpoints(kTestRoute.front(), kTestRoute.back()), RouterDelegate::kNoTimeout);
  });
  WaitFor([&] { return m_ready == 2; });
  OnGui([&] { TEST_EQUAL(m_extra, 0, ()); });
  TEST_EQUAL(m_steps->m_cancelled, 1, ());

  m_steps->Allow(1);
  WaitFor([&] { return m_extra == 1; });
  OnGui([&] { TEST_EQUAL(m_routesCount, 2, ("Only the variant of the new request is added.")); });
}

// The same, but the search is not cancelled: only the id of the result tells that the variant is stale.
UNIT_CLASS_TEST(ExtraRoutesTest, ExtraRoutes_ForeignResultDropped)
{
  Init(2 /* extraCount */);
  OnGui([&]
  {
    QueueVariant();
    Route route;
    route.SetGeometry(kTestAltRoute.begin(), kTestAltRoute.end());
    FillSubroutesInfo(route);
    m_session->AssignRouteForTesting(std::move(route), RouterResultCode::NoError);
  });
  OnGui([&]
  {
    TEST_EQUAL(m_extra, 0, ());
    m_session->RouteCall([](RoutesResult const & result) { TEST_EQUAL(result.m_routes.size(), 1, ()); });
  });
}

UNIT_CLASS_TEST(ExtraRoutesTest, ExtraRoutes_CancelDropsQueued)
{
  Init(1 /* extraCount */);
  OnGui([&]
  {
    QueueVariant();
    // The router has nothing more to search for.
    m_steps->Allow(1);
    auto const deadline = steady_clock::now() + kRouteBuildingMaxDuration;
    while (m_steps->m_finished == 0)
    {
      TEST(steady_clock::now() < deadline, ("Timeout."));
      this_thread::sleep_for(chrono::milliseconds(1));
    }
    m_session->CancelExtraRoutes();
  });
  OnGui([&]
  {
    TEST_EQUAL(m_extra, 0, ());
    TEST(m_session->IsRouteValid(), ("The shown route stays."));
  });
}

// The user taps a variant of the old route when the main route of a rebuild is already on its way.
UNIT_CLASS_TEST(ExtraRoutesTest, ExtraRoutes_PickFromReplacedResultDropped)
{
  Init(1 /* extraCount */);
  m_steps->Allow(2);
  WaitFor([&] { return m_extra == 1 && m_steps->m_finished == 1; });

  OnGui([&]
  {
    Rebuild();
    // The main route is queued before the variant.
    QueueVariant();
    TEST_EQUAL(m_rebuilt, 0, ());
    TEST(m_session->SwapActiveAlternative(1), ());
  });
  m_steps->Allow(1);
  WaitFor([&] { return m_rebuilt == 1 && m_steps->m_finished == 2; });

  OnGui([&] { Rebuild(); });
  WaitFor([&] { return m_rebuilt == 2; });
  TEST_EQUAL(m_steps->m_style.load(), RouteStyle::Main, ("The new result has its main route selected."));
}

// The same tap, but there is no new route: the picked variant stays and the next rebuild keeps it.
UNIT_CLASS_TEST(ExtraRoutesTest, ExtraRoutes_PickKeptIfReplacementFails)
{
  Init(1 /* extraCount */);
  m_steps->Allow(2);
  WaitFor([&] { return m_extra == 1 && m_steps->m_finished == 1; });

  m_steps->m_noRoute = true;
  OnGui([&]
  {
    Rebuild();
    auto const deadline = steady_clock::now() + kRouteBuildingMaxDuration;
    while (m_steps->m_started != 2)
    {
      TEST(steady_clock::now() < deadline, ("Timeout."));
      this_thread::sleep_for(chrono::milliseconds(1));
    }
    TEST(m_session->SwapActiveAlternative(1), ());
  });
  m_steps->Allow(1);
  WaitFor([&] { return m_steps->m_finished == 2; });
  OnGui([&]
  {
    TEST_EQUAL(m_rebuilt, 0, ());
    TEST(m_session->IsRouteValid(), ());
    m_session->RouteCall([](RoutesResult const & result) { TEST_EQUAL(result.m_activeIdx, 1, ()); });
    m_steps->m_noRoute = false;
    Rebuild();
  });
  WaitFor([&] { return m_rebuilt == 1; });
  TEST_EQUAL(m_steps->m_style.load(), RouteStyle::Alternative, ());
}

// The rebuild is cancelled instead: the choice made meanwhile stays too.
UNIT_CLASS_TEST(ExtraRoutesTest, ExtraRoutes_PickKeptIfReplacementCancelled)
{
  Init(1 /* extraCount */);
  m_steps->Allow(2);
  WaitFor([&] { return m_extra == 1 && m_steps->m_finished == 1; });

  OnGui([&]
  {
    Rebuild();
    TEST(m_session->SwapActiveAlternative(1), ());
    m_session->CancelBuilding();
    Rebuild();
  });
  WaitFor([&] { return m_rebuilt == 1; });
  TEST_EQUAL(m_steps->m_style.load(), RouteStyle::Alternative, ());
}

// A rebuild because of closed roads clears the router's state, but not the choice.
UNIT_CLASS_TEST(ExtraRoutesTest, ExtraRoutes_PickKeptIfRoadBlockRebuildFails)
{
  Init(1 /* extraCount */);
  m_steps->Allow(2);
  WaitFor([&] { return m_extra == 1 && m_steps->m_finished == 1; });

  int const clears = m_steps->m_clears;
  m_steps->m_noRoute = true;
  OnGui([&]
  {
    TEST(m_session->SwapActiveAlternative(1), ());
    m_session->SetRoadBlocks({}, true /* rebuild */);
  });
  m_steps->Allow(1);
  WaitFor([&] { return m_steps->m_finished == 2; });
  TEST_EQUAL(m_steps->m_clears, clears + 1, ());
  TEST_EQUAL(m_steps->m_style.load(), RouteStyle::Alternative, ());
  OnGui([&] { m_session->RouteCall([](RoutesResult const & result) { TEST_EQUAL(result.m_activeIdx, 1, ()); }); });
}

// The user goes on along the old route while a new one is calculated because of closed roads.
UNIT_CLASS_TEST(ExtraRoutesTest, RoadBlocks_CalculationIsSeenWhileMoving)
{
  Init(0 /* extraCount */);
  m_steps->Allow(1);
  WaitFor([&] { return m_steps->m_finished == 1; });

  int failed = 0;
  m2::PointD const position(0., 2.);
  m_steps->m_noRoute = true;
  OnGui([&]
  {
    TEST(!m_session->IsCalculating(), ());
    m_session->SetRebuildFailedCallback([&](RouterResultCode code)
    {
      TEST_EQUAL(code, RouterResultCode::RouteNotFound, ());
      TEST(!m_session->IsCalculating(), ());
      ++failed;
    });
    TEST(m_session->EnableFollowMode(), ());
    m_session->SetRoadBlocks({}, true /* rebuild */);
    TEST(m_session->IsCalculating(), ());

    location::GpsInfo info;
    info.m_horizontalAccuracy = 5;
    info.m_latitude = mercator::YToLat(kTestRoute.front().y);
    info.m_longitude = mercator::XToLon(kTestRoute.front().x);
    m_session->SetUserCurrentPosition(kTestRoute.front());
    m_session->OnLocationPositionChanged(info);
    TEST(m_session->IsOnRoute(), ());
    TEST(!m_session->IsBuilding(), ());
    TEST(m_session->IsCalculating(), ());
  });
  m_steps->Allow(1);
  WaitFor([&] { return failed == 1; });

  // Once more, and again before the next position comes: from where the user is, not where the old route began.
  OnGui([&]
  {
    m_session->SetRoadBlocks({}, true /* rebuild */);
    m_session->SetUserCurrentPosition(position);
  });
  m_steps->Allow(1);
  WaitFor([&] { return failed == 2; });
  OnGui([&]
  {
    TEST(m_session->IsRebuildingOnly(), ());
    m_session->SetRoadBlocks({}, true /* rebuild */);
  });
  m_steps->Allow(1);
  WaitFor([&] { return failed == 3; });
  TEST_EQUAL(m_steps->m_start, position, ());
  TEST_EQUAL(m_removed, 0, ());

  OnGui([&] { m_session->SetRebuildFailedCallback(nullptr); });
}

// The main route is queued for the busy gui thread when the whole request is dropped.
UNIT_CLASS_TEST(ExtraRoutesTest, ExtraRoutes_CancelBuildingDropsMainRoute)
{
  Init(1 /* extraCount */);
  m_steps->Allow(2);
  WaitFor([&] { return m_extra == 1 && m_steps->m_finished == 1; });
  OnGui([&]
  {
    m_session->BuildRoute(Checkpoints(kTestRoute.front(), kTestRoute.back()), RouterDelegate::kNoTimeout);
    QueueVariant();
    m_session->CancelBuilding();
    TEST(!m_session->IsBuilding(), ());
  });
  OnGui([&]
  {
    TEST_EQUAL(m_ready, 1, ());
    TEST_EQUAL(m_extra, 1, ());
  });
}

UNIT_CLASS_TEST(ExtraRoutesTest, ExtraRoutes_CancelledByReset)
{
  Init(2 /* extraCount */);
  OnGui([&] { m_session->Reset(); });
  WaitFor([&] { return m_steps->m_cancelled == 1; });
  OnGui([&]
  {
    TEST_EQUAL(m_extra, 0, ());
    TEST(!m_session->IsRouteValid(), ());
  });
}

UNIT_CLASS_TEST(ExtraRoutesTest, ExtraRoutes_LateErrorKeepsMainRoute)
{
  Init(0 /* extraCount */, RouterSteps::End::ErrorCode);
  m_steps->Allow(1);
  WaitFor([&] { return m_steps->m_finished == 1; });
  // The next build runs only after everything of the first one is handled by the router thread.
  Build();
  WaitFor([&] { return m_ready == 2; });
  OnGui([&]
  {
    TEST_EQUAL(m_removed, 0, ("No error is reported."));
    TEST(m_session->IsRouteValid(), ());
  });
}

UNIT_CLASS_TEST(ExtraRoutesTest, ExtraRoutes_LateExceptionKeepsMainRoute)
{
  Init(0 /* extraCount */, RouterSteps::End::Exception);
  m_steps->Allow(1);
  WaitFor([&] { return m_steps->m_finished == 1; });
  Build();
  WaitFor([&] { return m_ready == 2; });
  OnGui([&]
  {
    TEST_EQUAL(m_removed, 0, ("No error is reported."));
    TEST(m_session->IsRouteValid(), ());
  });
}

class RouteStyleSessionTest : public ExtraRoutesTest
{
public:
  void InitStyles()
  {
    OnGui([this]
    {
      InitRoutingSession();
      m_session->SetRouter(make_unique<AllStylesRouter>(m_requested), nullptr);
      m_session->SetRoutingCallbacks([this](RoutesResult const &, RouterResultCode) { ++m_ready; },
                                     [this](RoutesResult const &, RouterResultCode) { ++m_rebuilt; },
                                     nullptr /* needMoreMapsCallback */, nullptr /* removeRouteCallback */);
    });
  }

  void BuildAndWait(RouteStyle style = RouteStyle::Main)
  {
    int const ready = m_ready;
    OnGui([&]
    { m_session->BuildRoute(Checkpoints(kTestRoute.front(), kTestRoute.back()), RouterDelegate::kNoTimeout, style); });
    WaitFor([&] { return m_ready == ready + 1; });
  }

  // |rebuild| is called on the gui thread.
  template <class Fn>
  void RebuildAndWait(Fn && rebuild)
  {
    int const rebuilt = m_rebuilt;
    OnGui(rebuild);
    WaitFor([&] { return m_rebuilt == rebuilt + 1; });
  }

  void Pick(RouteStyle style)
  {
    size_t idx = 0;
    m_session->RouteCall([&](RoutesResult const & result)
    {
      while (result.m_routes[idx].GetStyle() != style)
        ++idx;
    });
    if (style != m_session->GetRoute()->GetStyle())
      TEST(m_session->SwapActiveAlternative(idx), ());
  }

  // Written by the router thread, read when it's idle.
  vector<RouteStyle> m_requested;
};

UNIT_CLASS_TEST(RouteStyleSessionTest, Jams_CountOnEveryRoute)
{
  InitStyles();
  BuildAndWait();

  auto const testTimes = [this](double expectedS)
  {
    TEST_ALMOST_EQUAL_ABS(m_session->GetRoute()->GetTotalTimeSec(), expectedS, 0.01, ());
    m_session->RouteCall([&](RoutesResult const & result)
    {
      TEST_EQUAL(result.m_routes.size(), size(kAllStyles), ());
      for (auto const & route : result.m_routes)
        TEST_ALMOST_EQUAL_ABS(route.GetTotalTimeSec(), expectedS, 0.01, ());
    });
  };
  // 100 seconds along the whole route instead of the usual 10 after the first point.
  auto const findJam = [](RouteBase const & route)
  {
    double const lengthM = route.GetRouteSegments().back().GetDistFromBeginningMeters();
    return vector<RouteBase::Jam>{{0.0, lengthM, lengthM / 100.0}};
  };

  OnGui([&]
  {
    testTimes(15.0);
    TEST(m_session->SetJamsFinder(findJam), ());
    testTimes(105.0);
    TEST(!m_session->SetJamsFinder(findJam), ());
    Pick(RouteStyle::Fun);
    testTimes(105.0);
  });

  // The jams are known before the next route.
  BuildAndWait();
  OnGui([&]
  {
    testTimes(105.0);
    TEST(m_session->SetJamsFinder([](RouteBase const &) { return vector<RouteBase::Jam>(); }), ());
    testTimes(15.0);
  });
}

int64_t constexpr kDeparture = 1800000000;

// A made-up straight road to the north.
m2::PointD RoadPoint(double metres)
{
  return mercator::FromLatLon(41.0 + metres / 111195.0, 1.0);
}

// 5 km to the north at the calculated speed of 10 m/s.
class StraightRoadRouter : public IRouter
{
public:
  string GetName() const override { return "straight road"; }
  void ClearState() override {}
  void SetGuides(GuidesTracks && /* guides */) override {}

  RouterResultCode CalculateRoute(Checkpoints const & /* checkpoints */, m2::PointD const & /* startDirection */,
                                  bool /* adjust */, bool /* needAlternatives */, RouterDelegate const & /* delegate */,
                                  RoutesResult & result) override
  {
    vector<m2::PointD> points = {RoadPoint(0)};
    vector<double> times;
    for (int i = 0; i <= 50; ++i)
    {
      // As in the real routes the first segment is only a point.
      points.push_back(RoadPoint(100.0 * i));
      times.push_back(10.0 * i);
    }
    vector<RouteSegment> segments;
    RouteSegmentsFrom({}, points, {}, {}, segments);
    FillSegmentInfo(times, segments);

    Route route;
    route.SetGeometry(points.begin(), points.end());
    route.SetSubroutes(vector<Route::SubrouteAttrs>(
        {Route::SubrouteAttrs(geometry::PointWithAltitude(points.front(), 0),
                              geometry::PointWithAltitude(points.back(), 0), 0, segments.size())}));
    route.SetRouteSegments(std::move(segments));
    route.SetCalculatedTimes(std::move(times), kDeparture);
    result.MakeFrom(GetName(), std::move(route));
    return RouterResultCode::NoError;
  }

  bool FindClosestProjectionToRoad(m2::PointD const &, m2::PointD const &, double, EdgeProj &) override
  {
    return false;
  }
};

class LearningSessionTest : public ExtraRoutesTest
{
public:
  // The recorder uses |m_history|, which is destroyed before the session.
  ~LearningSessionTest()
  {
    OnGui([this] { m_session->SetDriveRecorder(nullptr); });
  }

  void Start()
  {
    OnGui([this]
    {
      InitRoutingSession();
      m_session->SetRouter(make_unique<StraightRoadRouter>(), nullptr);
      m_session->SetRoutingSettings(GetRoutingSettings(VehicleType::Car));
      m_session->SetDriveRecorder(make_unique<DriveRecorder>(m_history, [] {}));
      m_session->SetRoutingCallbacks([this](RoutesResult const &, RouterResultCode) { ++m_ready; },
                                     nullptr /* rebuildReadyCallback */, nullptr /* needMoreMapsCallback */,
                                     nullptr /* removeRouteCallback */);
      m_session->BuildRoute(Checkpoints(RoadPoint(0), RoadPoint(5000)), RouterDelegate::kNoTimeout);
    });
    WaitFor([this] { return m_ready == 1; });
    OnGui([this] { TEST(m_session->EnableFollowMode(), ()); });
  }

  location::GpsInfo MakeInfo(location::TLocationSource source) const
  {
    auto const point = RoadPoint(m_atM);
    location::GpsInfo info;
    info.m_source = source;
    info.m_latitude = mercator::YToLat(point.y);
    info.m_longitude = mercator::XToLon(point.x);
    info.m_horizontalAccuracy = 5;
    info.m_bearing = 0;
    info.m_timestamp = m_time;
    return info;
  }

  // Call it on the gui thread. A position every second.
  void MoveTo(double metres, double speedMpS, location::TLocationSource source)
  {
    while (m_atM < metres)
    {
      m_atM = min(metres, m_atM + speedMpS);
      m_time += 1.0;
      m_session->OnLocationPositionChanged(MakeInfo(source));
    }
  }

  DriveHistory m_history;
  double m_atM = 0.0;
  double m_time = kDeparture;
};

UNIT_CLASS_TEST(LearningSessionTest, DriveRecorder_SessionLearnsNothingFromEstimates)
{
  Start();
  OnGui([this]
  {
    MoveTo(1100, 10.0, location::EAndroidNative);
    string const before = m_history.Serialize();

    // Into a tunnel. The estimate is slow and yet too far: the car is found 1 km behind it.
    MoveTo(3000, 4.0, location::EPredictor);
    TEST_EQUAL(m_history.Serialize(), before, ());
    m_atM = 2000;
    m_time += 1.0;
    auto const found = MakeInfo(location::EAndroidNative);
    m_session->ReturnOnRoute(found);
    // The road is measured on a slightly different earth than it is made of.
    TEST_ALMOST_EQUAL_ABS(m_session->GetRoute()->GetCurrentDistanceFromBeginMeters(), 2000.0, 10.0, ());
    m_session->OnLocationPositionChanged(found);
    TEST_EQUAL(m_history.Serialize(), before, ());

    // The measured rest teaches again, at its own speed.
    MoveTo(3500, 5.0, location::EAndroidNative);
    TEST_NOT_EQUAL(m_history.Serialize(), before, ());
    auto const factor = [this](double atM)
    { return m_history.GetFactor(RoadPoint(atM), RoadPoint(atM + 500.0), ToLocalMoment(static_cast<int64_t>(m_time))); };
    TEST_GREATER(factor(2500), 1.05, ());

    // The trip has measured times at both ends.
    MoveTo(5000, 10.0, location::EAndroidNative);
    TEST_EQUAL(m_history.GetTrips().size(), 1, ());
  });
}

// The same drive with measured positions only, so that the test above can't pass for another reason.
UNIT_CLASS_TEST(LearningSessionTest, DriveRecorder_SessionLearnsFromMeasuredPositions)
{
  Start();
  OnGui([this]
  {
    MoveTo(1100, 10.0, location::EAndroidNative);
    string const before = m_history.Serialize();
    MoveTo(3000, 4.0, location::EAndroidNative);
    TEST_NOT_EQUAL(m_history.Serialize(), before, ());
  });
}

UNIT_CLASS_TEST(RouteStyleSessionTest, RouteStyle_RebuildsKeepIt)
{
  InitStyles();
  for (auto const style : kAllStyles)
  {
    BuildAndWait();
    TEST_EQUAL(m_requested.back(), RouteStyle::Main, ("A new route starts from the default."));

    // While planning: an odd and an even number of choices.
    OnGui([&]
    {
      Pick(RouteStyle::Fun);
      Pick(style);
    });
    RebuildAndWait([&] { m_session->SetRoadBlocks({}, true /* rebuild */); });
    TEST_EQUAL(m_requested.back(), style, ());

    // While navigating: leaving the route, closed roads.
    OnGui([&] { TEST(m_session->EnableFollowMode(), ()); });
    for (int i = 0; i < 2; ++i)
    {
      RebuildAndWait([&] { Rebuild(); });
      TEST_EQUAL(m_requested.back(), style, ());
      RebuildAndWait([&] { m_session->SetRoadBlocks({}, true /* rebuild */); });
      TEST_EQUAL(m_requested.back(), style, ());
      OnGui([&] { TEST_EQUAL(m_session->GetRoute()->GetStyle(), style, ()); });
    }
  }
}

UNIT_CLASS_TEST(RouteStyleSessionTest, RouteStyle_KeptForSameFinishOnly)
{
  InitStyles();
  BuildAndWait();
  OnGui([&]
  {
    Pick(RouteStyle::Relaxing);
    TEST_EQUAL(m_session->GetStyleFor(kTestRoute.back()), RouteStyle::Relaxing, ());
    TEST_EQUAL(m_session->GetStyleFor(kTestRoute.front()), RouteStyle::Main, ("Another destination."));
  });

  BuildAndWait(RouteStyle::Relaxing);
  TEST_EQUAL(m_requested.back(), RouteStyle::Relaxing, ());
  RebuildAndWait([&] { Rebuild(); });
  TEST_EQUAL(m_requested.back(), RouteStyle::Relaxing, ());

  OnGui([&]
  {
    m_session->Reset();
    TEST_EQUAL(m_session->GetStyleFor(kTestRoute.back()), RouteStyle::Main, ("The route is closed."));
  });
  BuildAndWait();
  TEST_EQUAL(m_requested.back(), RouteStyle::Main, ());
}

UNIT_CLASS_TEST(RouteStyleSessionTest, RouteStyle_FollowsFallback)
{
  InitStyles();
  BuildAndWait();
  OnGui([&]
  {
    Pick(RouteStyle::Fun);
    // The router has found the main route only.
    Route route;
    route.SetGeometry(kTestRoute.begin(), kTestRoute.end());
    FillSubroutesInfo(route);
    m_session->AssignRouteForTesting(std::move(route), RouterResultCode::NoError);
  });
  RebuildAndWait([&] { Rebuild(); });
  TEST_EQUAL(m_requested.back(), RouteStyle::Main, ());
}

UNIT_CLASS_TEST(RouteStyleSessionTest, RouteHeights_OfReplacedRouteAreDropped)
{
  InitStyles();
  BuildAndWait();
  auto const makeHeights = [] { return RouteHeights({0.0, 1000.0}, {0.0, 50.0}, {false}); };
  OnGui([&]
  {
    auto const first = m_session->GetRouteWeak();
    TEST(m_session->GetRoute()->GetHeights().GetAltitudes().empty(), ());

    // Another variant is chosen while the heights are being read.
    Pick(RouteStyle::Fun);
    TEST(first.expired(), ());
    TEST(!m_session->SetRouteHeights(first, makeHeights()), ());
    TEST(m_session->GetRoute()->GetHeights().GetAltitudes().empty(), ());

    auto const second = m_session->GetRouteWeak();
    TEST(m_session->SetRouteHeights(second, makeHeights()), ());
    TEST_EQUAL(m_session->GetRoute()->GetHeights().GetAltitudes().size(), 2, ());

    m_session->Reset();
    TEST(!m_session->SetRouteHeights(second, makeHeights()), ());
    TEST(!m_session->SetRouteHeights({}, makeHeights()), ());
  });
}
}  // namespace routing_session_test
