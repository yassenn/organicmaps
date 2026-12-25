package app.organicmaps.sdk;

/**
 * Opt-in "3D night driving look". The map engine decides when to draw it: whenever the look is enabled and the map is
 * in a dark style, on the phone and on Android Auto alike. {@link MapStyle} keeps reporting the plain dark style.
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

  /** Whether the look is on the map now, i.e. it is enabled and the map is in night mode. */
  public static boolean isShowing()
  {
    return nativeIsShowing();
  }

  private static native boolean nativeIsEnabled();

  private static native void nativeSetEnabled(boolean enabled);

  private static native boolean nativeIsShowing();

  private Night3dLook() {}
}
