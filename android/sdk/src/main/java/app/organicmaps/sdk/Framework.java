package app.organicmaps.sdk;

import androidx.annotation.IntDef;
import androidx.annotation.Keep;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.Size;
import app.organicmaps.sdk.api.ParsedRoutingData;
import app.organicmaps.sdk.api.ParsedSearchRequest;
import app.organicmaps.sdk.api.RequestType;
import app.organicmaps.sdk.bookmarks.data.DistanceAndAzimut;
import app.organicmaps.sdk.bookmarks.data.MapObject;
import app.organicmaps.sdk.products.ProductsConfig;
import app.organicmaps.sdk.routing.ExtraRouteListener;
import app.organicmaps.sdk.routing.JunctionInfo;
import app.organicmaps.sdk.routing.RouteAlt;
import app.organicmaps.sdk.routing.RouteHeightsListener;
import app.organicmaps.sdk.routing.RouteMarkData;
import app.organicmaps.sdk.routing.RouteMarkType;
import app.organicmaps.sdk.routing.RoutingInfo;
import app.organicmaps.sdk.routing.RoutingListener;
import app.organicmaps.sdk.routing.RoutingLoadPointsListener;
import app.organicmaps.sdk.routing.RoutingProgressListener;
import app.organicmaps.sdk.routing.RoutingRecommendationListener;
import app.organicmaps.sdk.routing.TransitRouteInfo;
import app.organicmaps.sdk.routing.junction.JunctionWays;
import app.organicmaps.sdk.settings.SpeedCameraMode;
import app.organicmaps.sdk.widget.placepage.CoordinatesFormatEntry;
import app.organicmaps.sdk.widget.placepage.RouteInfo;
import dalvik.annotation.optimization.FastNative;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.text.ParseException;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * This class wraps android::Framework.cpp class
 * via static methods
 */
public class Framework
{
  @Retention(RetentionPolicy.SOURCE)
  @IntDef({DAY_TIME_TYPE_DAY, DAY_TIME_TYPE_NIGHT, DAY_TIME_TYPE_POLAR_DAY, DAY_TIME_TYPE_POLAR_NIGHT})
  public @interface DayTimeType
  {}

  public static final int DAY_TIME_TYPE_DAY = 0;
  public static final int DAY_TIME_TYPE_NIGHT = 1;
  public static final int DAY_TIME_TYPE_POLAR_DAY = 2;
  public static final int DAY_TIME_TYPE_POLAR_NIGHT = 3;

  // Used by JNI.
  @Keep
  @SuppressWarnings("unused")
  public static class Params3dMode
  {
    public boolean enabled;
    public boolean buildings;
  }

  // this class is just bridge between Java and C++ worlds, we must not create it
  private Framework() {}

  // The plain body, HTML body and subject basis produced by the core share::Build. Used by JNI.
  @Keep
  @SuppressWarnings("unused")
  public static final class ShareData
  {
    @NonNull
    public final String mText;
    @NonNull
    public final String mHtml;
    /// Place name, else address, else empty. Platforms build the localized email subject from it.
    @NonNull
    public final String mSubjectBasis;
    public final boolean mIsMyPosition;

    private ShareData(@NonNull String text, @NonNull String html, @NonNull String subjectBasis, boolean isMyPosition)
    {
      mText = text;
      mHtml = html;
      mSubjectBasis = subjectBasis;
      mIsMyPosition = isMyPosition;
    }
  }

  public static void setSpeedCamerasMode(@NonNull SpeedCameraMode mode)
  {
    nativeSetSpeedCamManagerMode(mode.ordinal());
  }

  public static native void nativeRestoreDownloadQueue();

  public static native void nativeShowTrackRect(long track);

  public static native int nativeGetDrawScale();

  /**
   * Car speed limit of the road at the position, without a route (free drive). Pass the GPS
   * bearing, or a negative value when it is unknown.
   *
   * @return m/s; 0 when the road has no limit; negative when the limit is unknown.
   */
  public static native double nativeGetRoadSpeedLimitMps(double lat, double lon, double bearing);

  /**
   * Number(s) of the road at the position for a driver going {@code bearing}, without a route (free
   * drive), as written in the map ("N-340", "A-7;E-15"). Any thread, after the map engine has started.
   *
   * @return empty when the road has no number or there is any doubt which road it is.
   */
  @NonNull
  public static native String nativeGetRoadNumber(double lat, double lon, double bearing);

