#pragma once

#include "map/bookmark_manager.hpp"
#include "map/extrapolation/extrapolator.hpp"
#include "map/junction_ways.hpp"
#include "map/route_ahead.hpp"
#include "map/route_highlights.hpp"
#include "map/road_closure.hpp"
#include "map/routing_mark.hpp"
#include "map/signs_ahead.hpp"
#include "map/transit/transit_display.hpp"
#include "map/transit/transit_reader.hpp"

#include "routing/following_info.hpp"
#include "routing/route.hpp"
#include "routing/router.hpp"
#include "routing/routing_callbacks.hpp"
#include "routing/routing_session.hpp"
#include "routing/speed_camera_manager.hpp"
#include "routing/timetable_store.hpp"

#include "storage/storage_defines.hpp"

#include "drape_frontend/drape_engine_safe_ptr.hpp"

#include "drape/pointers.hpp"

#include "base/thread_checker.hpp"

#include <chrono>
#include <functional>
#include <map>
#include <memory>
#include <mutex>
#include <optional>
#include <string>
#include <vector>

namespace storage
{
class CountryInfoGetter;
}

namespace routing
{
class NumMwmIds;
}

class DataSource;

namespace power_management
{
class PowerManager;
}

struct RoutePointInfo
{
  std::string m_name;
  RouteMarkType m_markType = RouteMarkType::Start;
  size_t m_intermediateIndex = 0;
  bool m_isPassed = false;
  bool m_isMyPosition = false;
  m2::PointD m_position;
};

class RoutingManager final
{
public:
  class Delegate
  {
  public:
    virtual void OnRouteFollow(routing::RouterType type) = 0;
    virtual ~Delegate() = default;
  };

  /// @todo Refactor and replace with the single interface of multiple function-members.
  struct Callbacks
  {
    using DataSourceGetterFn = std::function<DataSource &()>;
    using CountryInfoGetterFn = std::function<storage::CountryInfoGetter const &()>;
    using CountryParentNameGetterFn = std::function<std::string(std::string const &)>;
    using GetStringsBundleFn = std::function<StringsBundle const &()>;
    using PowerManagerGetter = std::function<power_management::PowerManager const &()>;

    template <typename DataSourceGetter, typename CountryInfoGetter, typename CountryParentNameGetter,
              typename StringsBundleGetter, typename PowerManagerGetter>
    Callbacks(DataSourceGetter && dataSourceGetter, CountryInfoGetter && countryInfoGetter,
              CountryParentNameGetter && countryParentNameGetter, StringsBundleGetter && stringsBundleGetter,
              PowerManagerGetter && powerManagerGetter)
      : m_dataSourceGetter(std::forward<DataSourceGetter>(dataSourceGetter))
      , m_countryInfoGetter(std::forward<CountryInfoGetter>(countryInfoGetter))
      , m_countryParentNameGetterFn(std::forward<CountryParentNameGetter>(countryParentNameGetter))
      , m_stringsBundleGetter(std::forward<StringsBundleGetter>(stringsBundleGetter))
      , m_powerManagerGetter(std::forward<PowerManagerGetter>(powerManagerGetter))
    {}

    DataSourceGetterFn m_dataSourceGetter;
    CountryInfoGetterFn m_countryInfoGetter;
    CountryParentNameGetterFn m_countryParentNameGetterFn;
    GetStringsBundleFn m_stringsBundleGetter;
    PowerManagerGetter m_powerManagerGetter;
  };

  using RouteBuildingCallback = std::function<void(routing::RouterResultCode, storage::CountriesSet const &)>;
  using RouteSpeedCamShowCallback = std::function<void(m2::PointD const &, double)>;
  using RouteSpeedCamsClearCallback = std::function<void()>;

  using RouteStartBuildCallback = std::function<void(std::vector<RouteMarkData> const & points)>;

