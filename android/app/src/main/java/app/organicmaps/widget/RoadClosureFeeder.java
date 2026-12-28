package app.organicmaps.widget;

import android.content.Context;
import android.location.Location;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.widget.Toast;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.UiThread;
import app.organicmaps.MwmApplication;
import app.organicmaps.R;
import app.organicmaps.sdk.Framework;
import app.organicmaps.sdk.routing.RoutingController;
import app.scarpirates.hazards.DgtLiveSync;
import app.scarpirates.hazards.HazardSettings;
import app.scarpirates.hazards.HazardStore;
import app.scarpirates.hazards.HazardTimes;
import app.scarpirates.hazards.HazardType;
import app.scarpirates.hazards.RoadClosures;
import app.scarpirates.hazards.TrafficJams;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * F3 — hands the active road closures (DGT live incidents and the driver's own reports) to the car
 * router, which then routes around them. When a new closure lands on the route being followed,
 * the route is rebuilt and the driver is told why. The jams going on now are handed over too: they
 * make the arrival times longer.
 */
public final class RoadClosureFeeder
{
  // Spain, Canary and Balearic Islands included: the area the closure feeds and reports cover.
  private static final double MIN_LAT = 27.0;
  private static final double MAX_LAT = 44.5;
  private static final double MIN_LON = -19.0;
  private static final double MAX_LON = 5.0;
  private static final long ROUTE_REFRESH_MS = 60_000;

  private static final int FIRST_READ_MS = 1_000;
  private static final int LONGEST_READ_MS = 4_000;
  private static final long BUILDING_RETRY_MS = 3_000;

  private final ExecutorService mExecutor = Executors.newSingleThreadExecutor();
  // Of all activities: the maps are read once, and neither the jams nor a new report wait for that.
  private static final ExecutorService sMapReader = Executors.newSingleThreadExecutor();
  private static volatile RoadClosures.Result sLatest;
  private final Handler mMainHandler = new Handler(Looper.getMainLooper());
  private long mLastRefreshMs;
  @Nullable
  private Runnable mRetry;

  /** Reads the closures and jams off the UI thread, then feeds them to the router on it. */
  @UiThread
  public void refresh(@NonNull Context context)
  {
    mLastRefreshMs = SystemClock.elapsedRealtime();
    final Context appContext = context.getApplicationContext();
    final Location location = MwmApplication.from(context).getLocationHelper().getSavedLocation();
    final double[] near = location == null ? null : new double[] {location.getLatitude(), location.getLongitude()};
    mExecutor.execute(() -> {
      final RoadClosures.Result closures;
      final TrafficJams.Result jams;
      final HazardStore store = new HazardStore(appContext);
      try
      {
        final long now = System.currentTimeMillis();
        final String nowUtc = HazardTimes.nowUtc(now);
        closures = RoadClosures.of(
            store.activeHazardsOfTypeInBox(nowUtc, HazardType.CLOSURE, MIN_LAT, MIN_LON, MAX_LAT, MAX_LON),
            new HazardSettings(appContext).isTypeEnabled(HazardType.CLOSURE), near);
        jams = TrafficJams.of(
            store.activeHazardsOfTypeInBox(nowUtc, HazardType.TRAFFIC_JAM, MIN_LAT, MIN_LON, MAX_LAT, MAX_LON),
            DgtLiveSync.freshFeeds(appContext, now));
      }
      finally
      {
        store.close();
      }
      mMainHandler.post(() -> applyJams(jams));
      sLatest = closures;
      sMapReader.execute(() -> readClosures(appContext, closures));
    });
  }

  /** Refreshes at most once a minute while a route is planned or followed (new closures arrive). */
  @UiThread
  public void onLocationUpdated(@NonNull Context context)
  {
    final RoutingController routing = RoutingController.get();
    if (!routing.isPlanning() && !routing.isNavigating())
      return;
    if (SystemClock.elapsedRealtime() - mLastRefreshMs >= ROUTE_REFRESH_MS)
      refresh(context);
  }

  /**
   * The first time there may be hundreds to find in the maps: those near the driver come first, and what is found
   * is applied in between. Given up for newer closures, for which what was found is kept.
   */
  private void readClosures(@NonNull Context context, @NonNull RoadClosures.Result closures)
  {
    int budgetMs = FIRST_READ_MS;
    boolean isDone = false;
    while (!isDone && closures == sLatest)
    {
      isDone = Framework.nativeReadRoadClosures(closures.latLons, closures.roads, closures.directions, budgetMs);
      budgetMs = LONGEST_READ_MS;
      mMainHandler.post(() -> applyClosures(context, closures));
    }
  }

  // Before the closures: a route rebuilt because of them counts the jams at once.
  @UiThread
  private static void applyJams(@NonNull TrafficJams.Result jams)
  {
    if (Framework.nativeSetTrafficJams(jams.latlons, jams.kinds))
      RoutingController.get().refreshRouteTimes();
  }

  @UiThread
  private void applyClosures(@NonNull Context context, @NonNull RoadClosures.Result closures)
  {
    if (closures != sLatest)
      return;
    // The engine does not disturb a route that is being built: it looks at it once it is there.
    if (mRetry != null)
      mMainHandler.removeCallbacks(mRetry);
    mRetry = RoutingController.get().isBuilding() ? () -> applyClosures(context, closures) : null;
    if (mRetry != null)
      mMainHandler.postDelayed(mRetry, BUILDING_RETRY_MS);
    final boolean rerouting = Framework.nativeSetRoadClosures(closures.latLons, closures.roads, closures.directions);
    if (rerouting && RoutingController.get().isNavigating())
      Toast.makeText(context, R.string.scar_road_closed_rerouting, Toast.LENGTH_LONG).show();
  }
}
