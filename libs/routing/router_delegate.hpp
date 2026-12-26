#pragma once

#include "routing/routing_callbacks.hpp"

#include "geometry/latlon.hpp"

#include "base/cancellable.hpp"
#include "base/timer.hpp"

#include <mutex>

namespace routing
{
class RouterDelegate
{
public:
  static auto constexpr kNoTimeout = std::numeric_limits<uint32_t>::max();

  RouterDelegate();

  /// Set routing progress. Waits current progress status from 0 to 100.
  void OnProgress(float progress) const;
  void OnPointCheck(ms::LatLon const & point) const;
  /// Called by a router on its thread when |result| has got one more route and the router goes on searching
  /// for others. The first call brings the main route. |result| must be copied, the router keeps changing it.
  void OnRouteAdded(RoutesResult const & result) const;

  void SetProgressCallback(ProgressCallback const & progressCallback);
  void SetRouteAddedCallback(RouteCallback const & routeAddedCallback);
  void SetPointCheckCallback(PointCheckCallback const & pointCallback);

  void SetTimeout(uint32_t timeoutSec);

  base::Cancellable const & GetCancellable() const { return m_cancellable; }
  void Reset() { return m_cancellable.Reset(); }
  void Cancel() { return m_cancellable.Cancel(); }
  bool IsCancelled() const { return m_cancellable.IsCancelled(); }

private:
  ProgressCallback m_progressCallback;
  PointCheckCallback m_pointCallback;
  RouteCallback m_routeAddedCallback;

  base::Cancellable m_cancellable;
};
}  //  namespace routing
