#include "routing_manager.hpp"

#include "map/routing_mark.hpp"
#include "map/timetable_json.hpp"

#include "routing/absent_regions_finder.hpp"
#include "routing/checkpoint_predictor.hpp"
#include "routing/drive_history.hpp"
#include "routing/index_router.hpp"
#include "routing/route.hpp"
#include "routing/routing_callbacks.hpp"
#include "routing/ruler_router.hpp"
#include "routing/speed_camera.hpp"
#include "routing/timetable_router.hpp"

#include "storage/country_info_getter.hpp"
#include "storage/routing_helpers.hpp"

#include "indexer/classificator.hpp"
#include "indexer/data_source.hpp"
#include "indexer/ftypes_matcher.hpp"

#include "drape_frontend/drape_engine.hpp"
#include "drape_frontend/visual_params.hpp"

#include "routing_common/num_mwm_id.hpp"

#include "platform/country_file.hpp"
#include "platform/distance.hpp"
#include "platform/duration.hpp"
#include "platform/platform.hpp"

#include "geometry/algorithm.hpp"
#include "geometry/mercator.hpp"  // kPointEqualityEps
#include "geometry/parametrized_segment.hpp"

#include "coding/file_reader.hpp"
#include "coding/file_writer.hpp"
#include "coding/internal/file_data.hpp"

#include "base/logging.hpp"
#include "base/scope_guard.hpp"
#include "base/small_map.hpp"
#include "base/stl_helpers.hpp"
#include "base/string_utils.hpp"

#include <glaze/json.hpp>

#include <algorithm>
#include <map>
#include <set>

using namespace routing;

namespace route_points_json
{
struct RoutePointJson
{
  int type = 0;
  std::string title;
  std::string subtitle;
  double x = 0.0;
  double y = 0.0;
  bool replaceWithMyPosition = false;
};

RoutePointJson ToRoutePointJson(RouteMarkData const & data)
{
  return {.type = static_cast<int>(data.m_pointType),
          .title = data.m_title,
          .subtitle = data.m_subTitle,
          .x = data.m_position.x,
          .y = data.m_position.y,
          .replaceWithMyPosition = data.m_replaceWithMyPositionAfterRestart};
}

RouteMarkData ToRouteMarkData(RoutePointJson const & point)
{
  RouteMarkData data;
  data.m_pointType = static_cast<RouteMarkType>(point.type);
  data.m_title = point.title;
  data.m_subTitle = point.subtitle;
  data.m_position = {point.x, point.y};
  data.m_replaceWithMyPositionAfterRestart = point.replaceWithMyPosition;
  return data;
}
}  // namespace route_points_json

namespace
{
std::string_view constexpr kRouterTypeKey = "router";

double constexpr kRouteScaleMultiplier = 1.5;
// The car is still moving when the new route comes: it must not begin with a turn that is already behind.
double constexpr kGapBeforeAvoidedM = 200.0;

std::string const kRoutePointsFile = "route_points.dat";

uint32_t constexpr kInvalidTransactionId = 0;

void FillTurnsDistancesForRendering(std::vector<RouteSegment> const & segments, double baseDistance,
                                    std::vector<double> & turns)
{
  using namespace routing::turns;
  turns.clear();
  turns.reserve(segments.size());
  for (auto const & s : segments)
  {
    auto const & t = s.GetTurn();
    CHECK_NOT_EQUAL(t.m_turn, CarDirection::Count, ());
    // We do not render some of the turn directions.
    if (t.m_turn == CarDirection::None || t.m_turn == CarDirection::StartAtEndOfStreet ||
        t.m_turn == CarDirection::StayOnRoundAbout || t.m_turn == CarDirection::ReachedYourDestination)
    {
      continue;
    }
    turns.push_back(s.GetDistFromBeginningMerc() - baseDistance);
  }
}

void FillTrafficForRendering(std::vector<RouteSegment> const & segments, std::vector<traffic::SpeedGroup> & traffic)
{
  traffic.clear();
  traffic.reserve(segments.size());
  for (auto const & s : segments)
    traffic.push_back(s.GetTraffic());
}

RouteMarkData GetLastPassedPoint(BookmarkManager * bmManager, std::vector<RouteMarkData> const & points)
{
  ASSERT_GREATER_OR_EQUAL(points.size(), 2, ());
  ASSERT(points[0].m_pointType == RouteMarkType::Start, ());
  RouteMarkData data = points[0];

  for (int i = static_cast<int>(points.size()) - 1; i >= 0; i--)
  {
    if (points[i].m_isPassed)
    {
      data = points[i];
      break;
    }
  }

  // Last passed point will be considered as start point.
  data.m_pointType = RouteMarkType::Start;
  data.m_intermediateIndex = 0;
  if (data.m_isMyPosition)
  {
    data.m_position = bmManager->MyPositionMark().GetPivot();
    data.m_isMyPosition = false;
    data.m_replaceWithMyPositionAfterRestart = true;
  }

  return data;
}

std::string SerializeRoutePoints(std::vector<RouteMarkData> const & points)
{
  ASSERT_GREATER_OR_EQUAL(points.size(), 2, ());
  std::vector<route_points_json::RoutePointJson> pointsJson;
  pointsJson.reserve(points.size());
  for (auto const & p : points)
    pointsJson.push_back(route_points_json::ToRoutePointJson(p));

  std::string buffer;
  if (auto const error = glz::write_json(pointsJson, buffer); error)
    MYTHROW(RootException, (glz::format_error(error)));
  return buffer;
}

std::vector<RouteMarkData> DeserializeRoutePoints(std::string const & data)
{
  std::vector<route_points_json::RoutePointJson> pointsJson;
  glz::opts constexpr opts{.error_on_unknown_keys = false, .error_on_missing_keys = false};
  if (auto const error = glz::read<opts>(pointsJson, data); error || pointsJson.empty())
    return {};

  std::vector<RouteMarkData> result;
  result.reserve(pointsJson.size());
  for (auto const & pointJson : pointsJson)
  {
    auto point = route_points_json::ToRouteMarkData(pointJson);
    if (point.m_position.EqualDxDy(m2::PointD::Zero(), mercator::kPointEqualityEps))
      continue;

    result.push_back(std::move(point));
  }

  if (result.size() < 2)
    return {};

  return result;
}

VehicleType GetVehicleType(RouterType routerType)
{
  switch (routerType)
  {
  case RouterType::Pedestrian: return VehicleType::Pedestrian;
  case RouterType::Bicycle: return VehicleType::Bicycle;
  case RouterType::Vehicle: return VehicleType::Car;
  case RouterType::Transit: return VehicleType::Transit;
  case RouterType::Ruler: return VehicleType::Transit;
  case RouterType::Count: CHECK(false, ("Invalid type", routerType)); return VehicleType::Count;
  }
  UNREACHABLE();
}

// Maps a barrier point-feature classificator type (stored in routing::Route::GetWarnings) to a UI
// warning mark type. Mirrors ftypes::IsWayChecker; this is the single place to extend when adding
// a new barrier warning kind.
class BarrierWarningChecker : public ftypes::BaseChecker
{
public:
  BarrierWarningChecker()
  {
    Classificator const & c = classif();
    std::pair<char const *, RoadWarningMarkType> const types[] = {
        {"gate", RoadWarningMarkType::Gate},
        {"lift_gate", RoadWarningMarkType::LiftGate},
    };

    m_marks.Reserve(std::size(types));
    for (auto const & e : types)
    {
      uint32_t const type = c.GetTypeByPath({"barrier", e.first});
      m_types.push_back(type);
      m_marks.Insert(type, e.second);
    }
    m_marks.FinishBuilding();
  }

  DECLARE_CHECKER_INSTANCE(BarrierWarningChecker);

  /// @returns RoadWarningMarkType::Count if |type| is not a known barrier warning.
  RoadWarningMarkType GetWarningType(uint32_t type) const
  {
    if (auto const * res = m_marks.Find(ftype::Trunc(type, 2)))
      return *res;
    return RoadWarningMarkType::Count;
  }

private:
  base::SmallMap<uint32_t, RoadWarningMarkType> m_marks;
};

drape_ptr<df::Subroute> CreateDrapeSubroute(std::vector<RouteSegment> const & segments, m2::PointD const & startPt,
                                            double baseDistance, double baseDepth, routing::RouterType routerType)
{
  auto subroute = make_unique_dp<df::Subroute>();
  subroute->m_baseDistance = baseDistance;
  subroute->m_baseDepthIndex = baseDepth;

  auto constexpr kBias = 1.0;

  if (routerType == RouterType::Transit)
  {
    subroute->m_headFakeDistance = -kBias;
    subroute->m_tailFakeDistance = kBias;
    subroute->m_polyline.Add(startPt);
    return subroute;
  }

  std::vector<m2::PointD> points;
  points.reserve(segments.size() + 1);
  points.push_back(startPt);
  for (auto const & s : segments)
    points.push_back(s.GetJunction().GetPoint());

  if (points.size() < 2)
  {
    LOG(LWARNING, ("Invalid subroute. Points number =", points.size()));
    return nullptr;
  }

  if (routerType == RouterType::Ruler)
  {
    auto const subrouteLen = segments.back().GetDistFromBeginningMerc() - baseDistance;
    subroute->m_headFakeDistance = -kBias;
    subroute->m_tailFakeDistance = subrouteLen + kBias;
    subroute->m_polyline = m2::PolylineD(std::move(points));
    return subroute;
  }

  // We support visualization of fake edges only in the head and in the tail of subroute.
  auto constexpr kInvalidId = std::numeric_limits<size_t>::max();
  auto firstReal = kInvalidId;
  auto lastReal = kInvalidId;
  for (size_t i = 0; i < segments.size(); ++i)
  {
    if (!segments[i].GetSegment().IsRealSegment())
      continue;

    if (firstReal == kInvalidId)
      firstReal = i;
    lastReal = i;
  }

  if (firstReal == kInvalidId)
  {
    // All segments are fake.
    subroute->m_headFakeDistance = 0.0;
    subroute->m_tailFakeDistance = 0.0;
  }
  else
  {
    CHECK_NOT_EQUAL(firstReal, kInvalidId, ());
    CHECK_NOT_EQUAL(lastReal, kInvalidId, ());

    auto constexpr kEps = 1e-5;

    // To prevent visual artefacts, in the case when all head segments are real
    // m_headFakeDistance must be less than 0.0.
    auto const headLen = (firstReal > 0) ? segments[firstReal - 1].GetDistFromBeginningMerc() - baseDistance : 0.0;
    if (AlmostEqualAbs(headLen, 0.0, kEps))
      subroute->m_headFakeDistance = -kBias;
    else
      subroute->m_headFakeDistance = headLen;

    // To prevent visual artefacts, in the case when all tail segments are real
    // m_tailFakeDistance must be greater than the length of the subroute.
    auto const subrouteLen = segments.back().GetDistFromBeginningMerc() - baseDistance;
    auto const tailLen = segments[lastReal].GetDistFromBeginningMerc() - baseDistance;
    if (AlmostEqualAbs(tailLen, subrouteLen, kEps))
      subroute->m_tailFakeDistance = subrouteLen + kBias;
    else
      subroute->m_tailFakeDistance = tailLen;
  }

  subroute->m_polyline = m2::PolylineD(std::move(points));
  return subroute;
}
}  // namespace

namespace
{
std::string_view constexpr kLearnFromDrivesKey = "LearnFromDrives";

std::string GetDriveHistoryPath()
{
  return GetPlatform().SettingsPathForFile("drive_times.txt");
}

void SaveDriveHistory(std::shared_ptr<routing::DriveHistory const> const & history)
{
  GetPlatform().RunTask(Platform::Thread::File, [history]()
  {
    auto const data = history->Serialize();
    base::WriteToTempAndRenameToFile(GetDriveHistoryPath(), [&data](std::string const & path)
    {
      try
      {
        FileWriter writer(path);
        writer.Write(data.data(), data.size());
        return true;
      }
      catch (RootException const & e)
      {
        LOG(LWARNING, ("Can't save the drive history:", e.Msg()));
        return false;
      }
    });
  });
}

void LoadDriveHistory(std::shared_ptr<routing::DriveHistory> const & history)
{
  GetPlatform().RunTask(Platform::Thread::File, [history]()
  {
    auto const path = GetDriveHistoryPath();
    if (!Platform::IsFileExistsByFullPath(path))
      return;
    std::string data;
    try
    {
      FileReader(path).ReadAsString(data);
    }
    catch (RootException const & e)
    {
      LOG(LWARNING, ("Can't read the drive history:", e.Msg()));
      return;
    }
    if (!history->Deserialize(data))
      LOG(LWARNING, ("The drive history is broken, starting a new one."));
  });
}

/// The followed route.
class RouteRoad : public extrapolation::Road
{
public:
  explicit RouteRoad(RoutingSession const & session) : m_session(session) {}

