package app.scarpirates.hazards;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import androidx.annotation.Nullable;
import app.organicmaps.sdk.Framework;

/**
 * Owns the live hazard mark layer on the map (SCA-54 wave 5). Whoever shows the map runs its own:
 * the phone's map screen, or the car session while the map is on the car's display.
 *
 * Wires the existing {@code Framework} viewport-change source into
 * {@link HazardLayerController#renderViewport}: the map's viewport callback is
 * debounced, then the visible hazards are queried and pushed to the native
 * HAZARD mark layer. Also exposes {@link #requestRefresh()} so the sync worker
 * and the settings screen can force a re-render.
 *
 * Lives inside {@code app.scarpirates.hazards}; the app shell only calls
 * {@link #start()}, {@link #stop()} and {@link #refresh()}.
 */
public final class HazardMapLayer implements Framework.ViewportChangedListener {
  private static final long DEBOUNCE_MS = 500L;

  /** Current live instance (main thread), so background triggers can reach it. */
  @Nullable
  private static volatile HazardMapLayer sActive;

  private final Context mAppContext;
  private final Handler mMainHandler = new Handler(Looper.getMainLooper());
  private final HazardLayerController mController;
  private final HazardSettings mSettings;
  private boolean mStarted;

  public HazardMapLayer(Context context) {
    final Context appContext = context.getApplicationContext();
    mAppContext = appContext;
    mSettings = new HazardSettings(appContext);
    mController = new HazardLayerController(new HazardStore(appContext), mSettings,
                                            new HazardDirectionStore(appContext), null);
    mController.showTruckLimits(appContext);
  }

  /** Registers the viewport listener and paints the startup (Spain) bbox. Idempotent. */
  public void start() {
    if (mStarted)
      return;
    mStarted = true;
    sActive = this;
    Framework.addViewportChangedListener(this);
    // Live DGT/SCT incidents: pull now (throttled) and every LIVE_POLL_MS while showing.
    mMainHandler.removeCallbacks(mLivePoll);
    mMainHandler.post(mLivePoll);
    // In the minimized (route-only) mode the launch view must stay clean: only what may warn is
    // drawn until a route exists. Otherwise pin the whole Spain region once the engine
    // is ready (the bundled snapshot is Spain-wide) so radars show before the user pans.
    if (mSettings.isRouteOnlyDisplay())
      renderMinimized();
    else
    {
      final double[] spain = HazardRegions.INSTANCE.getSPAIN();
      mController.renderViewport(spain[0], spain[1], spain[2], spain[3]);
    }
  }

  /** Foreground cadence for pulling DGT/SCT live incidents while the map is showing. */
  private static final long LIVE_POLL_MS = 120_000L;

  private final Runnable mLivePoll = new Runnable() {
    @Override
    public void run() {
      if (!mStarted)
        return;
      new Thread(() -> DgtLiveSync.pollIfDue(mAppContext), "scar-dgt-live").start();
      mMainHandler.postDelayed(this, LIVE_POLL_MS);
    }
  };

  /** Unregisters the viewport listener; safe to call when never started. */
  public void stop() {
    if (!mStarted)
      return;
    mStarted = false;
    if (sActive == this)
      sActive = null;
    mMainHandler.removeCallbacks(mDebouncedRefresh);
    mMainHandler.removeCallbacks(mLivePoll);
    Framework.removeViewportChangedListener(this);
  }

  /** Immediate re-render of the current viewport (resume, sync, settings change). */
  public void refresh() {
    mMainHandler.removeCallbacks(mDebouncedRefresh);
    renderCurrentViewport();
  }

  @Override
  public void onViewportChanged() {
    mMainHandler.removeCallbacks(mDebouncedRefresh);
    mMainHandler.postDelayed(mDebouncedRefresh, DEBOUNCE_MS);
  }

  private final Runnable mDebouncedRefresh = this::renderCurrentViewport;

  private void renderCurrentViewport() {
    final double[] bbox = Framework.nativeGetVisibleViewport();
    if (bbox == null || bbox.length != 4)
      return;
    // Guard against the invalid box the engine returns before its first viewport.
    if (!(bbox[0] < bbox[2] && bbox[1] < bbox[3]))
      return;
    // Route-aware view: with an active route, render EVERY hazard along the WHOLE route,
    // not just those currently on screen, so upcoming radars/cameras are already in the
    // mark layer and appear as you drive. The corridor filter keeps only on-route ones.
    final double[] route = Framework.nativeGetRoutePolyline();
    mLastRenderMs = android.os.SystemClock.elapsedRealtime();
    mLastRouteLen = (route != null) ? route.length : 0;
    if (route != null && route.length >= 4)
    {
      final double[] query = routeBounds(route, bbox);
      mController.renderViewport(query[0], query[1], query[2], query[3], route,
                                 RouteRoads.parse(Framework.nativeGetRouteRoadRefs(), route.length / 2 - 1));
      return;
    }
    if (mSettings.isRouteOnlyDisplay())
    {
      renderMinimized();
      return;
    }
    // No route: everything in view PLUS every camera around the user's position, even when the
    // map is panned away, so nearby radars and their bands are always on the map.
    final double lat = sUserLat, lon = sUserLon;
    if (Double.isNaN(lat))
    {
      mController.renderViewport(bbox[0], bbox[1], bbox[2], bbox[3], null);
      return;
    }
    mLastRenderLat = lat;
    mLastRenderLon = lon;
    mController.renderBoxes(new double[][] {bbox, aroundUser(lat, lon)}, null);
  }

