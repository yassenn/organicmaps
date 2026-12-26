package app.organicmaps.car.screens;

import android.os.Handler;
import android.os.Looper;
import androidx.annotation.NonNull;
import androidx.annotation.VisibleForTesting;
import androidx.car.app.Screen;
import androidx.lifecycle.DefaultLifecycleObserver;
import androidx.lifecycle.Lifecycle;
import androidx.lifecycle.LifecycleOwner;
import app.scarpirates.hazards.RadarHere;

/**
 * Tells a map screen whether its template is to offer "Radar here" and refreshes it when that
 * changes. The action itself is {@code UiHelpers.createRadarHereAction}.
 */
final class RadarHereCarButton implements DefaultLifecycleObserver
{
  @NonNull
  private final Runnable mRefresh;
  @NonNull
  private final Handler mHandler = new Handler(Looper.getMainLooper());
  // One instance: a fresh method reference in onStop would not remove the one added in onStart.
  @NonNull
  private final RadarHere.Listener mListener = this::onRadarHere;
  /** Whether the last template offered it. */
  private boolean mShown;

  RadarHereCarButton(@NonNull Screen screen)
  {
    this(screen.getLifecycle(), screen::invalidate);
  }

  @VisibleForTesting
  RadarHereCarButton(@NonNull Lifecycle lifecycle, @NonNull Runnable refresh)
  {
    mRefresh = refresh;
    lifecycle.addObserver(this);
  }

  boolean isOffered()
  {
    mShown = RadarHere.isOffered(System.currentTimeMillis());
    return mShown;
  }

  @Override
  public void onStart(@NonNull LifecycleOwner owner)
  {
    RadarHere.addListener(mListener);
    // The host may bring back the old template after the whole app was hidden.
    onRadarHere(RadarHere.isOffered(System.currentTimeMillis()));
  }

  @Override
  public void onStop(@NonNull LifecycleOwner owner)
  {
    RadarHere.removeListener(mListener);
    mHandler.removeCallbacksAndMessages(null);
  }

  private void onRadarHere(boolean offered)
  {
    // No fix may come to take it away: a tunnel, or no GPS any more.
    mHandler.removeCallbacksAndMessages(null);
    if (offered)
      mHandler.postDelayed(
          () -> onRadarHere(RadarHere.isOffered(System.currentTimeMillis())), RadarHere.LOST_MS + 1_000);
    if (offered != mShown)
      mRefresh.run();
  }
}