  /** Numbers of all roads within 100 m of the position, separated by ';'; empty when there are none. Any thread. */
  @NonNull
  public static native String nativeGetRoadNumbersAround(double lat, double lon);

  /**
   * Finds the roads of the closures in the maps, once for each while the maps stay the same, for
   * {@link #nativeSetRoadClosures}. Takes a while: not on the UI thread. Same parameters.
   *
   * @param budgetMs stops after this time.
   * @return false when there are more to find.
   */
  public static native boolean nativeReadRoadClosures(@NonNull double[] latLons, @NonNull String[] roads,
                                                      @NonNull int[] directions, int budgetMs);

  /**
   * Closes roads for the car router, so routes go around them: those that {@link #nativeReadRoadClosures} has
   * found so far. Call on the UI thread.
   *
   * @param latLons    4 coordinates per closure (fromLat, fromLon, toLat, toLon), both the same for a closed place.
   * @param roads      the number of each closed road, which is followed from one end to the other; empty when unknown.
   * @param directions 0 unknown, 1 closed from the first end to the second, 2 closed both ways.
   * @return true when the current route crossed a newly closed road and is being rebuilt.
   */
  public static native boolean nativeSetRoadClosures(@NonNull double[] latLons, @NonNull String[] roads,
                                                     @NonNull int[] directions);

  /**
   * Leads the car route around its next {@code lengthM} meters, until the routing is closed or
   * {@link #nativeStopAvoiding}. The new route comes later, like any other.
   *
   * @return false when there is nothing to avoid.
   */
  public static native boolean nativeAvoidRouteAhead(double lengthM);

  /** Takes back everything avoided with {@link #nativeAvoidRouteAhead}; the route is built again. */
  public static native void nativeStopAvoiding();

  /** Same order as RoutingManager::AvoidState in C++. */
  public static final int AVOID_NOTHING = 0;
  public static final int AVOID_DONE = 1;
  /** The route still takes most of what was to be avoided last. */
  public static final int AVOID_NO_WAY = 2;
  /** The next route will tell. */
  public static final int AVOID_CALCULATING = 3;

  @IntDef({AVOID_NOTHING, AVOID_DONE, AVOID_NO_WAY, AVOID_CALCULATING})
  @Retention(RetentionPolicy.SOURCE)
  public @interface AvoidState
  {}

  @AvoidState
  public static native int nativeGetAvoidState();

  /** Shows the rest of the route on the map. The map follows the car again after 20 seconds. */
  public static native void nativeShowRouteOverview();

  /** The roads at the junction of the next turn, null when there is none or the map doesn't know them. */
  @Nullable
  public static native JunctionWays nativeGetJunctionWays();

  /**
   * The next road sign on the route that is at most that far ahead.
   * @return its kind, one of those of SignAhead, and the meters to it; null when there is none.
   */
  @Nullable
  public static native int[] nativeGetSignAhead(double aheadM);

  /**
   * The jams going on now, which make the times of the car routes longer. Same arrays as in
   * {@link #nativeSetRouteHighlights}, kinds 1 and 2 only. Call on the UI thread.
   *
   * @return true when a time of the current route or of its variants has changed.
   */
  public static native boolean nativeSetTrafficJams(@NonNull double[] latlons, @NonNull int[] kinds);

  /** Whether the arrival times learn from the finished drives. What was learned stays on the device. */
  public static native boolean nativeIsDriveLearningEnabled();
  public static native void nativeSetDriveLearningEnabled(boolean enabled);

  /** A drive that is only shown: nothing is learned from it, and the saved plan and the route stay. */
  public static native void nativeSetPreviewDrive(boolean isPreview);
  public static native void nativeEraseDriveHistory();

  /** @return how many trips are remembered, and by how many percent the times of the latest ones were wrong. */
  @Size(2)
  @NonNull
  public static native int[] nativeGetLearnedTripsSummary();

  public static native void nativePokeSearchInViewport();

  @Size(2)
  public static native double[] nativeGetScreenRectCenter();

  public static native DistanceAndAzimut nativeGetDistanceAndAzimuth(double dstMerX, double dstMerY, double srcLat,
                                                                     double srcLon, double north);

  public static native DistanceAndAzimut nativeGetDistanceAndAzimuthFromLatLon(double dstLat, double dstLon,
                                                                               double srcLat, double srcLon,
                                                                               double north);

