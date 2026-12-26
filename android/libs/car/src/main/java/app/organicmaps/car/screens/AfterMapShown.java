package app.organicmaps.car.screens;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import java.util.concurrent.Executor;

/**
 * Holds what was chosen in the menu until the car host has been given the map again.
 * <p>
 * Hosts allow five steps in a row and count every new screen they are shown, also when the app replaces one screen by
 * another in one go. Only a navigation template, such as the map, starts again at step one. Opening a menu entry
 * straight from the menu would so cost one step, and "download the missing maps" for a fuel station would be the
 * sixth. Used on the main thread only.
 */
final class AfterMapShown
{
  @Nullable
  private Runnable mAction;

  void set(@NonNull Runnable action)
  {
    mAction = action;
  }

  /** Forgets the choice, for when something else is opened first. */
  void clear()
  {
    mAction = null;
  }

  /**
   * Call while building the map template. The action runs once, through the executor, which must run it later and not
   * at once: the host gets the template only after the current call returns.
   */
  void onMapTemplate(@NonNull Executor later)
  {
    if (mAction == null)
      return;
    final Runnable action = mAction;
    mAction = null;
    later.execute(action);
  }
}