  /**
   * Minimized (route-only) display mode with NO active route: the warnings of HazardAlertService go
   * on, so the hazards around the user that may warn are drawn, and the driver's own marks. No other
   * icon is, wherever the map is panned.
   */
  private void renderMinimized() {
    final double lat = sUserLat, lon = sUserLon;
    if (Double.isNaN(lat))
    {
      mController.renderMarksOnly();
      return;
    }
    mLastRenderLat = lat;
    mLastRenderLon = lon;
    final double[] box = aroundUser(lat, lon);
    mController.renderWarning(box[0], box[1], box[2], box[3]);
  }

  private static double[] aroundUser(double lat, double lon) {
    final double dLat = USER_RADIUS_M / 111_320.0;
    final double dLon = USER_RADIUS_M / (111_320.0 * Math.cos(Math.toRadians(lat)));
    return new double[] {lat - dLat, lon - dLon, lat + dLat, lon + dLon};
  }

  /**
   * Radius of the always-rendered area around the user when no route is active, metres. Larger than
   * the box HazardAlertService warns from, by more than {@link #MOVE_REFRESH_M}.
   */
  private static final double USER_RADIUS_M = 3000.0;
  /** Re-render once the user has moved this far since the last render (no viewport change). */
  private static final double MOVE_REFRESH_M = 250.0;
  /** Re-render at least this often while location fixes arrive (catches route set/cleared). */
  private static final long MAX_STALE_MS = 5000L;

  private static volatile double sUserLat = Double.NaN;
  private static volatile double sUserLon = Double.NaN;
  private long mLastRenderMs;
  private int mLastRouteLen;
  private double mLastRenderLat = Double.NaN;
  private double mLastRenderLon = Double.NaN;

  /**
   * Location fix from the alert pipeline (main thread). Keeps the user-area query current and
   * re-renders when the user moved, the route appeared/changed/cleared, or the layer is stale —
   * route building or driving does not always produce a viewport callback.
   */
  public static void onUserLocation(double lat, double lon) {
    sUserLat = lat;
    sUserLon = lon;
    final HazardMapLayer layer = sActive;
    if (layer != null)
      layer.mMainHandler.post(() -> layer.maybeRefreshForLocation(lat, lon));
  }

  private void maybeRefreshForLocation(double lat, double lon) {
    if (!mStarted)
      return;
    final long now = android.os.SystemClock.elapsedRealtime();
    // Runs on every location fix on the main thread: only the point count, never the polyline copy.
    final int routeLen = 2 * Framework.nativeGetRoutePointCount();
    boolean moved = Double.isNaN(mLastRenderLat);
    if (!moved) {
      final double dy = (lat - mLastRenderLat) * 111_320.0;
      final double dx = (lon - mLastRenderLon) * 111_320.0 * Math.cos(Math.toRadians(lat));
      moved = Math.hypot(dx, dy) > MOVE_REFRESH_M;
    }
    if (routeLen != mLastRouteLen || now - mLastRenderMs > MAX_STALE_MS || (routeLen < 4 && moved))
      refresh();
  }

  /**
   * Bounding box of the route polyline (flat [lat,lon,...]) with a small margin, or
   * [fallback] when there is no usable route.
   */
  private static double[] routeBounds(@Nullable double[] route, double[] fallback) {
    if (route == null || route.length < 4)
      return fallback;
    double minLat = Double.MAX_VALUE, minLon = Double.MAX_VALUE;
    double maxLat = -Double.MAX_VALUE, maxLon = -Double.MAX_VALUE;
    for (int i = 0; i + 1 < route.length; i += 2) {
      final double lat = route[i], lon = route[i + 1];
      if (lat < minLat) minLat = lat;
      if (lat > maxLat) maxLat = lat;
      if (lon < minLon) minLon = lon;
      if (lon > maxLon) maxLon = lon;
    }
    final double margin = 0.002; // ~220 m, covers the corridor edge
    return new double[] {minLat - margin, minLon - margin, maxLat + margin, maxLon + margin};
  }

  /**
   * Asks the live layer to re-render on the main thread. Safe to call from any
   * thread (sync worker, settings screen); no-op when no map is showing.
   */
  public static void requestRefresh() {
    final HazardMapLayer layer = sActive;
    if (layer != null)
      layer.mMainHandler.post(layer::refresh);
  }
}