  // Stable id of place_page::CoordinatesFormat::LatLonDecimal - the always-available default format.
  // Keep in sync with the C++ enum in libs/map/place_page_info.hpp.
  public static final int COORDINATES_FORMAT_DECIMAL = 1;

  // Bare coordinate value ("SW 7400 4210") for the given stable format id (see place_page::CoordinatesFormat).
  // Returns null if the format is unavailable at this location; used for the route point titles (decimal).
  public static native String nativeFormatLatLon(double lat, double lon, int formatId);

  // The formats available at this location, in display order, each with its labelled display string and
  // bare value. Resolves the region once, so the place page renders, cycles and copies from a single
  // call. Never empty: the decimal formats apply everywhere.
  @NonNull
  @Size(min = 1)
  public static native CoordinatesFormatEntry[] nativeGetCoordinateFormats(double lat, double lon);

  public static native String nativeFormatAltitude(double alt);

  public static native String nativeFormatSpeed(double speed);

  public static native String nativeGetGeoUri(double lat, double lon, double zoomLevel, String name);

  // Built by the core share::Build. Requires an open place page.
  @NonNull
  public static native ShareData nativeGetShareData();
  @NonNull
  public static native ShareData nativeGetShareDataForMyPosition(double lat, double lon);
  @NonNull
  public static native ShareData nativeGetShareDataForBookmark(long bookmarkId);

  public static native String nativeGetAddress(double lat, double lon);

  public static native void nativePlacePageActivationListener(@NonNull PlacePageActivationListener listener);

  public static native void nativeRemovePlacePageActivationListener(@NonNull PlacePageActivationListener listener);

  //  @UiThread
  //  public static native String nativeGetOutdatedCountriesString();
  //
  //  @UiThread
  //  @NonNull
  //  public static native String[] nativeGetOutdatedCountries();
  //
  //  @UiThread
  //  @DoAfterUpdate
  //  public static native int nativeToDoAfterUpdate();
  //
  //  public static native boolean nativeIsDataVersionChanged();
  //
  //  public static native void nativeUpdateSavedDataVersion();

  private static native long nativeGetDataVersion();

  public static Date getDataVersion()
  {
    long dataVersion = nativeGetDataVersion();
    final SimpleDateFormat format = new SimpleDateFormat("yyMMdd", Locale.ENGLISH);
    try
    {
      return format.parse(String.valueOf(dataVersion));
    }
    catch (ParseException e)
    {
      throw new AssertionError("Invalid data version code: " + dataVersion);
    }
  }

  public static native void nativeClearApiPoints();

  @NonNull
  public static native @RequestType int nativeParseAndSetApiUrl(String url);
  public static native ParsedRoutingData nativeGetParsedRoutingData();

  // Custom raster background tiles (Settings -> Background Map tiles).
  public static native void nativeSetBackgroundTiles(boolean enabled, @NonNull String url, int cacheSizeMB,
                                                     int areaOpacityPct);
  // Flips only the on/off flag, keeping the configured URL / cache size / area opacity.
  public static native void nativeSetBackgroundTilesEnabled(boolean enabled);
  @NonNull
  public static native String nativeGetBackgroundTilesUrl();
  // Basic check: http(s):// scheme + host + literal {z}/{x}/{y} placeholders.
  public static native boolean nativeIsWellFormedBackgroundTilesUrl(@NonNull String url);
  public static native int nativeGetBackgroundTilesCacheSizeMB();
  public static native boolean nativeIsBackgroundTilesEnabled();
  public static native int nativeGetBackgroundTilesAreaOpacity();
  public static native ParsedSearchRequest nativeGetParsedSearchRequest();
  public static native @Nullable String nativeGetParsedAppName();
  public static native @Nullable String nativeGetParsedOAuth2Code();
  @Nullable
  @Size(2)
  public static native double[] nativeGetParsedCenterLatLon();
  public static native @Nullable String nativeGetParsedBackUrl();

  /// @return true if a transit route selection was recovered.
  public static native boolean nativeDeactivatePopup();
  public static native void nativeDeactivateMapSelectionCircle(boolean restoreViewport);

  public static native String nativeGetDataFileExt();

  public static native String[] nativeGetMovableFilesExts();

  public static native String[] nativeGetBookmarksFilesExts();

  public static native String nativeGetBookmarkDir();

  public static native String nativeGetSettingsDir();

