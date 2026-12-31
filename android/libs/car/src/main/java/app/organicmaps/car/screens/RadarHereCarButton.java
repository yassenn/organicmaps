package app.organicmaps.car.screens;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.StringRes;
import androidx.annotation.VisibleForTesting;
import androidx.car.app.CarToast;
import androidx.car.app.Screen;
import androidx.car.app.model.Action;
import androidx.lifecycle.DefaultLifecycleObserver;
import androidx.lifecycle.Lifecycle;
import androidx.lifecycle.LifecycleOwner;
import app.organicmaps.car.R;
import app.organicmaps.car.util.UiHelpers;
import app.organicmaps.sdk.car.renderer.DrivePanel;
import app.scarpirates.hazards.RadarHere;
import java.util.function.IntConsumer;

/**
 * The "Radar here" button of a map screen, which refreshes the screen when the button changes. For the
 * seconds in which the radar just saved can be undone, the same button is Undo.
 */
final class RadarHereCarButton implements DefaultLifecycleObserver
{
  /** A second tap this soon belongs to the first: the button under the finger may have changed meanwhile. */
  static final long DEAF_MS = 1_500;

  private enum State
  {
    NONE,
    RADAR,
    UNDO
  }

  @NonNull
  private final Context mContext;
  /** On any road, not only in a radar zone. */
  private final boolean mIsAnywhere;
  @NonNull
  private final Runnable mRefresh;
  @NonNull
  private final IntConsumer mToast;
  @NonNull
  private final Handler mHandler = new Handler(Looper.getMainLooper());
  // One instance: a fresh method reference in onStop would not remove the one added in onStart.
  @NonNull
  private final RadarHere.Listener mListener = offered -> update();
  /** What the last template showed. */
  @NonNull
  private State mShown = State.NONE;
  private boolean mStarted;
  private long mTappedAtMs = -DEAF_MS;

  RadarHereCarButton(@NonNull Screen screen, boolean isAnywhere)
  {
    this(screen, isAnywhere, screen::invalidate);
  }

  RadarHereCarButton(@NonNull Screen screen, boolean isAnywhere, @NonNull Runnable refresh)
  {
    this(screen.getCarContext(), screen.getLifecycle(), isAnywhere, refresh,
         text -> CarToast.makeText(screen.getCarContext(), text, CarToast.LENGTH_SHORT).show());
  }

  @VisibleForTesting
  RadarHereCarButton(@NonNull Context context, @NonNull Lifecycle lifecycle, boolean isAnywhere,
                     @NonNull Runnable refresh, @NonNull IntConsumer toast)
  {
    mContext = context;
    mIsAnywhere = isAnywhere;
    mRefresh = refresh;
    mToast = toast;
    lifecycle.addObserver(this);
  }

  /** The button for the template being built; null when there is to be none. */
  @Nullable
  Action createAction()
  {
    mShown = state();
    return switch (mShown)
    {
      case NONE -> null;
      case RADAR -> UiHelpers.createRadarHereAction(mContext, /* isUndo */ false, this::onTap);
      case UNDO -> UiHelpers.createRadarHereAction(mContext, /* isUndo */ true, this::onUndo);
    };
  }

  /** The same button for the panel the app draws itself. */
  @NonNull
  DrivePanel.Button createPanelButton()
  {
    mShown = state();
    final boolean isUndo = mShown == State.UNDO;
    return new DrivePanel.Button(
        isUndo ? R.drawable.ic_radar_here_undo : R.drawable.ic_radar_here,
        mContext.getString(isUndo ? R.string.hazards_radar_here_undo : R.string.hazards_radar_here),
        isUndo ? this::onUndo : this::onTap);
  }

  @NonNull
  private State state()
  {
    final long now = System.currentTimeMillis();
    if (RadarHere.undoable(now) != null)
      return State.UNDO;
    return mIsAnywhere || RadarHere.isOffered(now) ? State.RADAR : State.NONE;
  }

  @Override
  public void onStart(@NonNull LifecycleOwner owner)
  {
    mStarted = true;
    RadarHere.addListener(mListener);
    // The host may bring back the old template after the whole app was hidden.
    update();
  }

  @Override
  public void onStop(@NonNull LifecycleOwner owner)
  {
    mStarted = false;
    RadarHere.removeListener(mListener);
    mHandler.removeCallbacksAndMessages(null);
  }

  private void update()
  {
    mHandler.removeCallbacksAndMessages(null);
    // An answer may come after the screen is gone.
    if (!mStarted)
      return;
    final long now = System.currentTimeMillis();
    final RadarHere.Saved saved = RadarHere.undoable(now);
    // No fix may come to end these: a tunnel, no GPS any more, or the car standing still.
    if (saved != null)
      mHandler.postDelayed(this::update, saved.untilMs - now);
    else if (RadarHere.isOffered(now))
      mHandler.postDelayed(this::update, RadarHere.LOST_MS + 1_000);
    if (state() != mShown)
      mRefresh.run();
  }

  private boolean isSecondTap()
  {
    final long now = SystemClock.elapsedRealtime();
    if (now - mTappedAtMs < DEAF_MS)
      return true;
    mTappedAtMs = now;
    return false;
  }

  private void onTap()
  {
    if (isSecondTap())
      return;
    RadarHere.tap(mContext, System.currentTimeMillis(), mIsAnywhere, result -> {
      mToast.accept(textOf(result));
      update();
    });
    // Undo at once: the answer comes when the mark is really stored.
    update();
  }

  private void onUndo()
  {
    if (isSecondTap())
      return;
    final RadarHere.Saved saved = RadarHere.undoable(System.currentTimeMillis());
    if (saved != null)
      RadarHere.remove(mContext, saved.mark.getId(), removed -> {
        mToast.accept(removed ? R.string.hazards_radar_here_removed : R.string.hazards_radar_here_remove_failed);
        update();
      });
    update();
  }

  @StringRes
  private static int textOf(@NonNull RadarHere.Result result)
  {
    return switch (result)
    {
      case SAVED -> R.string.hazards_radar_here_saved;
      case ALREADY_MARKED -> R.string.hazards_radar_here_already;
      case NO_POSITION, NO_DIRECTION -> R.string.hazards_radar_here_no_position;
      case NOT_IN_ZONE -> R.string.hazards_radar_here_left_zone;
      case FAILED -> R.string.hazards_radar_here_failed;
    };
  }
}