  uint64_t GetId() const override
  {
    auto const * route = m_session.GetRouteUnderCar();
    if (route != m_route || (route && route->GetTotalDistanceMeters() != m_lengthM))
    {
      m_route = route;
      m_lengthM = route ? route->GetTotalDistanceMeters() : 0.0;
      ++m_id;
    }
    return route ? m_id : 0;
  }

  std::optional<double> Find(location::GpsInfo const & info) const override
  {
    auto const * route = m_session.GetRouteUnderCar();
    return route ? route->FindDistance(info) : std::nullopt;
  }

  std::optional<Point> At(double distM) const override
  {
    auto const * route = m_session.GetRouteUnderCar();
    auto const place = route ? route->GetPlace(distM) : std::nullopt;
    if (!place)
      return {};
    return Point{place->m_pt, place->m_bearing};
  }

private:
  RoutingSession const & m_session;
  // Only to see that it is another one.
  mutable void const * m_route = nullptr;
  mutable double m_lengthM = 0.0;
  mutable uint64_t m_id = 0;
};
}  // namespace

RoutingManager::RoutingManager(Callbacks && callbacks, Delegate & delegate)
  : m_callbacks(std::move(callbacks))
  , m_delegate(delegate)
  , m_extrapolator([this](location::GpsInfo const & gpsInfo) { this->OnExtrapolatedLocationUpdate(gpsInfo); },
                   std::make_unique<RouteRoad>(m_routingSession))
  , m_timetables(std::make_shared<TimetableStore>(GetPlatform().SettingsDir() + "timetables"))
{
  m_routingSession.Init(
#ifdef SHOW_ROUTE_DEBUG_MARKS
      [this](m2::PointD const & pt)
  {
    if (m_bmManager == nullptr)
      return;
    auto editSession = m_bmManager->GetEditSession();
    editSession.SetIsVisible(UserMark::Type::DEBUG_MARK, true);
    editSession.CreateUserMark<DebugMarkPoint>(pt);
  }
#else
      nullptr
#endif
  );

  bool learnFromDrives = true;
  settings::TryGet(kLearnFromDrivesKey, learnFromDrives);
  m_driveHistory->SetEnabled(learnFromDrives);
  LoadDriveHistory(m_driveHistory);
  m_routingSession.SetDriveRecorder(
      std::make_unique<DriveRecorder>(*m_driveHistory, [this]() { SaveDriveHistory(m_driveHistory); }));

  m_routingSession.SetRoutingCallbacks([this](RoutesResult const & result, RouterResultCode code)
  {
    OnBuildRouteReady(result, code);
    CheckRoadBlocks(code);
  }, [this](RoutesResult const & result, RouterResultCode code)
  {
    OnRebuildRouteReady(result, code);
    CheckRoadBlocks(code);
  }, [this](uint64_t routeId, storage::CountriesSet const & absentCountries)
  { OnNeedMoreMaps(routeId, absentCountries); }, [this](RouterResultCode code) { OnRemoveRoute(code); });

  m_routingSession.SetRebuildFailedCallback([this](RouterResultCode code) { CheckRoadBlocks(code); });
  m_routingSession.SetExtraRouteCallback([this](RoutesResult const & result) { OnExtraRouteReady(result); });

  m_routingSession.SetCheckpointCallback([this](size_t passedCheckpointIdx)
  {
    GetPlatform().RunTask(Platform::Thread::Gui, [this, passedCheckpointIdx]()
    {
      size_t const pointsCount = GetRoutePointsCount();

      // TODO(@bykoianko). Since routing system may invoke callbacks from different threads and here
      // we have to use gui thread, ASSERT is not correct. Uncomment it and delete condition after
      // refactoring of threads usage in routing system.
      // ASSERT_LESS(passedCheckpointIdx, pointsCount, ());
      if (passedCheckpointIdx >= pointsCount)
        return;

      if (passedCheckpointIdx == 0)
        OnRoutePointPassed(RouteMarkType::Start, 0);
      else if (passedCheckpointIdx + 1 == pointsCount)
        OnRoutePointPassed(RouteMarkType::Finish, 0);
      else
        OnRoutePointPassed(RouteMarkType::Intermediate, passedCheckpointIdx - 1);
    });
  });

  m_routingSession.SetSpeedCamShowCallback([this](m2::PointD const & point, double cameraSpeedKmPH)
  {
    GetPlatform().RunTask(Platform::Thread::Gui, [this, point, cameraSpeedKmPH]()
    {
      if (m_routeSpeedCamShowCallback)
        m_routeSpeedCamShowCallback(point, cameraSpeedKmPH);

      auto editSession = m_bmManager->GetEditSession();
      auto mark = editSession.CreateUserMark<SpeedCameraMark>(point);

      mark->SetIndex(0);
      if (IsMotorwayCamera(*m_bmManager, point))
        mark->SetOnMotorway();
      if (cameraSpeedKmPH == SpeedCameraOnRoute::kNoSpeedInfo)
        return;

      double speed = cameraSpeedKmPH;
      if (measurement_utils::GetMeasurementUnits() == measurement_utils::Units::Imperial)
        speed = measurement_utils::KmphToMiph(cameraSpeedKmPH);

      mark->SetTitle(strings::to_string(static_cast<int>(speed + 0.5)));
    });
  });

  m_routingSession.SetSpeedCamClearCallback([this]()
  {
    GetPlatform().RunTask(Platform::Thread::Gui, [this]()
    {
      m_bmManager->GetEditSession().ClearGroup(UserMark::Type::SPEED_CAM);
      if (m_routeSpeedCamsClearCallback)
        m_routeSpeedCamsClearCallback();
    });
  });
}

void RoutingManager::SetBookmarkManager(BookmarkManager * bmManager)
{
  m_bmManager = bmManager;
}

void RoutingManager::SetTransitManager(TransitReadManager * transitManager)
{
  m_transitReadManager = transitManager;
}

void RoutingManager::OnBuildRouteReady(RoutesResult const & result, RouterResultCode code)
{
  // @TODO(bykoianko) Remove |code| from callback signature.
  CHECK_EQUAL(code, RouterResultCode::NoError, ());
  HidePreviewSegments();

  auto const hasWarnings = InsertRoute(result);
  m_drapeEngine.SafeCall(&df::DrapeEngine::StopLocationFollow);

  // Validate route (in case of bicycle routing it can be invalid).
  ASSERT(result.IsValid(), ());
  auto const & active = result.GetActive();
  // Do not show the full route if one or more stops were added, for easier multi-stop trip planning.
  if (active.IsValid() && active.GetSubrouteCount() < 2 && m_currentRouterType != routing::RouterType::Ruler)
  {
    m2::RectD routeRect = active.GetLimitRect();
    routeRect.Scale(kRouteScaleMultiplier);
    m_drapeEngine.SafeCall(&df::DrapeEngine::SetModelViewRect, routeRect, true /* applyRotation */, -1 /* zoom */,
                           true /* isAnim */, true /* useVisibleViewport */);
  }

  LoadRouteHeights();
  CallRouteBuilded(hasWarnings ? RouterResultCode::HasWarnings : code, storage::CountriesSet());
}

void RoutingManager::OnRebuildRouteReady(RoutesResult const & result, RouterResultCode code)
{
  HidePreviewSegments();

  if (code != RouterResultCode::NoError)
    return;

  auto const hasWarnings = InsertRoute(result);
  LoadRouteHeights();
  CallRouteBuilded(hasWarnings ? RouterResultCode::HasWarnings : code, storage::CountriesSet());
}

void RoutingManager::LoadRouteHeights()
{
  auto const * route = m_routingSession.GetRoute();
  if (m_currentRouterType != RouterType::Vehicle || !route || !m_numMwmIDs)
    return;

  RouteRoads roads(*route);
  std::map<NumMwmId, MwmSet::MwmId> mwmIds;
  for (auto const & segment : roads.m_segments)
  {
    auto const id = segment.GetMwmId();
    if (mwmIds.find(id) == mwmIds.end() && m_numMwmIDs->ContainsFileForMwm(id))
      mwmIds.emplace(id, GetMwmId(id));
  }

  auto weakRoute = m_routingSession.GetRouteWeak();
  auto const onReady = [this, weakRoute](RouteHeights && heights)
  {
    GetPlatform().RunTask(Platform::Thread::Gui, [this, weakRoute, heights = std::move(heights)]() mutable
    {
      if (m_routingSession.SetRouteHeights(weakRoute, std::move(heights)) && HasRouteAltitude() &&
          m_routeHeightsCallback)
        m_routeHeightsCallback();
    });
  };
  ReadRouteHeightsInBackground(
      std::make_shared<RouteHeightsReader>(m_callbacks.m_dataSourceGetter(), std::move(roads), std::move(mwmIds)),
      [weakRoute] { return weakRoute.expired(); }, onReady);
}

void RoutingManager::OnExtraRouteReady(RoutesResult const & result)
{
  // The shown routes, the camera and everything calculated for the selected route stay as they are.
  if (m_drapeEngine && m_currentRouterType != RouterType::Ruler)
  {
    auto const transitDisplay =
        m_currentRouterType == RouterType::Transit ? MakeTransitRouteDisplay() : std::shared_ptr<TransitRouteDisplay>();
    auto const countWarnings = [this]
    {
      size_t count = 0;
      for (auto const & [_, warnings] : m_roadWarnings)
        count += warnings.size();
      return count;
    };
    size_t const oldWarnings = countWarnings();
    InsertSingleRoute(result.m_routes.back(), false /* isActive */, 0.0 /* depthOffset */, transitDisplay,
                      m_roadWarnings);
    CreateRouteAltMarks(result);
    if (countWarnings() != oldWarnings)
      CreateRoadWarningMarks(m_roadWarnings, true /* onlyPlanning */);
  }

  if (m_extraRouteCallback)
    m_extraRouteCallback();
}

void RoutingManager::OnNeedMoreMaps(uint64_t routeId, storage::CountriesSet const & absentCountries)
{
  // No need to inform user about maps needed for the route if the method is called
  // when RoutingSession contains a new route.
  if (m_routingSession.IsRouteValid() && !m_routingSession.IsRouteId(routeId))
    return;

  HidePreviewSegments();
  CallRouteBuilded(RouterResultCode::NeedMoreMaps, absentCountries);
}

void RoutingManager::OnRemoveRoute(routing::RouterResultCode code)
{
  HidePreviewSegments();
  RemoveRoute(true /* deactivateFollowing */);
  CallRouteBuilded(code, storage::CountriesSet());
}

void RoutingManager::OnRoutePointPassed(RouteMarkType type, size_t intermediateIndex)
{
  // Remove route point.
  ASSERT(m_bmManager != nullptr, ());
  RoutePointsLayout routePoints(*m_bmManager);
  routePoints.PassRoutePoint(type, intermediateIndex);

  if (type == RouteMarkType::Finish)
    RemoveRoute(false /* deactivateFollowing */);

  // The stops passed in a preview are still to be driven to.
  if (!m_isPreviewDrive)
    SaveRoutePoints();
}

void RoutingManager::OnLocationUpdate(location::GpsInfo const & info)
{
  m_extrapolator.OnLocationUpdate(info);
}

RouterType RoutingManager::GetBestRouter(m2::PointD const & startPoint, m2::PointD const & finalPoint) const
{
  // todo Implement something more sophisticated here (or delete the method).
  return GetLastUsedRouter();
}

RouterType RoutingManager::GetLastUsedRouter() const
{
  std::string routerTypeStr;
  if (!settings::Get(kRouterTypeKey, routerTypeStr))
    return RouterType::Vehicle;

  auto const routerType = FromString(routerTypeStr);

  switch (routerType)
  {
  case RouterType::Pedestrian:
  case RouterType::Bicycle:
  case RouterType::Transit:
  case RouterType::Ruler: return routerType;
  default: return RouterType::Vehicle;
  }
}

bool RoutingManager::SetRoadBlocks(traffic::AllMwmTrafficInfo && blocks)
{
  m_closedRoads = std::move(blocks);
  return UpdateRoadBlocks(false /* forceRebuild */);
}

