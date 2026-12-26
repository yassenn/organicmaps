package app.organicmaps.sdk;

/**
 * Opt-in "3D driving look": 3D buildings and a tilted map while navigating, on the normal map by day and on a navy one
 * by night, on the phone and on Android Auto alike. {@link MapStyle} keeps reporting the plain light or dark style.
 */
public final class Night3dLook
{
  /** Whether the user turned the look on. Off by default. */
  public static boolean isEnabled()
  {
    return nativeIsEnabled();
  }

  /** Saves the choice and applies it to the map at once. */
  public static void setEnabled(boolean enabled)
  {
    nativeSetEnabled(enabled);
  }

  /** Whether the navy theme is on the map now, i.e. the look is enabled and the map is in night mode. */
  public static boolean isNightShowing()
  {
    return nativeIsNightShowing();
  }

  private static native boolean nativeIsEnabled();

  private static native void nativeSetEnabled(boolean enabled);

  private static native boolean nativeIsNightShowing();

  private Night3dLook() {}
}