  enum class Recommendation
  {
    // It can be recommended if location is found almost immediately
    // after restoring route points from file. In this case we can
    // rebuild route using "my position".
    RebuildAfterPointsLoading = 0,
  };
  using RouteRecommendCallback = std::function<void(Recommendation)>;
  using ExtraRouteCallback = std::function<void()>;
  using RouteHeightsCallback = std::function<void()>;

  RoutingManager(Callbacks && callbacks, Delegate & delegate);
  void Init(std::shared_ptr<routing::NumMwmIds> ptr);

  /// Feeds road closures to the car router as blocked segments. When the current route
  /// takes one that is new, it is rebuilt around them and true is returned. A route that is being built is looked at when
  /// it is ready.
  bool SetRoadBlocks(traffic::AllMwmTrafficInfo && blocks);

  /// Leads the car route around the next |lengthM| meters of it, until the routing is closed or StopAvoiding() is called.
  /// \returns false when there is nothing to avoid: no car route, or it ends before.
  bool AvoidRouteAhead(double lengthM);
  /// Takes the avoided roads back; the route is built again if there were any.
  void StopAvoiding();
  enum class AvoidState : uint8_t
  {
    Nothing,      // Nothing is avoided.
    Avoided,      // The route leads around it.
    NoWayAround,  // The route still takes most of what was to be avoided last.
    Calculating   // The next route will tell.
  };
  AvoidState GetAvoidState() const;

  /// Shows what is left of the route. While driving the map follows the position again by itself after a while.
  void ShowRouteOverview();

  void SetBookmarkManager(BookmarkManager * bmManager);
  void SetTransitManager(TransitReadManager * transitManager);

  routing::RoutingSession const & RoutingSession() const { return m_routingSession; }
  routing::RoutingSession & RoutingSession() { return m_routingSession; }
  void SetRouter(routing::RouterType type);
  routing::RouterType GetRouter() const { return m_currentRouterType; }
  bool IsRoutingActive() const { return m_routingSession.IsActive(); }
  bool IsRouteBuilt() const { return m_routingSession.IsBuilt(); }
  bool IsRouteBuilding() const { return m_routingSession.IsBuilding(); }
  bool IsRouteRebuildingOnly() const { return m_routingSession.IsRebuildingOnly(); }
  bool IsRouteFinished() const { return m_routingSession.IsFinished(); }
  bool IsOnRoute() const { return m_routingSession.IsOnRoute(); }
  bool IsRoutingFollowing() const { return m_routingSession.IsFollowing(); }
  bool IsRouteValid() const { return m_routingSession.IsRouteValid(); }
  void BuildRoute(uint32_t timeoutSec = routing::RouterDelegate::kNoTimeout);
  void SetUserCurrentPosition(m2::PointD const & position);
  void ResetRoutingSession() { m_routingSession.Reset(); }
  // FollowRoute has a bug where the router follows the route even if the method hads't been called.
  // This method was added because we do not want to break the behaviour that is familiar to our
  // users.
  bool DisableFollowMode();
  kml::TrackId SaveRoute();

  void SetRouteBuildingListener(RouteBuildingCallback const & buildingCallback)
  {
    m_routingBuildingCallback = buildingCallback;
  }

  void SetRouteSpeedCamShowListener(RouteSpeedCamShowCallback const & speedCamShowCallback)
  {
    m_routeSpeedCamShowCallback = speedCamShowCallback;
  }

  void SetRouteSpeedCamsClearListener(RouteSpeedCamsClearCallback const & speedCamsClearCallback)
  {
    m_routeSpeedCamsClearCallback = speedCamsClearCallback;
  }

