package app.organicmaps.sdk.routing;

import androidx.annotation.NonNull;
import app.organicmaps.sdk.settings.RoadType;
import java.util.HashSet;
import java.util.Set;

public final class RoutingOptions
{
  public static void addOption(@NonNull RoadType roadType)
  {
    nativeAddOption(roadType.ordinal());
  }

  public static void removeOption(@NonNull RoadType roadType)
  {
    nativeRemoveOption(roadType.ordinal());
  }

  public static boolean hasOption(@NonNull RoadType roadType)
  {
    return nativeHasOption(roadType.ordinal());
  }

  public static boolean hasAnyOptions()
  {
    for (RoadType each : RoadType.values())
    {
      if (hasOption(each))
        return true;
    }
    return false;
  }

  public static boolean isRouteOptimizationEnabled()
  {
    return nativeIsRouteOptimizationEnabled();
  }

  public static void setRouteOptimizationEnabled(boolean enabled)
  {
    nativeSetRouteOptimizationEnabled(enabled);
  }

  /**
   * The truck car routes must be passable for: centimetres and units of 10 kg, 0 = not entered.
   * Call only after the core is initialized.
   * @return whether it was another one before.
   */
  public static boolean setTruck(int height, int weight, int length, int width, int axle)
  {
    return nativeSetTruck(height, weight, length, width, axle);
  }

  /** No truck: routes don't care about truck limits. See {@link #setTruck}. */
  public static boolean clearTruck()
  {
    return nativeClearTruck();
  }

  @NonNull
  public static Set<RoadType> getActiveRoadTypes()
  {
    Set<RoadType> roadTypes = new HashSet<>();
    for (RoadType each : RoadType.values())
    {
      if (hasOption(each))
        roadTypes.add(each);
    }
    return roadTypes;
  }

  private RoutingOptions() throws IllegalAccessException
  {
    throw new IllegalAccessException("RoutingOptions is a utility class and should not be instantiated");
  }
  private static native void nativeAddOption(int option);

  private static native void nativeRemoveOption(int option);

  private static native boolean nativeHasOption(int option);

  private static native boolean nativeIsRouteOptimizationEnabled();

  private static native void nativeSetRouteOptimizationEnabled(boolean enabled);

  private static native boolean nativeSetTruck(int height, int weight, int length, int width, int axle);

  private static native boolean nativeClearTruck();
}
