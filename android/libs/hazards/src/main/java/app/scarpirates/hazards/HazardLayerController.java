package app.scarpirates.hazards;

import android.os.Handler;
import android.os.Looper;
import androidx.annotation.Nullable;
import app.organicmaps.sdk.Framework;
import java.util.ArrayList;
import java.util.List;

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
  private final Handler mMainHandler;
  private final Listener mListener;

  /** Shared empty route: "no route" -> the layer shows every hazard in view. */
  private static final double[] EMPTY_ROUTE = new double[0];

  public HazardLayerController(HazardStoreReader store, HazardSettings settings, @Nullable Listener listener) {
    mStore = store;
    mSettings = settings;
    mMainHandler = new Handler(Looper.getMainLooper());
    mListener = listener;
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
    final String nowUtc = HazardTimes.nowUtc(System.currentTimeMillis());
    final double fMinLat = minLat, fMinLon = minLon, fMaxLat = maxLat, fMaxLon = maxLon;
    final double[] route = (routeLatLon != null) ? routeLatLon : EMPTY_ROUTE;
    new Thread(() -> {
      final List<Hazard> hazards;
      try {
        hazards = mStore.activeHazardsInBox(nowUtc, fMinLat, fMinLon, fMaxLat, fMaxLon);
      } catch (final Exception e) {
        android.util.Log.w("ScarHazard", "store read failed", e);
        // A locked/corrupt store must never take the process down from this
        // background read; the map simply renders without marks until the
        // next refresh.
        return;
      }
      // No route (empty polyline) -> show everything; route -> corridor only.
      final List<Hazard> shown = HazardRouteFilter.INSTANCE.filter(hazards, route);
      mMainHandler.post(() -> pushToNative(shown, route));
    }).start();
  }

  private void pushToNative(List<Hazard> hazards, double[] route) {
    // Per-type filter (SCA-54 wave 5): drop types the user has switched off before
    // crossing JNI, so hidden types never reach the native mark layer (or get a band).
    final List<Hazard> shown = new ArrayList<>(hazards.size());
    for (int i = 0; i < hazards.size(); i++)
      if (mSettings.isTypeEnabled(hazards.get(i).getType()))
        shown.add(hazards.get(i));

    final int enabled = shown.size();
    String[] ids = new String[enabled];
    double[] latlons = new double[2 * enabled];
    int[] ordinals = new int[enabled];
    int[] headings = new int[enabled];
    for (int k = 0; k < enabled; k++) {
      final Hazard h = shown.get(k);
      ids[k] = h.getId();
      latlons[2 * k] = h.getLat();
      latlons[2 * k + 1] = h.getLon();
      ordinals[k] = ordinalFor(h.getType());
      // Compass direction the camera enforces (0..359); -1 when the row has none.
      final Integer heading = h.getHeading();
      headings[k] = (heading != null) ? heading : -1;
    }

    Framework.nativeSetHazardMarks(ids, latlons, ordinals, headings);

    // Red "enforced segment" overlay: the stretch of route before each camera (WS4b Stage 1).
    final HazardRouteSegments.Result segments = HazardRouteSegments.build(shown, route);
    android.util.Log.i("ScarHazard", "marks=" + enabled + " segments=" + segments.linePointCounts.length
        + " routePts=" + (route.length / 2));
    Framework.nativeSetHazardSegments(segments.latlons, segments.linePointCounts);

    if (mListener != null)
      mListener.onHazardsRendered(enabled);
  }

  /// Mirrors HazardMark::Type in libs/map/hazard_mark.hpp (FixedCamera=0 .. RedLightCamera=6).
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
    }
    return 4; // Defensive: unknown type -> generic hazard.
  }
}