  /// See warning above.
  void SetRouteProgressListener(routing::ProgressCallback const & progressCallback)
  {
    m_routingSession.SetProgressCallback(progressCallback);
  }
  /// |callback| is called when one more variant is added to GetRoutesResult(). The selected route is the same.
  void SetExtraRouteListener(ExtraRouteCallback const & callback) { m_extraRouteCallback = callback; }
  /// |callback| is called when HasRouteAltitude() becomes true for the current car route, after the route is shown.
  void SetRouteHeightsListener(RouteHeightsCallback const & callback) { m_routeHeightsCallback = callback; }
  void SetRouteRecommendationListener(RouteRecommendCallback const & recommendCallback)
  {
    m_routeRecommendCallback = recommendCallback;
  }
  void FollowRoute();
  /// For a drive that is only shown: a route that does not start at the user's position can be followed then too.
  void AllowFollowing() { m_routingSession.AllowFollowMode(); }
  void CloseRouting(bool removeRoutePoints);

  /// \brief Activate alternative |idx| (typically triggered by tapping its ETA balloon).
  /// Returns false if the index is out of range or already active. Re-renders the drape so
  /// the newly-active variant is highlighted and the previously-active becomes the alternative.
  bool SwapActiveAlternative(size_t idx);

  /// Stretches (tramo camera sections, traffic jams) painted red/yellow over the active car route.
  /// Kept across rebuilds; the route is redrawn only when the set changes. GUI thread.
  void SetRouteHighlights(std::vector<RouteHighlight> && highlights);

  /// Jams going on now: the times of all car routes, built or to be built, include the delay in them.
  /// \returns true if a time of the current routes has changed. GUI thread.
  bool SetTrafficJams(std::vector<RouteHighlight> && jams);

  /// What the finished drives have taught about the travel times. It stays on the device.
  routing::DriveHistory const & GetDriveHistory() const { return *m_driveHistory; }
  void SetDriveLearningEnabled(bool enabled);
  /// Nothing is learned from a drive that is only shown, the saved plan stays, and so does the route.
  void SetPreviewDrive(bool isPreview);
  void EraseDriveHistory();

  /// \brief Hit-tests |mercator| against the alternative-route polylines. If one is closer than
  /// a tap-area threshold (kTapPixels * |mercatorPerPixel|), swaps it to active and returns true.
  /// No-op when navigation is active (alts aren't drawn then) or there are no alternatives.
  bool TryTapOnAlternativeRoute(m2::PointD const & mercator, double mercatorPerPixel);

  /// \brief Returns the last built route result (active route plus any alternatives), or nullptr when no
  /// route has been built yet. The returned pointer aliases the routing session's cached result and is only
  /// valid for immediate, synchronous inspection on the routing thread; do not store it. Alternatives are
  /// only present while planning (not following): FollowRoute() clears them by design.
  routing::RoutesResult const * GetRoutesResult() const;

  void GetRouteFollowingInfo(routing::FollowingInfo & info) const { m_routingSession.GetRouteFollowingInfo(info); }

  TransitRouteInfo GetTransitRouteInfo() const;

  /// Trips of the timetables on the phone for the current public transport route, see timetable_json.hpp.
  std::string GetTimetableJson(bool isRouteFound) const;
  /// Who the timetables on the phone come from. May read files, so not for the ui thread.
  std::string GetTimetableSourcesJson() const;
  /// Is used by the next route.
  void SetTimetableTime(routing::TimetableTime const & time) { m_timetables->SetTime(time); }

