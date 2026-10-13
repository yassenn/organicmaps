package app.scarpirates.hazards;

import android.os.Handler;
import android.os.Looper;
import androidx.annotation.Nullable;
import app.organicmaps.sdk.Framework;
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

  public HazardLayerController(HazardStoreReader store, HazardSettings settings, @Nullable Listener listener) {
    mStore = store;
    mSettings = settings;
    mMainHandler = new Handler(Looper.getMainLooper());
    mListener = listener;
  }

  /**
   * Renders hazards inside the viewport box (degrees) on the map. Async; safe
   * to call from any thread. Expired rows are already filtered by the store.
   */
  public void renderViewport(double minLat, double minLon, double maxLat, double maxLon) {
    final String nowUtc = HazardTimes.nowUtc(System.currentTimeMillis());
    final double fMinLat = minLat, fMinLon = minLon, fMaxLat = maxLat, fMaxLon = maxLon;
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
      mMainHandler.post(() -> pushToNative(hazards));
    }).start();
  }

  private void pushToNative(List<Hazard> hazards) {
    // Per-type filter (SCA-54 wave 5): drop types the user has switched off
    // before crossing JNI, so hidden types never reach the native mark layer.
    int enabled = 0;
    for (int i = 0; i < hazards.size(); i++) {
      if (mSettings.isTypeEnabled(hazards.get(i).getType()))
        enabled++;
    }

    String[] ids = new String[enabled];
    double[] latlons = new double[2 * enabled];
    int[] ordinals = new int[enabled];
    int k = 0;
    for (int i = 0; i < hazards.size(); i++) {
      Hazard h = hazards.get(i);
      if (!mSettings.isTypeEnabled(h.getType()))
        continue;
      ids[k] = h.getId();
      latlons[2 * k] = h.getLat();
      latlons[2 * k + 1] = h.getLon();
      ordinals[k] = ordinalFor(h.getType());
      k++;
    }

    Framework.nativeSetHazardMarks(ids, latlons, ordinals);
    if (mListener != null)
      mListener.onHazardsRendered(enabled);
  }

  /// Mirrors HazardMark::Type in libs/map/hazard_mark.hpp (FixedCamera=0 .. TrafficJam=5).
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
    }
    return 4; // Defensive: unknown type -> generic hazard.
  }
}
