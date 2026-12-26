#pragma once

#include "routing/absent_regions_finder.hpp"
#include "routing/checkpoints.hpp"
#include "routing/route.hpp"
#include "routing/router.hpp"
#include "routing/router_delegate.hpp"
#include "routing/routing_callbacks.hpp"

#include "base/thread.hpp"

#include <atomic>
#include <condition_variable>
#include <memory>
#include <mutex>
#include <optional>
#include <set>
#include <string>

namespace routing
{

/// Dispatches a route calculation on a worker thread
class AsyncRouter final
{
public:
  /// AsyncRouter is a wrapper class to run routing routines in the different thread
  AsyncRouter(PointCheckCallback const & pointCheckCallback);
  ~AsyncRouter();

  /// Sets a synchronous router, current route calculation will be cancelled
  /// @param router pointer to a router implementation
  /// @param finder pointer to a router for generated absent wmwms.
  void SetRouter(std::unique_ptr<IRouter> && router, std::unique_ptr<AbsentRegionsFinder> && finder);

  /// Main method to calculate new route from startPt to finalPt with start direction
  /// Processed result will be passed to callback. Callback will be called at the GUI thread.
  ///
  /// @param checkpoints start, finish and intermadiate points
  /// @param direction start direction for routers with high cost of the turnarounds
  /// @param adjustToPrevRoute adjust route to the previous one if possible
  /// @param needAlternatives compute alternative routes; false while navigating, they aren't drawn
  /// @param readyCallback function to return routing result
  /// @param progressCallback function to update the router progress
  /// @param extraRouteCallback function to return route variants found after the main route was returned
  /// @param timeoutSec timeout to cancel routing. 0 is infinity.
  // @TODO(bykoianko) Gather |readyCallback|, |needMoreMapsCallback| and |removeRouteCallback|
  // to one delegate. No need to add |progressCallback| to the delegate.
  void CalculateRoute(Checkpoints const & checkpoints, m2::PointD const & direction, bool adjustToPrevRoute,
                      bool needAlternatives, ReadyCallbackOwnership const & readyCallback,
                      NeedMoreMapsCallback const & needMoreMapsCallback,
                      RemoveRouteCallback const & removeRouteCallback, ProgressCallback const & progressCallback,
                      ExtraRouteCallback const & extraRouteCallback, uint32_t timeoutSec = RouterDelegate::kNoTimeout);
  /// Stops searching for more variants and drops the found ones which are not returned yet.
  /// Does nothing until the main route is returned.
  void CancelExtraRoutes();
  /// Drops the last request, whatever is already found for it.
  void CancelRequest();

  void SetGuidesTracks(GuidesTracks && guides);
  /// Interrupt routing and clear buffers
  void ClearState();
  /// Forward to the underlying IRouter. See IRouter::SwapAltRouteToActive.
  void SwapAltRouteToActive();

  bool FindClosestProjectionToRoad(m2::PointD const & point, m2::PointD const & direction, double radius,
                                   EdgeProj & proj);

private:
  /// Worker thread function
  void ThreadFunc();

  /// This function is called in worker thread
  void CalculateRoute();
  /// Forwards |count| calls to |m_router|. |m_guard| must be locked and the router must not be calculating.
  void SwapRouterRoutes(size_t count);
  void ResetDelegate();
  static void LogCode(RouterResultCode code, double const elapsedSec);

  /// Blocks callbacks when routing has been cancelled
  class RouterDelegateProxy
  {
  public:
    RouterDelegateProxy(ReadyCallbackOwnership const & onReady, NeedMoreMapsCallback const & onNeedMoreMaps,
                        RemoveRouteCallback const & onRemoveRoute, PointCheckCallback const & onPointCheck,
                        ProgressCallback const & onProgress, ExtraRouteCallback const & onExtraRoute,
                        uint32_t timeoutSec);

    void OnReady(std::shared_ptr<RoutesResult> result, RouterResultCode resultCode);
    void OnNeedMoreMaps(uint64_t routeId, std::set<std::string> const & absentCounties);
    void OnRemoveRoute(RouterResultCode resultCode);
    void OnExtraRoute(uint64_t routesId, std::shared_ptr<RouteBase const> const & route,
                      std::optional<m2::PointD> const & mainDiffMidpoint);
    void SetRouteAddedCallback(RouteCallback const & callback) { m_delegate.SetRouteAddedCallback(callback); }
    /// The progress belongs to the main route, the searches after it are not reported.
    void StopProgress();
    void Cancel();

    /// Stops the search after the main route. The notice about absent regions is still delivered.
    void CancelExtraRoutes();
    /// The absent regions are found, so the search for them can't be broken by CancelExtraRoutes() any more.
    void OnAbsentRegionsReturned();

    /// The ui thread has got the route of this request or knows that there is none.
    bool IsAnswered() const { return m_isAnswered; }

    RouterDelegate const & GetDelegate() const { return m_delegate; }

  private:
    void OnProgress(float progress);
    void OnPointCheck(ms::LatLon const & pt);

    std::mutex m_guard;
    ReadyCallbackOwnership const m_onReadyOwnership;
    // |m_onNeedMoreMaps| may be called after |m_onReadyOwnership| if
    // - it's possible to build route only if to load some maps
    // - there's a faster route, but it's necessary to load some more maps to build it
    NeedMoreMapsCallback const m_onNeedMoreMaps;
    RemoveRouteCallback const m_onRemoveRoute;
    PointCheckCallback const m_onPointCheck;
    ProgressCallback m_onProgress;
    ExtraRouteCallback const m_onExtraRoute;
    RouterDelegate m_delegate;
    std::atomic<bool> m_isAnswered = false;
    bool m_isExtraCancelled = false;
    bool m_isAbsentReturned = false;
  };

private:
  std::mutex m_guard;

  /// Thread which executes routing calculation
  threads::SimpleThread m_thread;
  std::condition_variable m_threadCondVar;
  bool m_threadExit;
  bool m_hasRequest;

  /// Current request parameters
  bool m_clearState = false;
  Checkpoints m_checkpoints;
  GuidesTracks m_guides;

  m2::PointD m_startDirection = m2::PointD::Zero();
  bool m_adjustToPrevRoute = false;
  bool m_needAlternatives = true;
  std::shared_ptr<RouterDelegateProxy> m_delegateProxy;
  std::shared_ptr<AbsentRegionsFinder> m_absentRegionsFinder;
  std::shared_ptr<IRouter> m_router;

  // The router's state may be touched only when the worker thread is not inside IRouter::CalculateRoute().
  bool m_isCalculating = false;
  // The last started calculation returns other variants after the main route.
  bool m_hasExtraRoutes = false;
  // The last finished calculation has found a route.
  bool m_isRouteFound = false;
  // SwapAltRouteToActive() calls to forward when the running calculation ends.
  size_t m_pendingSwaps = 0;
  // The same, but made for the result which the next finished calculation replaces if it finds a route.
  size_t m_replacedResultSwaps = 0;
  // The router has got an odd number of SwapAltRouteToActive() calls since its last ClearState().
  bool m_isRouterSwapped = false;

  PointCheckCallback const m_pointCheckCallback;
  uint64_t m_routeCounter = 0;
};
}  // namespace routing