  public static native String nativeGetWritableDir();

  public static native void nativeChangeWritableDir(String newPath);

  // Routing.
  public static native boolean nativeIsRoutingActive();

  public static native boolean nativeIsRouteBuilt();

  public static native boolean nativeIsRouteBuilding();

  public static native void nativeCloseRouting();

  public static native void nativeBuildRoute();

  public static native void nativeRemoveRoute();

  public static native void nativeFollowRoute();

  public static native void nativeDisableFollowing();

  /** Takes {@link #nativeDisableFollowing} back, for a drive that is only shown. */
  public static native void nativeAllowFollowing();

  @FastNative
  @Nullable
  public static native RoutingInfo nativeGetRouteFollowingInfo();

  /**
   * Route variants (active + alternatives) computed for the current planning route, or null when there is
   * no alternative to show (a single route, or any state while navigating). Indices are stable and can be
   * passed back to {@link #nativeSwapActiveAlternative(int)}.
   */
  @Nullable
  public static native RouteAlt[] nativeGetRouteAlternatives();

  /**
   * Switches the active planning route to alternative {@code idx}. Returns false when the index is out of
   * range or already active. Re-fires the built-route callback, so cached route info refreshes.
   */
  public static native boolean nativeSwapActiveAlternative(int idx);

  /**
   * Random Drive (SCA-306) — asks the routing engine's round-trip planner for the via-points of a loop
   * that starts and finishes at {@code (startLat, startLon)} and is roughly {@code targetDistanceM}
   * long. The result is a flattened double[] laid out as
   * {@code [approxLoopLengthM, lat0, lon0, lat1, lon1, ...]}; an invalid request yields a single-element
   * {@code [0.0]} array. The caller routes start -> vias -> start through the normal router.
   *
   * @param style 0 = Normal, 1 = Fun, 2 = Relaxing (mirrors the native DriveStyle enum).
   */
  @Nullable
  public static native double[] nativeBuildRoundTrip(double startLat, double startLon, int style,
                                                     double targetDistanceM, int viaCount, long seed);

  @Nullable
  /// @param[in] maxDistM Max distance between points in meters.
  public static native JunctionInfo[] nativeGetRouteJunctionPoints(double maxDistM);

  @Nullable
  /** Null if there are no heights. For a car route they come later, see {@link RouteHeightsListener}. */
  public static native app.organicmaps.sdk.routing.RouteAltitudeData nativeGetRouteAltitudeData();

  public static native void nativeRouteSetElevationActivePoint(double distanceMeters);

  public static native void nativeRouteRemoveElevationActivePoint();

  // When an end user is going to a turn he gets sound turn instructions.
  // If C++ part wants the client to pronounce an instruction nativeGenerateTurnNotifications returns
  // an array of one of more strings. C++ part assumes that all these strings shall be pronounced by the client's TTS.
  // For example if C++ part wants the client to pronounce "Make a right turn." this method returns
  // an array with one string "Make a right turn.". The next call of the method returns nothing.
  // nativeGenerateTurnNotifications shall be called by the client when a new position is available.
  @Nullable
  public static native String[] nativeGenerateNotifications(boolean announceStreets);

  private static native void nativeSetSpeedCamManagerMode(int mode);

  public static native void nativeSetRoutingListener(@NonNull RoutingListener listener);

  public static native void nativeSetRouteProgressListener(@NonNull RoutingProgressListener listener);

  public static native void nativeSetRoutingRecommendationListener(@NonNull RoutingRecommendationListener listener);

  public static native void nativeSetExtraRouteListener(@NonNull ExtraRouteListener listener);

  public static native void nativeSetRouteHeightsListener(@NonNull RouteHeightsListener listener);

  public static native void nativeSetRoutingLoadPointsListener(@NonNull RoutingLoadPointsListener listener);

  public static native void nativeShowCountry(String countryId, boolean zoomToDownloadButton);

  public static boolean addRoutePoint(RouteMarkData point, boolean allowOptimization)
  {
    return Framework.nativeAddRoutePoint(point.mTitle, point.mSubtitle, point.mPointType, point.mIsMyPosition,
                                         point.mLat, point.mLon, allowOptimization);
  }

  public static native boolean nativeAddRoutePoint(String title, String subtitle, @NonNull RouteMarkType markType,
                                                   boolean isMyPosition, double lat, double lon,
                                                   boolean allowOptimization);

