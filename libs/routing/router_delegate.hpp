#pragma once

#include "routing/routing_callbacks.hpp"

#include "geometry/latlon.hpp"

#include "base/cancellable.hpp"
#include "base/timer.hpp"

#include <mutex>

namespace routing
{
/// Is also cancelled when the parent is, which must outlive it.
class LinkedCancellable : public base::Cancellable
{
public:
  void SetParent(base::Cancellable const & parent) { m_parent = &parent; }
  Status CancellationStatus() const override
  {
    auto const status = Cancellable::CancellationStatus();
    return status == Status::Active && m_parent ? m_parent->CancellationStatus() : status;
  }

private:
  base::Cancellable const * m_parent = nullptr;
};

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
  /// For a part of a longer search: stops with |parent| too, which must outlive this one.
  void SetParent(RouterDelegate const & parent) { m_cancellable.SetParent(parent.m_cancellable); }

  base::Cancellable const & GetCancellable() const { return m_cancellable; }
  void Reset() { return m_cancellable.Reset(); }
  void Cancel() { return m_cancellable.Cancel(); }
  bool IsCancelled() const { return m_cancellable.IsCancelled(); }

private:
  ProgressCallback m_progressCallback;
  PointCheckCallback m_pointCallback;
  RouteCallback m_routeAddedCallback;

  LinkedCancellable m_cancellable;
};
}  //  namespace routing