  m2::PointD GetRouteEndPoint() const { return m_routingSession.GetEndPoint(); }
  /// Returns the most situable router engine type.
  routing::RouterType GetBestRouter(m2::PointD const & startPoint, m2::PointD const & finalPoint) const;
  routing::RouterType GetLastUsedRouter() const;
  void SetLastUsedRouter(routing::RouterType type);
  // Sound notifications for turn instructions.
  void EnableTurnNotifications(bool enable) { m_routingSession.EnableTurnNotifications(enable); }
  bool AreTurnNotificationsEnabled() const { return m_routingSession.AreTurnNotificationsEnabled(); }
  /// \brief Sets a locale for TTS.
  /// \param locale is a string with locale code. For example "en", "ru", "zh-Hant" and so on.
  /// \note See sound/tts/languages.txt for the full list of available locales.
  void SetTurnNotificationsLocale(std::string const & locale) { m_routingSession.SetTurnNotificationsLocale(locale); }
  /// @return current TTS locale. For example "en", "ru", "zh-Hant" and so on.
  /// In case of error returns an empty string.
  /// \note The method returns correct locale after SetTurnNotificationsLocale has been called.
  /// If not, it returns an empty string.
  std::string GetTurnNotificationsLocale() const { return m_routingSession.GetTurnNotificationsLocale(); }
  // @return polyline of the route.
  m2::PolylineD const & GetRoutePolyline() const { return m_routingSession.GetRoute()->GetPoly(); }
  // @return generated turns on the route.
  std::vector<routing::turns::TurnItem> GetTurnsOnRouteForTests() const
  {
    std::vector<routing::turns::TurnItem> turns;
    m_routingSession.GetRoute()->GetTurnsForTesting(turns);
    return turns;
  }

  Callbacks & GetCallbacksForTests() { return m_callbacks; }
  /// \brief Adds to @param notifications strings - notifications, which are ready to be
  /// pronounced to end user right now.
  /// Adds notifications about turns and speed camera on the road.
  /// \param announceStreets is true when TTS street names should be pronounced
  ///
  /// \note Current notifications will be deleted after call and second call
  /// will not return previous data, only newer.
  void GenerateNotifications(std::vector<std::string> & notifications, bool announceStreets);

  /// Appends an intermediate stop before the finish, ignoring markData.m_intermediateIndex; Start/Finish replace the
  /// existing endpoint instead. A new stop is dropped at capacity, except when it takes over an existing My Position
  /// mark. optimize places only the new stop at the predicted position (needs both endpoints, ignored in Ruler mode,
  /// still applied while following). Returns false when a new point cannot be added at capacity.
  bool AddRoutePoint(RouteMarkData && markData, bool optimize);
  /// Replaces an existing slot without optimization. If the target is gone, adds the point normally; otherwise the
  /// target slot's current type overrides markData.
  void ReplaceRoutePoint(RouteMarkType type, size_t intermediateIndex, RouteMarkData && markData);
  /// Reorders stops after the last passed mark in place, keeping endpoints, passed marks, and earlier stops fixed.
  /// Returns whether the order changed; the caller rebuilds. No-op while following, in Ruler mode, or without
  /// both endpoints.
  bool OptimizeRoutePoints();
  bool ContinueRouteToPoint(RouteMarkData && markData);
  std::vector<RouteMarkData> GetRoutePoints() const;
  size_t GetRoutePointsCount() const;
  void RemoveRoutePoint(RouteMarkType type, size_t intermediateIndex = 0);
  void RemoveRoutePoints();
  void RemoveIntermediateRoutePoints();
  void RemovePassedRoutePoints();
  void MoveRoutePoint(size_t currentIndex, size_t targetIndex);
  void MoveRoutePoint(RouteMarkType currentType, size_t currentIntermediateIndex, RouteMarkType targetType,
                      size_t targetIntermediateIndex);
  /// Reverses the complete route, including intermediate points. Returns false without changing points if either
  /// endpoint is missing.
  bool ReverseRoutePoints();
  /// Exchanges the start and the finish and keeps the stops in their order. Returns false without changing points if
  /// either endpoint is missing.
  bool SwapStartAndFinish();
  void HideRoutePoint(RouteMarkType type, size_t intermediateIndex = 0);
  bool CouldAddIntermediatePoint() const;
  bool IsMyPosition(RouteMarkType type, size_t intermediateIndex = 0);

  void RemoveRoute(bool deactivateFollowing);

