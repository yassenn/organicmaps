package app.organicmaps.sdk;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Fans the engine's single viewport-change callback out to every registered listener, so map
 * layers (hazards, nearby places) no longer replace each other's hook. It owns the native slot:
 * set while at least one listener is registered, cleared when the last one leaves.
 */
public final class ViewportListeners implements Framework.ViewportChangedListener
{
  /** Sets (or clears, with null) the engine's single listener slot. */
  interface NativeSlot
  {
    void set(@Nullable Framework.ViewportChangedListener listener);
  }

  private final NativeSlot mSlot;
  private final CopyOnWriteArrayList<Framework.ViewportChangedListener> mListeners = new CopyOnWriteArrayList<>();

  ViewportListeners(@NonNull NativeSlot slot)
  {
    mSlot = slot;
  }

  public void add(@NonNull Framework.ViewportChangedListener listener)
  {
    if (mListeners.addIfAbsent(listener) && mListeners.size() == 1)
      mSlot.set(this);
  }

  public void remove(@NonNull Framework.ViewportChangedListener listener)
  {
    if (mListeners.remove(listener) && mListeners.isEmpty())
      mSlot.set(null);
  }

  @Override
  public void onViewportChanged()
  {
    for (Framework.ViewportChangedListener listener : mListeners)
      listener.onViewportChanged();
  }
}
