package app.organicmaps.sdk.routing;

import androidx.annotation.Keep;

/** Called when the heights along the current car route are read, some time after the route is shown. */
public interface RouteHeightsListener
{
  // Called from JNI.
  @Keep
  @SuppressWarnings("unused")
  void onRouteHeightsReady();
}
