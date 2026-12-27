package app.organicmaps.search;

import android.content.Context;
import android.view.View;
import android.widget.TextView;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import app.organicmaps.R;
import app.organicmaps.sdk.downloader.CountryItem;
import app.organicmaps.sdk.routing.RoutingController;
import app.organicmaps.sdk.search.PhraseRoute;
import app.organicmaps.sdk.search.SearchEngine;
import app.organicmaps.util.UiUtils;

/**
 * The row above the search results that suggests the route for a query like "Terrassa to Algeciras".
 * If the map of one of the ends is not downloaded, then the row of {@link MissingMapController} is shown instead.
 */
class PhraseRouteController
{
  interface Listener
  {
    void onPhraseRouteClicked(@NonNull PhraseRoute route);
  }

  @NonNull
  private final View mFrame;
  @NonNull
  private final TextView mTitle;
  @NonNull
  private final TextView mDetails;
  @NonNull
  private final MissingMapController mMissingMap;
  @NonNull
  private final Listener mListener;

  // The query which is looked up, or which has the answer.
  @Nullable
  private String mQuery;
  private boolean mIsLookingUp;
  private long mTimestamp;
  @Nullable
  private PhraseRoute mRoute;

  PhraseRouteController(@NonNull View frame, @NonNull MissingMapController missingMap, @NonNull Listener listener)
  {
    mFrame = frame;
    mTitle = frame.findViewById(R.id.phrase_route_title);
    mDetails = frame.findViewById(R.id.phrase_route_details);
    mMissingMap = missingMap;
    mListener = listener;
    mFrame.setOnClickListener(v -> {
      if (mRoute != null && canPlan())
        mListener.onPhraseRouteClicked(mRoute);
    });
  }

  /** Hides the row and forgets the answer. The offer of the missing map is reset on its own. */
  void reset()
  {
    mQuery = null;
    mIsLookingUp = false;
    mRoute = null;
    UiUtils.hide(mFrame);
  }

  /** A new search cancels the lookup in the engine, but the answer is kept until the query is changed. */
  void onSearchStart()
  {
    if (mIsLookingUp)
      reset();
  }

  void onSearchEnd(@NonNull String query, boolean isCategory)
  {
    if (!canPlan() || !MissingMapRules.canLookUp(query, isCategory))
    {
      reset();
      mMissingMap.onSearchEnd(query, isCategory);
      return;
    }

    // The same query is searched again, e.g. when one of the maps is downloaded.
    if (!query.equals(mQuery))
    {
      reset();
      mQuery = query;
      mTimestamp = System.nanoTime();
      mIsLookingUp = SearchEngine.findPhraseRoute(mFrame.getContext(), query, mTimestamp);
    }

    if (!mIsLookingUp)
      showAnswer();
  }

  void onPhraseRouteFound(@Nullable PhraseRoute route, @NonNull String currentQuery, long timestamp)
  {
    if (!mIsLookingUp || !MissingMapRules.isActual(mQuery, mTimestamp, currentQuery, timestamp))
      return;

    mIsLookingUp = false;
    mRoute = route;
    showAnswer();
  }

  private static boolean canPlan()
  {
    final RoutingController controller = RoutingController.get();
    return PhraseRouteRules.canPlan(controller.isNavigating(), controller.isWaitingPoiPick());
  }

  private void showAnswer()
  {
    if (mRoute == null)
    {
      // Not a route: the query may name a place in a missing map, as usual.
      mMissingMap.onSearchEnd(mQuery, false);
      return;
    }

    final Context context = mFrame.getContext();
    final CountryItem from = CountryItem.fill(mRoute.from.countryId);
    final CountryItem to = CountryItem.fill(mRoute.to.countryId);
    final CountryItem missing = PhraseRouteRules.getMissingMap(from, to);
    if (missing != null)
    {
      UiUtils.hide(mFrame);
      mMissingMap.offerForRoute(
          mQuery, missing, context.getString(R.string.scar_phrase_route_missing_map, mRoute.from.name, mRoute.to.name));
      return;
    }

    mMissingMap.reset();
    final String fromRegion = getRegion(from);
    final String toRegion = getRegion(to);
    mTitle.setText(context.getString(R.string.scar_phrase_route, mRoute.from.name, mRoute.to.name));
    mDetails.setText(fromRegion.equals(toRegion)
                         ? fromRegion
                         : context.getString(R.string.scar_phrase_route_regions, fromRegion, toRegion));
    UiUtils.show(mFrame);
  }

  @NonNull
  private static String getRegion(@NonNull CountryItem country)
  {
    return PhraseRouteRules.getRegion(country, CountryItem.isRoot(country.topmostParentId));
  }
}
