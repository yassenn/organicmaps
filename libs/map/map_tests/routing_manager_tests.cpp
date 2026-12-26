#include "testing/testing.hpp"

#include "map/framework.hpp"
#include "map/routing_mark.hpp"

#include "storage/routing_helpers.hpp"

#include "platform/gui_thread.hpp"
#include "platform/platform.hpp"
#include "platform/platform_tests_support/scoped_dir.hpp"

#include "geometry/mercator.hpp"

#include "base/file_name_utils.hpp"
#include "base/scope_guard.hpp"
#include "base/thread_safe_queue.hpp"

#include <algorithm>
#include <chrono>
#include <future>
#include <memory>
#include <optional>
#include <string>
#include <thread>
#include <utility>
#include <vector>

namespace routing_manager_tests
{
namespace
{
// Pump only this fixture's tasks, not callbacks left by earlier Framework instances.
class TestGuiThread final : public base::TaskLoop
{
public:
  PushResult Push(Task && task) override
  {
    m_tasks.Push(std::move(task));
    return {true, kNoId};
  }
  PushResult Push(Task const & task) override { return Push(Task(task)); }

  void RunNext()
  {
    Task task;
    m_tasks.WaitAndPop(task);
    task();
  }

private:
  threads::ThreadSafeQueue<Task> m_tasks;
};

void WaitForFileThread()
{
  std::promise<void> completed;
  auto future = completed.get_future();
  GetPlatform().RunTask(Platform::Thread::File, [&completed] { completed.set_value(); });
  future.wait();
}

bool LoadRoutePoints(RoutingManager & routingManager, TestGuiThread & guiThread)
{
  bool loaded = false;
  bool completed = false;
  // Failures may call back from the file thread, so always finish on the test GUI thread.
  routingManager.LoadRoutePoints([&](bool success)
  {
    GetPlatform().RunTask(Platform::Thread::Gui, [&, success]
    {
      loaded = success;
      completed = true;
    });
  });
  while (!completed)
    guiThread.RunNext();
  return loaded;
}

template <typename Fn>
void WithSavedRoute(Fn && fn)
{
  auto & platform = GetPlatform();
  auto const testSettingsDir = base::JoinPath(platform.WritableDir(), "routing_manager_save_load_test");
  platform::tests_support::ScopedDirCleanup settingsDir(testSettingsDir);

  auto testGuiThread = std::make_unique<TestGuiThread>();
  auto * guiThread = testGuiThread.get();
  platform.SetGuiThread(std::move(testGuiThread));
  SCOPE_GUARD(restoreGuiThread, [&platform] { platform.SetGuiThread(std::make_unique<platform::GuiThread>()); });

  // Initialize global settings before redirecting the saved route to its test directory.
  Framework framework(FrameworkParams(false /* m_enableDiffs */));
  auto const originalSettingsDir = platform.SettingsDir();
  platform.SetSettingsDir(testSettingsDir);
  SCOPE_GUARD(restoreSettingsDir, [&] { platform.SetSettingsDir(originalSettingsDir); });
  SCOPE_GUARD(drainFileThread, [] { WaitForFileThread(); });

  std::forward<Fn>(fn)(framework.GetRoutingManager(), framework.GetBookmarkManager(), *guiThread);
}

RouteMarkData MakeRoutePoint(RouteMarkType type, size_t intermediateIndex, double coord)
{
  RouteMarkData data;
  data.m_pointType = type;
  data.m_intermediateIndex = intermediateIndex;
  data.m_position = m2::PointD(coord, coord);
  return data;
}

RouteMarkData MakeRoutePointOnXAxis(RouteMarkType type, size_t intermediateIndex, double coord)
{
  auto point = MakeRoutePoint(type, intermediateIndex, coord);
  point.m_position.y = 0.0;
  return point;
}

size_t GetIntermediatePointsCount(std::vector<RouteMarkData> const & points)
{
  return std::count_if(points.begin(), points.end(),
                       [](RouteMarkData const & d) { return d.m_pointType == RouteMarkType::Intermediate; });
}

void FillRouteToLimit(RoutingManager & routingManager)
{
  TEST(routingManager.AddRoutePoint(MakeRoutePoint(RouteMarkType::Start, 0, 0.0), false /* optimize */), ());
  for (size_t i = 0; i < RoutePointsLayout::kMaxIntermediatePointsCount; ++i)
  {
    TEST(routingManager.AddRoutePoint(MakeRoutePoint(RouteMarkType::Intermediate, i, static_cast<double>(i + 1)),
                                      false /* optimize */),
         (i));
  }
  TEST(routingManager.AddRoutePoint(MakeRoutePoint(RouteMarkType::Finish, 0, 101.0), false /* optimize */), ());
}

void TestSavedRouteOrder(bool myPositionStart, size_t passedStops, bool hasCurrentPosition,
                         size_t intermediateCount = 3)
{
  WithSavedRoute([=](RoutingManager & routingManager, BookmarkManager & bookmarks, TestGuiThread & guiThread)
  {
    auto start = MakeRoutePoint(RouteMarkType::Start, 0, 1.0);
    start.m_title = "Start";
    start.m_subTitle = "Start subtitle";
    start.m_isMyPosition = myPositionStart;
    bookmarks.MyPositionMark().SetUserPosition(start.m_position, true /* hasPosition */);
    routingManager.AddRoutePoint(std::move(start), false /* optimize */);
    for (size_t i = 0; i < intermediateCount; ++i)
    {
      // Descending coordinates ensure that loading does not optimize the saved order.
      auto const coordinate = static_cast<double>(intermediateCount - i + 1);
      auto point = MakeRoutePoint(RouteMarkType::Intermediate, i, coordinate);
      point.m_title = "Stop " + std::to_string(i);
      point.m_subTitle = "Stop subtitle " + std::to_string(i);
      point.m_isPassed = i < passedStops;
      routingManager.AddRoutePoint(std::move(point), false /* optimize */);
    }
    auto finish = MakeRoutePoint(RouteMarkType::Finish, 0, 110.0);
    finish.m_title = "Finish";
    finish.m_subTitle = "Finish subtitle";
    routingManager.AddRoutePoint(std::move(finish), false /* optimize */);

    auto expected = routingManager.GetRoutePoints();
    expected.erase(expected.begin(), expected.begin() + passedStops);
    expected.front().m_pointType = RouteMarkType::Start;
    expected.front().m_intermediateIndex = 0;
    for (size_t i = 1; i + 1 < expected.size(); ++i)
      expected[i].m_intermediateIndex = i - 1;

    routingManager.SaveRoutePoints();
    routingManager.RemoveRoutePoints();
    m2::PointD const currentPosition(20.0, 20.0);
    bookmarks.MyPositionMark().SetUserPosition(currentPosition, hasCurrentPosition);
    bool const restoreMyPosition = myPositionStart && passedStops == 0;
    if (restoreMyPosition && hasCurrentPosition)
    {
      expected.front().m_position = currentPosition;
      expected.front().m_title.clear();
      expected.front().m_subTitle.clear();
    }

    TEST(LoadRoutePoints(routingManager, guiThread), ());

    auto const actual = routingManager.GetRoutePoints();
    TEST_EQUAL(actual.size(), expected.size(), ());
    for (size_t i = 0; i < actual.size(); ++i)
    {
      TEST(actual[i].m_pointType == expected[i].m_pointType, (i));
      TEST_EQUAL(actual[i].m_intermediateIndex, expected[i].m_intermediateIndex, (i));
      TEST_EQUAL(actual[i].m_position, expected[i].m_position, (i));
      TEST_EQUAL(actual[i].m_title, expected[i].m_title, (i));
      TEST_EQUAL(actual[i].m_subTitle, expected[i].m_subTitle, (i));
      TEST(!actual[i].m_isPassed, (i));
    }
    TEST_EQUAL(actual.front().m_isMyPosition, restoreMyPosition && hasCurrentPosition, ());
    TEST_EQUAL(actual.front().m_replaceWithMyPositionAfterRestart, restoreMyPosition && !hasCurrentPosition, ());

    WaitForFileThread();
    TEST(!routingManager.HasSavedRoutePoints(), ());
  });
}

void AddTestRoute(RoutingManager & manager, std::vector<double> const & stops)
{
  auto start = MakeRoutePointOnXAxis(RouteMarkType::Start, 0, -1.0);
  manager.AddRoutePoint(std::move(start), false /* optimize */);
  for (size_t i = 0; i < stops.size(); ++i)
  {
    auto point = MakeRoutePointOnXAxis(RouteMarkType::Intermediate, i, stops[i]);
    manager.AddRoutePoint(std::move(point), false /* optimize */);
  }
  manager.AddRoutePoint(MakeRoutePointOnXAxis(RouteMarkType::Finish, 0, 10.0), false /* optimize */);
}

std::vector<double> GetStopCoordinates(RoutingManager const & manager)
{
  std::vector<double> result;
  for (auto const & point : manager.GetRoutePoints())
    if (point.m_pointType == RouteMarkType::Intermediate)
      result.push_back(point.m_position.x);
  return result;
}

double GetRouteLengthMeters(RoutingManager const & manager)
{
  auto const points = manager.GetRoutePoints();
  double length = 0.0;
  for (size_t i = 1; i < points.size(); ++i)
    length += mercator::DistanceOnEarth(points[i - 1].m_position, points[i].m_position);
  return length;
}

// Returns the main route and one more variant, then goes on searching until it is cancelled.
class LateRouter : public routing::IRouter
{
public:
  LateRouter(std::promise<void> & variantQueued, std::promise<void> & cancelled)
    : m_variantQueued(variantQueued)
    , m_cancelled(cancelled)
  {}

  std::string GetName() const override { return "late"; }
  void ClearState() override {}
  void SetGuides(routing::GuidesTracks &&) override {}