bool RoutingManager::UpdateRoadBlocks(bool forceRebuild)
{
  traffic::AllMwmTrafficInfo blocks = m_closedRoads;
  for (auto const & [mwmId, avoided] : m_avoidedRoads)
  {
    if (!mwmId.IsAlive())
      continue;
    auto coloring = avoided;
    if (auto & closed = blocks[mwmId]; closed)
      coloring.insert(closed->begin(), closed->end());
    blocks[mwmId] = std::make_shared<traffic::TrafficInfo::Coloring const>(std::move(coloring));
  }

  auto const sameColoring = [](auto const & a, auto const & b) { return *a.second == *b.second; };
  if (blocks.size() == m_roadBlocks.size() &&
      std::equal(blocks.begin(), blocks.end(), m_roadBlocks.begin(),
                 [&](auto const & a, auto const & b) { return a.first == b.first && sameColoring(a, b); }))
  {
    return false;
  }

  // A route that is being built is not started again: that would take longer, and from where the old one began.
  // CheckRoadBlocks looks at it when it is there.
  bool const isBuilding = m_routingSession.IsCalculating();
  if (isBuilding)
  {
    m_routeBlocks.OnChangeWhileBuilding(m_roadBlocks);
    m_isRebuildDue |= forceRebuild;
  }
  m_roadBlocks = std::move(blocks);
  // The car of a preview would go on along the old route.
  bool const isRebuildNeeded = !isBuilding && !m_isPreviewDrive && (forceRebuild || HasNewBlockOnRoute());
  m_routingSession.SetRoadBlocks(m_roadBlocks, isRebuildNeeded);
  return isRebuildNeeded;
}

bool RoutingManager::AvoidRouteAhead(double lengthM)
{
  auto const route = m_routingSession.GetRoute();
  if (m_currentRouterType != RouterType::Vehicle || !m_routingSession.IsRouteValid() || !route || !m_numMwmIDs)
    return false;

  auto const & segments = route->GetRouteSegments();
  auto const [from, to] =
      route_ahead::SegmentsToAvoid(route->GetSegDistanceMeters(), segments.size(),
                                   route->GetCurrentDistanceFromBeginMeters(), kGapBeforeAvoidedM, lengthM);
  std::vector<std::pair<MwmSet::MwmId, traffic::TrafficInfo::RoadSegmentId>> roads;
  for (size_t i = from; i < to; ++i)
  {
    auto const & segment = segments[i].GetSegment();
    if (!segment.IsRealSegment() || !m_numMwmIDs->ContainsFileForMwm(segment.GetMwmId()))
      continue;
    auto const mwmId = GetMwmId(segment.GetMwmId());
    if (!mwmId.IsAlive())
      continue;
    roads.emplace_back(mwmId, ToRoadSegment(segment));
  }
  if (roads.empty())
    return false;

  for (auto const & [mwmId, road] : roads)
    m_avoidedRoads[mwmId][road] = traffic::SpeedGroup::TempBlock;
  m_lastAvoided = std::move(roads);
  UpdateRoadBlocks(false /* forceRebuild */);
  return true;
}

void RoutingManager::StopAvoiding()
{
  if (m_avoidedRoads.empty())
    return;
  m_avoidedRoads.clear();
  m_lastAvoided.clear();
  UpdateRoadBlocks(m_routingSession.IsRouteValid() /* forceRebuild */);
}

RoutingManager::AvoidState RoutingManager::GetAvoidState() const
{
  if (m_avoidedRoads.empty())
    return AvoidState::Nothing;
  auto const route = m_routingSession.GetRoute();
  if (m_routingSession.IsCalculating() || !m_routingSession.IsRouteValid() || !route || !m_numMwmIDs)
    return AvoidState::Calculating;

  std::set<std::pair<MwmSet::MwmId, traffic::TrafficInfo::RoadSegmentId>> ahead;
  auto const & segments = route->GetRouteSegments();
  for (size_t i = std::min(route->GetCurrentIter().m_ind, segments.size()); i < segments.size(); ++i)
  {
    auto const & segment = segments[i].GetSegment();
    if (segment.IsRealSegment() && m_numMwmIDs->ContainsFileForMwm(segment.GetMwmId()))
      ahead.emplace(GetMwmId(segment.GetMwmId()), ToRoadSegment(segment));
  }
  // The new route has to leave the old one somewhere, so a part of it may stay.
  auto const count = std::count_if(m_lastAvoided.begin(), m_lastAvoided.end(),
                                   [&ahead](auto const & road) { return ahead.contains(road); });
  return 2 * static_cast<size_t>(count) > m_lastAvoided.size() ? AvoidState::NoWayAround : AvoidState::Avoided;
}

void RoutingManager::ShowRouteOverview()
{
  auto const route = m_routingSession.GetRoute();
  if (!m_routingSession.IsRouteValid() || !route)
    return;

  auto const & points = route->GetPoly().GetPoints();
  m2::RectD rect;
  for (size_t i = std::min(route->GetCurrentIter().m_ind, points.size()); i < points.size(); ++i)
    rect.Add(points[i]);
  if (!rect.IsValid())
    return;

  rect.Scale(kRouteScaleMultiplier);
  m_drapeEngine.SafeCall(&df::DrapeEngine::StopLocationFollow);
  m_drapeEngine.SafeCall(&df::DrapeEngine::SetModelViewRect, rect, true /* applyRotation */, -1 /* zoom */,
                         true /* isAnim */, true /* useVisibleViewport */);
}

traffic::TrafficInfo::RoadSegmentId RoutingManager::ToRoadSegment(Segment const & segment)
{
  using RoadSegmentId = traffic::TrafficInfo::RoadSegmentId;
  return {segment.GetFeatureId(), static_cast<uint16_t>(segment.GetSegmentIdx()),
          segment.IsForward() ? RoadSegmentId::kForwardDirection : RoadSegmentId::kReverseDirection};
}

void RoutingManager::CheckRoadBlocks(RouterResultCode code)
{
  bool const isRebuildDue = std::exchange(m_isRebuildDue, false);
  if (m_routeBlocks.OnRouteReady(m_roadBlocks, code == RouterResultCode::NoError) || isRebuildDue)
    RebuildIfNewBlockOnRoute(isRebuildDue);
}

void RoutingManager::RebuildIfNewBlockOnRoute(bool forceRebuild)
{
  // After everybody has got the route.
  GetPlatform().RunTask(Platform::Thread::Gui, [this, forceRebuild]()
  {
    if (m_routingSession.IsCalculating() || m_isPreviewDrive)
      return;
    if (forceRebuild ? m_routingSession.IsRouteValid() : HasNewBlockOnRoute())
      m_routingSession.SetRoadBlocks(m_roadBlocks, true /* rebuild */);
  });
}

bool RoutingManager::HasNewBlockOnRoute() const
{
  auto const route = m_routingSession.GetRoute();
  if (!route || !m_numMwmIDs)
    return false;

  // Closed segments by country name, as route segments carry the router's NumMwmId.
  using Blocks = std::map<std::string, traffic::TrafficInfo::Coloring const *>;
  auto const byCountry = [](traffic::AllMwmTrafficInfo const & blocks)
  {
    Blocks res;
    for (auto const & [mwmId, coloring] : blocks)
      if (mwmId.IsAlive())
        res[mwmId.GetInfo()->GetCountryName()] = coloring.get();
    return res;
  };
  auto const now = byCountry(m_roadBlocks);
  auto const before = byCountry(m_routeBlocks.BuiltWith());
  auto const isClosed = [](Blocks const & blocks, std::string const & country,
                           traffic::TrafficInfo::RoadSegmentId const & segment)
  {
    auto const it = blocks.find(country);
    return it != blocks.end() && it->second->count(segment) != 0;
  };

  for (auto const & routeSegment : route->GetRouteSegments())
  {
    auto const & segment = routeSegment.GetSegment();
    if (!m_numMwmIDs->ContainsFileForMwm(segment.GetMwmId()))
      continue;
    auto const & country = m_numMwmIDs->GetFile(segment.GetMwmId()).GetName();
    auto const id = ToRoadSegment(segment);
    if (isClosed(now, country, id) && !isClosed(before, country, id))
      return true;
  }
  return false;
}

void RoutingManager::Init(std::shared_ptr<routing::NumMwmIds> ptr)
{
  m_numMwmIDs = std::move(ptr);
  m_numMwmTree = MakeNumMwmTree(*m_numMwmIDs, m_callbacks.m_countryInfoGetter());

  SetRouterImpl(GetLastUsedRouter());
}

void RoutingManager::SetRouterImpl(RouterType type)
{
  VehicleType const vehicleType = GetVehicleType(type);

  m_loadAltitudes = vehicleType != VehicleType::Car;

  std::unique_ptr<IRouter> router;
  std::unique_ptr<AbsentRegionsFinder> absentFinder;

  if (type == RouterType::Ruler)
    router = std::make_unique<RulerRouter>();
  else
  {
    auto & dataSource = m_callbacks.m_dataSourceGetter();

    auto const countryFileGetter = [this](m2::PointD const & p)
    { return m_callbacks.m_countryInfoGetter().GetRegionCountryId(p); };

    auto const localFileChecker = [this, &dataSource](std::string const & countryFile)
    {
      MwmSet::MwmId mwmId = dataSource.GetMwmIdByCountryFile(platform::CountryFile(countryFile));
      if (!mwmId.IsAlive())
      {
        /// @todo Temporary hack, works only for splitted regions.
        /// Should delegate "old" (outdated) countries check to the Framework.
        platform::CountryFile parent(m_callbacks.m_countryParentNameGetterFn(countryFile));
        if (!parent.IsEmpty())
          mwmId = dataSource.GetMwmIdByCountryFile(parent);
      }

      return mwmId.IsAlive();
    };

    auto const getMwmRectByName = [this](std::string const & countryId)
    { return m_callbacks.m_countryInfoGetter().GetLimitRectForLeaf(countryId); };

    auto const makeIndexRouter = [this, countryFileGetter, getMwmRectByName, &dataSource](VehicleType vehicle)
    {
      auto indexRouter = std::make_unique<IndexRouter>(
          vehicle, vehicle != VehicleType::Car, m_callbacks.m_countryParentNameGetterFn, countryFileGetter,
          getMwmRectByName, m_numMwmIDs, m_numMwmTree, m_routingSession, dataSource);
      indexRouter->SetDriveHistory(m_driveHistory);
      return indexRouter;
    };
    router = makeIndexRouter(vehicleType);
    if (type == RouterType::Transit)
    {
      router = std::make_unique<TimetableRouter>(
          m_timetables, std::move(router), [makeIndexRouter] { return makeIndexRouter(VehicleType::Pedestrian); });
    }
    absentFinder = std::make_unique<AbsentRegionsFinder>(countryFileGetter, localFileChecker, m_numMwmIDs, dataSource);
  }

  m_routingSession.SetRoutingSettings(GetRoutingSettings(vehicleType));
  m_routingSession.SetRouter(std::move(router), std::move(absentFinder));
  m_currentRouterType = type;
}

void RoutingManager::RemoveRoute(bool deactivateFollowing)
{
  GetPlatform().RunTask(Platform::Thread::Gui, [this, deactivateFollowing]()
  {
    {
      auto es = m_bmManager->GetEditSession();
      es.ClearGroup(UserMark::Type::TRANSIT);
      es.ClearGroup(UserMark::Type::SPEED_CAM);
      es.ClearGroup(UserMark::Type::ROAD_WARNING);
      es.ClearGroup(UserMark::Type::ROUTE_ALT);
    }
    if (deactivateFollowing)
      SetPointsFollowingMode(false /* enabled */);
  });

  if (deactivateFollowing)
  {
    m_transitReadManager->BlockTransitSchemeMode(false /* isBlocked */);
    // Remove all subroutes.
    m_drapeEngine.SafeCall(&df::DrapeEngine::RemoveSubroute, dp::DrapeID(), true /* deactivateFollowing */);
  }
  else
  {
    df::DrapeEngineLockGuard lock(m_drapeEngine);
    if (lock)
    {
      std::lock_guard<std::mutex> lockSubroutes(m_drapeSubroutesMutex);
      for (auto const & subrouteId : m_drapeSubroutes)
        lock.Get()->RemoveSubroute(subrouteId, false /* deactivateFollowing */);
    }
  }

  {
    std::lock_guard<std::mutex> lock(m_drapeSubroutesMutex);
    m_drapeSubroutes.clear();
    m_transitRouteInfo = TransitRouteInfo();
  }
}

