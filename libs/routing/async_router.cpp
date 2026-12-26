#include "routing/async_router.hpp"

#include "platform/platform.hpp"

#include "base/logging.hpp"
#include "base/macros.hpp"
#include "base/timer.hpp"

#include <functional>
#include <utility>

namespace routing
{
using std::lock_guard;
// ----------------------------------------------------------------------------------------------------------------------------

AsyncRouter::RouterDelegateProxy::RouterDelegateProxy(ReadyCallbackOwnership const & onReady,
                                                      NeedMoreMapsCallback const & onNeedMoreMaps,
                                                      RemoveRouteCallback const & onRemoveRoute,
                                                      PointCheckCallback const & onPointCheck,
                                                      ProgressCallback const & onProgress,
                                                      ExtraRouteCallback const & onExtraRoute, uint32_t timeoutSec)
  : m_onReadyOwnership(onReady)
  , m_onNeedMoreMaps(onNeedMoreMaps)
  , m_onRemoveRoute(onRemoveRoute)
  , m_onPointCheck(onPointCheck)
  , m_onProgress(onProgress)
  , m_onExtraRoute(onExtraRoute)
{
  m_delegate.Reset();
  m_delegate.SetPointCheckCallback(std::bind(&RouterDelegateProxy::OnPointCheck, this, std::placeholders::_1));
  m_delegate.SetProgressCallback(std::bind(&RouterDelegateProxy::OnProgress, this, std::placeholders::_1));
  m_delegate.SetTimeout(timeoutSec);
}

void AsyncRouter::RouterDelegateProxy::OnReady(std::shared_ptr<RoutesResult> result, RouterResultCode resultCode)
{
  {
    lock_guard l(m_guard);
    if (m_delegate.IsCancelled())
      return;
    m_isAnswered = true;
  }
  if (!m_onReadyOwnership)
    return;
  m_onReadyOwnership(std::move(result), resultCode);
}

void AsyncRouter::RouterDelegateProxy::OnNeedMoreMaps(uint64_t routeId, std::set<std::string> const & absentCounties)
{
  m_isAnswered = true;
  if (!m_onNeedMoreMaps)
    return;
  {
    lock_guard l(m_guard);
    if (m_delegate.IsCancelled() && !m_isExtraCancelled)
      return;
  }
  m_onNeedMoreMaps(routeId, absentCounties);
}

void AsyncRouter::RouterDelegateProxy::OnRemoveRoute(RouterResultCode resultCode)
{
  m_isAnswered = true;
  if (!m_onRemoveRoute)
    return;
  {
    lock_guard l(m_guard);
    if (m_delegate.IsCancelled())
      return;
  }
  m_onRemoveRoute(resultCode);
}

void AsyncRouter::RouterDelegateProxy::OnExtraRoute(uint64_t routesId, std::shared_ptr<RouteBase const> const & route,
                                                    std::optional<m2::PointD> const & mainDiffMidpoint)
{
  if (!m_onExtraRoute)
    return;
  {
    lock_guard l(m_guard);
    if (m_isExtraCancelled || m_delegate.IsCancelled())
      return;
  }
  m_onExtraRoute(routesId, route, mainDiffMidpoint);
}

void AsyncRouter::RouterDelegateProxy::StopProgress()
{
  lock_guard l(m_guard);
  m_onProgress = nullptr;
}

void AsyncRouter::RouterDelegateProxy::Cancel()
{
  lock_guard l(m_guard);
  m_isExtraCancelled = false;
  m_delegate.Cancel();
}

void AsyncRouter::RouterDelegateProxy::CancelExtraRoutes()
{
  lock_guard l(m_guard);
  m_isExtraCancelled = true;
  if (m_isAbsentReturned)
    m_delegate.Cancel();
}

void AsyncRouter::RouterDelegateProxy::OnAbsentRegionsReturned()
{
  lock_guard l(m_guard);
  m_isAbsentReturned = true;
  if (m_isExtraCancelled)
    m_delegate.Cancel();
}

bool AsyncRouter::FindClosestProjectionToRoad(m2::PointD const & point, m2::PointD const & direction, double radius,
                                              EdgeProj & proj)
{
  // The router's road graph is not thread-safe. The lock keeps the worker thread from starting a calculation.
  lock_guard ul(m_guard);
  if (m_isCalculating)
    return false;
  return m_router->FindClosestProjectionToRoad(point, direction, radius, proj);
}

void AsyncRouter::RouterDelegateProxy::OnProgress(float progress)
{
  ProgressCallback onProgress = nullptr;

  {
    lock_guard l(m_guard);
    if (!m_onProgress)
      return;

    if (m_delegate.IsCancelled())
      return;

    onProgress = m_onProgress;
    GetPlatform().RunTask(Platform::Thread::Gui, [onProgress, progress]() { onProgress(progress); });
  }
}

void AsyncRouter::RouterDelegateProxy::OnPointCheck(ms::LatLon const & pt)
{
#ifdef SHOW_ROUTE_DEBUG_MARKS
  PointCheckCallback onPointCheck = nullptr;
  m2::PointD point;
  {
    lock_guard<mutex> l(m_guard);
    CHECK(m_onPointCheck, ());

    if (m_delegate.IsCancelled())
      return;

    onPointCheck = m_onPointCheck;
    point = mercator::FromLatLon(pt);
  }

  GetPlatform().RunTask(Platform::Thread::Gui, [onPointCheck, point]() { onPointCheck(point); });
#else
  UNUSED_VALUE(pt);
#endif
}

// -------------------------------------------------------------------------------------------------

AsyncRouter::AsyncRouter(PointCheckCallback const & pointCheckCallback)
  : m_threadExit(false)
  , m_hasRequest(false)
  , m_clearState(false)
  , m_pointCheckCallback(pointCheckCallback)
{
  m_thread = threads::SimpleThread(&AsyncRouter::ThreadFunc, this);
}

AsyncRouter::~AsyncRouter()
{
  {
    lock_guard ul(m_guard);

    // Delete AbsentRegionsFinder _before_ the delegate.
    m_absentRegionsFinder.reset();

    ResetDelegate();

    m_threadExit = true;
    m_threadCondVar.notify_one();
  }

  m_thread.join();
}

void AsyncRouter::SetRouter(std::unique_ptr<IRouter> && router, std::unique_ptr<AbsentRegionsFinder> && finder)
{
  lock_guard ul(m_guard);

  ResetDelegate();

  m_router = std::move(router);
  m_pendingSwaps = 0;
  m_replacedResultSwaps = 0;
  m_isRouterSwapped = false;
  m_absentRegionsFinder = std::move(finder);
}

void AsyncRouter::CalculateRoute(Checkpoints const & checkpoints, m2::PointD const & direction, bool adjustToPrevRoute,
                                 bool needAlternatives, ReadyCallbackOwnership const & readyCallback,
                                 NeedMoreMapsCallback const & needMoreMapsCallback,
                                 RemoveRouteCallback const & removeRouteCallback,
                                 ProgressCallback const & progressCallback,
                                 ExtraRouteCallback const & extraRouteCallback, uint32_t timeoutSec)
{
  lock_guard ul(m_guard);

  m_checkpoints = checkpoints;
  m_startDirection = direction;
  m_adjustToPrevRoute = adjustToPrevRoute;
  m_needAlternatives = needAlternatives;

  ResetDelegate();

  m_delegateProxy =
      std::make_shared<RouterDelegateProxy>(readyCallback, needMoreMapsCallback, removeRouteCallback,
                                            m_pointCheckCallback, progressCallback, extraRouteCallback, timeoutSec);

  m_hasRequest = true;
  m_threadCondVar.notify_one();
}

void AsyncRouter::CancelExtraRoutes()
{
  lock_guard ul(m_guard);
  // |m_delegateProxy| belongs to the last request. If that one is not answered, there is nothing to cancel: its
  // main route is still needed, and the variants of the former request are cancelled already.
  if (m_hasExtraRoutes && m_delegateProxy && m_delegateProxy->IsAnswered())
    m_delegateProxy->CancelExtraRoutes();
}

void AsyncRouter::CancelRequest()
{
  lock_guard ul(m_guard);
  m_hasRequest = false;
  ResetDelegate();
}

void AsyncRouter::SetGuidesTracks(GuidesTracks && guides)
{
  lock_guard ul(m_guard);
  m_guides = std::move(guides);
}

void AsyncRouter::ClearState()
{
  lock_guard ul(m_guard);

  m_clearState = true;
  m_threadCondVar.notify_one();

  ResetDelegate();
}

void AsyncRouter::SwapAltRouteToActive()
{
  lock_guard ul(m_guard);
  if (!m_router)
    return;

  // The started request may replace the result the user has picked from: the choice matters only if it finds no
  // route. A request which isn't started yet follows the choice, unless the router's state is cleared for it; then
  // the choice is kept for the case of a failure too, see ThreadFunc().
  bool const canBeReplaced = !m_hasRequest && m_delegateProxy && !m_delegateProxy->IsAnswered();
  if (m_isCalculating)
    ++(canBeReplaced ? m_replacedResultSwaps : m_pendingSwaps);
  else if (!canBeReplaced || !m_isRouteFound)
    SwapRouterRoutes(1);
}

void AsyncRouter::SwapRouterRoutes(size_t count)
{
  for (size_t i = 0; i < count; ++i)
    m_router->SwapAltRouteToActive();
  if (count % 2 != 0)
    m_isRouterSwapped = !m_isRouterSwapped;
}

// static
void AsyncRouter::LogCode(RouterResultCode code, double const elapsedSec)
{
  switch (code)
  {
  case RouterResultCode::StartPointNotFound: LOG(LWARNING, ("Can't find start or end node")); break;
  case RouterResultCode::EndPointNotFound: LOG(LWARNING, ("Can't find end point node")); break;
  case RouterResultCode::PointsInDifferentMWM: LOG(LWARNING, ("Points are in different MWMs")); break;
  case RouterResultCode::RouteNotFound: LOG(LWARNING, ("Route not found")); break;
  case RouterResultCode::NeedMoreMaps:
    LOG(LINFO, ("Routing can find a better way with additional maps, elapsed seconds:", elapsedSec));
    break;
  case RouterResultCode::Cancelled: LOG(LINFO, ("Route calculation cancelled, elapsed seconds:", elapsedSec)); break;
  case RouterResultCode::NoError: LOG(LINFO, ("Route found, elapsed seconds:", elapsedSec)); break;
  case RouterResultCode::NoCurrentPosition: LOG(LINFO, ("No current position")); break;
  case RouterResultCode::InternalError: LOG(LINFO, ("Internal error")); break;
  case RouterResultCode::FileTooOld: LOG(LINFO, ("File too old")); break;
  case RouterResultCode::IntermediatePointNotFound: LOG(LWARNING, ("Can't find intermediate point node")); break;
  case RouterResultCode::TransitRouteNotFoundNoNetwork:
    LOG(LWARNING, ("No transit route is found because there's no transit network in the mwm of "
                   "the route point"));
    break;
  case RouterResultCode::TransitRouteNotFoundTooLongPedestrian:
    LOG(LWARNING, ("No transit route is found because pedestrian way is too long"));
    break;
  case RouterResultCode::RouteNotFoundRedressRouteError:
    LOG(LWARNING, ("Route not found because of a redress route error"));
    break;
  case RouterResultCode::HasWarnings: LOG(LINFO, ("Route has warnings, elapsed seconds:", elapsedSec)); break;
  }
}

void AsyncRouter::ResetDelegate()
{
  if (m_delegateProxy)
  {
    m_delegateProxy->Cancel();
    m_delegateProxy.reset();
  }
}

void AsyncRouter::ThreadFunc()
{
  while (true)
  {
    {
      std::unique_lock ul(m_guard);
      m_threadCondVar.wait(ul, [this]() { return m_threadExit || m_hasRequest || m_clearState; });

      if (m_clearState && m_router)
      {
        m_router->ClearState();
        m_clearState = false;
        // The router has forgotten the picked variant, but it's still shown until there is a new route.
        m_replacedResultSwaps += m_isRouterSwapped;
        m_isRouterSwapped = false;
      }

      if (m_threadExit)
        break;

      if (!m_hasRequest)
        continue;
    }

    CalculateRoute();
  }
}

void AsyncRouter::CalculateRoute()
{
  Checkpoints checkpoints;
  std::shared_ptr<RouterDelegateProxy> delegateProxy;
  m2::PointD startDirection;
  bool adjustToPrevRoute = false;
  bool needAlternatives = true;
  std::shared_ptr<AbsentRegionsFinder> absentRegionsFinder;
  std::shared_ptr<IRouter> router;
  uint64_t routeId = 0;
  std::string routerName;

  {
    lock_guard ul(m_guard);

    bool hasRequest = m_hasRequest;
    m_hasRequest = false;
    if (!hasRequest)
      return;
    if (!m_router)
      return;
    if (!m_delegateProxy)
      return;

    checkpoints = m_checkpoints;
    startDirection = m_startDirection;
    adjustToPrevRoute = m_adjustToPrevRoute;
    delegateProxy = m_delegateProxy;
    router = m_router;
    absentRegionsFinder = m_absentRegionsFinder;
    routeId = ++m_routeCounter;
    routerName = router->GetName();
    router->SetGuides(std::move(m_guides));
    m_guides.clear();
    needAlternatives = m_needAlternatives;
    m_isCalculating = true;
    m_hasExtraRoutes = false;
  }

  // Must be called when |router| is not used by this thread any more.
  auto const finishCalculation = [&](bool isRouteFound)
  {
    delegateProxy->SetRouteAddedCallback(nullptr);

    lock_guard ul(m_guard);
    m_isCalculating = false;
    m_isRouteFound = isRouteFound;
    size_t swaps = std::exchange(m_pendingSwaps, 0);
    // The former result stays if there is no new one, or if nobody is going to take it.
    size_t const replacedResultSwaps = std::exchange(m_replacedResultSwaps, 0);
    if (!isRouteFound || (delegateProxy->GetDelegate().IsCancelled() && !delegateProxy->IsAnswered()))
      swaps += replacedResultSwaps;
    if (m_router == router)
      SwapRouterRoutes(swaps);
  };

  auto result = std::make_shared<RoutesResult>(router->GetName(), routeId);
  RouterResultCode code = RouterResultCode::NoError;

  base::Timer timer;
  double elapsedSec = 0.0;

  auto const returnAbsentRegions = [&]
  {
    AbsentRegionsFinder::RegionsSetT absent;
    if (absentRegionsFinder)
      absent = absentRegionsFinder->GetAbsentRegions();
    if (absent.empty())
      return false;

    LOG(LDEBUG, ("Absent regions:", absent));
    /// @todo Move 'absent' regions.
    GetPlatform().RunTask(Platform::Thread::Gui,
                          [delegateProxy, routeId, absent]() { delegateProxy->OnNeedMoreMaps(routeId, absent); });
    return true;
  };

  // Used on this thread only.
  bool isMainRouteReturned = false;
  delegateProxy->SetRouteAddedCallback([&](RoutesResult const & added)
  {
    if (!isMainRouteReturned)
    {
      isMainRouteReturned = true;
      LOG(LINFO, ("The main route is found, elapsed seconds:", timer.ElapsedSeconds()));
      delegateProxy->StopProgress();
      {
        // Before the ui thread gets the route and can start navigation or pick a variant.
        lock_guard ul(m_guard);
        m_hasExtraRoutes = true;
      }
      // |added| stays with the router, the ui thread gets its own copy.
      GetPlatform().RunTask(Platform::Thread::Gui, [delegateProxy, copy = std::make_shared<RoutesResult>(added)]()
      { delegateProxy->OnReady(copy, RouterResultCode::NoError); });
      returnAbsentRegions();
      delegateProxy->OnAbsentRegionsReturned();
      return;
    }

    GetPlatform().RunTask(Platform::Thread::Gui,
                          [delegateProxy, routeId, route = std::make_shared<RouteBase const>(added.m_routes.back()),
                           midpoint = added.GetActive().GetDiffMidpoint()]()
    { delegateProxy->OnExtraRoute(routeId, route, midpoint); });
  });

  try
  {
    LOG(LINFO, ("Calculating the route of direct length", checkpoints.GetSummaryLengthBetweenPointsMeters(),
                "m. checkpoints:", checkpoints, "startDirection:", startDirection, "router name:", router->GetName()));

    // Can be nullptr for the Ruler router.
    if (absentRegionsFinder)
      code = absentRegionsFinder->GenerateAbsentRegions(checkpoints, delegateProxy->GetDelegate());

    if (code == RouterResultCode::NoError)
    {
      code = router->CalculateRoute(checkpoints, startDirection, adjustToPrevRoute, needAlternatives,
                                    delegateProxy->GetDelegate(), *result);
    }

    router->SetGuides({});
    finishCalculation(isMainRouteReturned || code == RouterResultCode::NoError);
    elapsedSec = timer.ElapsedSeconds();  // routing build time
    LogCode(code, elapsedSec);
    if (result->IsValid())
      LOG(LINFO, ("ETA:", result->GetActive().GetTotalTimeSec(), "sec."));
  }
  catch (RootException const & e)
  {
    finishCalculation(isMainRouteReturned);
    if (isMainRouteReturned)
    {
      LOG(LWARNING, ("Exception happened while calculating extra routes:", e.Msg()));
      return;
    }
    code = RouterResultCode::InternalError;
    LOG(LERROR, ("Exception happened while calculating route:", e.Msg()));
    // Note. After call of this method |result| should be used only on ui thread.
    // And |result| should stop using on routing background thread, in this method.
    GetPlatform().RunTask(Platform::Thread::Gui,
                          [delegateProxy, result, code]() { delegateProxy->OnReady(result, code); });
    return;
  }

  // Everything is already returned, and whatever happened after the main route must not remove it.
  if (isMainRouteReturned)
    return;

  // Draw route without waiting network latency.
  if (code == RouterResultCode::NoError)
  {
    // Note. After call of this method |result| should be used only on ui thread.
    // And |result| should stop using on routing background thread, in this method.
    GetPlatform().RunTask(Platform::Thread::Gui,
                          [delegateProxy, result, code]() { delegateProxy->OnReady(result, code); });
  }

  if (code != RouterResultCode::Cancelled && returnAbsentRegions())
    code = RouterResultCode::NeedMoreMaps;

  elapsedSec = timer.ElapsedSeconds();  // routing time + absents fetch time
  LogCode(code, elapsedSec);

  // Call callback only if we have some new data.
  if (code != RouterResultCode::NoError && code != RouterResultCode::NeedMoreMaps)
    GetPlatform().RunTask(Platform::Thread::Gui, [delegateProxy, code]() { delegateProxy->OnRemoveRoute(code); });
}
}  // namespace routing