  routing::RouterResultCode CalculateRoute(routing::Checkpoints const & checkpoints, m2::PointD const &, bool, bool,
                                           routing::RouterDelegate const & delegate,
                                           routing::RoutesResult & result) override
  {
    result.MakeFrom(GetName(), MakeRoute(checkpoints));
    delegate.OnRouteAdded(result);
    result.m_routes.emplace_back(MakeRoute(checkpoints));
    delegate.OnRouteAdded(result);
    m_variantQueued.set_value();

    while (!delegate.IsCancelled())
      std::this_thread::sleep_for(std::chrono::milliseconds(1));
    m_cancelled.set_value();
    return routing::RouterResultCode::NoError;
  }

  bool FindClosestProjectionToRoad(m2::PointD const &, m2::PointD const &, double, routing::EdgeProj &) override
  {
    return false;
  }

  static routing::Route MakeRoute(routing::Checkpoints const & checkpoints)
  {
    geometry::PointWithAltitude const start(checkpoints.GetStart(), 0);
    geometry::PointWithAltitude const finish(checkpoints.GetFinish(), 0);

    routing::Route route;
    std::vector<m2::PointD> const points = {start.GetPoint(), finish.GetPoint()};
    route.SetGeometry(points.begin(), points.end());
    std::vector<routing::RouteSegment> segments;
    segments.emplace_back(routing::Segment(0, 0, 0, true),
                          routing::turns::TurnItem(1, routing::turns::CarDirection::ReachedYourDestination), finish,
                          routing::RouteSegment::RoadNameInfo());
    segments.back().SetDistancesAndTime(1.0 /* distFromBeginningMeters */, 1.0 /* distFromBeginningMerc */,
                                        1.0 /* timeFromBeginningS */);
    route.SetRouteSegments(std::move(segments));
    route.SetSubroutes(
        std::vector<routing::Route::SubrouteAttrs>({routing::Route::SubrouteAttrs(start, finish, 0, 1)}));
    return route;
  }

private:
  std::promise<void> & m_variantQueued;
  std::promise<void> & m_cancelled;
};

// Builds ruler routes, which need no maps, and returns the results reported to the UI.
class RulerRouteBuilder
{
public:
  RulerRouteBuilder()
  {
    auto guiThread = std::make_unique<TestGuiThread>();
    m_guiThread = guiThread.get();
    GetPlatform().SetGuiThread(std::move(guiThread));

    m_framework.emplace(FrameworkParams(false /* m_enableDiffs */));
    auto & manager = GetManager();
    manager.Init(routing::CreateNumMwmIds(m_framework->GetStorage()));
    m_originalRouter = manager.GetLastUsedRouter();
    manager.SetRouter(routing::RouterType::Ruler);
    manager.SetRouteBuildingListener([this](routing::RouterResultCode code, storage::CountriesSet const &)
    { m_result = code; });
  }

  ~RulerRouteBuilder()
  {
    GetManager().SetLastUsedRouter(m_originalRouter);
    m_framework.reset();
    GetPlatform().SetGuiThread(std::make_unique<platform::GuiThread>());
  }

  RoutingManager & GetManager() { return m_framework->GetRoutingManager(); }
  Framework & GetFramework() { return *m_framework; }

  void Add(RouteMarkType type, m2::PointD const & position)
  {
    // The manager appends stops in the order they are added.
    auto point = MakeRoutePoint(type, 0 /* intermediateIndex */, 0.0);
    point.m_position = position;
    TEST(GetManager().AddRoutePoint(std::move(point), false /* optimize */), (position));
  }

  routing::RouterResultCode Build()
  {
    m_result.reset();
    GetManager().BuildRoute();
    while (!m_result)
      m_guiThread->RunNext();
    return *m_result;
  }

private:
  TestGuiThread * m_guiThread = nullptr;
  std::optional<Framework> m_framework;
  std::optional<routing::RouterResultCode> m_result;
  routing::RouterType m_originalRouter = routing::RouterType::Vehicle;
};

// Builds a route through |positions|, then adds each of |laterStops| before the finish and builds again, and finally
// removes as many first stops as |stopsToRemove|, building after each one. Returns one result per build.
std::vector<routing::RouterResultCode> BuildRoutes(std::vector<m2::PointD> const & positions,
                                                   std::vector<m2::PointD> const & laterStops,
                                                   size_t stopsToRemove = 0)
{
  RulerRouteBuilder builder;
  builder.Add(RouteMarkType::Start, positions.front());
  builder.Add(RouteMarkType::Finish, positions.back());
  for (size_t i = 1; i + 1 < positions.size(); ++i)
    builder.Add(RouteMarkType::Intermediate, positions[i]);

  std::vector<routing::RouterResultCode> results = {builder.Build()};
  for (auto const & stop : laterStops)
  {
    builder.Add(RouteMarkType::Intermediate, stop);
    results.push_back(builder.Build());
  }
  for (size_t i = 0; i < stopsToRemove; ++i)
  {
    builder.GetManager().RemoveRoutePoint(RouteMarkType::Intermediate, 0 /* intermediateIndex */);
    results.push_back(builder.Build());
  }
  return results;
}

routing::RouterResultCode BuildRouteThrough(std::vector<m2::PointD> const & positions)
{
  return BuildRoutes(positions, {} /* laterStops */).front();
}

// Returns the route of the requested style and the fun one, and records the request.
class StyleRouter : public routing::IRouter
{
public:
  explicit StyleRouter(routing::RouteStyle & requested) : m_requested(requested) {}

  std::string GetName() const override { return "style"; }
  void ClearState() override {}
  void SetGuides(routing::GuidesTracks &&) override {}
  void SetRouteStyle(routing::RouteStyle style) override { m_requested = style; }

  routing::RouterResultCode CalculateRoute(routing::Checkpoints const & checkpoints, m2::PointD const &, bool, bool,
                                           routing::RouterDelegate const &, routing::RoutesResult & result) override
  {
    auto route = LateRouter::MakeRoute(checkpoints);
    route.SetStyle(m_requested);
    result.MakeFrom(GetName(), std::move(route));
    route = LateRouter::MakeRoute(checkpoints);
    route.SetStyle(routing::RouteStyle::Fun);
    result.m_routes.emplace_back(std::move(route));
    return routing::RouterResultCode::NoError;
  }

