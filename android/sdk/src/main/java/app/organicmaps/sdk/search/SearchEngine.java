package app.organicmaps.sdk.search;

import android.content.Context;
import androidx.annotation.MainThread;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import app.organicmaps.sdk.Framework;
import app.organicmaps.sdk.util.Language;
import app.organicmaps.sdk.util.concurrency.UiThread;
import java.nio.charset.StandardCharsets;
import org.chromium.base.ObserverList;

public enum SearchEngine implements SearchListener, MapSearchListener,
                                    BookmarkSearchListener
{
  INSTANCE;

  // Query, which results are shown on the map.
  @Nullable
  private String mQuery;

  @Nullable
  private SearchResult[] mCachedResults = null;
  private boolean mHasFinalResults = false;
  @Nullable
  private String mCachedSearchBarQuery = null;

  @Override
  public void onResultsUpdate(@NonNull final SearchResult[] results, final long timestamp)
  {
    UiThread.run(() -> {
      mCachedResults = results;
      for (SearchListener listener : mListeners)
        listener.onResultsUpdate(results, timestamp);
    });
  }

  @Override
  public void onResultsEnd(final long timestamp)
  {
    UiThread.run(() -> {
      mHasFinalResults = mCachedResults != null;
      for (SearchListener listener : mListeners)
        listener.onResultsEnd(timestamp);
    });
  }

  @Override
  public void onPlaceMapFound(@NonNull final String countryId, final long timestamp)
  {
    UiThread.run(() -> {
      for (SearchListener listener : mListeners)
        listener.onPlaceMapFound(countryId, timestamp);
    });
  }

  @Override
  public void onPhraseRouteFound(@Nullable final PhraseRoute route, final long timestamp)
  {
    UiThread.run(() -> {
      for (SearchListener listener : mListeners)
        listener.onPhraseRouteFound(route, timestamp);
    });
  }

  @Override
  public void onMapSearchResults(@NonNull final MapSearchListener.Result[] results, final long timestamp,
                                 final boolean isLast)
  {
    UiThread.run(() -> {
      for (MapSearchListener listener : mMapListeners)
        listener.onMapSearchResults(results, timestamp, isLast);
    });
  }

  @Override
  public void onBookmarkSearchResultsUpdate(@Nullable long[] bookmarkIds, long timestamp)
  {
    for (BookmarkSearchListener listener : mBookmarkListeners)
      listener.onBookmarkSearchResultsUpdate(bookmarkIds, timestamp);
  }

  @Override
  public void onBookmarkSearchResultsEnd(@Nullable long[] bookmarkIds, long timestamp)
  {
    for (BookmarkSearchListener listener : mBookmarkListeners)
      listener.onBookmarkSearchResultsEnd(bookmarkIds, timestamp);
  }

  private final ObserverList<SearchListener> mListeners = new ObserverList<>();

  private final ObserverList<MapSearchListener> mMapListeners = new ObserverList<>();

  private final ObserverList<BookmarkSearchListener> mBookmarkListeners = new ObserverList<>();

  public void addListener(SearchListener listener)
  {
    mListeners.addObserver(listener);
  }

  public void removeListener(SearchListener listener)
  {
    mListeners.removeObserver(listener);
  }

  public void addMapListener(MapSearchListener listener)
  {
    mMapListeners.addObserver(listener);
  }

  public void removeMapListener(MapSearchListener listener)
  {
    mMapListeners.removeObserver(listener);
  }

  public void addBookmarkListener(BookmarkSearchListener listener)
  {
    mBookmarkListeners.addObserver(listener);
  }

  public void removeBookmarkListener(BookmarkSearchListener listener)
  {
    mBookmarkListeners.removeObserver(listener);
  }

  /**
   *
   * @param context
   * @param timestamp Search results are filtered according to it after multiple requests.
   * @return whether search was actually started.
   */
  @MainThread
  public boolean search(@NonNull Context context, @NonNull String query, boolean isCategory, long timestamp,
                        boolean hasLocation, double lat, double lon)
  {
    boolean started = nativeRunSearch(query.getBytes(StandardCharsets.UTF_8), isCategory,
                                      Language.getKeyboardLocale(context), timestamp, hasLocation, lat, lon);
    if (started)
    {
      mCachedSearchBarQuery = query;
      mHasFinalResults = false;
    }
    return started;
  }

  @MainThread
  public boolean searchInteractive(@NonNull String query, boolean isCategory, @NonNull String locale, long timestamp,
                                   boolean isMapAndTable, boolean hasLocation, double lat, double lon)
  {
    final boolean started = nativeRunInteractiveSearch(query.getBytes(StandardCharsets.UTF_8), isCategory, locale,
                                                       timestamp, isMapAndTable, hasLocation, lat, lon);
    // Cache the search-bar query only for map+table searches. Viewport-only searches (e.g. the
    // navigation search wheel) don't deliver list results, so caching their query would pair it
    // with the previous search's cached results when the search fragment is recreated.
    if (started && isMapAndTable)
    {
      mCachedSearchBarQuery = query;
      mHasFinalResults = false;
    }
    return started;
  }

  @MainThread
  public boolean searchInteractive(@NonNull String query, boolean isCategory, @NonNull String locale, long timestamp,
                                   boolean isMapAndTable)
  {
    return searchInteractive(query, isCategory, locale, timestamp, isMapAndTable, false, 0, 0);
  }

  @MainThread
  public boolean searchInteractive(@NonNull Context context, @NonNull String query, boolean isCategory, long timestamp,
                                   boolean isMapAndTable)
  {
    return searchInteractive(query, isCategory, Language.getKeyboardLocale(context), timestamp, isMapAndTable, false, 0,
                             0);
  }

  /**
   * Looks for the map with the city or the town named in the finished search {@code query}. Results are delivered to
   * {@link SearchListener#onPlaceMapFound} only if that search didn't find what is named.
   * The map may be already downloaded. Any new search or {@link #cancel()} drops the request.
   */
  @MainThread
  public static void findPlaceMap(@NonNull Context context, @NonNull String query, long timestamp)
  {
    nativeFindPlaceMap(query.getBytes(StandardCharsets.UTF_8), Language.getKeyboardLocale(context), timestamp);
  }

  /**
   * Looks for both ends of the route in a query like "Terrassa to Algeciras", only in the maps on the device.
   * The answer is delivered to {@link SearchListener#onPhraseRouteFound}. The next lookup or {@link #cancel()}
   * drops the request.
   * @return {@code false} if the query is not like such a phrase, then there is no answer.
   */
  @MainThread
  public static boolean findPhraseRoute(@NonNull Context context, @NonNull String query, long timestamp)
  {
    return nativeFindPhraseRoute(query.getBytes(StandardCharsets.UTF_8), Language.getKeyboardLocale(context),
                                 timestamp);
  }

  @MainThread
  public static void searchMaps(@NonNull Context context, @NonNull String query, long timestamp)
  {
    nativeRunSearchMaps(query.getBytes(StandardCharsets.UTF_8), Language.getKeyboardLocale(context), timestamp);
  }

  @MainThread
  public boolean searchInBookmarks(@NonNull String query, long categoryId, long timestamp)
  {
    return nativeRunSearchInBookmarks(query.getBytes(StandardCharsets.UTF_8), categoryId, timestamp);
  }

  public void setQuery(@Nullable String query)
  {
    mQuery = query;
  }

  @Nullable
  public String getQuery()
  {
    return mQuery;
  }

  @MainThread
  public void cancel()
  {
    cancelApiCall();
    cancelAllSearches();
  }

  @MainThread
  private static void cancelApiCall()
  {
    Framework.nativeClearApiPoints();
  }

  @MainThread
  public void cancelInteractiveSearch()
  {
    mQuery = "";
    mCachedResults = null;
    mHasFinalResults = false;
    mCachedSearchBarQuery = null;
    nativeCancelInteractiveSearch();
  }

  @MainThread
  private void cancelAllSearches()
  {
    mQuery = "";
    mCachedResults = null;
    mHasFinalResults = false;
    mCachedSearchBarQuery = null;
    nativeCancelAllSearches();
  }

  @MainThread
  public void showResult(int index)
  {
    mQuery = "";
    nativeShowResult(index);
  }

  @MainThread
  public void selectResult(int index)
  {
    // Do not clear mQuery here to preserve interactive search highlights on the map.
    nativeSelectResult(index);
  }

  /**
   * Applies the search results viewport policy to the last results, see Framework::UpdateViewport().
   */
  @MainThread
  public void updateViewportWithLastResults()
  {
    nativeUpdateViewportWithLastResults();
  }

  @Nullable
  public SearchResult[] getCachedResults()
  {
    return mCachedResults;
  }

  /**
   * @return {@code false} if the search is still running, so {@link #getCachedResults()} may be incomplete.
   */
  public boolean hasFinalResults()
  {
    return mHasFinalResults;
  }

  @Nullable
  public String getCachedSearchBarQuery()
  {
    return mCachedSearchBarQuery;
  }

  public void initialize()
  {
    nativeInit();
  }

  private native void nativeInit();

  /**
   * @param bytes utf-8 formatted bytes of query.
   */
  private static native boolean nativeRunSearch(byte[] bytes, boolean isCategory, String language, long timestamp,
                                                boolean hasLocation, double lat, double lon);

  /**
   * @param bytes utf-8 formatted query bytes
   */
  private static native boolean nativeRunInteractiveSearch(byte[] bytes, boolean isCategory, String language,
                                                           long timestamp, boolean isMapAndTable, boolean hasLocation,
                                                           double lat, double lon);

  /**
   * @param bytes utf-8 formatted query bytes
   */
  private static native void nativeRunSearchMaps(byte[] bytes, String language, long timestamp);

  /**
   * @param bytes utf-8 formatted query bytes
   */
  private static native void nativeFindPlaceMap(byte[] bytes, String language, long timestamp);

  /**
   * @param bytes utf-8 formatted query bytes
   */
  private static native boolean nativeFindPhraseRoute(byte[] bytes, String language, long timestamp);

  private static native boolean nativeRunSearchInBookmarks(byte[] bytes, long categoryId, long timestamp);

  private static native void nativeShowResult(int index);

  private static native void nativeSelectResult(int index);

  private static native void nativeUpdateViewportWithLastResults();

  private static native void nativeCancelInteractiveSearch();

  private static native void nativeCancelAllSearches();
}
