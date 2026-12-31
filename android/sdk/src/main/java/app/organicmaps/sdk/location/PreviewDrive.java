package app.organicmaps.sdk.location;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

/** A drive along the route that is only shown: where the car is, how fast it goes, paused or sped up. Main thread. */
public final class PreviewDrive
{
  /** The navigation would end by itself on the last meters, and take the plan with it. */
  static final double END_M = 60;
  static final double MIN_MPS = 8;
  static final double MAX_MPS = 33;
  private static final double BEND_MPS = 7;
  /** Turns within this distance ahead slow the car down. */
  private static final double LOOK_AHEAD_M = 40;
  private static final double FULL_BEND_DEG = 70;
  private static final double SPEED_UP_MPS2 = 2.5;
  private static final int VALUES_PER_POINT = 3;

  public interface Listener
  {
    /** Paused, resumed, another speed, or at the end. */
    void onPreviewDriveChanged();
  }

  private final RouteAhead mRoute;
  private final double mCruiseMps;
  private double mAlongM;
  private double mSpeedMps;
  private int mFactor = 1;
  private boolean mIsPaused;
  private boolean mIsHidden;
  private boolean mIsAtEnd;
  @Nullable
  private Listener mListener;

  private PreviewDrive(@NonNull RouteAhead route, double cruiseMps)
  {
    mRoute = route;
    mCruiseMps = Geo.clamp(cruiseMps, MIN_MPS, MAX_MPS);
    mSpeedMps = MIN_MPS;
  }

  /**
   * @param latLons the route as [lat, lon, ...]
   * @param seconds how long the route takes, 0 if that is not known
   * @return null if the route is too short to show.
   */
  @Nullable
  public static PreviewDrive create(@Nullable double[] latLons, double seconds)
  {
    if (latLons == null || latLons.length < 4)
      return null;
    final double[] values = new double[latLons.length / 2 * VALUES_PER_POINT];
    for (int i = 0; i < latLons.length / 2; ++i)
    {
      values[VALUES_PER_POINT * i] = latLons[2 * i];
      values[VALUES_PER_POINT * i + 1] = latLons[2 * i + 1];
    }
    final RouteAhead route = RouteAhead.parse(values);
    if (route == null || route.length() <= 2 * END_M)
      return null;
    return new PreviewDrive(route, seconds > 0 ? route.length() / seconds : 14);
  }

  public void setListener(@Nullable Listener listener)
  {
    mListener = listener;
  }

  public boolean isPaused()
  {
    return mIsPaused;
  }

  public boolean isAtEnd()
  {
    return mIsAtEnd;
  }

  /** How many times faster than a real drive. */
  public int getFactor()
  {
    return mFactor;
  }

  public void togglePause()
  {
    mIsPaused = !mIsPaused;
    changed();
  }

  /** While nobody looks the car waits, and so it never arrives in the background. */
  public void setHidden(boolean isHidden)
  {
    mIsHidden = isHidden;
  }

  /** 1, 2, 4 and again 1. */
  public void nextFactor()
  {
    mFactor = mFactor >= 4 ? 1 : mFactor * 2;
    changed();
  }

  /** Drives on for this long in the time of the drive. */
  void advance(double seconds)
  {
    if (mIsPaused || mIsHidden || mIsAtEnd)
      return;
    final double bend = Math.abs(mRoute.bearingAt(mAlongM + LOOK_AHEAD_M) - mRoute.bearingAt(mAlongM));
    final double part = Geo.clamp(bend / FULL_BEND_DEG, 0, 1);
    final double wanted = mCruiseMps + (Math.min(BEND_MPS, mCruiseMps) - mCruiseMps) * part;
    mSpeedMps = Math.min(wanted, mSpeedMps + SPEED_UP_MPS2 * seconds);
    mAlongM += mSpeedMps * seconds;
    if (mAlongM < mRoute.length() - END_M)
      return;
    mAlongM = mRoute.length() - END_M;
    mIsAtEnd = true;
    changed();
  }

  /** @return {lat, lon} */
  @NonNull
  double[] getPlace()
  {
    return mRoute.pointAt(mAlongM);
  }

  double getAlong()
  {
    return mAlongM;
  }

  double getSpeed()
  {
    return mIsPaused || mIsHidden || mIsAtEnd ? 0 : mSpeedMps;
  }

  /** In degrees from 0 to 360. */
  double getBearing()
  {
    final double bearing = mRoute.bearingAt(mAlongM) % 360;
    return bearing < 0 ? bearing + 360 : bearing;
  }

  private void changed()
  {
    if (mListener != null)
      mListener.onPreviewDriveChanged();
  }
}
