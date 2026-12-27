#pragma once

#include "routing/router.hpp"
#include "routing/timetable_store.hpp"

#include <functional>
#include <map>
#include <memory>
#include <optional>
#include <string>
#include <utility>
#include <vector>

namespace routing
{
/// Public transport by the clock from the timetables on the phone. Without a trip in them, or with stops on the way,
/// it returns the route of |transit|, whose times are only estimates.
class TimetableRouter : public IRouter
{
public:
  using MakeRouterFn = std::function<std::unique_ptr<IRouter>()>;

  TimetableRouter(std::shared_ptr<TimetableStore> store, std::unique_ptr<IRouter> transit, MakeRouterFn makePedestrian);

  // IRouter overrides:
  std::string GetName() const override { return m_transit->GetName(); }
  void ClearState() override;
  void SetGuides(GuidesTracks && guides) override;
  RouterResultCode CalculateRoute(Checkpoints const & checkpoints, m2::PointD const & startDirection,
                                  bool adjustToPrevRoute, bool needAlternatives, RouterDelegate const & delegate,
                                  RoutesResult & result) override;
  bool FindClosestProjectionToRoad(m2::PointD const & point, m2::PointD const & direction, double radius,
                                   EdgeProj & proj) override;
  void SetRouteStyle(RouteStyle style) override { m_transit->SetRouteStyle(style); }

private:
  struct MeasuredWalk
  {
    timetable::Walk m_walk;
    std::vector<m2::PointD> m_path;
  };
  using WalkKey = std::pair<timetable::StopId, timetable::StopId>;
  using MeasuredWalks = std::map<WalkKey, MeasuredWalk>;

  timetable::Result FindTrips(timetable::Planner const & planner, timetable::Query & query, MeasuredWalks & walks,
                              RouterDelegate const & delegate);
  /// nullopt when the map gives no answer, so the estimate stays.
  std::optional<MeasuredWalk> MeasureWalk(m2::PointD const & from, m2::PointD const & to, double straightMeters,
                                          uint32_t timeoutSec, RouterDelegate const & parent);
  static RouteBase MakeRoute(timetable::Planner const & planner, timetable::Query const & query,
                             timetable::Journey const & journey, MeasuredWalks const & walks);

  std::shared_ptr<TimetableStore> m_store;
  std::unique_ptr<IRouter> m_transit;
  MakeRouterFn m_makePedestrian;
  std::unique_ptr<IRouter> m_pedestrian;
};
}  // namespace routing