  void CheckLocationForRouting(location::GpsInfo const & info);
  void CallRouteBuilded(routing::RouterResultCode code, storage::CountriesSet const & absentCountries);
  void OnBuildRouteReady(routing::RoutesResult const & result, routing::RouterResultCode code);
  void OnRebuildRouteReady(routing::RoutesResult const & result, routing::RouterResultCode code);
  /// The last route of |result| is found after the others were shown, see OnBuildRouteReady().
  void OnExtraRouteReady(routing::RoutesResult const & result);
  void OnNeedMoreMaps(uint64_t routeId, storage::CountriesSet const & absentCountries);
  void OnRemoveRoute(routing::RouterResultCode code);
  void OnRoutePointPassed(RouteMarkType type, size_t intermediateIndex);
  void OnLocationUpdate(location::GpsInfo const & info);

  routing::SpeedCameraManager & GetSpeedCamManager() { return m_routingSession.GetSpeedCamManager(); }
  bool IsSpeedCamLimitExceeded() const;

  void SetTurnNotificationsUnits(measurement_utils::Units const units)
  {
    m_routingSession.SetTurnNotificationsUnits(units);
  }
  void SetDrapeEngine(ref_ptr<df::DrapeEngine> engine);
  /// \returns true if altitude information along |m_route| is available and
  /// false otherwise. For cars it is not available at once, see SetRouteHeightsListener().
  bool HasRouteAltitude() const;

  /// \return False if current route is invalid or doesn't have altitudes.
  bool GetRouteElevationInfo(ElevationInfo & ei) const;

  /// \brief Interpolates a point along the current route polyline at the given distance from start.
  /// \return Nullopt if the route is invalid.
  std::optional<m2::PointD> GetRoutePointAtDistance(double distanceMeters) const;

  /// \returns the route from |behindM| behind the car to |aheadM| ahead of it with its tunnels, but not
  /// beyond the next stop. Nothing if there is no route.
  std::vector<route_ahead::Point> GetRouteAhead(double behindM, double aheadM) const;

  /// \returns the roads at the junction of the next turn. No ways if there is no route or no turn before the finish.
  junction_ways::Junction const & GetJunctionWays();

  /// \returns the next road sign on the route that is at most |aheadM| ahead, with its distance from the car.
  std::optional<signs_ahead::Sign> GetSignAhead(double aheadM);

  /// \brief The first real position after estimated ones, see RoutingSession::ReturnOnRoute().
  void ReturnOnRoute(location::GpsInfo const & info);

  uint32_t OpenRoutePointsTransaction();
  void ApplyRoutePointsTransaction(uint32_t transactionId);
  void CancelRoutePointsTransaction(uint32_t transactionId);
  static uint32_t InvalidRoutePointsTransactionId();

  /// \returns true if there are route points saved in file and false otherwise.
  bool HasSavedRoutePoints() const;
  /// \brief It loads road points from file and delete file after loading.
  /// The result of the loading will be sent via SafeCallback.
  using LoadRouteHandler = platform::SafeCallback<void(bool success)>;
  void LoadRoutePoints(LoadRouteHandler const & handler);
  /// \brief It saves route points to file.
  void SaveRoutePoints();
  /// \brief It deletes file with saved route points if it exists.
  void DeleteSavedRoutePoints();

  void UpdatePreviewMode();
  void CancelPreviewMode();

  routing::RouterType GetCurrentRouterType() const { return m_currentRouterType; }

private:
  void SetRouterImpl(routing::RouterType type);

  struct RoadInfo
  {
    RoadInfo() = default;

    explicit RoadInfo(m2::PointD const & pt, FeatureID const & featureId) : m_startPoint(pt), m_featureId(featureId) {}

    m2::PointD m_startPoint;
    FeatureID m_featureId;
    double m_distance = 0.0;
  };
  using RoadWarningsCollection = std::map<RoadWarningMarkType, std::vector<RoadInfo>>;

  MwmSet::MwmId GetMwmId(routing::NumMwmId numMwmId) const;