  bool FindClosestProjectionToRoad(m2::PointD const &, m2::PointD const &, double, routing::EdgeProj &) override
  {
    return false;
  }

private:
  routing::RouteStyle & m_requested;
};
}  // namespace

UNIT_TEST(RoutingManager_AddedStopKeepsRouteStyle)
{
  WithSavedRoute([](RoutingManager & manager, BookmarkManager &, TestGuiThread & guiThread)
  {
    int built = 0;
    manager.SetRouteBuildingListener([&built](routing::RouterResultCode code, storage::CountriesSet const &)
    {
      TEST_EQUAL(code, routing::RouterResultCode::NoError, ());
      ++built;
    });
    routing::RouteStyle requested = routing::RouteStyle::Main;
    manager.RoutingSession().SetRouter(std::make_unique<StyleRouter>(requested), nullptr /* finder */);
    auto const build = [&]
    {
      int const expected = built + 1;
      manager.BuildRoute();
      while (built < expected)
        guiThread.RunNext();
    };

    manager.RemoveRoutePoints();
    manager.AddRoutePoint(MakeRoutePoint(RouteMarkType::Start, 0, 1.0), false /* optimize */);
    manager.AddRoutePoint(MakeRoutePoint(RouteMarkType::Finish, 0, 4.0), false /* optimize */);
    build();
    TEST_EQUAL(requested, routing::RouteStyle::Main, ());

    // The fun route is picked and followed, then a stop is added.
    TEST(manager.SwapActiveAlternative(1), ());
    TEST(manager.RoutingSession().EnableFollowMode(), ());
    manager.AddRoutePoint(MakeRoutePoint(RouteMarkType::Intermediate, 0, 2.0), false /* optimize */);
    build();
    TEST_EQUAL(requested, routing::RouteStyle::Fun, ());
    build();
    TEST_EQUAL(requested, routing::RouteStyle::Fun, ("The same route once more."));

    // Another destination.
    manager.AddRoutePoint(MakeRoutePoint(RouteMarkType::Finish, 0, 5.0), false /* optimize */);
    build();
    TEST_EQUAL(requested, routing::RouteStyle::Main, ());

    // The route is closed.
    TEST(manager.SwapActiveAlternative(1), ());
    manager.CloseRouting(false /* removeRoutePoints */);
    build();
    TEST_EQUAL(requested, routing::RouteStyle::Main, ());

    manager.RoutingSession().Reset();
    manager.SetRouteBuildingListener({});
  });
}

// The points are changed while the router looks for other variants, but the new route can't be built.
UNIT_TEST(RoutingManager_NoCurrentPositionCancelsExtraRoutes)
{
  WithSavedRoute([](RoutingManager & manager, BookmarkManager &, TestGuiThread & guiThread)
  {
    std::promise<void> variantQueued;
    std::promise<void> cancelled;
    std::vector<routing::RouterResultCode> codes;
    int extraRoutes = 0;
    manager.SetRouteBuildingListener([&codes](routing::RouterResultCode code, storage::CountriesSet const &)
    { codes.push_back(code); });
    manager.SetExtraRouteListener([&extraRoutes] { ++extraRoutes; });

    auto & session = manager.RoutingSession();
    session.SetRouter(std::make_unique<LateRouter>(variantQueued, cancelled), nullptr /* finder */);
    session.BuildRoute(routing::Checkpoints(m2::PointD(1.0, 1.0), m2::PointD(1.0, 1.1)),
                       routing::RouterDelegate::kNoTimeout);
    // The variant waits in the queue of the gui thread.
    TEST(variantQueued.get_future().wait_for(std::chrono::seconds(30)) == std::future_status::ready, ());
    while (codes.empty())
      guiThread.RunNext();
    TEST_EQUAL(codes, std::vector<routing::RouterResultCode>({routing::RouterResultCode::NoError}), ());
    TEST_EQUAL(extraRoutes, 0, ());

    auto start = MakeRoutePoint(RouteMarkType::Start, 0, 1.0);
    start.m_isMyPosition = true;
    manager.AddRoutePoint(std::move(start), false /* optimize */);
    manager.AddRoutePoint(MakeRoutePoint(RouteMarkType::Finish, 0, 2.0), false /* optimize */);
    manager.BuildRoute();
    TEST_EQUAL(codes.back(), routing::RouterResultCode::NoCurrentPosition, ());
    TEST(cancelled.get_future().wait_for(std::chrono::seconds(30)) == std::future_status::ready, ());

    bool drained = false;
    GetPlatform().RunTask(Platform::Thread::Gui, [&drained] { drained = true; });
    while (!drained)
      guiThread.RunNext();
    TEST_EQUAL(extraRoutes, 0, ("A variant of the former route must not be shown."));

    session.Reset();
    manager.SetRouteBuildingListener({});
    manager.SetExtraRouteListener({});
  });
}

UNIT_TEST(RoutingManager_ReverseRoutePointsRequiresBothEndpoints)
{
  Framework framework(FrameworkParams(false /* m_enableDiffs */));
  auto & manager = framework.GetRoutingManager();

  TEST(!manager.ReverseRoutePoints(), ());

  manager.AddRoutePoint(MakeRoutePoint(RouteMarkType::Start, 0, 1.0), false /* optimize */);
  manager.AddRoutePoint(MakeRoutePoint(RouteMarkType::Intermediate, 0, 2.0), false /* optimize */);
  auto const startAndStop = manager.GetRoutePoints();
  TEST(!manager.ReverseRoutePoints(), ());
  auto const afterMissingFinish = manager.GetRoutePoints();
  TEST_EQUAL(afterMissingFinish.size(), startAndStop.size(), ());
  for (size_t i = 0; i < startAndStop.size(); ++i)
  {
    TEST(afterMissingFinish[i].m_pointType == startAndStop[i].m_pointType, (i));
    TEST_EQUAL(afterMissingFinish[i].m_position, startAndStop[i].m_position, (i));
  }

  manager.RemoveRoutePoints();
  manager.AddRoutePoint(MakeRoutePoint(RouteMarkType::Intermediate, 0, 2.0), false /* optimize */);
  manager.AddRoutePoint(MakeRoutePoint(RouteMarkType::Finish, 0, 3.0), false /* optimize */);
  auto const stopAndFinish = manager.GetRoutePoints();
  TEST(!manager.ReverseRoutePoints(), ());
  auto const afterMissingStart = manager.GetRoutePoints();
  TEST_EQUAL(afterMissingStart.size(), stopAndFinish.size(), ());
  for (size_t i = 0; i < stopAndFinish.size(); ++i)
  {
    TEST(afterMissingStart[i].m_pointType == stopAndFinish[i].m_pointType, (i));
    TEST_EQUAL(afterMissingStart[i].m_position, stopAndFinish[i].m_position, (i));
  }
}

UNIT_TEST(RoutingManager_ReverseRoutePointsReversesEntireRoute)
{
  Framework framework(FrameworkParams(false /* m_enableDiffs */));
  auto & manager = framework.GetRoutingManager();

  auto start = MakeRoutePoint(RouteMarkType::Start, 0, 1.0);
  start.m_title = "Start";
  start.m_isMyPosition = true;
  manager.AddRoutePoint(std::move(start), false /* optimize */);
  for (size_t i = 0; i < 3; ++i)
  {
    auto stop = MakeRoutePoint(RouteMarkType::Intermediate, i, static_cast<double>(i + 2));
    stop.m_title = "Stop " + std::to_string(i);
    manager.AddRoutePoint(std::move(stop), false /* optimize */);
  }
  auto finish = MakeRoutePoint(RouteMarkType::Finish, 0, 5.0);
  finish.m_title = "Finish";
  manager.AddRoutePoint(std::move(finish), false /* optimize */);
  {
    RoutePointsLayout layout(framework.GetBookmarkManager());
    layout.PassRoutePoint(RouteMarkType::Intermediate, 0);
  }

  TEST(manager.ReverseRoutePoints(), ());
  auto const reversed = manager.GetRoutePoints();
  TEST_EQUAL(reversed.size(), 5, ());
  for (size_t i = 0; i < reversed.size(); ++i)
  {
    TEST_EQUAL(reversed[i].m_position, m2::PointD(5.0 - i, 5.0 - i), (i));
    TEST(!reversed[i].m_isPassed, (i));
    TEST_EQUAL(reversed[i].m_isVisible, i != reversed.size() - 1, (i));
    if (i > 0 && i + 1 < reversed.size())
    {
      TEST(reversed[i].m_pointType == RouteMarkType::Intermediate, (i));
      TEST_EQUAL(reversed[i].m_intermediateIndex, i - 1, (i));
      TEST_EQUAL(reversed[i].m_title, "Stop " + std::to_string(3 - i), (i));
    }
  }
  TEST(reversed.front().m_pointType == RouteMarkType::Start, ());
  TEST_EQUAL(reversed.front().m_title, "Finish", ());
  TEST(reversed.back().m_pointType == RouteMarkType::Finish, ());
  TEST_EQUAL(reversed.back().m_title, "Start", ());
  TEST(reversed.back().m_isMyPosition, ());

  TEST(manager.ReverseRoutePoints(), ());
  auto const originalOrder = manager.GetRoutePoints();
  for (size_t i = 0; i < originalOrder.size(); ++i)
    TEST_EQUAL(originalOrder[i].m_position, m2::PointD(i + 1.0, i + 1.0), (i));
}

UNIT_TEST(RoutingManager_ReverseRoutePointsWithNoStops)
{
  Framework framework(FrameworkParams(false /* m_enableDiffs */));
  auto & manager = framework.GetRoutingManager();
  manager.AddRoutePoint(MakeRoutePoint(RouteMarkType::Start, 0, 1.0), false /* optimize */);
  manager.AddRoutePoint(MakeRoutePoint(RouteMarkType::Finish, 0, 2.0), false /* optimize */);

  TEST(manager.ReverseRoutePoints(), ());
  auto const points = manager.GetRoutePoints();
  TEST_EQUAL(points.size(), 2, ());
  TEST(points[0].m_pointType == RouteMarkType::Start, ());
  TEST_EQUAL(points[0].m_position, m2::PointD(2.0, 2.0), ());
  TEST(points[1].m_pointType == RouteMarkType::Finish, ());
  TEST_EQUAL(points[1].m_position, m2::PointD(1.0, 1.0), ());
}

UNIT_TEST(RoutingManager_SwapStartAndFinishKeepsStops)
{
  double constexpr kStart = 1.0;
  double constexpr kFinish = 100.0;
  enum class MyPosition { None, Start, Finish };

  for (auto const myPosition : {MyPosition::None, MyPosition::Start, MyPosition::Finish})
  {
    for (size_t stopsCount : {0, 1, 3})
    {
      Framework framework(FrameworkParams(false /* m_enableDiffs */));
      auto & manager = framework.GetRoutingManager();

      std::vector<double> expected = {kFinish};
      auto start = MakeRoutePoint(RouteMarkType::Start, 0, kStart);
      start.m_isMyPosition = myPosition == MyPosition::Start;
      manager.AddRoutePoint(std::move(start), false /* optimize */);
      for (size_t i = 0; i < stopsCount; ++i)
      {
        double const coord = 10.0 * (i + 1);
        manager.AddRoutePoint(MakeRoutePoint(RouteMarkType::Intermediate, i, coord), false /* optimize */);
        expected.push_back(coord);
      }
      auto finish = MakeRoutePoint(RouteMarkType::Finish, 0, kFinish);
      finish.m_isMyPosition = myPosition == MyPosition::Finish;
      manager.AddRoutePoint(std::move(finish), false /* optimize */);
      expected.push_back(kStart);

      TEST(manager.SwapStartAndFinish(), ());

      auto const points = manager.GetRoutePoints();
      std::vector<double> actual;
      for (auto const & point : points)
        actual.push_back(point.m_position.x);
      TEST_EQUAL(actual, expected, (static_cast<int>(myPosition), stopsCount));
      TEST(points.front().m_pointType == RouteMarkType::Start, ());
      TEST(points.back().m_pointType == RouteMarkType::Finish, ());
      TEST_EQUAL(points.front().m_isMyPosition, myPosition == MyPosition::Finish, ());
      TEST_EQUAL(points.back().m_isMyPosition, myPosition == MyPosition::Start, ());
      for (auto const & point : points)
        TEST_EQUAL(point.m_isVisible, !point.m_isMyPosition, ());
      for (size_t i = 0; i < stopsCount; ++i)
      {
        TEST(points[i + 1].m_pointType == RouteMarkType::Intermediate, (i));
        TEST_EQUAL(points[i + 1].m_intermediateIndex, i, ());
      }
    }
  }
}

UNIT_TEST(RoutingManager_SwapStartAndFinishRequiresBothEndpoints)
{
  Framework framework(FrameworkParams(false /* m_enableDiffs */));
  auto & manager = framework.GetRoutingManager();
  TEST(!manager.SwapStartAndFinish(), ());

  for (auto const type : {RouteMarkType::Start, RouteMarkType::Finish})
  {
    manager.RemoveRoutePoints();
    manager.AddRoutePoint(MakeRoutePoint(type, 0, 1.0), false /* optimize */);
    manager.AddRoutePoint(MakeRoutePoint(RouteMarkType::Intermediate, 0, 2.0), false /* optimize */);
    TEST(!manager.SwapStartAndFinish(), ());

    auto const points = manager.GetRoutePoints();
    TEST_EQUAL(points.size(), 2, ());
    auto const & end = type == RouteMarkType::Start ? points.front() : points.back();
    TEST(end.m_pointType == type, ());
    TEST_EQUAL(end.m_position.x, 1.0, ());
  }
}

// The calls that RoutingController.setStartPoint() makes on Android.
void PickStart(RoutingManager & manager, RouteMarkData const & point)
{
  manager.AddRoutePoint(RouteMarkData(point), true /* optimize */);
  auto const finish = manager.GetRoutePoints().back();
  manager.AddRoutePoint(RouteMarkData(point), true /* optimize */);
  if (finish.m_pointType == RouteMarkType::Finish)
    manager.AddRoutePoint(RouteMarkData(finish), true /* optimize */);
}

// The calls that RoutingController.setEndPoint() makes on Android.
void PickFinish(RoutingManager & manager, RouteMarkData const & point)
{
  auto const points = manager.GetRoutePoints();
  manager.AddRoutePoint(RouteMarkData(point), true /* optimize */);
  if (!points.empty() && points.front().m_pointType == RouteMarkType::Start)
    manager.AddRoutePoint(RouteMarkData(points.front()), true /* optimize */);
  manager.AddRoutePoint(RouteMarkData(point), true /* optimize */);
}

enum class PickWay
{
  Start,
  Finish,
  ReplaceStart,
  ReplaceFinish,
  Append
};

UNIT_TEST(RoutingManager_MyPositionAtBothEndsKeepsAllPoints)
{
  double constexpr kPickedBefore = 1.0;
  double constexpr kCurrent = 2.0;
  double constexpr kOtherEnd = 100.0;

  for (auto const way :
       {PickWay::Start, PickWay::Finish, PickWay::ReplaceStart, PickWay::ReplaceFinish, PickWay::Append})
  {
    bool const pickStart = way == PickWay::Start || way == PickWay::ReplaceStart;
    for (size_t stopsCount : {0, 1, 3})
    {
      Framework framework(FrameworkParams(false /* m_enableDiffs */));
      auto & manager = framework.GetRoutingManager();
      framework.GetBookmarkManager().MyPositionMark().SetUserPosition({kCurrent, kCurrent}, true /* hasPosition */);

      // The current position is the end that is not going to be picked.
      auto start = MakeRoutePoint(RouteMarkType::Start, 0, pickStart ? kOtherEnd : kPickedBefore);
      start.m_isMyPosition = !pickStart;
      manager.AddRoutePoint(std::move(start), false /* optimize */);
      std::vector<double> expectedStops;
      for (size_t i = 0; i < stopsCount; ++i)
      {
        double const coord = 10.0 * (i + 1);
        manager.AddRoutePoint(MakeRoutePoint(RouteMarkType::Intermediate, i, coord), false /* optimize */);
        expectedStops.push_back(coord);
      }
      auto finish = MakeRoutePoint(RouteMarkType::Finish, 0, pickStart ? kPickedBefore : kOtherEnd);
      finish.m_isMyPosition = pickStart;
      manager.AddRoutePoint(std::move(finish), false /* optimize */);

      auto myPosition = MakeRoutePoint(pickStart ? RouteMarkType::Start : RouteMarkType::Finish, 0, kCurrent);
      myPosition.m_isMyPosition = true;
      myPosition.m_title = "Current position";
      switch (way)
      {
      case PickWay::Start: PickStart(manager, myPosition); break;
      case PickWay::Finish: PickFinish(manager, myPosition); break;
      case PickWay::ReplaceStart:
      case PickWay::ReplaceFinish:
      {
        auto const type = myPosition.m_pointType;
        manager.ReplaceRoutePoint(type, 0 /* intermediateIndex */, std::move(myPosition));
        break;
      }
      case PickWay::Append:
        TEST(manager.ContinueRouteToPoint(std::move(myPosition)), ());
        expectedStops.push_back(kOtherEnd);
        break;
      }

      auto const points = manager.GetRoutePoints();
      TEST_EQUAL(GetStopCoordinates(manager), expectedStops, (static_cast<int>(way), stopsCount));
      TEST_EQUAL(points.size(), expectedStops.size() + 2, (static_cast<int>(way), stopsCount));
      // The start follows the current position, the finish stays where the current position was when it was picked.
      TEST(points.front().m_pointType == RouteMarkType::Start, ());
      TEST(points.front().m_isMyPosition, ());
      TEST(points.back().m_pointType == RouteMarkType::Finish, ());
      TEST(!points.back().m_isMyPosition, ());
      TEST(points.back().m_isVisible, ());
      TEST_EQUAL(points.back().m_position, m2::PointD(kCurrent, kCurrent), ());
      TEST_EQUAL(points.back().m_title, "Current position", ());
    }
  }
}

UNIT_TEST(RoutingManager_MyPositionAtBothEndsBuildsOnlyWithStops)
{
  for (bool const pickStart : {true, false})
  {
    for (bool const hasStop : {true, false})
    {
      RulerRouteBuilder builder;
      auto & manager = builder.GetManager();
      m2::PointD const current(2.0, 2.0);
      builder.GetFramework().GetBookmarkManager().MyPositionMark().SetUserPosition(current, true /* hasPosition */);

      // The other end was picked before the current position changed.
      auto otherEnd = MakeRoutePoint(pickStart ? RouteMarkType::Finish : RouteMarkType::Start, 0, 1.0);
      otherEnd.m_isMyPosition = true;
      manager.AddRoutePoint(std::move(otherEnd), false /* optimize */);
      builder.Add(pickStart ? RouteMarkType::Start : RouteMarkType::Finish, {50.0, 50.0});
      if (hasStop)
        builder.Add(RouteMarkType::Intermediate, {10.0, 10.0});

      auto myPosition = MakeRoutePoint(pickStart ? RouteMarkType::Start : RouteMarkType::Finish, 0, 2.0);
      myPosition.m_isMyPosition = true;
      if (pickStart)
        PickStart(manager, myPosition);
      else
        PickFinish(manager, myPosition);

      TEST_EQUAL(builder.Build(), hasStop ? routing::RouterResultCode::NoError : routing::RouterResultCode::Cancelled,
                 (pickStart, hasStop));
      TEST_EQUAL(manager.GetRoutePointsCount(), hasStop ? 3 : 2, ());
    }
  }
}

enum class MyPositionPick
{
  AddStop,
  ReplaceSecondStop,
  Append,
  Start,
  Finish
};

struct MyPositionPickCase
{
  MyPositionPick m_pick;
  // Index of the point of the plan {0, 10, 20, 100} that is the current position already.
  size_t m_oldIndex;
  std::vector<double> m_expected;
  // Index of the only point that follows the current position after the pick.
  size_t m_followingIndex;
};

// Picks the current position once more, like RoutingController does on Android, and checks that no point is lost.
void TestMyPositionPick(MyPositionPickCase const & c, bool hasPosition)
{
  double constexpr kPickedBefore = 1.0;
  double constexpr kCurrent = 2.0;
  std::vector<double> plan = {0, 10, 20, 100};
  plan[c.m_oldIndex] = kPickedBefore;

  Framework framework(FrameworkParams(false /* m_enableDiffs */));
  auto & manager = framework.GetRoutingManager();
  if (hasPosition)
    framework.GetBookmarkManager().MyPositionMark().SetUserPosition({kCurrent, kCurrent}, true /* hasPosition */);

  for (size_t const i : {0, 3, 1, 2})
  {
    auto const type = i == 0 ? RouteMarkType::Start : i == 3 ? RouteMarkType::Finish : RouteMarkType::Intermediate;
    auto point = MakeRoutePoint(type, 0 /* intermediateIndex */, plan[i]);
    point.m_isMyPosition = i == c.m_oldIndex;
    TEST(manager.AddRoutePoint(std::move(point), false /* optimize */), ());
  }

  auto myPosition = MakeRoutePoint(RouteMarkType::Intermediate, 0 /* intermediateIndex */, kCurrent);
  myPosition.m_isMyPosition = true;
  myPosition.m_title = "Current position";
  switch (c.m_pick)
  {
  case MyPositionPick::AddStop: TEST(manager.AddRoutePoint(std::move(myPosition), true /* optimize */), ()); break;
  case MyPositionPick::ReplaceSecondStop:
    manager.ReplaceRoutePoint(RouteMarkType::Intermediate, 1 /* intermediateIndex */, std::move(myPosition));
    break;
  case MyPositionPick::Append:
    myPosition.m_pointType = RouteMarkType::Finish;
    TEST(manager.ContinueRouteToPoint(std::move(myPosition)), ());
    break;
  case MyPositionPick::Start:
    myPosition.m_pointType = RouteMarkType::Start;
    PickStart(manager, myPosition);
    break;
  case MyPositionPick::Finish:
    myPosition.m_pointType = RouteMarkType::Finish;
    PickFinish(manager, myPosition);
    break;
  }

  auto const points = manager.GetRoutePoints();
  std::vector<double> coordinates;
  for (auto const & point : points)
    coordinates.push_back(point.m_position.x);
  TEST_EQUAL(coordinates, c.m_expected, (static_cast<int>(c.m_pick), c.m_oldIndex, hasPosition));

  for (size_t i = 0; i < points.size(); ++i)
  {
    bool const isFollowing = i == c.m_followingIndex;
    TEST_EQUAL(points[i].m_isMyPosition, isFollowing, (static_cast<int>(c.m_pick), c.m_oldIndex, i));
    TEST_EQUAL(points[i].m_isVisible, !isFollowing, (static_cast<int>(c.m_pick), c.m_oldIndex, i));
    if (points[i].m_position.x == kCurrent)
      TEST_EQUAL(points[i].m_title, "Current position", (static_cast<int>(c.m_pick), c.m_oldIndex, i));
    if (i == 0)
      TEST(points[i].m_pointType == RouteMarkType::Start, ());
    else if (i + 1 == points.size())
      TEST(points[i].m_pointType == RouteMarkType::Finish, ());
    else
      TEST(points[i].m_pointType == RouteMarkType::Intermediate && points[i].m_intermediateIndex == i - 1, (i));
  }
}

UNIT_TEST(RoutingManager_MyPositionPickedAsStopKeepsAllPoints)
{
  for (auto const & c : {
           MyPositionPickCase{MyPositionPick::AddStop, 0, {1, 2, 10, 20, 100}, 0},
           MyPositionPickCase{MyPositionPick::AddStop, 1, {0, 2, 2, 20, 100}, 1},
           MyPositionPickCase{MyPositionPick::AddStop, 3, {0, 10, 20, 2, 2}, 3},
           MyPositionPickCase{MyPositionPick::ReplaceSecondStop, 0, {1, 10, 2, 100}, 0},
           MyPositionPickCase{MyPositionPick::ReplaceSecondStop, 1, {0, 2, 2, 100}, 2},
           MyPositionPickCase{MyPositionPick::ReplaceSecondStop, 2, {0, 10, 2, 100}, 2},
           MyPositionPickCase{MyPositionPick::ReplaceSecondStop, 3, {0, 10, 2, 2}, 2},
       })
    for (bool const hasPosition : {true, false})
      TestMyPositionPick(c, hasPosition);
}

UNIT_TEST(RoutingManager_MyPositionPickedAsEndKeepsStops)
{
  for (auto const & c : {
           MyPositionPickCase{MyPositionPick::Start, 1, {2, 2, 20, 100}, 0},
           MyPositionPickCase{MyPositionPick::Start, 2, {2, 10, 2, 100}, 0},
           MyPositionPickCase{MyPositionPick::Finish, 1, {0, 2, 20, 2}, 3},
           MyPositionPickCase{MyPositionPick::Finish, 2, {0, 10, 2, 2}, 3},
           MyPositionPickCase{MyPositionPick::Append, 0, {1, 10, 20, 100, 2}, 0},
           MyPositionPickCase{MyPositionPick::Append, 1, {0, 2, 20, 100, 2}, 4},
           MyPositionPickCase{MyPositionPick::Append, 3, {0, 10, 20, 2, 2}, 4},
       })
    for (bool const hasPosition : {true, false})
      TestMyPositionPick(c, hasPosition);
}

UNIT_TEST(RoutingManager_FixedMyPositionStopWorksWhenRebuilding)
{
  RulerRouteBuilder builder;
  auto & manager = builder.GetManager();
  auto & bookmarks = builder.GetFramework().GetBookmarkManager();
  auto const moveTo = [&bookmarks](double coord)
  { bookmarks.MyPositionMark().SetUserPosition({coord, coord}, true /* hasPosition */); };
  auto const pass = [&bookmarks](RouteMarkType type)
  { RoutePointsLayout(bookmarks).PassRoutePoint(type, 0 /* intermediateIndex */); };
  auto const makeMyPosition = [](RouteMarkType type)
  {
    auto point = MakeRoutePoint(type, 0 /* intermediateIndex */, 2.0);
    point.m_isMyPosition = true;
    return point;
  };

  moveTo(2.0);
  manager.AddRoutePoint(makeMyPosition(RouteMarkType::Start), false /* optimize */);
  builder.Add(RouteMarkType::Finish, {50.0, 50.0});
  builder.Add(RouteMarkType::Intermediate, {10.0, 10.0});
  builder.Add(RouteMarkType::Intermediate, {20.0, 20.0});
  manager.ReplaceRoutePoint(RouteMarkType::Intermediate, 1, makeMyPosition(RouteMarkType::Intermediate));
  TEST_EQUAL(builder.Build(), routing::RouterResultCode::NoError, ());
  TEST_EQUAL(GetStopCoordinates(manager), (std::vector<double>{10, 2}), ());

  // Rebuild on the way, after passing the start.
  moveTo(5.0);
  pass(RouteMarkType::Start);
  TEST_EQUAL(builder.Build(), routing::RouterResultCode::NoError, ());
  TEST_EQUAL(GetStopCoordinates(manager), (std::vector<double>{10, 2}), ());

  // Pass the first stop, and then the fixed one.
  moveTo(10.0);
  pass(RouteMarkType::Intermediate);
  TEST_EQUAL(builder.Build(), routing::RouterResultCode::NoError, ());
  TEST_EQUAL(GetStopCoordinates(manager), (std::vector<double>{2}), ());
  moveTo(3.0);
  pass(RouteMarkType::Intermediate);
  TEST_EQUAL(builder.Build(), routing::RouterResultCode::NoError, ());
  TEST_EQUAL(manager.GetRoutePointsCount(), 2, ());
  TEST(manager.GetRoutePoints().front().m_isMyPosition, ());

  // A stop right after the start is the same place twice in a row, and the points stay in the plan.
  moveTo(2.0);
  manager.AddRoutePoint(makeMyPosition(RouteMarkType::Intermediate), true /* optimize */);
  TEST_EQUAL(builder.Build(), routing::RouterResultCode::Cancelled, ());
  TEST_EQUAL(manager.GetRoutePointsCount(), 3, ());

  bookmarks.MyPositionMark().SetUserPosition({2.0, 2.0}, false /* hasPosition */);
  TEST_EQUAL(builder.Build(), routing::RouterResultCode::NoCurrentPosition, ());
  TEST_EQUAL(manager.GetRoutePointsCount(), 3, ());
}

UNIT_TEST(RoutingManager_MoveSingleRoutePointBetweenEndpoints)
{
  Framework framework(FrameworkParams(false /* m_enableDiffs */));
  auto & manager = framework.GetRoutingManager();
  auto point = MakeRoutePoint(RouteMarkType::Start, 0, 1.0);
  point.m_title = "Only point";
  manager.AddRoutePoint(std::move(point), false /* optimize */);
  auto const getMarkId = [&framework]
  {
    RoutePointsLayout layout(framework.GetBookmarkManager());
    return layout.GetRoutePoints().front()->GetId();
  };
  auto const markId = getMarkId();

  manager.MoveRoutePoint(0, 1);
  auto const finish = manager.GetRoutePoints();
  TEST_EQUAL(finish.size(), 1, ());
  TEST(finish.front().m_pointType == RouteMarkType::Finish, ());
  TEST_EQUAL(finish.front().m_position, m2::PointD(1.0, 1.0), ());
  TEST_EQUAL(finish.front().m_title, "Only point", ());
  TEST_EQUAL(getMarkId(), markId, ());

  manager.MoveRoutePoint(1, 0);
  auto const start = manager.GetRoutePoints();
  TEST_EQUAL(start.size(), 1, ());
  TEST(start.front().m_pointType == RouteMarkType::Start, ());
  TEST_EQUAL(start.front().m_position, m2::PointD(1.0, 1.0), ());
  TEST_EQUAL(getMarkId(), markId, ());

  // Empty endpoint cells can also be dragged onto the existing point.
  manager.MoveRoutePoint(1, 0);
  auto const finishFromEmptyStart = manager.GetRoutePoints();
  TEST(finishFromEmptyStart.front().m_pointType == RouteMarkType::Finish, ());
  TEST_EQUAL(getMarkId(), markId, ());

  manager.MoveRoutePoint(0, 1);
  auto const startFromEmptyFinish = manager.GetRoutePoints();
  TEST(startFromEmptyFinish.front().m_pointType == RouteMarkType::Start, ());
  TEST_EQUAL(getMarkId(), markId, ());
}

UNIT_TEST(RoutingManager_OptimizationWithIncompleteRoute)
{
  Framework framework(FrameworkParams(false /* m_enableDiffs */));
  auto & manager = framework.GetRoutingManager();

  TEST(!manager.OptimizeRoutePoints(), ());
  manager.AddRoutePoint(MakeRoutePointOnXAxis(RouteMarkType::Start, 0, -1.0), false /* optimize */);
  manager.AddRoutePoint(MakeRoutePointOnXAxis(RouteMarkType::Intermediate, 0, 2.0), false /* optimize */);
  TEST(!manager.OptimizeRoutePoints(), ());
  manager.AddRoutePoint(MakeRoutePointOnXAxis(RouteMarkType::Finish, 0, 10.0), false /* optimize */);
  TEST(!manager.OptimizeRoutePoints(), ());
  TEST_EQUAL(GetStopCoordinates(manager), (std::vector<double>{2}), ());
}

UNIT_TEST(RoutingManager_OptimizationCannotChangeWhileFollowing)
{
  Framework framework(FrameworkParams(false /* m_enableDiffs */));
  auto & manager = framework.GetRoutingManager();

  AddTestRoute(manager, {3, 1, 2});
  manager.RoutingSession().SetState(routing::SessionState::RouteNotStarted);
  TEST(manager.RoutingSession().EnableFollowMode(), ());
  TEST(manager.IsRoutingFollowing(), ());
  TEST(!manager.OptimizeRoutePoints(), ());
  TEST_EQUAL(GetStopCoordinates(manager), (std::vector<double>{3, 1, 2}), ());
}

UNIT_TEST(RoutingManager_RulerPreservesMeasurementOrder)
{
  for (bool const enabled : {false, true})
  {
    Framework framework(FrameworkParams(false /* m_enableDiffs */));
    auto & manager = framework.GetRoutingManager();
    manager.Init(routing::CreateNumMwmIds(framework.GetStorage()));

    auto const originalRouter = manager.GetLastUsedRouter();
    SCOPE_GUARD(restoreRouter, [&] { manager.SetLastUsedRouter(originalRouter); });
    manager.SetRouter(routing::RouterType::Pedestrian);
    AddTestRoute(manager, {3, 1, 2});
    auto const before = GetStopCoordinates(manager);
    manager.SetRouter(routing::RouterType::Ruler);
    TEST(manager.GetRouter() == routing::RouterType::Ruler, ());
    TEST_EQUAL(GetStopCoordinates(manager), before, ());
    TEST(!manager.OptimizeRoutePoints(), ());
    TEST_EQUAL(GetStopCoordinates(manager), before, ());
    manager.AddRoutePoint(MakeRoutePointOnXAxis(RouteMarkType::Intermediate, 0, 0.5), enabled /* optimize */);
    auto expected = before;
    expected.push_back(0.5);
    TEST_EQUAL(GetStopCoordinates(manager), expected, ());
  }
}

UNIT_TEST(RoutingManager_OptimizeRoutePointsUsesRouteMarks)
{
  Framework framework(FrameworkParams(false /* m_enableDiffs */));
  auto & manager = framework.GetRoutingManager();

  AddTestRoute(manager, {5, 4, 3, 2, 1});
  std::vector<double> const optimized = {1, 2, 3, 4, 5};
  TEST(manager.OptimizeRoutePoints(), ());
  TEST_EQUAL(GetStopCoordinates(manager), optimized, ());

  manager.MoveRoutePoint(1, 4);
  TEST_EQUAL(GetStopCoordinates(manager), (std::vector<double>{2, 3, 4, 1, 5}), ());
  TEST(manager.OptimizeRoutePoints(), ());
  TEST_EQUAL(GetStopCoordinates(manager), optimized, ());
  TEST(!manager.OptimizeRoutePoints(), ());
}

UNIT_TEST(RoutingManager_OptimizationNeverIncreasesRouteLength)
{
  Framework framework(FrameworkParams(false /* m_enableDiffs */));
  auto & manager = framework.GetRoutingManager();

  RouteMarkData start;
  start.m_pointType = RouteMarkType::Start;
  start.m_position = {0.0, 0.0};
  manager.AddRoutePoint(std::move(start), false /* optimize */);

  std::vector<m2::PointD> const stops = {
      {9.226, 1.094}, {-0.569, -2.191}, {-1.687, 1.795}, {-1.871, 4.575}, {7.611, 5.628}};
  for (size_t i = 0; i < stops.size(); ++i)
  {
    RouteMarkData stop;
    stop.m_pointType = RouteMarkType::Intermediate;
    stop.m_intermediateIndex = i;
    stop.m_position = stops[i];
    manager.AddRoutePoint(std::move(stop), false /* optimize */);
  }

  RouteMarkData finish;
  finish.m_pointType = RouteMarkType::Finish;
  finish.m_position = {10.0, 0.0};
  manager.AddRoutePoint(std::move(finish), false /* optimize */);

  double previousLength = GetRouteLengthMeters(manager);
  bool stabilized = false;
  for (size_t i = 0; i < stops.size(); ++i)
  {
    bool const changed = manager.OptimizeRoutePoints();
    double const currentLength = GetRouteLengthMeters(manager);
    TEST_LESS_OR_EQUAL(currentLength, previousLength, (i, currentLength, previousLength));
    if (!changed)
    {
      stabilized = true;
      break;
    }
    previousLength = currentLength;
  }
  TEST(stabilized, ());
}

UNIT_TEST(RoutingManager_ManualEditsAndNextAddPreserveExistingOrder)
{
  Framework framework(FrameworkParams(false /* m_enableDiffs */));
  auto & manager = framework.GetRoutingManager();

  AddTestRoute(manager, {5, 4, 3, 2, 1});
  manager.OptimizeRoutePoints();
  manager.MoveRoutePoint(1, 4);
  manager.ReplaceRoutePoint(RouteMarkType::Intermediate, 1, MakeRoutePointOnXAxis(RouteMarkType::Intermediate, 0, 8.0));
  manager.RemoveRoutePoint(RouteMarkType::Intermediate, 2);
  std::vector<double> const edited = {2, 8, 1, 5};
  TEST_EQUAL(GetStopCoordinates(manager), edited, ());

  manager.AddRoutePoint(MakeRoutePointOnXAxis(RouteMarkType::Intermediate, 0, 1.5), true /* optimize */);
  auto existingStops = GetStopCoordinates(manager);
  TEST_EQUAL(std::erase(existingStops, 1.5), 1, ());
  TEST_EQUAL(existingStops, edited, ());
}

UNIT_TEST(RoutingManager_SaveLoadKeepsVisibleOrder)
{
  for (bool const enabled : {false, true})
  {
    WithSavedRoute([enabled](RoutingManager & manager, BookmarkManager &, TestGuiThread & guiThread)
    {
      std::vector<double> const original = {5, 4, 3, 2, 1};
      AddTestRoute(manager, original);
      if (enabled)
        manager.OptimizeRoutePoints();
      manager.MoveRoutePoint(1, 4);
      auto const displayed = GetStopCoordinates(manager);
      manager.SaveRoutePoints();
      WaitForFileThread();
      manager.RemoveRoutePoints();
      TEST(LoadRoutePoints(manager, guiThread), ());
      TEST_EQUAL(GetStopCoordinates(manager), displayed, ());
    });
  }
}

UNIT_TEST(RoutingManager_UpdatingMyPositionKeepsAppendOrder)
{
  Framework framework(FrameworkParams(false /* m_enableDiffs */));
  auto & manager = framework.GetRoutingManager();

  AddTestRoute(manager, {4, 3, 2});
  auto start = MakeRoutePoint(RouteMarkType::Start, 0, -1.0);
  start.m_isMyPosition = true;
  manager.AddRoutePoint(std::move(start), false /* optimize */);
  auto moved = MakeRoutePointOnXAxis(RouteMarkType::Intermediate, 0, 6.0);
  moved.m_isMyPosition = true;
  manager.AddRoutePoint(std::move(moved), false /* optimize */);
  TEST_EQUAL(manager.GetRoutePoints().front().m_position.x, -1.0, ());
  TEST_EQUAL(GetStopCoordinates(manager), (std::vector<double>{4, 3, 2, 6}), ());
  auto next = MakeRoutePointOnXAxis(RouteMarkType::Intermediate, 0, 7.0);
  manager.AddRoutePoint(std::move(next), false /* optimize */);
  TEST_EQUAL(GetStopCoordinates(manager), (std::vector<double>{4, 3, 2, 6, 7}), ());
}

UNIT_TEST(RoutingManager_ReplaceStopWithMyPositionKeepsSlot)
{
  // Only one My Position mark may exist, and the other one stays in its slot as an ordinary point.
  struct Case
  {
    RouteMarkType m_myPositionType;
    size_t m_replacedIndex;
    std::vector<double> m_stops;
    double m_start;
    double m_finish;
  };
  for (auto const & c : {Case{RouteMarkType::Start, 1, {1, 5, 3}, -1, 10},
                         Case{RouteMarkType::Start, 0, {5, 2, 3}, -1, 10},
                         Case{RouteMarkType::Finish, 2, {1, 2, 5}, -1, 5}})
  {
    Framework framework(FrameworkParams(false /* m_enableDiffs */));
    auto & manager = framework.GetRoutingManager();

    AddTestRoute(manager, {1, 2, 3});
    bool const isStart = c.m_myPositionType == RouteMarkType::Start;
    auto endpoint = MakeRoutePointOnXAxis(c.m_myPositionType, 0, isStart ? -1.0 : 10.0);
    endpoint.m_isMyPosition = true;
    manager.AddRoutePoint(std::move(endpoint), false /* optimize */);

    auto replacement = MakeRoutePointOnXAxis(RouteMarkType::Intermediate, 0, 5.0);
    replacement.m_isMyPosition = true;
    manager.ReplaceRoutePoint(RouteMarkType::Intermediate, c.m_replacedIndex, std::move(replacement));

    TEST_EQUAL(GetStopCoordinates(manager), c.m_stops, (c.m_replacedIndex));
    auto const points = manager.GetRoutePoints();
    TEST_EQUAL(points.front().m_position.x, c.m_start, (c.m_replacedIndex));
    TEST_EQUAL(points.back().m_position.x, c.m_finish, (c.m_replacedIndex));
    for (size_t i = 1; i + 1 < points.size(); ++i)
      TEST_EQUAL(points[i].m_intermediateIndex, i - 1, (i));
  }
}

UNIT_TEST(RoutingManager_AddAppendsRegardlessOfSuppliedIndex)
{
  Framework framework(FrameworkParams(false /* m_enableDiffs */));
  auto & manager = framework.GetRoutingManager();

  AddTestRoute(manager, {4, 2});
  for (size_t const index : {0, 1, 100})
    manager.AddRoutePoint(MakeRoutePoint(RouteMarkType::Intermediate, index, index + 10.0), false /* optimize */);
  TEST_EQUAL(GetStopCoordinates(manager), (std::vector<double>{4, 2, 10, 11, 110}), ());
  auto const points = manager.GetRoutePoints();
  for (size_t i = 1; i + 1 < points.size(); ++i)
    TEST_EQUAL(points[i].m_intermediateIndex, i - 1, ());
  TEST_EQUAL(points.back().m_position.x, 10.0, ());
}

UNIT_TEST(RoutingManager_NewStopInsertionUsesRouteEndpointsAndPreservesPassedStops)
{
  for (bool const passed : {false, true})
  {
    Framework framework(FrameworkParams(false /* m_enableDiffs */));
    auto & manager = framework.GetRoutingManager();
    auto & bookmarks = framework.GetBookmarkManager();

    AddTestRoute(manager, {2, 8});
    RoutePointsLayout layout(bookmarks);
    auto const * firstStop = layout.GetRoutePoint(RouteMarkType::Intermediate, 0);
    auto const firstStopId = firstStop->GetId();
    if (passed)
      layout.PassRoutePoint(RouteMarkType::Intermediate, 0);

    auto added = MakeRoutePointOnXAxis(RouteMarkType::Intermediate, 0, 1.0);
    manager.AddRoutePoint(std::move(added), true /* optimize */);
    auto const expected = passed ? std::vector<double>{2, 1, 8} : std::vector<double>{1, 2, 8};
    TEST_EQUAL(GetStopCoordinates(manager), expected, ());
    TEST_EQUAL(layout.GetRoutePoint(RouteMarkType::Intermediate, passed ? 0 : 1)->GetId(), firstStopId, ());
    TEST_EQUAL(firstStop->IsPassed(), passed, ());
    TEST_EQUAL(firstStop->IsVisible(), !passed, ());
    auto const points = manager.GetRoutePoints();
    for (size_t i = 1; i + 1 < points.size(); ++i)
      TEST_EQUAL(points[i].m_intermediateIndex, i - 1, ());
  }
}

UNIT_TEST(RoutingManager_AddingEndpointDoesNotReorderStops)
{
  Framework framework(FrameworkParams(false /* m_enableDiffs */));
  auto & manager = framework.GetRoutingManager();

  auto start = MakeRoutePointOnXAxis(RouteMarkType::Start, 0, -1.0);
  manager.AddRoutePoint(std::move(start), true /* optimize */);
  for (double const coordinate : {3.0, 2.0, 1.0})
  {
    auto point = MakeRoutePointOnXAxis(RouteMarkType::Intermediate, 0, coordinate);
    manager.AddRoutePoint(std::move(point), true /* optimize */);
  }
  TEST_EQUAL(GetStopCoordinates(manager), (std::vector<double>{3, 2, 1}), ());
  auto finish = MakeRoutePointOnXAxis(RouteMarkType::Finish, 0, 10.0);
  manager.AddRoutePoint(std::move(finish), true /* optimize */);
  TEST_EQUAL(GetStopCoordinates(manager), (std::vector<double>{3, 2, 1}), ());
  TEST(manager.OptimizeRoutePoints(), ());
  TEST_EQUAL(GetStopCoordinates(manager), (std::vector<double>{1, 2, 3}), ());
}

UNIT_TEST(RoutingManager_ReplacementAtCapacityKeepsSlot)
{
  Framework framework(FrameworkParams(false /* m_enableDiffs */));
  auto & manager = framework.GetRoutingManager();
  auto & bookmarks = framework.GetBookmarkManager();

  std::vector<double> stops;
  for (size_t i = 0; i < RoutePointsLayout::kMaxIntermediatePointsCount; ++i)
    stops.push_back(9.0 - i * 0.05);
  AddTestRoute(manager, stops);
  manager.OptimizeRoutePoints();
  auto expected = GetStopCoordinates(manager);
  size_t const index = expected.size() / 2;
  kml::MarkId replacedId = kml::kInvalidMarkId;
  {
    RoutePointsLayout layout(bookmarks);
    auto const * replaced = layout.GetRoutePoint(RouteMarkType::Intermediate, index);
    TEST(replaced != nullptr, ());
    replacedId = replaced->GetId();
  }
  expected[index] = 0.5;
  manager.ReplaceRoutePoint(RouteMarkType::Intermediate, index,
                            MakeRoutePointOnXAxis(RouteMarkType::Intermediate, 0, 0.5));
  TEST_EQUAL(manager.GetRoutePointsCount(), RoutePointsLayout::kMaxRoutePointsCount, ());
  TEST_EQUAL(GetStopCoordinates(manager), expected, ());
  {
    RoutePointsLayout layout(bookmarks);
    auto const * replaced = layout.GetRoutePoint(RouteMarkType::Intermediate, index);
    TEST(replaced != nullptr, ());
    TEST_EQUAL(replaced->GetId(), replacedId, ());
    TEST_EQUAL(replaced->GetPivot(), (m2::PointD{0.5, 0.0}), ());
  }
}

UNIT_TEST(RoutingManager_ReplacingPassedStopMakesItPending)
{
  Framework framework(FrameworkParams(false /* m_enableDiffs */));
  auto & manager = framework.GetRoutingManager();
  auto & bookmarks = framework.GetBookmarkManager();

  AddTestRoute(manager, {1, 2, 3});
  {
    RoutePointsLayout layout(bookmarks);
    layout.PassRoutePoint(RouteMarkType::Intermediate, 0);
    layout.PassRoutePoint(RouteMarkType::Intermediate, 1);
  }

  manager.ReplaceRoutePoint(RouteMarkType::Intermediate, 0,
                            MakeRoutePointOnXAxis(RouteMarkType::Intermediate, 0, 50.0));

  auto const points = manager.GetRoutePoints();
  TEST(!points[1].m_isPassed, ());
  TEST(points[1].m_isVisible, ());
  TEST(points[2].m_isPassed, ());

  // BuildRoute() starts with this cleanup. The new stop must remain to be visited.
  manager.RemovePassedRoutePoints();
  TEST_EQUAL(GetStopCoordinates(manager), (std::vector<double>{50, 3}), ());
}

UNIT_TEST(RoutingManager_AddingOptimizedStopAfterPassedStopReplacement)
{
  Framework framework(FrameworkParams(false /* m_enableDiffs */));
  auto & manager = framework.GetRoutingManager();
  auto & bookmarks = framework.GetBookmarkManager();

  AddTestRoute(manager, {1, 2, 3});
  {
    RoutePointsLayout layout(bookmarks);
    layout.PassRoutePoint(RouteMarkType::Intermediate, 0);
    layout.PassRoutePoint(RouteMarkType::Intermediate, 1);
  }
  manager.ReplaceRoutePoint(RouteMarkType::Intermediate, 0,
                            MakeRoutePointOnXAxis(RouteMarkType::Intermediate, 0, 50.0));

  TEST(manager.AddRoutePoint(MakeRoutePointOnXAxis(RouteMarkType::Intermediate, 0, 4.0), true /* optimize */), ());
  TEST_EQUAL(GetStopCoordinates(manager), (std::vector<double>{50, 2, 3, 4}), ());
  TEST(manager.GetRoutePoints()[2].m_isPassed, ());

  manager.RemovePassedRoutePoints();
  TEST_EQUAL(GetStopCoordinates(manager), (std::vector<double>{50, 3, 4}), ());
}

UNIT_TEST(RoutingManager_ReplaceMissingStopAddsNormally)
{
  Framework framework(FrameworkParams(false /* m_enableDiffs */));
  auto & manager = framework.GetRoutingManager();

  AddTestRoute(manager, {1, 2});
  manager.ReplaceRoutePoint(RouteMarkType::Intermediate, 10,
                            MakeRoutePointOnXAxis(RouteMarkType::Intermediate, 0, 3.0));
  TEST_EQUAL(GetStopCoordinates(manager), (std::vector<double>{1, 2, 3}), ());
}

UNIT_TEST(RoutingManager_EndpointReplacementDoesNotOptimize)
{
  for (auto const type : {RouteMarkType::Start, RouteMarkType::Finish})
  {
    Framework framework(FrameworkParams(false /* m_enableDiffs */));
    auto & manager = framework.GetRoutingManager();

    AddTestRoute(manager, {5, 4, 3, 2, 1});
    manager.OptimizeRoutePoints();
    auto replacement = MakeRoutePointOnXAxis(type, 0, type == RouteMarkType::Start ? 20.0 : -10.0);
    manager.AddRoutePoint(std::move(replacement), true /* optimize */);
    TEST_EQUAL(GetStopCoordinates(manager), (std::vector<double>{1, 2, 3, 4, 5}), ());
  }
}

UNIT_TEST(RoutingManager_SaveLoadRoutePointsPreservesOrder)
{
  TestSavedRouteOrder(false /* myPositionStart */, 0 /* passedStops */, false /* hasCurrentPosition */,
                      0 /* intermediateCount */);
  TestSavedRouteOrder(false /* myPositionStart */, 0 /* passedStops */, false /* hasCurrentPosition */);
  TestSavedRouteOrder(false /* myPositionStart */, 0 /* passedStops */, false /* hasCurrentPosition */,
                      RoutePointsLayout::kMaxIntermediatePointsCount);
}

UNIT_TEST(RoutingManager_SaveLoadRoutePointsPreservesRemainingStops)
{
  TestSavedRouteOrder(false /* myPositionStart */, 1 /* passedStops */, false /* hasCurrentPosition */);
  TestSavedRouteOrder(true /* myPositionStart */, 1 /* passedStops */, true /* hasCurrentPosition */);
  TestSavedRouteOrder(true /* myPositionStart */, 1 /* passedStops */, false /* hasCurrentPosition */);
  TestSavedRouteOrder(true /* myPositionStart */, 3 /* passedStops */, true /* hasCurrentPosition */);
}

UNIT_TEST(RoutingManager_SaveLoadRoutePointsRestoresMyPosition)
{
  TestSavedRouteOrder(true /* myPositionStart */, 0 /* passedStops */, false /* hasCurrentPosition */);
  TestSavedRouteOrder(true /* myPositionStart */, 0 /* passedStops */, true /* hasCurrentPosition */);
}

UNIT_TEST(RoutingManager_ContinueRouteToPointAtLimitKeepsFinish)
{
  Framework framework(FrameworkParams(false /* m_enableDiffs */));
  auto & routingManager = framework.GetRoutingManager();

  FillRouteToLimit(routingManager);

  auto const pointsBefore = routingManager.GetRoutePoints();
  TEST_EQUAL(pointsBefore.size(), RoutePointsLayout::kMaxRoutePointsCount, ());
  TEST_EQUAL(GetIntermediatePointsCount(pointsBefore), RoutePointsLayout::kMaxIntermediatePointsCount, ());
  TEST(pointsBefore.back().m_pointType == RouteMarkType::Finish, ());

  auto newFinish = MakeRoutePoint(RouteMarkType::Finish, 0, 102.0);
  TEST(!routingManager.ContinueRouteToPoint(std::move(newFinish)), ());

  auto const pointsAfter = routingManager.GetRoutePoints();
  TEST_EQUAL(pointsAfter.size(), pointsBefore.size(), ());
  TEST_EQUAL(GetIntermediatePointsCount(pointsAfter), RoutePointsLayout::kMaxIntermediatePointsCount, ());
  TEST(pointsAfter.back().m_pointType == RouteMarkType::Finish, ());
  TEST_EQUAL(pointsAfter.back().m_position.x, pointsBefore.back().m_position.x, ());
  TEST_EQUAL(pointsAfter.back().m_position.y, pointsBefore.back().m_position.y, ());
}

UNIT_TEST(RoutingManager_AddRoutePointAtLimitReportsFailure)
{
  Framework framework(FrameworkParams(false /* m_enableDiffs */));
  auto & routingManager = framework.GetRoutingManager();

  FillRouteToLimit(routingManager);

  auto const pointsBefore = routingManager.GetRoutePoints();
  TEST_EQUAL(pointsBefore.size(), RoutePointsLayout::kMaxRoutePointsCount, ());
  TEST(!routingManager.AddRoutePoint(MakeRoutePoint(RouteMarkType::Intermediate, 100, 102.0), false /* optimize */),
       ());
  auto const pointsAfter = routingManager.GetRoutePoints();
  TEST_EQUAL(pointsAfter.size(), pointsBefore.size(), ());
  TEST_EQUAL(GetIntermediatePointsCount(pointsAfter), GetIntermediatePointsCount(pointsBefore), ());
  TEST_EQUAL(pointsAfter.front().m_position, pointsBefore.front().m_position, ());
  TEST_EQUAL(pointsAfter.back().m_position, pointsBefore.back().m_position, ());
}

// Callers ignore AddRoutePoint()'s result for start and finish because the layout drops the point
// standing in the slot before adding. Pin that: at the limit only a new intermediate point can be rejected.
UNIT_TEST(RoutingManager_ReplaceStartAndFinishAtLimitSucceeds)
{
  Framework framework(FrameworkParams(false /* m_enableDiffs */));
  auto & routingManager = framework.GetRoutingManager();

  FillRouteToLimit(routingManager);

  TEST(routingManager.AddRoutePoint(MakeRoutePoint(RouteMarkType::Start, 0, 200.0), false /* optimize */), ());
  TEST(routingManager.AddRoutePoint(MakeRoutePoint(RouteMarkType::Finish, 0, 201.0), false /* optimize */), ());

  auto const points = routingManager.GetRoutePoints();
  TEST_EQUAL(points.size(), RoutePointsLayout::kMaxRoutePointsCount, ());
  TEST_EQUAL(GetIntermediatePointsCount(points), RoutePointsLayout::kMaxIntermediatePointsCount, ());
  TEST(points.front().m_pointType == RouteMarkType::Start, ());
  TEST(points.back().m_pointType == RouteMarkType::Finish, ());
  TEST_EQUAL(points.front().m_position, m2::PointD(200.0, 200.0), ());
  TEST_EQUAL(points.back().m_position, m2::PointD(201.0, 201.0), ());
}

// If route marks are wiped between IsRoutingActive() and ContinueRouteToPoint(),
// the latter must return false without mutating the (empty) layout.
UNIT_TEST(RoutingManager_ContinueRouteToPointWithoutFinishFailsCleanly)
{
  Framework framework(FrameworkParams(false /* m_enableDiffs */));
  auto & routingManager = framework.GetRoutingManager();

  TEST_EQUAL(routingManager.GetRoutePointsCount(), 0, ());

  auto newFinish = MakeRoutePoint(RouteMarkType::Finish, 0, 1.0);
  TEST(!routingManager.ContinueRouteToPoint(std::move(newFinish)), ());
  TEST_EQUAL(routingManager.GetRoutePointsCount(), 0, ());
}

UNIT_TEST(RoutingManager_OptimizeRoutePointsPreservesPassedStops)
{
  Framework framework(FrameworkParams(false /* m_enableDiffs */));
  auto & routingManager = framework.GetRoutingManager();
  auto & bookmarks = framework.GetBookmarkManager();

  std::vector<double> const intermediateCoordinates = {1.0, 4.0, 2.0, 3.0};
  std::vector<double> const expectedCoordinates = {1.0, 2.0, 3.0, 4.0};

  auto start = MakeRoutePointOnXAxis(RouteMarkType::Start, 0, 0.0);
  routingManager.AddRoutePoint(std::move(start), false /* optimize */);
  auto finish = MakeRoutePointOnXAxis(RouteMarkType::Finish, 0, 10.0);
  routingManager.AddRoutePoint(std::move(finish), false /* optimize */);
  for (size_t i = 0; i < intermediateCoordinates.size(); ++i)
  {
    auto point = MakeRoutePointOnXAxis(RouteMarkType::Intermediate, i, intermediateCoordinates[i]);
    routingManager.AddRoutePoint(std::move(point), false /* optimize */);
  }

  kml::MarkId passedId;
  {
    RoutePointsLayout layout(bookmarks);
    auto const * passedPoint = layout.GetRoutePoint(RouteMarkType::Intermediate, 0);
    TEST(passedPoint != nullptr, ());
    passedId = passedPoint->GetId();
    layout.PassRoutePoint(RouteMarkType::Intermediate, 0);
  }

  auto const markIds = bookmarks.GetUserMarkIds(UserMark::Type::ROUTING);
  routingManager.OptimizeRoutePoints();

  TEST_EQUAL(bookmarks.GetUserMarkIds(UserMark::Type::ROUTING).size(), markIds.size(), ());
  for (auto const markId : markIds)
    TEST(bookmarks.GetMark<RouteMarkPoint>(markId) != nullptr, (markId));

  RoutePointsLayout layout(bookmarks);
  auto const points = layout.GetRoutePoints();
  TEST_EQUAL(points.size(), expectedCoordinates.size() + 2, ());
  for (size_t i = 0; i < expectedCoordinates.size(); ++i)
    TEST_EQUAL(points[i + 1]->GetPivot(), m2::PointD(expectedCoordinates[i], 0.0), (i));

  auto const * passedPoint = layout.GetRoutePoint(RouteMarkType::Intermediate, 0);
  TEST(passedPoint != nullptr, ());
  TEST_EQUAL(passedPoint->GetId(), passedId, ());
  TEST(passedPoint->IsPassed(), ());
  TEST(!passedPoint->IsVisible(), ());
}

// A round trip, like Random drive, starts and finishes at the same place.
UNIT_TEST(RoutingManager_BuildsRoundTripWithStops)
{
  m2::PointD const home(1.0, 1.0);
  TEST_EQUAL(BuildRouteThrough({home, {2.0, 1.0}, home}), routing::RouterResultCode::NoError, ());
  TEST_EQUAL(BuildRouteThrough({home, {2.0, 1.0}, {2.0, 2.0}, home}), routing::RouterResultCode::NoError, ());
}

// Random drive sets both ends first and then adds its stops one by one, building every time.
UNIT_TEST(RoutingManager_BuildsRoundTripOnceStopsAreAdded)
{
  m2::PointD const home(1.0, 1.0);
  std::vector<routing::RouterResultCode> const expected = {
      routing::RouterResultCode::Cancelled, routing::RouterResultCode::NoError, routing::RouterResultCode::NoError};
  TEST_EQUAL(BuildRoutes({home, home}, {{2.0, 1.0}, {2.0, 2.0}}), expected, ());
}

UNIT_TEST(RoutingManager_RefusesRoundTripOnceItsOnlyStopIsRemoved)
{
  m2::PointD const home(1.0, 1.0);
  std::vector<routing::RouterResultCode> const expected = {routing::RouterResultCode::NoError,
                                                           routing::RouterResultCode::Cancelled};
  TEST_EQUAL(BuildRoutes({home, {2.0, 1.0}, home}, {} /* laterStops */, 1 /* stopsToRemove */), expected, ());
}

UNIT_TEST(RoutingManager_RefusesSameNeighbouringPoints)
{
  m2::PointD const a(1.0, 1.0);
  m2::PointD const b(2.0, 1.0);
  m2::PointD const c(2.0, 2.0);
  TEST_EQUAL(BuildRouteThrough({a, a, b}), routing::RouterResultCode::Cancelled, ());
  TEST_EQUAL(BuildRouteThrough({a, b, b, c}), routing::RouterResultCode::Cancelled, ());
  TEST_EQUAL(BuildRouteThrough({a, b, b}), routing::RouterResultCode::Cancelled, ());
  // A round trip whose only stop is the start itself.
  TEST_EQUAL(BuildRouteThrough({a, a, a}), routing::RouterResultCode::Cancelled, ());
}

UNIT_TEST(RoutingManager_RefusesSameStartAndFinishWithoutStops)
{
  m2::PointD const a(1.0, 1.0);
  TEST_EQUAL(BuildRouteThrough({a, a}), routing::RouterResultCode::Cancelled, ());
}
}  // namespace routing_manager_tests
