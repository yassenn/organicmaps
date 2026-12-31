package app.scarpirates.hazards;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import androidx.annotation.Nullable;
import app.organicmaps.sdk.Framework;
import app.scarpirates.trucks.LimitKind;
import app.scarpirates.trucks.TruckLimits;
import app.scarpirates.trucks.TruckReport;
import app.scarpirates.trucks.TruckSpot;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Pushes the on-device hazards into the map's HAZARD user-mark layer.
 *
 * Runs on the main thread (native mark edits are UI-thread-only upstream); the
 * store queries themselves stay on a worker thread. Lives inside
 * {@code app.scarpirates.hazards} so upstream never imports hazard code.
 */
public final class HazardLayerController {
  /** Callback for the mark-layer refresh; called on the main thread. */
  public interface Listener {
    void onHazardsRendered(int count);
  }

  private final HazardStoreReader mStore;
  private final HazardSettings mSettings;
  private final HazardDirectionStore mDirections;
  private final Handler mMainHandler;
  private final Listener mListener;
  /** Set when the truck limits of the route are drawn too. */
  @Nullable
  private Context mTruckContext;

  private static final long RETRY_MS = 1000L;
  /** One thread for all repaints: {@link RoutePath} keeps the measured route per thread. */
  private static final java.util.concurrent.ExecutorService REPAINTS =
      java.util.concurrent.Executors.newSingleThreadExecutor(r -> {
        final Thread thread = new Thread(r, "ScarHazardRepaint");
        thread.setDaemon(true);
        return thread;
      });
  private final java.util.concurrent.atomic.AtomicLong mGeneration = new java.util.concurrent.atomic.AtomicLong();

  /** Shared empty route: "no route" -> the layer shows every hazard in view. */
  private static final double[] EMPTY_ROUTE = new double[0];

  /**
   * Parked (2026-11-12): the per-camera direction arrows depend on the same uncertain
   * headings, so they are switched OFF too. {@link HazardRouteSegments#buildArrows} and its
   * tests are kept — flip this to true to restore them.
   */
  private static final boolean ARROWS_ENABLED = false;

  public HazardLayerController(HazardStoreReader store, HazardSettings settings,
                               HazardDirectionStore directions, @Nullable Listener listener) {
    mStore = store;
    mSettings = settings;
    mDirections = directions;
    mMainHandler = new Handler(Looper.getMainLooper());
    mListener = listener;
  }

  /** Also draws the limits for the driver's truck on the route, if he has entered one in the settings. */
  void showTruckLimits(Context context) {
    mTruckContext = context;
  }

  /**
   * Renders hazards inside the viewport box (degrees) on the map, with NO route filter
   * (all hazards in view). Async; safe to call from any thread.
   */
  public void renderViewport(double minLat, double minLon, double maxLat, double maxLon) {
    renderViewport(minLat, minLon, maxLat, maxLon, null);
  }

  /**
   * Renders hazards inside the viewport box (degrees). When [routeLatLon] is a non-empty
   * `[lat, lon, ...]` route polyline, only hazards within the route corridor are shown
   * (traffic-surveillance wave); otherwise every active hazard in view is shown. Async;
   * safe to call from any thread. Expired rows are already filtered by the store.
   */
  public void renderViewport(double minLat, double minLon, double maxLat, double maxLon,
                             @Nullable double[] routeLatLon) {
    renderViewport(minLat, minLon, maxLat, maxLon, routeLatLon, null);
  }

  /** As above, with the route's road numbers: they tell a radar zone's road from one beside it. */
  public void renderViewport(double minLat, double minLon, double maxLat, double maxLon,
                             @Nullable double[] routeLatLon, @Nullable RouteRoads roads) {
    renderBoxes(new double[][] {{minLat, minLon, maxLat, maxLon}}, routeLatLon, roads);
  }

  /**
   * Renders the union of several boxes ({minLat, minLon, maxLat, maxLon} each, deduped by
   * hazard id) — e.g. the viewport plus the area around the user. Route semantics as in
   * {@link #renderViewport(double, double, double, double, double[])}. Async; any thread.
   */
  public void renderBoxes(final double[][] boxes, @Nullable double[] routeLatLon) {
    renderBoxes(boxes, routeLatLon, null);
  }

