package app.organicmaps.sdk.routing;

import androidx.annotation.Keep;

/** Called when the engine finds one more route variant after the main route is shown. */
public interface ExtraRouteListener
{
  // Called from JNI.
  @Keep
  @SuppressWarnings("unused")
  void onExtraRouteAdded();
}
