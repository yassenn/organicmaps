package app.organicmaps.sdk.search;

import androidx.annotation.Keep;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

/**
 * Native search will return results via this interface.
 */
public interface SearchListener
{
  /**
   * @param results   Search results.
   * @param timestamp Timestamp of search request.
   */
  // Called by JNI.
  @Keep
  @SuppressWarnings("unused")
  default void onResultsUpdate(@NonNull SearchResult[] results, long timestamp)
  {}

  /**
   * @param timestamp Timestamp of search request.
   */
  // Called by JNI.
  @Keep
  @SuppressWarnings("unused")
  default void onResultsEnd(long timestamp)
  {}

  /**
   * @param countryId Map with the place named in the query, see {@link SearchEngine#findPlaceMap}.
   * @param timestamp Timestamp of the {@link SearchEngine#findPlaceMap} request.
   */
  // Called by JNI.
  @Keep
  @SuppressWarnings("unused")
  default void onPlaceMapFound(@NonNull String countryId, long timestamp)
  {}

  /**
   * @param route     Both ends of the route named in the query, or {@code null} if they are not found.
   * @param timestamp Timestamp of the {@link SearchEngine#findPhraseRoute} request.
   */
  // Called by JNI.
  @Keep
  @SuppressWarnings("unused")
  default void onPhraseRouteFound(@Nullable PhraseRoute route, long timestamp)
  {}
}