  /// Scar Hazard Maps hazard layer (app.scarpirates.hazards).
  /// Ordinal of the wire type name ("fixed_camera", "police", ...); unknown -> hazard.
  public static native int nativeGetHazardTypeOrdinal(@NonNull String typeName);

  /// Replaces the whole HAZARD mark layer: parallel arrays hazardIds[n],
  /// latlons[2n] (lat, lon pairs), typeOrdinals[n], headings[n] (compass 0..359,
  /// -1 when the hazard carries no direction). Call from the main thread.
  public static native void nativeSetHazardMarks(@NonNull String[] hazardIds, @NonNull double[] latlons,
                                                 @NonNull int[] typeOrdinals, @NonNull int[] headings,
                                                 @NonNull int[] otherSide);

  /// Camera direction arrows. `latlons` is the flat (lat, lon) coordinates of every polyline
  /// point concatenated; `linePointCounts[m]` is the number of points in polyline m. Empty
  /// arrays clear them. Call from main thread.
  public static native void nativeSetHazardArrows(@NonNull double[] latlons, @NonNull int[] linePointCounts);

  /// Whether tapping a camera mark opens a place page (hazard id as the subtitle, no raw types).
  /// On only while the phone's map, which has a card for it, is on screen. Call from the main thread.
  public static native void nativeSetHasCameraCards(boolean hasCards);

  /// Stretches painted over the active car route (route line recoloured). `latlons` holds 4
  /// values per stretch: fromLat, fromLon, toLat, toLon in the direction of travel (from == to:
  /// the 400 m before that point). `kinds`: 0 tramo camera section (red), 1 heavy jam (red),
  /// 2 moderate jam (yellow). Empty arrays clear them. Call from the main thread.
  public static native void nativeSetRouteHighlights(@NonNull double[] latlons, @NonNull int[] kinds);

  /// Scar Hazard Maps parking layer (app.scarpirates.parking). Replaces the
  /// PARKING mark layer with at most one mark at latlon[2] (lat, lon); when
  /// hasSpot is false the layer is cleared. Call from the main thread.
  public static native void nativeSetParkingMark(@NonNull double[] latlon, boolean hasSpot);

  /// Scar Hazard Maps nearby-places layer (app.scarpirates.nearby). Replaces the
  /// whole NEARBY mark layer: fuel stations (+ SOS providers) as parallel arrays,
  /// `latlons` holding (lat, lon) pairs and `sosKinds` the NearbyMark.Kind ordinal
  /// per SOS row. Call from the main thread.
  public static native void nativeSetNearbyMarks(@NonNull String[] fuelIds, @NonNull double[] fuelLatlons,
                                                 @NonNull String[] sosIds, @NonNull double[] sosLatlons,
                                                 @NonNull int[] sosKinds);

  public static native void nativeReplaceRoutePoint(String title, String subtitle, @NonNull RouteMarkType markType,
                                                    int intermediateIndex, boolean isMyPosition, double lat,
                                                    double lon);

  /**
   * Appends the point to the end of the route: the current finish becomes the last intermediate point and
   * the given point becomes the new finish.
   *
   * @return {@code false} if the route has no finish point or the route points limit is reached.
   */
  public static native boolean nativeContinueRouteToPoint(String title, String subtitle, boolean isMyPosition,
                                                          double lat, double lon);

  public static native void nativeRemoveRoutePoints();

  public static native void nativeRemoveRoutePoint(@NonNull RouteMarkType markType, int intermediateIndex);

  public static native void nativeRemoveIntermediateRoutePoints();

  public static native boolean nativeOptimizeRoutePoints();

  public static native boolean nativeCouldAddIntermediatePoint();

  /** Checks the mark limit even when a route build has failed and routing is inactive. */
  public static native boolean nativeIsRoutePointsLimitReached();

  @NonNull
  public static native RouteMarkData[] nativeGetRoutePoints();

  public static native void nativeMoveRoutePoint(int currentIndex, int targetIndex);

  /**
   * Reverses the complete route, including intermediate points.
   *
   * @return {@code false} without changing points if either endpoint is missing.
   */
  public static native boolean nativeReverseRoutePoints();

  /**
   * Exchanges the start and the finish and keeps the intermediate points in their order.
   *
   * @return {@code false} without changing points if either endpoint is missing.
   */
  public static native boolean nativeSwapStartAndFinish();