void RoutingManager::ClearAlternativeRoutes()
{
  // Synchronously clear ETA balloons. RemoveRoute uses RunTask(Gui) which only fires after
  // the current GUI flow returns, leaving stale marks briefly visible; we call the same path
  // directly since RoutingManager is GUI-thread-only.
  m_bmManager->GetEditSession().ClearGroup(UserMark::Type::ROUTE_ALT);

  m_drapeEngine.SafeCall(&df::DrapeEngine::RemoveAlternativeSubroutes);
}

void RoutingManager::CollectRoadWarnings(std::vector<routing::RouteSegment> const & segments,
                                         m2::PointD const & startPt, double baseDistance,
                                         RoadWarningsCollection & roadWarnings)
{
  double currentDistance = baseDistance;
  double startDistance = baseDistance;
  RoadWarningMarkType lastWarn = RoadWarningMarkType::Count;
  for (size_t i = 0; i < segments.size(); ++i)
  {
    auto const currentWarn = ChooseRoadWarning(segments[i].GetRoadTypes(), m_currentRouterType);
    if (currentWarn != lastWarn)
    {
      if (lastWarn != RoadWarningMarkType::Count)
      {
        ASSERT(!roadWarnings[lastWarn].empty(), ());
        roadWarnings[lastWarn].back().m_distance = segments[i].GetDistFromBeginningMeters() - startDistance;
      }

      if (currentWarn != RoadWarningMarkType::Count)
      {
        startDistance = currentDistance;
        auto const featureId =
            FeatureID(GetMwmId(segments[i].GetSegment().GetMwmId()), segments[i].GetSegment().GetFeatureId());
        auto const markPoint = i == 0 ? startPt : segments[i - 1].GetJunction().GetPoint();
        roadWarnings[currentWarn].push_back(RoadInfo(markPoint, featureId));
      }
      lastWarn = currentWarn;
    }
    currentDistance = segments[i].GetDistFromBeginningMeters();
  }
  if (lastWarn != RoadWarningMarkType::Count)
    roadWarnings[lastWarn].back().m_distance = segments.back().GetDistFromBeginningMeters() - startDistance;
}

void RoutingManager::CollectRoadPointWarnings(RouteBase const & route, RoadWarningsCollection & roadWarnings)
{
  // The heavy barrier lookup already ran on the routing thread (IndexRouter::RedressRoute);
  // here we just translate the stored barrier types into UI mark types and filter by router type.
  auto const & checker = BarrierWarningChecker::Instance();
  for (auto const & warning : route.GetWarnings())
  {
    auto const markType = checker.GetWarningType(warning.m_type);
    if (markType == RoadWarningMarkType::Count || !IsWarningShownFor(markType, m_currentRouterType))
      continue;

    // Check for duplicates (from alt routes).
    RoadInfo const toInsert(warning.m_point, warning.m_featureId);
    auto & resVec = roadWarnings[markType];
    if (!base::IsExistIf(resVec, [&toInsert](RoadInfo const & ri)
    {
      return ri.m_featureId == toInsert.m_featureId &&
             ri.m_startPoint.EqualDxDy(toInsert.m_startPoint, kMwmPointAccuracy);
    }))
      resVec.push_back(toInsert);
  }
}

void RoutingManager::CreateRoadWarningMarks(RoadWarningsCollection roadWarnings, bool onlyPlanning)
{
  if (roadWarnings.empty())
    return;

  GetPlatform().RunTask(Platform::Thread::Gui, [this, roadWarnings = std::move(roadWarnings), onlyPlanning]()
  {
    // Navigation could start before this task.
    if (onlyPlanning && (m_routingSession.IsFollowing() || !m_routingSession.IsRouteValid()))
      return;

    auto es = m_bmManager->GetEditSession();
    es.ClearGroup(UserMark::Type::ROAD_WARNING);
    for (auto const & typeInfo : roadWarnings)
    {
      auto const type = typeInfo.first;
      for (size_t i = 0; i < typeInfo.second.size(); ++i)
      {
        auto const & routeInfo = typeInfo.second[i];
        auto mark = es.CreateUserMark<RoadWarningMark>(routeInfo.m_startPoint);
        mark->SetIndex(static_cast<uint32_t>(i));
        mark->SetRoadWarningType(type);
        mark->SetFeatureId(routeInfo.m_featureId);
        // Point warnings (gate/lift_gate) sit on a single vertex and carry no span length.
        if (routeInfo.m_distance > 0.0)
          mark->SetDistance(platform::Distance::CreateFormatted(routeInfo.m_distance).ToString());
      }
    }
  });
}

namespace
{
// Multiplier applied to the alpha channel of subroute colors for alternative (non-active) routes.
float constexpr kAlternativeRouteAlphaMul = 0.5f;

}  // namespace

void RoutingManager::CreateRouteAltMarks(routing::RoutesResult const & result)
{
  if (result.m_routes.empty())
    return;

  // Snapshot the data we need so the Gui-thread task doesn't depend on |result|'s lifetime.
  struct AltMarkInfo
  {
    m2::PointD m_pt;
    std::string m_eta;
    size_t m_idx;
    bool m_isActive;
  };
  std::vector<AltMarkInfo> infos;
  infos.reserve(result.m_routes.size());

  for (size_t i = 0; i < result.m_routes.size(); ++i)
  {
    auto const & r = result.m_routes[i];
    if (!r.IsValid())
      continue;

    // Alts carry a divergence midpoint (set by IndexRouter::CalculateRoute) so the balloon lands
    // where the alt actually differs from the active route. Active route has no diff — fall back
    // to the geometric midpoint of the whole route.
    auto const & diffMid = r.GetDiffMidpoint();
    m2::PointD const pivot = diffMid ? *diffMid : r.GetMidpoint();
    // Whole minutes past, at least one, as in the panels: rounded up it said another time than they do.
    auto const minutes = std::max(1UL, static_cast<unsigned long>(r.GetTotalTimeSec()) / 60);
    infos.push_back({pivot, platform::Duration(minutes * 60).GetHoursMinutesString(), i,
                     i == result.m_activeIdx});
  }

  GetPlatform().RunTask(Platform::Thread::Gui, [this, infos = std::move(infos)]()
  {
    // Place each balloon up or down based on the midpoint's latitude relative to the others:
    // the northern midpoint (larger mercator y) gets the up balloon, the southern one goes down.
    // +y in drape vertex-normal space is downward, so (0, -N) lifts the body above the pivot.
    float constexpr kAltMarkOffsetPx = 50.0f;
    double avgY = 0.0;
    for (auto const & info : infos)
      avgY += info.m_pt.y;
    avgY /= static_cast<double>(infos.size());

    // Navigation could start before this task.
    if (m_routingSession.IsFollowing() || !m_routingSession.IsRouteValid())
      return;

    auto es = m_bmManager->GetEditSession();
    es.ClearGroup(UserMark::Type::ROUTE_ALT);
    for (auto const & info : infos)
    {
      auto mark = es.CreateUserMark<RouteAltMark>(info.m_pt);
      mark->SetEta(info.m_eta);
      mark->SetRouteIdx(info.m_idx);
      mark->SetIsActive(info.m_isActive);
      float const sign = (info.m_pt.y >= avgY) ? -1.0f : 1.0f;
      mark->SetPixelOffset({0.0f, sign * kAltMarkOffsetPx});
    }
  });
}

MwmSet::MwmId RoutingManager::GetMwmId(routing::NumMwmId numMwmId) const
{
  return m_callbacks.m_dataSourceGetter().GetMwmIdByCountryFile(m_numMwmIDs->GetFile(numMwmId));
}

std::vector<route_ahead::Point> RoutingManager::GetRouteAhead(double behindM, double aheadM) const
{
  auto const * route = m_routingSession.GetRoute();
  if (!m_routingSession.IsRouteValid() || !route || !m_numMwmIDs)
    return {};

  auto const & segments = route->GetRouteSegments();
  route_ahead::TunnelReader tunnels(m_callbacks.m_dataSourceGetter(), [this](NumMwmId id)
  { return m_numMwmIDs->ContainsFileForMwm(id) ? GetMwmId(id) : MwmSet::MwmId(); });

  // Up to the next stop: an estimate must not pass it.
  size_t end = segments.size();
  size_t const current = route->GetCurrentIter().m_ind;
  if (route->GetCurrentSubrouteIdx() < route->GetSubrouteCount())
  {
    size_t const stop = route->GetSubrouteAttrs(route->GetCurrentSubrouteIdx()).GetEndSegmentIdx();
    if (stop > current)
      end = std::min(end, stop);
  }

  return route_ahead::Collect(route->GetPoly().GetPoints(), route->GetSegDistanceMeters(), end, current,
                              route->GetCurrentDistanceFromBeginMeters(), behindM, aheadM, [&](size_t i)
  { return i < segments.size() && tunnels.IsTunnel(segments[i].GetSegment()); });
}

junction_ways::Junction const & RoutingManager::GetJunctionWays()
{
  static junction_ways::Junction const kNone;
  auto const * route = m_routingSession.GetRoute();
  if (!m_routingSession.IsRouteValid() || !route || !m_numMwmIDs)
    return kNone;

  double distanceM;
  turns::TurnItem turn;
  route->GetNearestTurn(distanceM, turn);
  auto const & points = route->GetPoly().GetPoints();
  auto const & segments = route->GetRouteSegments();
  size_t const i = turn.m_index;
  if (i == 0 || i >= segments.size() || i + 1 >= points.size())
    return kNone;

  if (!m_junctionAhead || m_junctionAhead->m_point != points[i] || m_junctionAhead->m_before != points[i - 1] ||
      m_junctionAhead->m_after != points[i + 1])
  {
    m_junctionAhead = JunctionAhead{points[i - 1], points[i], points[i + 1], {}};
    auto const id = segments[i].GetSegment().GetMwmId();
    if (m_numMwmIDs->ContainsFileForMwm(id))
    {
      m_junctionAhead->m_junction =
          junction_ways::Read(m_callbacks.m_dataSourceGetter(), GetMwmId(id), points[i - 1], points[i], points[i + 1]);
    }
  }
  return m_junctionAhead->m_junction;
}

std::optional<signs_ahead::Sign> RoutingManager::GetSignAhead(double aheadM)
{
  // The map is read once per stretch, before the car comes to the end of the former one.
  double constexpr kStretchM = 3000.0;
  double constexpr kReadBeforeEndM = 1000.0;

  auto const * route = m_routingSession.GetRoute();
  if (!m_routingSession.IsRouteValid() || !route || !m_numMwmIDs)
    return {};

  auto const & points = route->GetPoly().GetPoints();
  auto const & segments = route->GetRouteSegments();
  auto const & endsM = route->GetSegDistanceMeters();
  double const currentM = route->GetCurrentDistanceFromBeginMeters();
  double const routeM = endsM.back();

  auto const & read = m_stretchSigns;
  if (!read || read->m_start != points.front() || read->m_finish != points.back() || read->m_routeM != routeM ||
      currentM < read->m_fromM || (read->m_toM < routeM && currentM > read->m_toM - kReadBeforeEndM))
  {
    size_t const from = route->GetCurrentIter().m_ind;
    std::vector<m2::PointD> stretch = {points[from]};
    std::vector<double> distancesM = {from > 0 ? endsM[from - 1] : 0.0};
    std::vector<MwmSet::MwmId> mwmIds;
    for (size_t i = from; i < segments.size() && distancesM.back() < currentM + kStretchM; ++i)
    {
      stretch.push_back(points[i + 1]);
      distancesM.push_back(endsM[i]);
      auto const id = segments[i].GetSegment().GetMwmId();
      if (!m_numMwmIDs->ContainsFileForMwm(id))
        continue;
      if (auto const mwmId = GetMwmId(id); mwmIds.empty() || mwmIds.back() != mwmId)
        mwmIds.push_back(mwmId);
    }
    base::SortUnique(mwmIds);
    m_stretchSigns = StretchSigns{points.front(),
                                  points.back(),
                                  routeM,
                                  distancesM.front(),
                                  distancesM.back(),
                                  signs_ahead::Read(m_callbacks.m_dataSourceGetter(), mwmIds, stretch, distancesM)};
  }

  auto sign = signs_ahead::FindNext(m_stretchSigns->m_signs, currentM, aheadM);
  if (sign)
    sign->m_distanceM -= currentM;
  return sign;
}

void RoutingManager::ReturnOnRoute(location::GpsInfo const & info)
{
  if (IsRoutingActive())
    m_routingSession.ReturnOnRoute(info);
}

