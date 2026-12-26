package app.organicmaps.sdk;

import androidx.annotation.NonNull;

/**
 * What marks the driver's position on the map, in day and night mode, on the phone and on Android Auto: the flat arrow
 * (default) or a car. Every change is saved and shown on the map at once. Main thread, after the core is initialized.
 */
public final class PositionMarker
{
  /** Cars that can be drawn, see libs/map/position_marker.cpp. */
  public static final String CAR_PEUGEOT_208 = "car-peugeot-208-ii";
  public static final String CAR_RENAULT_MEGANE = "car-renault-megane-iv";
  public static final String CAR_FORD_KUGA = "car-ford-kuga-iii";

  public static boolean isCar()
  {
    return nativeIsCar();
  }

  public static void setCar(boolean isCar)
  {
    nativeSetCar(isCar);
  }

  /** The car to draw: the one picked by the user, else the connected one, else the first of the picker. */
  @NonNull
  public static String getCarId()
  {
    return nativeGetCarId();
  }

  /** Whether the user picked a car, which then wins over the connected one. */
  public static boolean isCarPicked()
  {
    return nativeIsCarPicked();
  }

  /** @param id empty to follow the connected car again. */
  public static void pickCar(@NonNull String id)
  {
    nativePickCar(id);
  }

  /** @param id the car Android Auto is connected to, empty if it is none of ours. */
  public static void setConnectedCar(@NonNull String id)
  {
    nativeSetConnectedCar(id);
  }

  private static native boolean nativeIsCar();

  private static native void nativeSetCar(boolean isCar);

  @NonNull
  private static native String nativeGetCarId();

  private static native boolean nativeIsCarPicked();

  private static native void nativePickCar(@NonNull String id);

  private static native void nativeSetConnectedCar(@NonNull String id);

  private PositionMarker() {}
}