  @NonNull
  public static native TransitRouteInfo nativeGetTransitRouteInfo();

  /**
   * Trips of the offline timetables for the current public transport route as JSON (libs/map/timetable_json.cpp),
   * or an empty string when the route has nothing to do with timetables. Without a route only the time of travel
   * and the state of the timetables are known.
   */
  @NonNull
  public static native String nativeGetTimetableTrips(boolean isRouteFound);

  /** Who made the timetables on the phone, as JSON. May read files: call it on a background thread. */
  @NonNull
  public static native String nativeGetTimetableSources();

  /**
   * The day since 1970 until which most of a timetable file is valid, -1 for a file that can't be used. Checks the
   * whole file: call it on a background thread. Works without the map engine.
   */
  public static native long nativeGetTimetableEnd(@NonNull String path);

  /** When the next public transport route starts, or ends with {@code isArriveBy}. The time is ignored for now. */
  public static native void nativeSetTimetableTime(boolean isNow, boolean isArriveBy, long utcSeconds);

  /**
   * Registers all maps(.mwms). Adds them to the models, generates indexes and does all necessary stuff.
   */
  public static native void nativeReloadWorldMaps();

  /**
   * Determines if currently is day or night at the given location. Used to switch day/night styles.
   * @param utcTimeSeconds Unix time in seconds.
   * @param lat latitude of the current location.
   * @param lon longitude of the current location.
   * @return {@code true} if it is day now or {@code false} otherwise.
   */
  public static native boolean nativeIsDayTime(long utcTimeSeconds, double lat, double lon);

  /**
   * Returns the current astronomical day state at the given location.
   */
  public static native @DayTimeType int nativeGetDayTimeType(long utcTimeSeconds, double lat, double lon);

  /**
   * Returns the UTC time in seconds of sunrise for the local day represented by {@code utcTimeSeconds}.
   * Returns -1 for polar day/night.
   */
  public static native long nativeGetSunriseTime(long utcTimeSeconds, double lat, double lon);

  /**
   * Returns the UTC time in seconds of sunset for the local day represented by {@code utcTimeSeconds}.
   * Returns -1 for polar day/night.
   */
  public static native long nativeGetSunsetTime(long utcTimeSeconds, double lat, double lon);

  public static native void nativeGet3dMode(Params3dMode result);
  public static native void nativeSet3dMode(boolean allow3d, boolean allow3dBuildings);

  public static native boolean nativeGetAutoZoomEnabled();
  public static native void nativeSetAutoZoomEnabled(boolean enabled);

  public static native void nativeSetTransitSchemeEnabled(boolean enabled);
  public static native void nativeSaveSettingSchemeEnabled(boolean enabled);
  public static native boolean nativeIsTransitSchemeEnabled();

  public static native void nativeSetIsolinesLayerEnabled(boolean enabled);
  public static native boolean nativeIsIsolinesLayerEnabled();

  public static native void nativeSetOutdoorsLayerEnabled(boolean enabled);
  public static native boolean nativeIsOutdoorsLayerEnabled();

  public static native void nativeSetHikingLayerEnabled(boolean enabled);
  public static native boolean nativeIsHikingLayerEnabled();

  public static native void nativeSetCyclingLayerEnabled(boolean enabled);
  public static native boolean nativeIsCyclingLayerEnabled();

  public static native boolean nativeNeedUpdateForRoutes();

  @NonNull
  public static native MapObject nativeDeleteBookmarkFromMapObject();

  @NonNull
  public static native String nativeGetPoiContactUrl(int metadataType);

  public static native void nativeZoomToPoint(double lat, double lon, int zoom, boolean animate);

  public static native boolean nativeIsDownloadedMapAtScreenCenter();

  public static native String nativeGetActiveObjectFormattedCuisine();

  @Nullable
  public static native RouteInfo[] nativeGetActiveObjectRoutes();

  public static native void nativeShowRouteTransit(int relId);

  public static native void nativeSelectTrackCandidate(int candidateIndex);

  @Nullable
  public static native String nativeGetActiveTransitRouteRef();

  public static native void nativeSetVisibleRect(int left, int top, int right, int bottom);

  /// Called on the GUI thread whenever the map viewport (pan/zoom) changes.
  public interface ViewportChangedListener
  {
    // Called from JNI; implementations are kept by a rule in app/proguard-rules.pro.
    @Keep
    void onViewportChanged();
  }