std::shared_ptr<TransitRouteDisplay> RoutingManager::MakeTransitRouteDisplay()
{
  // clang-format off
  return std::make_shared<TransitRouteDisplay>(*m_transitReadManager,
        [this](routing::NumMwmId numMwmId) { return GetMwmId(numMwmId); },
        m_callbacks.m_stringsBundleGetter, m_bmManager, m_transitSymbolSizes);
  // clang-format on
}

bool RoutingManager::InsertRoute(RoutesResult const & result)
{
  if (!m_drapeEngine || result.m_routes.empty())
    return false;

  // TODO: Now we always update whole route, so we need to remove previous one.
  RemoveRoute(false /* deactivateFollowing */);

  RoadWarningsCollection roadWarnings;

  bool const isTransitRoute = (m_currentRouterType == RouterType::Transit);
  std::shared_ptr<TransitRouteDisplay> transitRouteDisplay;
  if (isTransitRoute)
    transitRouteDisplay = MakeTransitRouteDisplay();

  // In follow (navigation) mode only the active route is drawn — alternatives and ETA balloons
  // would clutter the moving map and the ETA is shown in the navigation UI instead.
  bool const isFollowing = m_routingSession.IsFollowing();
  // The trips of a timetable are in a list with their times, on the map they would only cover each other.
  bool const isTimetable = result.m_timetableStatus == TimetableStatus::Trips;
  if (!isFollowing && !isTimetable)
  {
    for (size_t i = 0; i < result.m_routes.size(); ++i)
    {
      if (i == result.m_activeIdx)
        continue;
      // A TransitRouteDisplay accumulates steps/distance across all subroutes fed to it, so an
      // alternative route must use its own throwaway display: it draws just its (muted) polyline,
      // without corrupting the active route's distance/steps or duplicating its stop marks (the
      // alt's display is never asked for route info or marks).
      auto const altDisplay = isTransitRoute ? MakeTransitRouteDisplay() : transitRouteDisplay;
      InsertSingleRoute(result.m_routes[i], false /* isActive */, 0.0 /* depthOffset */, altDisplay, roadWarnings);
    }
  }
  // Lift the active route by 10 so it stays above alternative subroutes even when polylines overlap.
  // The offset must exceed the per-route subroute count (count is typically 1, so 10 is plenty).
  InsertSingleRoute(result.GetActive(), true /* isActive */, 10.0 /* depthOffset */, transitRouteDisplay, roadWarnings);

  if (!isFollowing && !isTimetable && m_currentRouterType != RouterType::Ruler && result.m_routes.size() >= 2)
    CreateRouteAltMarks(result);

  {
    std::lock_guard<std::mutex> lock(m_drapeSubroutesMutex);
    m_transitRouteInfo = isTransitRoute ? transitRouteDisplay->GetRouteInfo() : TransitRouteInfo();
  }

  if (isTransitRoute)
  {
    GetPlatform().RunTask(Platform::Thread::Gui, [transitRouteDisplay = std::move(transitRouteDisplay)]()
    { transitRouteDisplay->CreateTransitMarks(); });
  }

  // We render marks for every warning, but only an avoidable warning (toll/ferry/dirty) on a car
  // route should surface the "driving options" affordance via RouterResultCode::HasWarnings.
  // Steps/gate/lift_gate have no avoid option, and non-car routes have no driving options at all.
  bool const hasDrivingOptionsWarning =
      m_currentRouterType == RouterType::Vehicle &&
      base::AnyOf(roadWarnings, [](auto const & w) { return IsAvoidableRoadWarning(w.first); });

  m_roadWarnings = std::move(roadWarnings);
  CreateRoadWarningMarks(m_roadWarnings, false /* onlyPlanning */);

  return hasDrivingOptionsWarning;
}

void RoutingManager::InsertSingleRoute(RouteBase const & route, bool isActive, double depthOffset,
                                       std::shared_ptr<TransitRouteDisplay> const & transitRouteDisplay,
                                       RoadWarningsCollection & roadWarnings)
{
  if (!route.IsValid())
    return;

  float const alphaMul = isActive ? 1.0f : kAlternativeRouteAlphaMul;

  std::vector<RouteSegment> segments;
  double distance = 0.0;
  auto const subroutesCount = route.GetSubrouteCount();
  for (size_t subrouteIndex = route.GetCurrentSubrouteIdx(); subrouteIndex < subroutesCount; ++subrouteIndex)
  {
    route.GetSubrouteInfo(subrouteIndex, segments);

    auto const startPt = route.GetSubrouteAttrs(subrouteIndex).GetStart().GetPoint();
    auto subroute =
        CreateDrapeSubroute(segments, startPt, distance,
                            static_cast<double>(subroutesCount - subrouteIndex - 1) + depthOffset, m_currentRouterType);
    if (!subroute)
      continue;
    subroute->m_alphaMul = alphaMul;
    distance = segments.back().GetDistFromBeginningMerc();
    switch (m_currentRouterType)
    {
    case RouterType::Vehicle:
    {
      subroute->m_routeType = df::RouteType::Car;
      subroute->AddStyle(df::SubrouteStyle(df::kRouteColor, df::kRouteOutlineColor));
      // Skip traffic colors on alternatives — keep them visually muted and easy to distinguish.
      if (isActive)
      {
        FillTrafficForRendering(segments, subroute->m_traffic);
        FillTurnsDistancesForRendering(segments, subroute->m_baseDistance, subroute->m_turns);
        std::lock_guard<std::mutex> lock(m_routeHighlightsMutex);
        subroute->m_segmentColors =
            route_highlights::ComputeSegmentColors(subroute->m_polyline.GetPoints(), m_routeHighlights);
        if (!m_routeHighlights.empty())
        {
          auto const painted = std::count_if(subroute->m_segmentColors.begin(), subroute->m_segmentColors.end(),
                                             [](std::string const & c) { return !c.empty(); });
          LOG(LINFO, ("Route highlights:", m_routeHighlights.size(), "given,", painted, "of",
                      subroute->m_polyline.GetSize() - 1, "route segments painted"));
        }
      }
      break;
    }
    case RouterType::Transit:
    {
      subroute->m_routeType = df::RouteType::Transit;
      auto const & trip = route.GetTimetableTrip();
      if (!(trip ? transitRouteDisplay->ProcessTimetableTrip(*trip, segments, *subroute)
                 : transitRouteDisplay->ProcessSubroute(segments, *subroute)))
      {
        continue;
      }
      break;
    }
    case RouterType::Pedestrian:
    {
      subroute->m_routeType = df::RouteType::Pedestrian;
      subroute->AddStyle(df::SubrouteStyle(df::kRoutePedestrian, df::RoutePattern(4.0, 2.0)));
      break;
    }
    case RouterType::Bicycle:
    {
      subroute->m_routeType = df::RouteType::Bicycle;
      subroute->AddStyle(df::SubrouteStyle(df::kRouteBicycle, df::RoutePattern(8.0, 2.0)));
      if (isActive)
        FillTurnsDistancesForRendering(segments, subroute->m_baseDistance, subroute->m_turns);
      break;
    }
    case RouterType::Ruler:
    {
      subroute->m_routeType = df::RouteType::Ruler;
      subroute->AddStyle(df::SubrouteStyle(df::kRouteRuler, df::RoutePattern(16.0, 2.0)));
      break;
    }
    default: CHECK(false, ("Unknown router type"));
    }

    CollectRoadWarnings(segments, startPt, subroute->m_baseDistance, roadWarnings);

    auto const subrouteId =
        m_drapeEngine.SafeCallWithResult(&df::DrapeEngine::AddSubroute, df::SubrouteConstPtr(subroute.release()));

    std::lock_guard<std::mutex> lock(m_drapeSubroutesMutex);
    m_drapeSubroutes.push_back(subrouteId);
  }

  // Point warnings (barrier nodes) are precomputed on the routing thread (IndexRouter::RedressRoute)
  // and stored in the route; read them once (route-global, not per-subroute).
  CollectRoadPointWarnings(route, roadWarnings);
}

void RoutingManager::FollowRoute()
{
  if (!m_routingSession.EnableFollowMode())
    return;

  m_transitReadManager->BlockTransitSchemeMode(true /* isBlocked */);

  // On a route positions are predicted for cars and bicycles only.
  m_extrapolator.SetMode(m_currentRouterType == RouterType::Vehicle || m_currentRouterType == RouterType::Bicycle
                             ? extrapolation::Extrapolator::Mode::Always
                             : extrapolation::Extrapolator::Mode::Off);
  m_delegate.OnRouteFollow(m_currentRouterType);

  m_bmManager->GetEditSession().ClearGroup(UserMark::Type::ROAD_WARNING);
  HideRoutePoint(RouteMarkType::Start);
  SetPointsFollowingMode(true /* enabled */);

  ClearAlternativeRoutes();

  CancelRecommendation(Recommendation::RebuildAfterPointsLoading);
}

void RoutingManager::SetRouteHighlights(std::vector<RouteHighlight> && highlights)
{
  {
    std::lock_guard<std::mutex> lock(m_routeHighlightsMutex);
    if (m_routeHighlights == highlights)
      return;
    m_routeHighlights = std::move(highlights);
  }

  // The hazard layer pushes highlights as soon as it sees the route polyline, which can be before
  // the session reports the route built; waiting for that state lost them (and the unchanged set
  // is never pushed again). RouteCall is a no-op when no route has been delivered yet.
  bool hasRoute = false;
  m_routingSession.RouteCall([&hasRoute](RoutesResult const &) { hasRoute = true; });
  if (route_highlights::RedrawOnChange(m_currentRouterType == RouterType::Vehicle, hasRoute))
    m_routingSession.RouteCall([this](RoutesResult const & result) { InsertRoute(result); });
}

bool RoutingManager::SetTrafficJams(std::vector<RouteHighlight> && jams)
{
  if (m_trafficJams == jams)
    return false;
  m_trafficJams = std::move(jams);

  bool const changed = m_routingSession.SetJamsFinder([this](RouteBase const & route)
  {
    if (m_currentRouterType != RouterType::Vehicle || !route.IsValid())
      return std::vector<RouteBase::Jam>();
    auto const & segments = route.GetRouteSegments();
    std::vector<m2::PointD> polyline;
    polyline.reserve(segments.size() + 1);
    polyline.push_back(route.GetSubroutes().front().GetStart().GetPoint());
    for (auto const & s : segments)
      polyline.push_back(s.GetJunction().GetPoint());
    return route_highlights::FindJams(polyline, m_trafficJams);
  });

  if (changed && !m_routingSession.IsFollowing())
  {
    m_routingSession.RouteCall([this](RoutesResult const & result)
    {
      if (result.m_routes.size() >= 2)
        CreateRouteAltMarks(result);
    });
  }
  return changed;
}

void RoutingManager::SetDriveLearningEnabled(bool enabled)
{
  settings::Set(kLearnFromDrivesKey, enabled);
  m_driveHistory->SetEnabled(enabled);
}

void RoutingManager::SetPreviewDrive(bool isPreview)
{
  m_isPreviewDrive = isPreview;
  bool learnFromDrives = true;
  settings::TryGet(kLearnFromDrivesKey, learnFromDrives);
  m_driveHistory->SetEnabled(learnFromDrives && !isPreview);
}

void RoutingManager::EraseDriveHistory()
{
  m_driveHistory->Erase();
  SaveDriveHistory(m_driveHistory);
}

bool RoutingManager::SwapActiveAlternative(size_t idx)
{
  if (!m_routingSession.SwapActiveAlternative(idx))
    return false;

  // Re-render drape with the new active variant and notify platform UI (elevation profile,
  // route info, etc.) via the same RouteBuilded callback path used by the initial build, so
  // any cached route data on the Android/iOS side is refreshed for the new active route.
  bool hasWarnings = false;
  m_routingSession.RouteCall([this, &hasWarnings](routing::RoutesResult const & result)
  { hasWarnings = InsertRoute(result); });
  LoadRouteHeights();
  CallRouteBuilded(hasWarnings ? RouterResultCode::HasWarnings : RouterResultCode::NoError, storage::CountriesSet());
  // The variants that were not active have not been looked at.
  RebuildIfNewBlockOnRoute(false /* forceRebuild */);
  return true;
}

routing::RoutesResult const * RoutingManager::GetRoutesResult() const
{
  // RouteCall is a no-op when no result has been delivered yet, so the out param stays null.
  routing::RoutesResult const * result = nullptr;
  m_routingSession.RouteCall([&result](routing::RoutesResult const & r) { result = &r; });
  return result;
}

