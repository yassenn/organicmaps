package app.scarpirates.hazards;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import androidx.annotation.Nullable;
import app.organicmaps.sdk.Framework;

/**
 * Owns the live hazard mark layer on the phone map (SCA-54 wave 5).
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

  private final Handler mMainHandler = new Handler(Looper.getMainLooper());
  private final HazardLayerController mController;
  private boolean mStarted;

  public HazardMapLayer(Context context) {
    final Context appContext = context.getApplicationContext();
    mController = new HazardLayerController(new HazardStore(appContext), new HazardSettings(appContext), null);
  }

  /** Registers the viewport listener and paints the startup (Spain) bbox. Idempotent. */
  public void start() {
    if (mStarted)
      return;
    mStarted = true;
    sActive = this;
    Framework.nativeSetViewportChangedListener(this);
    // Pins on first launch before the user pans: the bundled snapshot is
    // Spain-wide, so render the whole region once the engine is ready.
    final double[] spain = HazardRegions.INSTANCE.getSPAIN();
    mController.renderViewport(spain[0], spain[1], spain[2], spain[3]);
  }

  /** Unregisters the viewport listener; safe to call when never started. */
  public void stop() {
    if (!mStarted)
      return;
    mStarted = false;
    if (sActive == this)
      sActive = null;
    mMainHandler.removeCallbacks(mDebouncedRefresh);
    Framework.nativeSetViewportChangedListener(null);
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
    final double[] query = routeBounds(route, bbox);
    mController.renderViewport(query[0], query[1], query[2], query[3], route);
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
