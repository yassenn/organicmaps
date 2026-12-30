package app.organicmaps.sdk;

/**
 * The 3D terrain: the tilted map follows the heights of the ground, with the relief shaded, and tunnels and bridges
 * keep their own heights. Needs the file of ground heights that comes with the app. Also the third-person view, a
 * closer camera behind the position while driving.
 */
public final class Terrain3d
{
  /** The heights the user can choose: how many times higher than usual the ground is drawn. */
  private static final double[] HEIGHTS = {0.6, 1.0, 1.6, 2.5};
  public static final int DEFAULT_HEIGHT_LEVEL = 1;
  /** The heights of the 3D buildings the user can choose: how many times higher than they are. */
  private static final double[] BUILDINGS_HEIGHTS = {1.0, 1.5, 2.0, 3.0};
  public static final int DEFAULT_BUILDINGS_HEIGHT_LEVEL = 0;

  /** Whether the ground is drawn with its heights. On by default. */
  public static boolean isEnabled()
  {
    return nativeIsEnabled();
  }

  /** Saves the choice and applies it to the map at once. */
  public static void setEnabled(boolean enabled)
  {
    nativeSet(enabled, nativeGetExaggeration());
  }

  /** The index of the chosen height, from the lowest. */
  public static int getHeightLevel()
  {
    return levelOf(nativeGetExaggeration());
  }

  /** Saves the height and applies it to the map at once. A level out of range is taken as the nearest one. */
  public static void setHeightLevel(int level)
  {
    nativeSet(nativeIsEnabled(), HEIGHTS[Math.max(0, Math.min(level, HEIGHTS.length - 1))]);
  }

  /** The level whose height is the nearest to the given one. */
  static int levelOf(double exaggeration)
  {
    return nearest(HEIGHTS, exaggeration);
  }

  /** The index of the chosen height of the 3D buildings, from the real one. */
  public static int getBuildingsHeightLevel()
  {
    return buildingsLevelOf(nativeGetBuildingsHeightScale());
  }

  /** Saves the height of the 3D buildings and applies it to the map at once. */
  public static void setBuildingsHeightLevel(int level)
  {
    nativeSetBuildingsHeightScale(BUILDINGS_HEIGHTS[Math.max(0, Math.min(level, BUILDINGS_HEIGHTS.length - 1))]);
  }

  /** The level of the buildings whose height is the nearest to the given one. */
  static int buildingsLevelOf(double scale)
  {
    return nearest(BUILDINGS_HEIGHTS, scale);
  }

  private static int nearest(double[] values, double value)
  {
    int best = 0;
    for (int i = 1; i < values.length; ++i)
      if (Math.abs(values[i] - value) < Math.abs(values[best] - value))
        best = i;
    return best;
  }

  /** Whether the camera follows closer behind the position while driving. Off by default. */
  public static boolean isThirdPersonView()
  {
    return nativeIsThirdPersonView();
  }

  /** Saves the choice and applies it to the map at once. */
  public static void setThirdPersonView(boolean enabled)
  {
    nativeSetThirdPersonView(enabled);
  }

  private static native boolean nativeIsEnabled();

  private static native double nativeGetExaggeration();

  private static native void nativeSet(boolean enabled, double exaggeration);

  private static native double nativeGetBuildingsHeightScale();

  private static native void nativeSetBuildingsHeightScale(double scale);

  private static native boolean nativeIsThirdPersonView();

  private static native void nativeSetThirdPersonView(boolean enabled);

  private Terrain3d() {}
}
