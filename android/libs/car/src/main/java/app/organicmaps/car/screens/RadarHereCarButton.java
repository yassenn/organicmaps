package app.organicmaps.car.screens;

import androidx.annotation.NonNull;
import androidx.car.app.Screen;
import androidx.lifecycle.DefaultLifecycleObserver;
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
  // One instance: a fresh method reference in onStop would not remove the one added in onStart.
  @NonNull
  private final RadarHere.Listener mListener = this::onRadarHere;
  /** Whether the last template offered it. */
  private boolean mShown;

  RadarHereCarButton(@NonNull Screen screen)
  {
    mRefresh = screen::invalidate;
    screen.getLifecycle().addObserver(this);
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
  }

  private void onRadarHere(boolean offered)
  {
    if (offered != mShown)
      mRefresh.run();
  }
}