  private void renderBoxes(double[][] boxes, @Nullable double[] routeLatLon, @Nullable RouteRoads roads) {
    renderBoxes(boxes, routeLatLon, roads, false);
  }

  /** [warningOnly]: of the hazards that would be drawn, only those that may warn ({@link HazardSettings#isAlertEnabled}). */
  private void renderBoxes(final double[][] boxes, @Nullable double[] routeLatLon, @Nullable RouteRoads roads,
                           final boolean warningOnly) {
    final String nowUtc = HazardTimes.nowUtc(System.currentTimeMillis());
    final double[] route = (routeLatLon != null) ? routeLatLon : EMPTY_ROUTE;
    // Each request gets a generation; only the newest one may reach the map, so a slow,
    // older query (old viewport / old route) can never overwrite a newer result.
    final long generation = mGeneration.incrementAndGet();
    REPAINTS.execute(() -> {
      // A newer request waits already: its result is the one that counts.
      if (mGeneration.get() != generation)
        return;
      // Nothing thrown while working out the repaint may end the app: an uncaught exception on this thread would.
      try {
      final List<Hazard> hazards = new ArrayList<>();
      final java.util.HashSet<String> seen = new java.util.HashSet<>();
      try {
        for (final double[] box : boxes) {
          for (final Hazard h : mStore.activeHazardsInBox(nowUtc, box[0], box[1], box[2], box[3]))
            if (seen.add(h.getId()))
              hazards.add(h);
        }
        for (final Hazard h : mStore.marks(nowUtc))
          if (seen.add(h.getId()))
            hazards.add(h);
      } catch (final Exception e) {
        android.util.Log.w("ScarHazard", "store read failed", e);
        // A locked/corrupt store must never take the process down; retry shortly instead of
        // leaving the map without marks until the next viewport change.
        mMainHandler.postDelayed(() -> {
          if (mGeneration.get() == generation)
            renderBoxes(boxes, routeLatLon, roads, warningOnly);
        }, RETRY_MS);
        return;
      }
      // No route (empty polyline) -> show everything; route -> corridor + direction filter.
      // The driver's approach-card answers win over the rows' headings.
      final Map<String, UserDirection> overrides = mDirections.all();
      final List<Hazard> shown = HazardRouteFilter.INSTANCE.filter(
          hazards, route, HazardRouteFilter.DEFAULT_CORRIDOR_METERS,
          HazardRouteFilter.DEFAULT_MAX_HEADING_OFFSET_DEG, overrides, roads);
      final List<Hazard> enabled = warningOnly ? warningOnly(shown, mSettings) : enabledOnly(shown);
      final List<Hazard> drawn = withOwnMarks(enabled, hazards);
      final List<Hazard> entries = sectionEntries(hazards, route, roads);
      drawn.addAll(warningOnly ? warningOnly(entries, mSettings) : enabledOnly(entries));
      // Tramo sections (red), jams (red/yellow), roadworks (orange) and radar zones (purple) recolour
      // the route line itself; native snaps them onto the route and only redraws it when the set
      // changes. Route-only. Measured here: a long route must not hold the main thread.
      final HazardRouteHighlights.Result highlights = route.length >= 4
          ? HazardRouteHighlights.forRoute(enabledOnly(hazards), enabled, route, roads)
          : HazardRouteHighlights.empty();
      // Not ready yet: the layer is asked to repaint once it is.
      final TruckReport truck = mTruckContext != null ? TruckLimits.reportFor(mTruckContext, route, roads) : null;
      mMainHandler.post(() -> {
        if (mGeneration.get() != generation)
          return;
        pushToNative(drawn, highlights, overrides, truck);
        RouteHazards.publish(route, drawn);
      });
      } catch (final Throwable t) {
        android.util.Log.e("ScarHazard", "map repaint failed, marks left as they were", t);
      }
    });
  }

