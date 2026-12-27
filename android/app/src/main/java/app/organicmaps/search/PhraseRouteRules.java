package app.organicmaps.search;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import app.organicmaps.sdk.downloader.CountryItem;

/**
 * Decides what the search shows for a query like "Terrassa to Algeciras".
 */
final class PhraseRouteRules
{
  private PhraseRouteRules() {}

  /**
   * A new plan would replace the followed route, or the one that waits for a point from the search.
   */
  static boolean canPlan(boolean isNavigating, boolean isWaitingPoiPick)
  {
    return !isNavigating && !isWaitingPoiPick;
  }

  /**
   * The route can't be built without the maps of both ends. They are offered one by one.
   * @return {@code null} if both maps are on the device.
   */
  @Nullable
  static CountryItem getMissingMap(@NonNull CountryItem from, @NonNull CountryItem to)
  {
    // An outdated map is present too, also while it is being updated.
    if (!from.present)
      return from;
    return to.present ? null : to;
  }

  /**
   * Tells apart places with the same name: "Ohio, United States of America".
   */
  @NonNull
  static String getRegion(@NonNull CountryItem country, boolean isTopLevel)
  {
    if (isTopLevel)
      return country.name;
    if (country.topmostParentId.equals(country.directParentId))
      return country.topmostParentName;
    return country.directParentName + ", " + country.topmostParentName;
  }
}