std::string RoutingManager::GetTimetableJson(bool isRouteFound) const
{
  if (!isRouteFound)
  {
    // The time of travel can still be changed, and the timetable may be the reason.
    routing::RoutesResult nothing;
    if (m_currentRouterType == RouterType::Transit)
      nothing.m_timetableStatus = m_timetables->GetLastStatus();
    return ::GetTimetableJson(nothing, m_timetables->GetTime());
  }
  auto const * result = GetRoutesResult();
  return result && m_currentRouterType == RouterType::Transit ? ::GetTimetableJson(*result, m_timetables->GetTime())
                                                              : std::string();
}

std::string RoutingManager::GetTimetableSourcesJson() const
{
  return ::GetTimetableSourcesJson(m_timetables->GetFeeds());
}

bool RoutingManager::TryTapOnAlternativeRoute(m2::PointD const & mercator, double mercatorPerPixel)
{
  // Alts aren't drawn during navigation and the active route shouldn't be tap-swappable.
  if (!IsRoutingActive() || m_routingSession.IsFollowing() || !m_routingSession.IsRouteValid())
    return false;

  // Pixel-radius for the tap area. Matches the visual half-width the routes are drawn with;
  // closer than this and we treat the tap as hitting that polyline.
  double constexpr kTapPixels = 16.0;
  double const tapMerc = kTapPixels * df::VisualParams::Instance().GetVisualScale() * mercatorPerPixel;
  double const tapMercSq = tapMerc * tapMerc;
  m2::RectD const tapRect(mercator, tapMerc, tapMerc);

  // Only the chosen trip of a timetable is drawn, the others are in the list.
  if (auto const * result = GetRoutesResult(); result && result->m_timetableStatus == routing::TimetableStatus::Trips)
    return false;

  int targetIdx = -1;
  double bestSq = tapMercSq;
  m_routingSession.RouteCall([&](routing::RoutesResult const & result)
  {
    for (size_t i = 0; i < result.m_routes.size(); ++i)
    {
      if (i == result.m_activeIdx)
        continue;

      std::optional<m2::PointD> prev;
      result.m_routes[i].ForEachPoint([&](geometry::PointWithAltitude const & p)
      {
        if (prev)
        {
          auto const & p2 = p.GetPoint();
          if (m2::RectD(*prev, p2).IsIntersect(tapRect))
          {
            m2::ParametrizedSegment<m2::PointD> seg(*prev, p2);
            double const distSq = seg.SquaredDistanceToPoint(mercator);
            if (distSq < bestSq)
            {
              bestSq = distSq;
              targetIdx = i;
            }
          }
        }
        prev = p.GetPoint();
      });
    }
  });

  return targetIdx >= 0 ? SwapActiveAlternative(targetIdx) : false;
}

void RoutingManager::CloseRouting(bool removeRoutePoints)
{
  m_extrapolator.SetMode(extrapolation::Extrapolator::Mode::Driving);
  // Hide preview.
  HidePreviewSegments();

  if (m_routingSession.IsBuilt())
    m_routingSession.EmitCloseRoutingEvent();
  m_routingSession.Reset();
  RemoveRoute(true /* deactivateFollowing */);

  if (removeRoutePoints)
  {
    m_bmManager->GetEditSession().ClearGroup(UserMark::Type::ROUTING);
    CancelRecommendation(Recommendation::RebuildAfterPointsLoading);
    m_timetables->SetTime({});  // The next trip is for now again.
    StopAvoiding();
    m_isRebuildDue = false;
  }
}

void RoutingManager::SetLastUsedRouter(RouterType type)
{
  settings::Set(kRouterTypeKey, ToString(type));
}

void RoutingManager::HideRoutePoint(RouteMarkType type, size_t intermediateIndex)
{
  RoutePointsLayout routePoints(*m_bmManager);
  RouteMarkPoint * mark = routePoints.GetRoutePointForEdit(type, intermediateIndex);
  if (mark != nullptr)
    mark->SetIsVisible(false);
}

bool RoutingManager::IsMyPosition(RouteMarkType type, size_t intermediateIndex)
{
  RoutePointsLayout routePoints(*m_bmManager);
  RouteMarkPoint const * mark = routePoints.GetRoutePoint(type, intermediateIndex);
  return mark != nullptr && mark->IsMyPosition();
}

std::vector<RouteMarkData> RoutingManager::GetRoutePoints() const
{
  std::vector<RouteMarkData> result;
  RoutePointsLayout routePoints(*m_bmManager);
  for (auto const & p : routePoints.GetRoutePoints())
    result.push_back(p->GetMarkData());
  return result;
}

size_t RoutingManager::GetRoutePointsCount() const
{
  RoutePointsLayout routePoints(*m_bmManager);
  return routePoints.GetRoutePointsCount();
}

bool RoutingManager::CouldAddIntermediatePoint() const
{
  if (!IsRoutingActive())
    return false;

  return m_bmManager->GetUserMarkIds(UserMark::Type::ROUTING).size() < RoutePointsLayout::kMaxRoutePointsCount;
}

void RoutingManager::KeepSingleMyPosition(RoutePointsLayout & layout, RouteMarkData & added) const
{
  ASSERT(added.m_isMyPosition, ());
  auto const * existing = layout.GetMyPositionPoint();
  if (existing == nullptr)
    return;

  // BuildRoute() moves the following point to the same position, so it refuses these two as neighbours.
  auto const & myPosition = m_bmManager->MyPositionMark();
  auto const position = myPosition.HasPosition() ? myPosition.GetPivot() : added.m_position;

  // When a start is added, |existing| may be a stop that is the start only until then.
  auto const existingType = existing->GetRoutePointType();
  if (added.m_pointType != RouteMarkType::Start && existingType == RouteMarkType::Start)
  {
    added.m_isMyPosition = false;
    added.m_position = position;
    return;
  }

  auto fixed = existing->GetMarkData();
  fixed.m_isMyPosition = false;
  fixed.m_isVisible = !fixed.m_isPassed;
  fixed.m_position = position;
  fixed.m_title = added.m_title;
  fixed.m_subTitle = added.m_subTitle;
  layout.GetRoutePointForEdit(existingType, existing->GetIntermediateIndex())->SetMarkData(std::move(fixed));
}

bool RoutingManager::AddRoutePoint(RouteMarkData && markData, bool optimize)
{
  ASSERT(m_bmManager != nullptr, ());
  RoutePointsLayout routePoints(*m_bmManager);
  bool const isIntermediate = markData.m_pointType == RouteMarkType::Intermediate;

  if (!isIntermediate)
    routePoints.RemoveRoutePoint(markData.m_pointType);

  if (markData.m_isMyPosition)
    KeepSingleMyPosition(routePoints, markData);

  bool const hasStart = routePoints.GetRoutePoint(RouteMarkType::Start) != nullptr;
  bool const hasFinish = routePoints.GetRoutePoint(RouteMarkType::Finish) != nullptr;
  if (isIntermediate)
    markData.m_intermediateIndex = routePoints.GetRoutePointsCount() - hasStart - hasFinish;

  markData.m_isVisible = !markData.m_isMyPosition;
  auto const * addedPoint = routePoints.AddRoutePoint(std::move(markData));
  if (addedPoint == nullptr)
    return false;

  // Ruler points describe the user's measurement, not a route to optimize.
  if (isIntermediate && optimize && hasStart && hasFinish && m_currentRouterType != RouterType::Ruler)
    ReorderIntermediatePoints(routePoints, addedPoint);
  return true;
}

void RoutingManager::ReplaceRoutePoint(RouteMarkType type, size_t intermediateIndex, RouteMarkData && markData)
{
  ASSERT(m_bmManager != nullptr, ());
  RoutePointsLayout routePoints(*m_bmManager);
  auto * target = routePoints.GetRoutePointForEdit(type, intermediateIndex);
  if (target == nullptr)
  {
    markData.m_pointType = type;
    AddRoutePoint(std::move(markData), false /* optimize */);
    return;
  }

  markData.m_pointType = type;
  markData.m_intermediateIndex = target->GetIntermediateIndex();
  if (markData.m_isMyPosition && !target->IsMyPosition())
    KeepSingleMyPosition(routePoints, markData);

  markData.m_isVisible = !markData.m_isMyPosition;
  target->SetMarkData(std::move(markData));
}

bool RoutingManager::OptimizeRoutePoints()
{
  ASSERT(m_bmManager != nullptr, ());
  if (IsRoutingFollowing() || m_currentRouterType == RouterType::Ruler ||
      m_bmManager->GetUserMarkIds(UserMark::Type::ROUTING).size() < 3)
    return false;
  RoutePointsLayout layout(*m_bmManager);
  if (layout.GetRoutePoint(RouteMarkType::Start) == nullptr || layout.GetRoutePoint(RouteMarkType::Finish) == nullptr)
    return false;
  return ReorderIntermediatePoints(layout, nullptr /* added */);
}

bool RoutingManager::ContinueRouteToPoint(RouteMarkData && markData)
{
  ASSERT(m_bmManager != nullptr, ());
  ASSERT(markData.m_pointType == RouteMarkType::Finish, ("New route point should have type RouteMarkType::Finish"));
  RoutePointsLayout routePoints(*m_bmManager);

  if (routePoints.GetRoutePointsCount() >= RoutePointsLayout::kMaxRoutePointsCount)
  {
    LOG(LWARNING, ("Cannot continue route: route points limit reached."));
    return false;
  }

  // Finish point is now Intermediate point
  RouteMarkPoint * finishMarkData = routePoints.GetRoutePointForEdit(RouteMarkType::Finish);
  if (finishMarkData == nullptr)
  {
    LOG(LWARNING, ("Cannot continue route: finish point is missing."));
    return false;
  }
  finishMarkData->SetRoutePointType(RouteMarkType::Intermediate);
  finishMarkData->SetIntermediateIndex(routePoints.GetRoutePointsCount() - 2);

  if (markData.m_isMyPosition)
    KeepSingleMyPosition(routePoints, markData);

  markData.m_intermediateIndex = routePoints.GetRoutePointsCount() - 1;
  markData.m_isVisible = !markData.m_isMyPosition;
  routePoints.AddRoutePoint(std::move(markData));
  return true;
}

void RoutingManager::RemoveRoutePoint(RouteMarkType type, size_t intermediateIndex)
{
  ASSERT(m_bmManager != nullptr, ());
  RoutePointsLayout routePoints(*m_bmManager);
  routePoints.RemoveRoutePoint(type, intermediateIndex);
}

void RoutingManager::RemoveRoutePoints()
{
  ASSERT(m_bmManager != nullptr, ());
  RoutePointsLayout routePoints(*m_bmManager);
  routePoints.RemoveRoutePoints();
}

void RoutingManager::RemoveIntermediateRoutePoints()
{
  ASSERT(m_bmManager != nullptr, ());
  RoutePointsLayout routePoints(*m_bmManager);
  routePoints.RemoveIntermediateRoutePoints();
}

void RoutingManager::RemovePassedRoutePoints()
{
  ASSERT(m_bmManager != nullptr, ());
  RoutePointsLayout routePoints(*m_bmManager);
  if (!routePoints.RemovePassedRoutePoints())
    return;

  // If the passed Start was removed, add a new one at the current position.
  if (routePoints.GetRoutePoint(RouteMarkType::Start) == nullptr)
  {
    RouteMarkData startPt;
    startPt.m_pointType = RouteMarkType::Start;
    startPt.m_isMyPosition = true;
    startPt.m_isVisible = false;
    startPt.m_position = m_bmManager->MyPositionMark().GetPivot();
    routePoints.AddRoutePoint(std::move(startPt));
  }
}

void RoutingManager::MoveRoutePoint(RouteMarkType currentType, size_t currentIntermediateIndex,
                                    RouteMarkType targetType, size_t targetIntermediateIndex)
{
  ASSERT(m_bmManager != nullptr, ());
  RoutePointsLayout routePoints(*m_bmManager);
  routePoints.MoveRoutePoint(currentType, currentIntermediateIndex, targetType, targetIntermediateIndex);
}