  /// \brief Renders every route in |result| via drape subroutes. The active alternative
  /// (result.m_activeIdx) is drawn with normal styling; the rest are dimmed. Also creates
  /// road-warning marks for the active route.
  /// \returns true if the active route has an avoidable warning (toll/ferry/dirty) on a car route,
  /// i.e. one that should surface the "driving options" affordance (RouterResultCode::HasWarnings).
  bool InsertRoute(routing::RoutesResult const & result);
  std::shared_ptr<TransitRouteDisplay> MakeTransitRouteDisplay();

  // Helper: build drape subroutes for a single route. |isActive| controls styling
  // (alternatives are dimmed). |roadWarnings| is appended for every route (active and alternatives)
  // so warning marks of all routes are shown together.
  void InsertSingleRoute(routing::RouteBase const & route, bool isActive, double depthOffset,
                         std::shared_ptr<TransitRouteDisplay> const & transitRouteDisplay,
                         RoadWarningsCollection & roadWarnings);

  // Linear warnings (toll/ferry/dirty/steps): a span of the route sharing the same road type.
  void CollectRoadWarnings(std::vector<routing::RouteSegment> const & segments, m2::PointD const & startPt,
                           double baseDistance, RoadWarningsCollection & roadWarnings);
  // Point warnings (gate/lift_gate): barrier nodes precomputed on the routing thread and stored in
  // the route (see routing::RouteBase::GetWarnings); here we just map them to mark types.
  void CollectRoadPointWarnings(routing::RouteBase const & route, RoadWarningsCollection & roadWarnings);
  /// Replaces the shown warning marks. |onlyPlanning| skips it if navigation has started meanwhile.
  void CreateRoadWarningMarks(RoadWarningsCollection roadWarnings, bool onlyPlanning);

  // Creates an ETA balloon (RouteAltMark) at the midpoint of each route variant in |result|.
  // Active variant uses the route palette; alternatives use a dimmer palette.
  void CreateRouteAltMarks(routing::RoutesResult const & result);

  // Synchronously remove the alternative-route subroutes from drape and clear the alt ETA
  // balloons. Used when entering navigation mode (FollowRoute) so the alts drawn at build
  // time disappear immediately. The active route is left untouched.
  void ClearAlternativeRoutes();

  /// \returns false if the location could not be matched to the route and should be matched to the
  /// road graph. Otherwise returns true.
  void MatchLocationToRoute(location::GpsInfo & info, location::RouteMatchingInfo & routeMatchingInfo);
  location::RouteMatchingInfo GetRouteMatchingInfo(location::GpsInfo & info);
  uint32_t GenerateRoutePointsTransactionId() const;

  void SetPointsFollowingMode(bool enabled);

  /// Reads the heights of the current car route in background. The router does not read them, it would be slower.
  void LoadRouteHeights();

  /// A route may have only one point that follows the current position. If there is one already, keeps the start
  /// following, or |added| if the start does not follow, and turns the other of the two into an ordinary point at the
  /// current position. |added| must have its final type.
  void KeepSingleMyPosition(RoutePointsLayout & layout, RouteMarkData & added) const;

  /// Places |added| among the unpassed stops, keeping their relative order, or re-inserts all of them if it is null.
  /// Returns whether any stop index changed.
  bool ReorderIntermediatePoints(RoutePointsLayout & layout, RouteMarkPoint const * added);

  m2::RectD ShowPreviewSegments(std::vector<RouteMarkData> const & routePoints);
  void HidePreviewSegments();

  void SetSubroutesVisibility(bool visible);

  void CancelRecommendation(Recommendation recommendation);

  std::vector<RouteMarkData> GetRoutePointsToSave() const;

  void OnExtrapolatedLocationUpdate(location::GpsInfo const & info);

