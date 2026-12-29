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
    int best = 0;
    for (int i = 1; i < HEIGHTS.length; ++i)
      if (Math.abs(HEIGHTS[i] - exaggeration) < Math.abs(HEIGHTS[best] - exaggeration))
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

  private static native boolean nativeIsThirdPersonView();

  private static native void nativeSetThirdPersonView(boolean enabled);

  private Terrain3d() {}
}