  /// Registers the single viewport-change listener; pass null to clear it. Map layers use
  /// addViewportChangedListener() instead, so they do not replace each other.
  public static native void nativeSetViewportChangedListener(@Nullable ViewportChangedListener listener);

  private static final ViewportListeners sViewportListeners =
      new ViewportListeners(Framework::nativeSetViewportChangedListener);

  /// Adds a viewport-change listener next to the others. Main thread.
  public static void addViewportChangedListener(@NonNull ViewportChangedListener listener)
  {
    sViewportListeners.add(listener);
  }

  /// Removes a listener added with addViewportChangedListener(). Main thread.
  public static void removeViewportChangedListener(@NonNull ViewportChangedListener listener)
  {
    sViewportListeners.remove(listener);
  }

  /// Current map viewport as {minLat, minLon, maxLat, maxLon} in degrees. Returns
  /// an invalid/empty box before the engine has reported its first viewport.
  @Nullable
  @Size(4)
  public static native double[] nativeGetVisibleViewport();

  /// Active route polyline as a flat [lat, lon, lat, lon, ...] array, or an empty
  /// array when no valid route is built. Used to show only the radars/cameras that
  /// lie on the calculated route.
  @NonNull
  public static native double[] nativeGetRoutePolyline();

  /// The active route from behindM meters behind the car to aheadM meters ahead of it as a flat
  /// [lat, lon, isTunnel, ...] array, where isTunnel (1 or 0) is about the road from this point to the next.
  /// It ends at the next stop. Empty when no valid route is built.
  @NonNull
  public static native double[] nativeGetRouteAhead(double behindM, double aheadM);

  /// The first real position after estimated ones, which may have run ahead of it on the route.
  /// The bearing is negative if it is not known.
  public static native void nativeReturnOnRoute(double lat, double lon, float accuracyM, float bearing);

  /// Road numbers along the active route, one per segment of nativeGetRoutePolyline(), runs of equal
  /// neighbours as "count TAB refs LF". Empty when no valid route is built.
  @NonNull
  public static native String nativeGetRouteRoadRefs();

  /// Number of points of the active route polyline (0 = no route), without copying the polyline.
  public static native int nativeGetRoutePointCount();

  // Navigation.
  public static native boolean nativeIsRouteFinished();

  public static native void nativeRunFirstLaunchAnimation();

  public static native int nativeOpenRoutePointsTransaction();
  public static native void nativeApplyRoutePointsTransaction(int transactionId);
  public static native void nativeCancelRoutePointsTransaction(int transactionId);
  public static native int nativeInvalidRoutePointsTransactionId();

  public static native boolean nativeHasSavedRoutePoints();
  public static native void nativeLoadRoutePoints();
  public static native void nativeSaveRoutePoints();
  public static native void nativeDeleteSavedRoutePoints();
  public static native void nativeMakeCrash();

  public static native void nativeSetPowerManagerFacility(int facilityType, boolean state);
  public static native int nativeGetPowerManagerScheme();
  public static native void nativeSetPowerManagerScheme(int schemeType);

  public static native int nativeGetBookmarksTextPlacement();
  public static native void nativeSetBookmarksTextPlacement(int enumIndex);

  public static native boolean nativeIsShowDownloadedRegions();
  public static native void nativeSetShowDownloadedRegions(boolean show);

  public static native void nativeSetViewportCenter(double lat, double lon, int zoom);
  public static native void nativeStopLocationFollow();

  public static native void nativeSetSearchViewport(double lat, double lon, int zoom);

  /**
   * In case of the app was dumped by system to the hard drive, Java map object can be
   * restored from parcelable, but c++ framework is created from scratch and internal
   * place page object is not initialized. So, do not restore place page in this case.
   *
   * @return true if c++ framework has initialized internal place page object, otherwise - false.
   */
  public static native boolean nativeHasPlacePageInfo();

  public static native void nativeMemoryWarning();

  public static native boolean nativeShouldShowProducts();

  @Nullable
  public static native ProductsConfig nativeGetProductsConfiguration();

  public static native void nativeDidCloseProductsPopup(String reason);

  public static native void nativeDidSelectProduct(String title, String link);

  public static native void nativeSaveRoute();

  public static native boolean nativeCanShowCrowdfundingPromo();

  public static native void nativeDidShowDonationPage();

  public static native void nativeResetDonations();
}