void RoutingManager::MoveRoutePoint(size_t currentIndex, size_t targetIndex)
{
  ASSERT(m_bmManager != nullptr, ());

  RoutePointsLayout routePoints(*m_bmManager);
  size_t const sz = routePoints.GetRoutePointsCount();
  if (sz == 1)
  {
    auto * point = routePoints.GetRoutePoints().front();
    auto const currentType = point->GetRoutePointType();
    ASSERT(currentType != RouteMarkType::Intermediate, ());
    ASSERT_LESS(currentIndex, 2, ());
    ASSERT_LESS(targetIndex, 2, ());
    ASSERT_NOT_EQUAL(currentIndex, targetIndex, ());
    // Either endpoint slot may be dragged, so flip the real point regardless of drag direction.
    point->SetRoutePointFullType(currentType == RouteMarkType::Start ? RouteMarkType::Finish : RouteMarkType::Start, 0);
    return;
  }
  auto const convertIndex = [sz](RouteMarkType & type, size_t & index)
  {
    if (index == 0)
    {
      type = RouteMarkType::Start;
      index = 0;
    }
    else if (index + 1 == sz)
    {
      type = RouteMarkType::Finish;
      index = 0;
    }
    else
    {
      type = RouteMarkType::Intermediate;
      --index;
    }
  };
  RouteMarkType currentType;
  RouteMarkType targetType;

  convertIndex(currentType, currentIndex);
  convertIndex(targetType, targetIndex);

  routePoints.MoveRoutePoint(currentType, currentIndex, targetType, targetIndex);
}

bool RoutingManager::ReverseRoutePoints()
{
  ASSERT(m_bmManager != nullptr, ());
  RoutePointsLayout routePoints(*m_bmManager);
  auto const points = routePoints.GetRoutePoints();
  if (points.size() < 2 || points.front()->GetRoutePointType() != RouteMarkType::Start ||
      points.back()->GetRoutePointType() != RouteMarkType::Finish)
    return false;

  for (size_t i = 0; i < points.size(); ++i)
  {
    size_t const reversedIndex = points.size() - 1 - i;
    auto * point = points[i];
    if (reversedIndex == 0)
      point->SetRoutePointFullType(RouteMarkType::Start, 0);
    else if (reversedIndex + 1 == points.size())
      point->SetRoutePointFullType(RouteMarkType::Finish, 0);
    else
      point->SetRoutePointFullType(RouteMarkType::Intermediate, reversedIndex - 1);

    point->SetPassed(false);
    point->SetIsVisible(!point->IsMyPosition());
  }
  return true;
}

bool RoutingManager::SwapStartAndFinish()
{
  ASSERT(m_bmManager != nullptr, ());
  RoutePointsLayout routePoints(*m_bmManager);
  auto * start = routePoints.GetRoutePointForEdit(RouteMarkType::Start);
  auto * finish = routePoints.GetRoutePointForEdit(RouteMarkType::Finish);
  if (start == nullptr || finish == nullptr)
    return false;

  start->SetRoutePointFullType(RouteMarkType::Finish, 0);
  finish->SetRoutePointFullType(RouteMarkType::Start, 0);
  for (auto * point : {start, finish})
  {
    point->SetPassed(false);
    point->SetIsVisible(!point->IsMyPosition());
  }
  return true;
}

void RoutingManager::SetPointsFollowingMode(bool enabled)
{
  ASSERT(m_bmManager != nullptr, ());
  RoutePointsLayout routePoints(*m_bmManager);
  routePoints.SetFollowingMode(enabled);
}

bool RoutingManager::ReorderIntermediatePoints(RoutePointsLayout & layout, RouteMarkPoint const * added)
{
  auto const points = layout.GetRoutePoints();
  ASSERT_GREATER_OR_EQUAL(points.size(), 3, ());
  ASSERT(points.front()->GetRoutePointType() == RouteMarkType::Start, ());
  ASSERT(points.back()->GetRoutePointType() == RouteMarkType::Finish, ());

  // Passed stops keep their slots; the rest of the route starts from the last of them.
  size_t lastPassedIndex = 0;
  for (size_t i = 1; i + 1 < points.size(); ++i)
    if (points[i]->IsPassed())
      lastPassedIndex = i;

  std::vector<RouteMarkPoint *> ordered;
  std::vector<RouteMarkPoint *> toPlace;
  for (size_t i = lastPassedIndex + 1; i + 1 < points.size(); ++i)
    if (added == nullptr || points[i] == added)
      toPlace.push_back(points[i]);
    else
      ordered.push_back(points[i]);

  std::vector<m2::PointD> positions;
  for (auto const * point : ordered)
    positions.push_back(point->GetPivot());

  CheckpointPredictor const predictor(points[lastPassedIndex]->GetPivot(), points.back()->GetPivot());
  for (auto * point : toPlace)
  {
    size_t const index = predictor.PredictPosition(positions, point->GetPivot());
    positions.insert(positions.begin() + index, point->GetPivot());
    ordered.insert(ordered.begin() + index, point);
  }

  // Greedy re-insertion depends on the current order and may produce a longer route. Commit only a strictly shorter
  // one to prevent repeated optimization from flipping between orders.
  if (added == nullptr)
  {
    double currentLength = 0.0;
    for (size_t i = lastPassedIndex; i + 1 < points.size(); ++i)
      currentLength += mercator::DistanceOnEarth(points[i]->GetPivot(), points[i + 1]->GetPivot());

    double optimizedLength = 0.0;
    m2::PointD const * previous = &points[lastPassedIndex]->GetPivot();
    for (auto const & position : positions)
    {
      optimizedLength += mercator::DistanceOnEarth(*previous, position);
      previous = &position;
    }
    optimizedLength += mercator::DistanceOnEarth(*previous, points.back()->GetPivot());
    if (optimizedLength >= currentLength)
      return false;
  }

  bool changed = false;
  for (size_t i = 0; i < ordered.size(); ++i)
  {
    size_t const index = lastPassedIndex + i;
    if (ordered[i]->GetIntermediateIndex() != index)
    {
      ordered[i]->SetIntermediateIndex(index);
      changed = true;
    }
  }
  return changed;
}

void RoutingManager::GenerateNotifications(std::vector<std::string> & turnNotifications, bool announceStreets)
{
  m_routingSession.GenerateNotifications(turnNotifications, announceStreets);
}

void RoutingManager::BuildRoute(uint32_t timeoutSec)
{
  CHECK_THREAD_CHECKER(m_threadChecker, ("BuildRoute"));

  m_bmManager->GetEditSession().ClearGroup(UserMark::Type::TRANSIT);

  // Remove already passed intermediate points so they don't affect the new route.
  // https://github.com/organicmaps/organicmaps/issues/7939
  // https://github.com/organicmaps/organicmaps/issues/9592
  // https://github.com/organicmaps/organicmaps/issues/11256
  RemovePassedRoutePoints();

  auto routePoints = GetRoutePoints();
  if (routePoints.size() < 2)
  {
    CallRouteBuilded(RouterResultCode::Cancelled, storage::CountriesSet());
    CloseRouting(false /* remove route points */);
    return;
  }

  // Update my position.
  for (auto & p : routePoints)
  {
    if (!p.m_isMyPosition)
      continue;

    auto const & myPosition = m_bmManager->MyPositionMark();
    if (!myPosition.HasPosition())
    {
      // Whatever is being searched for doesn't fit the changed points any more.
      m_routingSession.CancelBuilding();
      HidePreviewSegments();
      CallRouteBuilded(RouterResultCode::NoCurrentPosition, storage::CountriesSet());
      return;
    }
    p.m_position = myPosition.GetPivot();
  }

  // Check for equal neighbouring points. A place may repeat further along, as in a round trip.
  for (size_t i = 1; i < routePoints.size(); i++)
  {
    if (routePoints[i - 1].m_position.EqualDxDy(routePoints[i].m_position, mercator::kPointEqualityEps))
    {
      CallRouteBuilded(RouterResultCode::Cancelled, storage::CountriesSet());
      CloseRouting(false /* remove route points */);
      return;
    }
  }

  // The way to the same destination, e.g. with one more stop, keeps the picked style. CloseRouting() forgets it.
  auto const style = m_routingSession.GetStyleFor(routePoints.back().m_position);

  if (IsRoutingActive())
    CloseRouting(false /* remove route points */);

  ShowPreviewSegments(routePoints);

  // Route points preview.
  // Disabled preview zoom to fix https://github.com/organicmaps/organicmaps/issues/5409.
  // Uncomment next lines to enable back zoom on route point add/remove.

  // m2::RectD rect = ShowPreviewSegments(routePoints);
  // rect.Scale(kRouteScaleMultiplier);
  // m_drapeEngine.SafeCall(&df::DrapeEngine::SetModelViewRect, rect, true /* applyRotation */,
  //                        -1 /* zoom */, true /* isAnim */, true /* useVisibleViewport */);

  m_routingSession.ClearPositionAccumulator();
  m_routingSession.SetUserCurrentPosition(routePoints.front().m_position);

  std::vector<m2::PointD> points;
  points.reserve(routePoints.size());
  for (auto const & point : routePoints)
    points.push_back(point.m_position);

  m_routingSession.BuildRoute(Checkpoints(std::move(points)), timeoutSec, style);
}

void RoutingManager::SetUserCurrentPosition(m2::PointD const & position)
{
  m_routingSession.PushPositionAccumulator(position);

  if (IsRoutingActive())
    m_routingSession.SetUserCurrentPosition(position);

  if (m_routeRecommendCallback != nullptr)
  {
    // Check if we've found my position almost immediately after route points loading.
    auto constexpr kFoundLocationInterval = 2.0;
    auto const elapsed = std::chrono::steady_clock::now() - m_loadRoutePointsTimestamp;
    auto const sec = std::chrono::duration_cast<std::chrono::duration<double>>(elapsed).count();
    if (sec <= kFoundLocationInterval)
    {
      m_routeRecommendCallback(Recommendation::RebuildAfterPointsLoading);
      CancelRecommendation(Recommendation::RebuildAfterPointsLoading);
    }
  }
}

static std::string GetNameFromPoint(RouteMarkData const & rmd)
{
  if (rmd.m_subTitle.empty())
    return "";
  return rmd.m_title;
}

kml::TrackId RoutingManager::SaveRoute()
{
  RouteJunctions junctions;
  if (!RoutingSession().GetRouteJunctionPoints(junctions))
    return kml::kInvalidTrackId;

  base::Unique(junctions, [](geometry::PointWithAltitude const & p1, geometry::PointWithAltitude const & p2)
  { return AlmostEqualAbs(p1, p2, kMwmPointAccuracy); });

  auto const routePoints = GetRoutePoints();
  std::string const from = GetNameFromPoint(routePoints.front());
  std::string const to = GetNameFromPoint(routePoints.back());

  return m_bmManager->SaveRoute(std::move(junctions), from, to);
}

bool RoutingManager::DisableFollowMode()
{
  bool const disabled = m_routingSession.DisableFollowMode();
  if (disabled)
  {
    m_transitReadManager->BlockTransitSchemeMode(false /* isBlocked */);
    m_drapeEngine.SafeCall(&df::DrapeEngine::DeactivateRouteFollowing);
  }
  return disabled;
}

void RoutingManager::CheckLocationForRouting(location::GpsInfo const & info)
{
  if (!IsRoutingActive())
    return;

  // A trip by the clock is a plan, it must not be replaced by another one while the user moves.
  if (auto const * result = GetRoutesResult(); result && result->m_timetableStatus == routing::TimetableStatus::Trips)
    return;

  SessionState const state = m_routingSession.OnLocationPositionChanged(info);
  if (state == SessionState::RouteNeedRebuild)
  {
    m_routingSession.RebuildRoute(mercator::FromLatLon(info.m_latitude, info.m_longitude),
                                  [this](RoutesResult const & result, RouterResultCode code)
    {
      OnRebuildRouteReady(result, code);
      CheckRoadBlocks(code);
    }, nullptr /* needMoreMapsCallback */, [this](RouterResultCode code) { CheckRoadBlocks(code); },
                                  RouterDelegate::kNoTimeout, SessionState::RouteRebuilding,
                                  true /* adjustToPrevRoute */);
  }
}

void RoutingManager::CallRouteBuilded(RouterResultCode code, storage::CountriesSet const & absentCountries)
{
  CHECK(m_routingBuildingCallback, ());
  m_routingBuildingCallback(code, absentCountries);
}

void RoutingManager::MatchLocationToRoute(location::GpsInfo & location, location::RouteMatchingInfo & routeMatchingInfo)
{
  if (!IsRoutingActive())
    return;

  bool const matchedToRoute = m_routingSession.MatchLocationToRoute(location, routeMatchingInfo);

  if (!matchedToRoute && m_currentRouterType == RouterType::Vehicle)
    m_routingSession.MatchLocationToRoadGraph(location);
}

location::RouteMatchingInfo RoutingManager::GetRouteMatchingInfo(location::GpsInfo & info)
{
  CheckLocationForRouting(info);

  location::RouteMatchingInfo routeMatchingInfo;
  MatchLocationToRoute(info, routeMatchingInfo);
  return routeMatchingInfo;
}