  /**
   * The entries of the average-speed sections among [hazards], on the route if there is one: that is where
   * the driver is warned of a section ({@link CameraSection}), its own point may be kilometres on or off the road.
   */
  static List<Hazard> sectionEntries(List<Hazard> hazards, double[] route, @Nullable RouteRoads roads) {
    final List<Hazard> out = new ArrayList<>();
    for (final Hazard h : hazards) {
      final Hazard entry = CameraSection.INSTANCE.atEntry(h);
      if (entry != null)
        out.add(entry);
    }
    // With the road numbers although cameras need none: the route is measured once for both.
    return out.isEmpty() ? out
                         : HazardRouteFilter.INSTANCE.filter(
                               out, route, HazardRouteFilter.DEFAULT_CORRIDOR_METERS,
                               HazardRouteFilter.DEFAULT_MAX_HEADING_OFFSET_DEG, java.util.Collections.emptyMap(), roads);
  }

  /**
   * [shown] and all the driver's own marks among [all], also those off the route or of a type he has
   * switched off: a mark's card on the map is the only place where a wrong one can be removed.
   */
  static List<Hazard> withOwnMarks(List<Hazard> shown, List<Hazard> all) {
    final List<Hazard> out = new ArrayList<>(shown);
    final java.util.HashSet<String> ids = new java.util.HashSet<>();
    for (final Hazard h : shown)
      ids.add(h.getId());
    for (final Hazard h : all)
      if (RadarHere.isMark(h.getId()) && ids.add(h.getId()))
        out.add(h);
    return out;
  }

  /**
   * Draws the hazards in the box that may warn, and the driver's own marks. Used by the "minimized /
   * route only" display mode while there is no active route: the warnings go on without a route, and
   * what warns must be on the map. Async; safe to call from any thread.
   */
  public void renderWarning(double minLat, double minLon, double maxLat, double maxLon) {
    renderBoxes(new double[][] {{minLat, minLon, maxLat, maxLon}}, null, null, true);
  }

  /**
   * Draws the driver's own radar marks and nothing else. Used by the "minimized / route only"
   * display mode while there is neither a route nor a position: his marks stay in reach there,
   * because their card is where a wrong one is removed. Async; safe to call from any thread.
   */
  public void renderMarksOnly() {
    renderBoxes(new double[0][], null);
  }

  /**
   * [shown]: the hazards that passed the route filter and the per-type switches (SCA-54 wave 5), so
   * hidden types never reach the native mark layer, and the driver's own marks; [highlights]: what to paint on the route.
   */
  private void pushToNative(List<Hazard> shown, HazardRouteHighlights.Result highlights,
                            Map<String, UserDirection> overrides, @Nullable TruckReport truck) {
    final int enabled = shown.size();
    final int bridges = truck == null ? 0 : truck.getBridgesWithoutHeight().size();
    final int limits = truck == null ? 0 : truck.getLimits().size();
    final int all = enabled + bridges + limits;
    String[] ids = new String[all];
    double[] latlons = new double[2 * all];
    int[] ordinals = new int[all];
    int[] headings = new int[all];
    // 1 = the driver said this camera watches the other side: drawn GREEN, not hidden.
    int[] otherSide = new int[all];
    for (int k = 0; k < enabled; k++) {
      final Hazard h = shown.get(k);
      ids[k] = h.getId();
      latlons[2 * k] = h.getLat();
      latlons[2 * k + 1] = h.getLon();
      ordinals[k] = ordinalFor(h);
      // Compass direction the camera enforces (0..359); -1 when the row has none.
      final Integer heading = h.getHeading();
      headings[k] = (heading != null) ? heading : -1;
      otherSide[k] = HazardRouteFilter.isOtherSide(h, overrides) ? 1 : 0;
    }
    for (int k = enabled; k < all; k++) {
      final boolean isLimit = k >= enabled + bridges;
      final TruckSpot spot = isLimit ? truck.getLimits().get(k - enabled - bridges)
                                     : truck.getBridgesWithoutHeight().get(k - enabled);
      ids[k] = "truck-" + (k - enabled);
      latlons[2 * k] = spot.getLat();
      latlons[2 * k + 1] = spot.getLon();
      ordinals[k] = isLimit ? truckOrdinalFor(spot.getLimit().getKind()) : BRIDGE_WITHOUT_HEIGHT_ORDINAL;
      headings[k] = -1;
    }

    Framework.nativeSetHazardMarks(ids, latlons, ordinals, headings, otherSide);

    Framework.nativeSetRouteHighlights(highlights.latlons, highlights.kinds);

    // Small arrow showing the direction each directional camera monitors: PARKED — see
    // ARROWS_ENABLED. Kept for when the headings are trustworthy.
    final HazardRouteSegments.Result arrows =
        ARROWS_ENABLED ? HazardRouteSegments.buildArrows(shown) : HazardRouteSegments.empty();
    Framework.nativeSetHazardArrows(arrows.latlons, arrows.linePointCounts);

    if (mListener != null)
      mListener.onHazardsRendered(enabled);
  }

