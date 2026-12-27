package app.organicmaps.search;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockStatic;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.when;

import android.app.Activity;
import android.app.Application;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.os.Looper;
import android.util.TypedValue;
import android.view.ContextThemeWrapper;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;
import androidx.lifecycle.SavedStateHandle;
import app.organicmaps.R;
import app.organicmaps.sdk.downloader.CountryItem;
import app.organicmaps.sdk.downloader.MapManager;
import app.organicmaps.sdk.routing.RoutingController;
import app.organicmaps.sdk.search.PhraseRoute;
import app.organicmaps.sdk.search.SearchEngine;
import app.organicmaps.sdk.util.StringUtils;
import java.io.File;
import java.io.FileOutputStream;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.mockito.MockedStatic;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.Shadows;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;
import org.robolectric.annotation.Implementation;
import org.robolectric.annotation.Implements;

/**
 * The rows above the search results on their real layouts. With SCAR_SHOTS_DIR set it also saves pictures.
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34, application = Application.class, shadows = PhraseRouteControllerTest.Maps.class,
        instrumentedPackages = "app.organicmaps.sdk.downloader")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
public class PhraseRouteControllerTest
{
  /** Stands for the native storage. */
  @Implements(MapManager.class)
  public static class Maps
  {
    static Set<String> sDownloaded;

    @Implementation
    protected static String nativeGetRoot()
    {
      return "Countries";
    }

    @Implementation
    protected static int nativeSubscribe(MapManager.StorageCallback callback)
    {
      return 1;
    }

    @Implementation
    protected static void nativeGetAttributes(CountryItem item)
    {
      item.present = sDownloaded.contains(item.id);
      item.status = item.present ? CountryItem.STATUS_DONE : CountryItem.STATUS_DOWNLOADABLE;
      item.name = item.id.equals(FROM_MAP) ? "Catalonia — Barcelona" : "Andalusia — Seville";
      item.directParentId = item.topmostParentId = "Spain";
      item.directParentName = item.topmostParentName = "Spain";
    }
  }

  private static final String QUERY = "Terrassa to Algeciras";
  private static final String FROM_MAP = "Spain_Catalonia_Provincia de Barcelona";
  private static final String TO_MAP = "Spain_Andalusia_Sevilla";
  private static final PhraseRoute ROUTE =
      new PhraseRoute("Terrassa", 41.56, 2.01, FROM_MAP, "Algeciras", 36.13, -5.45, TO_MAP);

  private final Set<String> mDownloaded = new HashSet<>(Set.of(FROM_MAP, TO_MAP));
  private final List<PhraseRoute> mClicked = new ArrayList<>();
  private final RoutingController mRouting = mock(RoutingController.class);
  private MockedStatic<SearchEngine> mEngine;
  private MockedStatic<RoutingController> mRoutingStatic;
  private MockedStatic<StringUtils> mStrings;

  private ViewGroup mRoot;
  private View mRouteRow;
  private View mMapRow;
  private MissingMapController mMissingMap;
  private PhraseRouteController mController;
  private long mTimestamp;
  private int mSearchesAfterDownload;

  @Before
  public void setUp()
  {
    mEngine = mockStatic(SearchEngine.class);
    mEngine.when(() -> SearchEngine.findPhraseRoute(any(), anyString(), anyLong())).thenAnswer(call -> {
      mTimestamp = call.getArgument(2);
      return call.<String>getArgument(1).contains(" to ");
    });
    Maps.sDownloaded = mDownloaded;
    mRoutingStatic = mockStatic(RoutingController.class);
    mRoutingStatic.when(RoutingController::get).thenReturn(mRouting);
    mStrings = mockStatic(StringUtils.class);
    mStrings.when(() -> StringUtils.getFileSizeString(any(), anyLong())).thenReturn("107 MB");
    create("en-w360dp-h640dp-xhdpi");
  }

  @After
  public void tearDown()
  {
    mStrings.close();
    mRoutingStatic.close();
    mEngine.close();
  }

  private void create(String qualifiers)
  {
    RuntimeEnvironment.setQualifiers(qualifiers);
    final Activity activity = Robolectric.buildActivity(Activity.class).get();
    final ContextThemeWrapper context = new ContextThemeWrapper(activity, R.style.MwmTheme_MainActivity);
    final LinearLayout root = new LinearLayout(context);
    root.setOrientation(LinearLayout.VERTICAL);
    final TypedValue background = new TypedValue();
    context.getTheme().resolveAttribute(R.attr.windowBackgroundForced, background, true);
    root.setBackgroundColor(background.resourceId == 0 ? background.data : context.getColor(background.resourceId));
    mRoot = root;
    final LayoutInflater inflater = LayoutInflater.from(context);
    mRouteRow = inflater.inflate(R.layout.search_phrase_route, root, false);
    mMapRow = inflater.inflate(R.layout.search_missing_map, root, false);
    mRouteRow.setVisibility(View.GONE);
    mMapRow.setVisibility(View.GONE);
    root.addView(mRouteRow);
    root.addView(mMapRow);
    mMissingMap = new MissingMapController(mMapRow, new SearchPageViewModel(new SavedStateHandle()),
                                           () -> ++mSearchesAfterDownload);
    mController = new PhraseRouteController(mRouteRow, mMissingMap, mClicked::add);
  }

  private void search(String query)
  {
    mMissingMap.onSearchStart();
    mController.onSearchStart();
    mController.onSearchEnd(query, false);
  }

  private String text(View row, int id)
  {
    return row.<TextView>findViewById(id).getText().toString();
  }

  private void assertRows(boolean route, boolean map)
  {
    assertEquals("The route row", route, mRouteRow.getVisibility() == View.VISIBLE);
    assertEquals("The map row", map, mMapRow.getVisibility() == View.VISIBLE);
  }

  private void verifyPlaceLookups(int count)
  {
    Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(1));
    mEngine.verify(() -> SearchEngine.findPlaceMap(any(), anyString(), anyLong()), times(count));
  }

  @Test
  public void routeIsShownAndOpenedByTapOnly()
  {
    search(QUERY);
    assertRows(false, false);
    mController.onPhraseRouteFound(ROUTE, QUERY, mTimestamp);
    assertRows(true, false);
    assertEquals("Route: Terrassa to Algeciras", text(mRouteRow, R.id.phrase_route_title));
    assertEquals("Spain", text(mRouteRow, R.id.phrase_route_details));
    assertTrue(mClicked.isEmpty());
    mRouteRow.performClick();
    assertEquals(List.of(ROUTE), mClicked);
    // The usual offer would contradict the route.
    verifyPlaceLookups(0);

    // The next search hides the row until it has its own answer.
    search(QUERY);
    assertRows(false, false);
    mController.onPhraseRouteFound(ROUTE, QUERY, mTimestamp);
    assertRows(true, false);
  }

  @Test
  public void staleAnswersAreDropped()
  {
    search(QUERY);
    final long first = mTimestamp;
    // The text is changed, but the new search is not started yet.
    mController.onPhraseRouteFound(ROUTE, QUERY + "x", first);
    assertRows(false, false);
    mController.reset();
    mController.onPhraseRouteFound(ROUTE, QUERY, first);
    assertRows(false, false);
    // A new search has cancelled the lookup.
    search(QUERY);
    search(QUERY);
    mController.onPhraseRouteFound(ROUTE, QUERY, first);
    assertRows(false, false);
    mController.onPhraseRouteFound(ROUTE, QUERY, mTimestamp);
    assertRows(true, false);
    mController.reset();
    assertRows(false, false);
  }

  @Test
  public void otherQueriesGetTheUsualOffer()
  {
    search("puerto de Algeciras");
    verifyPlaceLookups(1);
    search("Stairway to heaven");
    verifyPlaceLookups(1);
    mController.onPhraseRouteFound(null, "Stairway to heaven", mTimestamp);
    verifyPlaceLookups(2);
    assertRows(false, false);
  }

  @Test
  public void missingMapsAreOfferedOneByOneInsteadOfRoute()
  {
    mDownloaded.clear();
    search(QUERY);
    mController.onPhraseRouteFound(ROUTE, QUERY, mTimestamp);
    assertRows(false, true);
    assertEquals("Catalonia — Barcelona", text(mMapRow, R.id.missing_map_name));
    assertEquals("Map needed for Terrassa to Algeciras. Downloading it needs internet.",
                 text(mMapRow, R.id.missing_map_status));
    assertEquals(View.VISIBLE, mMapRow.<Button>findViewById(R.id.missing_map_download).getVisibility());

    downloaded(FROM_MAP);
    assertEquals(1, mSearchesAfterDownload);
    search(QUERY);
    mController.onPhraseRouteFound(ROUTE, QUERY, mTimestamp);
    assertRows(false, true);
    assertEquals("Andalusia — Seville", text(mMapRow, R.id.missing_map_name));

    downloaded(TO_MAP);
    search(QUERY);
    mController.onPhraseRouteFound(ROUTE, QUERY, mTimestamp);
    assertRows(true, false);
  }

  @Test
  public void villageIsFoundAfterItsMapIsDownloaded()
  {
    search(QUERY);
    mController.onPhraseRouteFound(null, QUERY, mTimestamp);
    assertRows(false, false);
    // The same query is searched again, now the village is on the map.
    search(QUERY);
    mController.onPhraseRouteFound(ROUTE, QUERY, mTimestamp);
    assertRows(true, false);
  }

  private void downloaded(String countryId)
  {
    mDownloaded.add(countryId);
    mMissingMap.onStatusChanged(
        List.of(new MapManager.StorageCallbackData(countryId, CountryItem.STATUS_DONE, CountryItem.ERROR_NONE, true)));
  }

  @Test
  public void usedPlanIsNotReplaced()
  {
    when(mRouting.isNavigating()).thenReturn(true);
    search(QUERY);
    assertRows(false, false);
    mEngine.verify(() -> SearchEngine.findPhraseRoute(any(), anyString(), anyLong()), never());

    when(mRouting.isNavigating()).thenReturn(false);
    search(QUERY);
    mController.onPhraseRouteFound(ROUTE, QUERY, mTimestamp);
    assertRows(true, false);
    when(mRouting.isWaitingPoiPick()).thenReturn(true);
    mRouteRow.performClick();
    assertTrue(mClicked.isEmpty());
  }

  @Test
  public void rowsFitScreens() throws Exception
  {
    for (String qualifiers : new String[] {"en-w360dp-h640dp-xhdpi", "en-w360dp-h640dp-night-xhdpi",
                                           "es-w640dp-h360dp-land-xhdpi", "es-w320dp-h480dp-night-xhdpi"})
    {
      for (boolean isDownloaded : new boolean[] {true, false})
      {
        mDownloaded.clear();
        if (isDownloaded)
          mDownloaded.addAll(Set.of(FROM_MAP, TO_MAP));
        create(qualifiers);
        search(QUERY);
        mController.onPhraseRouteFound(ROUTE, QUERY, mTimestamp);
        assertRows(isDownloaded, !isDownloaded);
        layoutAndSave(qualifiers + (isDownloaded ? "-route" : "-map"));

        final View row = isDownloaded ? mRouteRow : mMapRow;
        final TextView title = row.findViewById(isDownloaded ? R.id.phrase_route_title : R.id.missing_map_status);
        assertTrue(qualifiers, title.getHeight() >= title.getLayout().getHeight());
        assertTrue(qualifiers, row.getHeight() >= title.getHeight());
        assertFalse(qualifiers, title.getCurrentTextColor()
                                    == ((android.graphics.drawable.ColorDrawable) mRoot.getBackground()).getColor());
      }
    }
  }

  private void layoutAndSave(String name) throws Exception
  {
    final int width = mRoot.getResources().getDisplayMetrics().widthPixels;
    mRoot.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                  View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
    mRoot.layout(0, 0, width, mRoot.getMeasuredHeight());
    final String dir = System.getenv("SCAR_SHOTS_DIR");
    if (dir == null)
      return;
    final Bitmap bitmap = Bitmap.createBitmap(width, mRoot.getHeight(), Bitmap.Config.ARGB_8888);
    mRoot.draw(new Canvas(bitmap));
    try (FileOutputStream out = new FileOutputStream(new File(dir, name + ".png")))
    {
      bitmap.compress(Bitmap.CompressFormat.PNG, 100, out);
    }
  }
}