void RoutingManager::SetDrapeEngine(ref_ptr<df::DrapeEngine> engine)
{
  m_drapeEngine.Set(engine);
  if (engine == nullptr)
    return;

  // Apply gps info which was set before drape engine creation.
  if (m_gpsInfoCache != nullptr)
  {
    auto routeMatchingInfo = GetRouteMatchingInfo(*m_gpsInfoCache);
    m_drapeEngine.SafeCall(&df::DrapeEngine::SetGpsInfo, *m_gpsInfoCache, m_routingSession.IsNavigable(),
                           routeMatchingInfo);
    m_gpsInfoCache.reset();
  }

  std::vector<std::string> symbols;
  symbols.reserve(kTransitSymbols.size() * 2);
  for (auto const & typePair : kTransitSymbols)
  {
    symbols.push_back(typePair.second + "-s");
    symbols.push_back(typePair.second + "-m");
  }
  m_drapeEngine.SafeCall(&df::DrapeEngine::RequestSymbolsSize, symbols,
                         [this](std::map<std::string, m2::PointF> && sizes)
  {
    GetPlatform().RunTask(Platform::Thread::Gui, [this, sizes = std::move(sizes)]() mutable
    {
      m_transitSymbolSizes = std::move(sizes);

      // In case of the engine reinitialization recover route.
      if (IsRoutingActive())
        m_routingSession.RouteCall([this](RoutesResult const & result) { InsertRoute(result); });
    });
  });
}

bool RoutingManager::HasRouteAltitude() const
{
  // The router reads altitudes for all but cars.
  if (m_loadAltitudes)
    return m_routingSession.HasRouteAltitude();
  auto const * route = m_routingSession.GetRoute();
  return route && !route->GetHeights().GetAltitudes().empty();
}

bool RoutingManager::GetRouteElevationInfo(ElevationInfo & ei) const
{
  auto const * route = m_routingSession.GetRoute();
  if (!route || !route->IsValid() || !HasRouteAltitude())
    return false;

  geometry::Altitudes altitudes;
  if (m_loadAltitudes)
    route->GetAltitudes(altitudes);
  else
    altitudes = route->GetHeights().GetAltitudes();

  ei.Assign(route->GetSegDistanceMeters(), altitudes);
  ei.Simplify();
  return true;
}

std::optional<m2::PointD> RoutingManager::GetRoutePointAtDistance(double distanceMeters) const
{
  auto const * route = m_routingSession.GetRoute();
  if (!route || !route->IsValid())
    return std::nullopt;

  auto const & distances = route->GetSegDistanceMeters();
  auto const & points = route->GetPoly().GetPoints();
  return m2::InterpolatePointAtDistance(distances, points, distanceMeters);
}

void RoutingManager::SetRouter(RouterType type)
{
  CHECK_THREAD_CHECKER(m_threadChecker, ("SetRouter"));

  if (m_currentRouterType == type)
    return;

  // Hide preview.
  HidePreviewSegments();

  SetLastUsedRouter(type);

  // m_numMwmIDs is initialized in Init(), which runs on the GUI thread after async map loading
  // completes (Framework::InitRouting). SetRouter() can be called earlier (e.g. route restoration
  // triggers onRoutePointsLoaded → RoutingController.prepare → Router.set before maps finish loading).
  // Deferring is safe: Init() calls SetRouterImpl(GetLastUsedRouter()), picking up the type saved above.
  /// @TODO(AB): The proper fix is to not set mFrameworkInitialized=true in Android's OrganicMaps.java
  /// until the async native callback fires, so Java subsystems never see a half-initialized core.
  if (!m_numMwmIDs)
    return;

  SetRouterImpl(type);
}

// static
uint32_t RoutingManager::InvalidRoutePointsTransactionId()
{
  return kInvalidTransactionId;
}

uint32_t RoutingManager::GenerateRoutePointsTransactionId() const
{
  static uint32_t id = kInvalidTransactionId + 1;
  return id++;
}

uint32_t RoutingManager::OpenRoutePointsTransaction()
{
  auto const id = GenerateRoutePointsTransactionId();
  m_routePointsTransactions[id].m_routeMarks = GetRoutePoints();
  return id;
}

void RoutingManager::ApplyRoutePointsTransaction(uint32_t transactionId)
{
  if (m_routePointsTransactions.find(transactionId) == m_routePointsTransactions.end())
    return;

  // If we apply a transaction we can remove all earlier transactions.
  // All older transactions must be kept since they can be applied or cancelled later.
  for (auto it = m_routePointsTransactions.begin(); it != m_routePointsTransactions.end();)
    if (it->first <= transactionId)
      it = m_routePointsTransactions.erase(it);
    else
      ++it;
}

void RoutingManager::CancelRoutePointsTransaction(uint32_t transactionId)
{
  auto const it = m_routePointsTransactions.find(transactionId);
  if (it == m_routePointsTransactions.end())
    return;
  auto routeMarks = it->second.m_routeMarks;

  // If we cancel a transaction we must remove all later transactions.
  for (auto it = m_routePointsTransactions.begin(); it != m_routePointsTransactions.end();)
    if (it->first >= transactionId)
      it = m_routePointsTransactions.erase(it);
    else
      ++it;

  // Revert route points.
  ASSERT(m_bmManager != nullptr, ());
  auto editSession = m_bmManager->GetEditSession();
  editSession.ClearGroup(UserMark::Type::ROUTING);
  RoutePointsLayout routePoints(*m_bmManager);
  for (auto & markData : routeMarks)
    routePoints.AddRoutePoint(std::move(markData));
}

bool RoutingManager::HasSavedRoutePoints() const
{
  auto const fileName = GetPlatform().SettingsPathForFile(kRoutePointsFile);
  return GetPlatform().IsFileExistsByFullPath(fileName);
}

void RoutingManager::LoadRoutePoints(LoadRouteHandler const & handler)
{
  GetPlatform().RunTask(Platform::Thread::File, [this, handler]()
  {
    if (!HasSavedRoutePoints())
    {
      if (handler)
        handler(false /* success */);
      return;
    }

    // Delete file after loading.
    auto const fileName = GetPlatform().SettingsPathForFile(kRoutePointsFile);
    SCOPE_GUARD(routePointsFileGuard, std::bind(&FileWriter::DeleteFileX, std::cref(fileName)));

    std::string data;
    try
    {
      ReaderPtr<Reader>(GetPlatform().GetReader(fileName)).ReadAsString(data);
    }
    catch (RootException const & ex)
    {
      LOG(LWARNING, ("Loading road points failed:", ex.Msg()));
      if (handler)
        handler(false /* success */);
      return;
    }

    auto points = DeserializeRoutePoints(data);
    if (handler && points.empty())
    {
      handler(false /* success */);
      return;
    }

    GetPlatform().RunTask(Platform::Thread::Gui, [this, handler, points = std::move(points)]() mutable
    {
      ASSERT(m_bmManager != nullptr, ());
      // If we have found my position and the saved route used the user's position, we use my position as start point.
      bool routeUsedPosition = false;
      auto const & myPosMark = m_bmManager->MyPositionMark();
      auto editSession = m_bmManager->GetEditSession();
      editSession.ClearGroup(UserMark::Type::ROUTING);
      // Saved points have no intermediate indices; replay their order without optimization.
      for (auto & p : points)
      {
        // Check if the saved route used the user's position
        if (p.m_replaceWithMyPositionAfterRestart && p.m_pointType == RouteMarkType::Start)
          routeUsedPosition = true;

        if (p.m_replaceWithMyPositionAfterRestart && p.m_pointType == RouteMarkType::Start && myPosMark.HasPosition())
        {
          RouteMarkData startPt;
          startPt.m_pointType = RouteMarkType::Start;
          startPt.m_isMyPosition = true;
          startPt.m_position = myPosMark.GetPivot();
          AddRoutePoint(std::move(startPt), false /* optimize */);
        }
        else
        {
          AddRoutePoint(std::move(p), false /* optimize */);
        }
      }

      // If we don't have my position and the saved route used it, save loading timestamp.
      // Probably we will get my position soon.
      if (routeUsedPosition && !myPosMark.HasPosition())
        m_loadRoutePointsTimestamp = std::chrono::steady_clock::now();

      if (handler)
        handler(true /* success */);
    });
  });
}

void RoutingManager::SaveRoutePoints()
{
  auto points = GetRoutePointsToSave();
  if (points.empty())
  {
    DeleteSavedRoutePoints();
    return;
  }

  GetPlatform().RunTask(Platform::Thread::File, [points = std::move(points)]()
  {
    try
    {
      auto const fileName = GetPlatform().SettingsPathForFile(kRoutePointsFile);
      FileWriter writer(fileName);
      std::string const pointsData = SerializeRoutePoints(points);
      writer.Write(pointsData.c_str(), pointsData.length());
    }
    catch (RootException const & ex)
    {
      LOG(LWARNING, ("Saving road points failed:", ex.Msg()));
    }
  });
}

std::vector<RouteMarkData> RoutingManager::GetRoutePointsToSave() const
{
  auto points = GetRoutePoints();
  if (points.size() < 2 || points.back().m_isPassed)
    return {};

  std::vector<RouteMarkData> result;
  result.reserve(points.size());

  // Resume from the last passed point, or the original start when none was passed.
  result.emplace_back(GetLastPassedPoint(m_bmManager, points));

  for (auto & p : points)
  {
    // Here we skip passed points and the start point.
    if (p.m_isPassed || p.m_pointType == RouteMarkType::Start)
      continue;

    result.push_back(std::move(p));
  }

  if (result.size() < 2)
    return {};

  return result;
}

void RoutingManager::OnExtrapolatedLocationUpdate(location::GpsInfo const & info)
{
  location::GpsInfo gpsInfo(info);
  if (!m_drapeEngine)
    m_gpsInfoCache = std::make_unique<location::GpsInfo>(gpsInfo);

  auto routeMatchingInfo = GetRouteMatchingInfo(gpsInfo);
  m_drapeEngine.SafeCall(&df::DrapeEngine::SetGpsInfo, gpsInfo, m_routingSession.IsNavigable(), routeMatchingInfo);
}

void RoutingManager::DeleteSavedRoutePoints()
{
  if (!HasSavedRoutePoints())
    return;

  GetPlatform().RunTask(Platform::Thread::File, []()
  {
    auto const fileName = GetPlatform().SettingsPathForFile(kRoutePointsFile);
    FileWriter::DeleteFileX(fileName);
  });
}

void RoutingManager::UpdatePreviewMode()
{
  SetSubroutesVisibility(false /* visible */);
  HidePreviewSegments();
  ShowPreviewSegments(GetRoutePoints());
}

void RoutingManager::CancelPreviewMode()
{
  SetSubroutesVisibility(true /* visible */);
  HidePreviewSegments();
}

m2::RectD RoutingManager::ShowPreviewSegments(std::vector<RouteMarkData> const & routePoints)
{
  df::DrapeEngineLockGuard lock(m_drapeEngine);
  if (!lock)
    return mercator::Bounds::FullRect();

  m2::RectD rect;
  for (size_t pointIndex = 0; pointIndex + 1 < routePoints.size(); pointIndex++)
  {
    rect.Add(routePoints[pointIndex].m_position);
    rect.Add(routePoints[pointIndex + 1].m_position);
    lock.Get()->AddRoutePreviewSegment(routePoints[pointIndex].m_position, routePoints[pointIndex + 1].m_position);
  }
  return rect;
}

void RoutingManager::HidePreviewSegments()
{
  m_drapeEngine.SafeCall(&df::DrapeEngine::RemoveAllRoutePreviewSegments);
}

void RoutingManager::CancelRecommendation(Recommendation recommendation)
{
  if (recommendation == Recommendation::RebuildAfterPointsLoading)
    m_loadRoutePointsTimestamp = std::chrono::steady_clock::time_point();
}

TransitRouteInfo RoutingManager::GetTransitRouteInfo() const
{
  std::lock_guard<std::mutex> lock(m_drapeSubroutesMutex);
  return m_transitRouteInfo;
}

void RoutingManager::SetSubroutesVisibility(bool visible)
{
  df::DrapeEngineLockGuard lock(m_drapeEngine);
  if (!lock)
    return;

  std::lock_guard<std::mutex> lockSubroutes(m_drapeSubroutesMutex);
  for (auto const & subrouteId : m_drapeSubroutes)
    lock.Get()->SetSubrouteVisibility(subrouteId, visible);
}

bool RoutingManager::IsSpeedCamLimitExceeded() const
{
  return m_routingSession.IsSpeedCamLimitExceeded();
}
