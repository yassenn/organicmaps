package app.organicmaps.sdk;

import android.content.Context;
import android.os.Build;
import android.os.PowerManager;
import androidx.annotation.NonNull;
import androidx.annotation.RequiresApi;
import androidx.core.content.ContextCompat;
import app.organicmaps.sdk.util.log.Logger;

/**
 * How much of the 3D map is drawn: chosen by the user, or automatically from how smooth the map is, how hot the phone
 * is and how much memory it has.
 */
public final class Detail3d
{
  private static final String TAG = Detail3d.class.getSimpleName();

  /** The choices, synchronized with df::DetailLevel. */
  public static final int AUTOMATIC = -1;
  public static final int OFF = 0;
  public static final int LOW = 1;
  public static final int MEDIUM = 2;
  public static final int HIGH = 3;

  /** Synchronized with df::Heat. */
  static final int HEAT_NORMAL = 0;
  static final int HEAT_MODERATE = 1;
  static final int HEAT_SEVERE = 2;
  static final int HEAT_CRITICAL = 3;

  /** What the user chose. Automatic by default. */
  public static int getChoice()
  {
    return nativeGetChoice();
  }

  /** Saves the choice and applies it to the map at once. */
  public static void setChoice(int choice)
  {
    nativeSetChoice(choice);
  }

  /** The level that is drawn now, never {@link #AUTOMATIC}. */
  public static int getLevel()
  {
    return nativeGetLevel();
  }

  /** To be called when the system is about to kill apps for memory while the map is on the screen. */
  public static void onMemoryCritical()
  {
    nativeOnMemoryCritical();
  }

  /** Follows the heat of the phone, from Android 10 on, for as long as the process lives. */
  static void followHeat(@NonNull Context context)
  {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q)
      Api29.followHeat(context);
  }

  @RequiresApi(Build.VERSION_CODES.Q)
  private static final class Api29
  {
    static void followHeat(@NonNull Context context)
    {
      final PowerManager manager = context.getSystemService(PowerManager.class);
      if (manager == null)
        return;
      try
      {
        // The status of now comes at once.
        manager.addThermalStatusListener(ContextCompat.getMainExecutor(context),
                                         status -> nativeSetHeat(heatOf(status)));
      }
      catch (RuntimeException e)
      {
        // Phones without the thermal service of the system: the frame rate alone tells then.
        Logger.w(TAG, "The heat of the phone is not known", e);
      }
    }
  }

  /** The heat by the thermal status of {@link PowerManager}. */
  static int heatOf(int thermalStatus)
  {
    if (thermalStatus < PowerManager.THERMAL_STATUS_MODERATE)
      return HEAT_NORMAL;
    if (thermalStatus == PowerManager.THERMAL_STATUS_MODERATE)
      return HEAT_MODERATE;
    if (thermalStatus == PowerManager.THERMAL_STATUS_SEVERE)
      return HEAT_SEVERE;
    return HEAT_CRITICAL;
  }

  private static native int nativeGetChoice();

  private static native void nativeSetChoice(int choice);

  private static native int nativeGetLevel();

  private static native void nativeSetHeat(int heat);

  private static native void nativeOnMemoryCritical();

  private Detail3d() {}
}
