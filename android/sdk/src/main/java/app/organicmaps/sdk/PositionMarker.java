package app.organicmaps.sdk;

import androidx.annotation.ColorInt;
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

  /** In percent, see libs/map/position_marker.hpp. */
  public static final int DEFAULT_CAR_SIZE = 100;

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

  public static boolean isHaloEnabled()
  {
    return nativeIsHaloEnabled();
  }

  /** A soft glow around the car. Its color is remembered while it is off. */
  public static void enableHalo(boolean enable)
  {
    nativeEnableHalo(enable);
  }

  @ColorInt
  public static int getHaloColor()
  {
    return 0xFF000000 | nativeGetHaloColor();
  }

  /** The alpha of the color is ignored. */
  public static void setHaloColor(@ColorInt int color)
  {
    nativeSetHaloColor(color & 0xFFFFFF);
  }

  /** Of the car and its halo, in percent. The arrow keeps its size. */
  public static int getCarSize()
  {
    return nativeGetCarSize();
  }

  /** From 50 to 250, other sizes become the nearest of them. */
  public static void setCarSize(int percent)
  {
    nativeSetCarSize(percent);
  }

  /** Whether the car is seen as far off its top as the map is tilted, else more from above. On by default. */
  public static boolean isTiltFollowed()
  {
    return nativeIsTiltFollowed();
  }

  public static void followTilt(boolean follow)
  {
    nativeFollowTilt(follow);
  }

  /** Whether the car is seen from even lower. Remembered, but not used, while the tilt is not followed. */
  public static boolean isLowViewEnabled()
  {
    return nativeIsLowViewEnabled();
  }

  public static void enableLowView(boolean enable)
  {
    nativeEnableLowView(enable);
  }

  private static native boolean nativeIsTiltFollowed();

  private static native void nativeFollowTilt(boolean follow);

  private static native boolean nativeIsLowViewEnabled();

  private static native void nativeEnableLowView(boolean enable);

  private static native boolean nativeIsHaloEnabled();

  private static native void nativeEnableHalo(boolean enable);

  private static native int nativeGetHaloColor();

  private static native void nativeSetHaloColor(int rgb);

  private static native int nativeGetCarSize();

  private static native void nativeSetCarSize(int percent);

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
