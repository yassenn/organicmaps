package app.organicmaps.sdk.routing;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import app.organicmaps.sdk.Router;

/** Why navigation can't be started from the route plan. */
public enum StartBlocker
{
  /** The ruler measures straight lines: there is no route to follow, with or without stops. */
  RULER,
  TRANSIT,
  MISSING_END,
  BUILDING,
  SAME_PLACE,
  SAME_NEIGHBOURS,
  BUILD_ERROR,
  NOT_BUILT;

  /** @return null when nothing is in the way. */
  @Nullable
  static StartBlocker find(@NonNull Router router, boolean hasBothEnds, @NonNull RoutingController.BuildState state,
                           boolean isPlanRefused, boolean hasStops)
  {
    // These two can never be started, so nothing else is worth fixing first.
    if (router == Router.Ruler)
      return RULER;
    if (router == Router.Transit)
      return TRANSIT;
    if (!hasBothEnds)
      return MISSING_END;
    return switch (state)
    {
      case BUILT -> null;
      case BUILDING -> BUILDING;
      case ERROR -> BUILD_ERROR;
      case NONE -> isPlanRefused ? (hasStops ? SAME_NEIGHBOURS : SAME_PLACE) : NOT_BUILT;
    };
  }
}
