package app.organicmaps.sdk.location;

import android.content.Context;
import android.location.Location;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import androidx.annotation.NonNull;
import app.organicmaps.sdk.routing.JunctionInfo;

/** Positions of a {@link PreviewDrive}. Unlike a plain simulation it can be stopped and started again. */
final class PreviewDriveProvider extends RouteSimulationProvider
{
  private static final long INTERVAL_MS = 1000;

  @NonNull
  private final PreviewDrive mDrive;
  private final Handler mHandler = new Handler(Looper.getMainLooper());
  private final Runnable mTick = this::tick;
  private boolean mIsFirst = true;

  PreviewDriveProvider(@NonNull Context context, @NonNull Listener listener, @NonNull PreviewDrive drive)
  {
    super(context, listener, new JunctionInfo[0]);
    mDrive = drive;
  }

  @Override
  public void start(long interval)
  {
    mHandler.removeCallbacks(mTick);
    mHandler.post(mTick);
  }

  @Override
  public void stop()
  {
    mHandler.removeCallbacks(mTick);
  }

  private void tick()
  {
    // Before the listeners: one of them may stop the drive.
    mHandler.postDelayed(mTick, INTERVAL_MS / mDrive.getFactor());
    if (!mIsFirst)
      mDrive.advance(INTERVAL_MS / 1000.0);
    mIsFirst = false;

    // Also while paused: without positions the app would think that it has lost the GPS.
    final double[] place = mDrive.getPlace();
    final Location location = new Location(LocationUtils.PREVIEW_PROVIDER);
    location.setLatitude(place[0]);
    location.setLongitude(place[1]);
    location.setAccuracy(1.0f);
    location.setSpeed((float) mDrive.getSpeed());
    location.setBearing((float) mDrive.getBearing());
    location.setElapsedRealtimeNanos(SystemClock.elapsedRealtimeNanos());
    location.setTime(System.currentTimeMillis());
    mListener.onLocationChanged(location);
  }
}
