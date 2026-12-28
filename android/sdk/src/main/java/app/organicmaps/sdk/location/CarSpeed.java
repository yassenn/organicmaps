package app.organicmaps.sdk.location;

import androidx.annotation.MainThread;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

/**
 * The speed of the wheels, when a connected car shares it. Written by the car session and read by {@link
 * LocationHelper} while there is no GPS.
 */
@MainThread
public final class CarSpeed
{
  public static final float UNKNOWN = -1f;

  public interface Listener
  {
    /** @param speedMps in meters per second, or {@link #UNKNOWN}. */
    void onCarSpeed(float speedMps);
  }

  @Nullable
  private static Listener sListener;

  private CarSpeed() {}

  static void setListener(@NonNull Listener listener)
  {
    sListener = listener;
  }

  /** @param speedMps in meters per second, negative when driving backwards, or null when the car does not tell it. */
  public static void set(@Nullable Float speedMps)
  {
    if (sListener != null)
      sListener.onCarSpeed(speedMps == null || speedMps.isNaN() || speedMps.isInfinite() ? UNKNOWN
                                                                                         : Math.abs(speedMps));
  }
}
