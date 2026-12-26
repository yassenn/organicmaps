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

  /** The car to draw: the connected one if it is used and known, else the picked one, else the first. */
  @NonNull
  public static String getCarId()
  {
    return nativeGetCarId();
  }

  /** Whether the connected car is drawn when it is known. On until the user picks a car or turns it off. */
  public static boolean isConnectedCarUsed()
  {
    return nativeIsConnectedCarUsed();
  }

  /** Keeps the user's pick, it is drawn when the connected car is not known. */
  public static void useConnectedCar(boolean use)
  {
    nativeUseConnectedCar(use);
  }

  /** The user's pick, it wins over the connected car from now on. */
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

  private static native boolean nativeIsConnectedCarUsed();

  private static native void nativeUseConnectedCar(boolean use);

  private static native void nativePickCar(@NonNull String id);

  private static native void nativeSetConnectedCar(@NonNull String id);

  private PositionMarker() {}
}