  private List<Hazard> enabledOnly(List<Hazard> hazards) {
    return enabledOnly(hazards, mSettings);
  }

  /** The rows whose type the driver has switched on: only these are drawn, painted or counted. */
  static List<Hazard> enabledOnly(List<Hazard> hazards, HazardSettings settings) {
    final List<Hazard> out = new ArrayList<>(hazards.size());
    for (int i = 0; i < hazards.size(); i++)
      if (settings.isTypeEnabled(WatchedZone.shownType(hazards.get(i))))
        out.add(hazards.get(i));
    return out;
  }

  /** The rows that may raise a warning: their type is switched on and, for traffic CCTV, the driver wants to hear of it. */
  static List<Hazard> warningOnly(List<Hazard> hazards, HazardSettings settings) {
    final List<Hazard> out = new ArrayList<>(hazards.size());
    for (final Hazard h : hazards)
      if (settings.isAlertEnabled(WatchedZone.shownType(h)))
        out.add(h);
    return out;
  }

  /// HazardMark::Type values that are no hazard type.
  private static final int BRIDGE_WITHOUT_HEIGHT_ORDINAL = 15;
  private static final int WATCHED_STRETCH_ORDINAL = 22;
  private static final int MOTORWAY_CAMERA_ORDINAL = 23;

  static int ordinalFor(Hazard hazard) {
    if (HazardSigns.isWatchedStretch(hazard))
      return WATCHED_STRETCH_ORDINAL;
    final HazardType type = WatchedZone.shownType(hazard);
    return hazard.isOnMotorway() && type == HazardType.FIXED_CAMERA ? MOTORWAY_CAMERA_ORDINAL : ordinalFor(type);
  }

  static int truckOrdinalFor(LimitKind kind)
  {
    return switch (kind)
    {
      case BAN -> 14;
      case UNKNOWN_HEIGHT, UNSIGNED_HEIGHT -> BRIDGE_WITHOUT_HEIGHT_ORDINAL;
      case HEIGHT -> 16;
      case WEIGHT -> 17;
      case AXLE -> 18;
      case LENGTH -> 19;
      case WIDTH -> 20;
      case UNSUITABLE -> 21;
    };
  }

  /// Mirrors HazardMark::Type in libs/map/hazard_mark.hpp (FixedCamera=0 .. PossibleRadar=13).
  private static int ordinalFor(HazardType type) {
    switch (type) {
      case FIXED_CAMERA:
        return 0;
      case MOBILE_CAMERA:
        return 1;
      case POLICE:
        return 2;
      case ACCIDENT:
        return 3;
      case HAZARD:
        return 4;
      case TRAFFIC_JAM:
        return 5;
      case RED_LIGHT_CAMERA:
        return 6;
      case ROADWORKS:
        return 7;
      case CLOSURE:
        return 8;
      case WEATHER:
        return 9;
      case OBSTACLE:
        return 10;
      case DANGER_ZONE:
        return 11;
      case SURVEILLANCE_CAMERA:
        return 12;
      case POSSIBLE_RADAR:
        return 13;
    }
    return 4; // Defensive: unknown type -> generic hazard.
  }
}