  RouteBuildingCallback m_routingBuildingCallback;
  RouteSpeedCamShowCallback m_routeSpeedCamShowCallback;
  RouteSpeedCamsClearCallback m_routeSpeedCamsClearCallback;
  RouteRecommendCallback m_routeRecommendCallback;
  ExtraRouteCallback m_extraRouteCallback;
  RouteHeightsCallback m_routeHeightsCallback;
  Callbacks m_callbacks;
  df::DrapeEngineSafePtr m_drapeEngine;
  routing::RouterType m_currentRouterType = routing::RouterType::Count;
  bool m_loadAltitudes = false;
  // Before the session, which uses it until the end.
  std::shared_ptr<routing::DriveHistory> m_driveHistory = std::make_shared<routing::DriveHistory>();
  routing::RoutingSession m_routingSession;
  Delegate & m_delegate;

  BookmarkManager * m_bmManager = nullptr;
  extrapolation::Extrapolator m_extrapolator;

  std::vector<dp::DrapeID> m_drapeSubroutes;
  mutable std::mutex m_drapeSubroutesMutex;

  std::vector<RouteHighlight> m_routeHighlights;
  mutable std::mutex m_routeHighlightsMutex;
  // Used on the gui thread.
  std::vector<RouteHighlight> m_trafficJams;

  std::unique_ptr<location::GpsInfo> m_gpsInfoCache;

  TransitRouteInfo m_transitRouteInfo;
  std::shared_ptr<routing::TimetableStore> m_timetables;
  // Warnings of all shown routes. Used on the gui thread.
  RoadWarningsCollection m_roadWarnings;

  struct RoutePointsTransaction
  {
    std::vector<RouteMarkData> m_routeMarks;
  };
  std::map<uint32_t, RoutePointsTransaction> m_routePointsTransactions;
  std::chrono::steady_clock::time_point m_loadRoutePointsTimestamp;
  std::map<std::string, m2::PointF> m_transitSymbolSizes;

  std::shared_ptr<routing::NumMwmIds> m_numMwmIDs;
  // True when the current route takes a segment that was closed after the route was built.
  bool HasNewBlockOnRoute() const;
  /// To be called when the building of a route has ended, well or not.
  void CheckRoadBlocks(routing::RouterResultCode code);
  void RebuildIfNewBlockOnRoute(bool forceRebuild);

  /// Hands |m_closedRoads| and |m_avoidedRoads| to the router. See SetRoadBlocks.
  bool UpdateRoadBlocks(bool forceRebuild);
  /// \returns the segment as the traffic of its map knows it.
  static traffic::TrafficInfo::RoadSegmentId ToRoadSegment(routing::Segment const & segment);

  traffic::AllMwmTrafficInfo m_closedRoads;
  std::map<MwmSet::MwmId, traffic::TrafficInfo::Coloring> m_avoidedRoads;
  /// What AvoidRouteAhead added last.
  std::vector<std::pair<MwmSet::MwmId, traffic::TrafficInfo::RoadSegmentId>> m_lastAvoided;
  /// StopAvoiding was called while a route was being built.
  bool m_isRebuildDue = false;
  bool m_isPreviewDrive = false;

  struct JunctionAhead
  {
    m2::PointD m_before;
    m2::PointD m_point;
    m2::PointD m_after;
    junction_ways::Junction m_junction;
  };
  std::optional<JunctionAhead> m_junctionAhead;

  /// The signs on a stretch of the route. The route is told by its ends and length.
  struct StretchSigns
  {
    m2::PointD m_start;
    m2::PointD m_finish;
    double m_routeM = 0.0;
    double m_fromM = 0.0;
    double m_toM = 0.0;
    std::vector<signs_ahead::Sign> m_signs;
  };
  std::optional<StretchSigns> m_stretchSigns;
  /// Both of them, as the router has them.
  traffic::AllMwmTrafficInfo m_roadBlocks;
  road_closure::RouteBlocks<traffic::AllMwmTrafficInfo> m_routeBlocks;
  std::shared_ptr<m4::Tree<routing::NumMwmId>> m_numMwmTree;

  TransitReadManager * m_transitReadManager = nullptr;

  DECLARE_THREAD_CHECKER(m_threadChecker);
};
