package app.organicmaps;

import static android.Manifest.permission.ACCESS_COARSE_LOCATION;
import static android.Manifest.permission.ACCESS_FINE_LOCATION;
import static android.Manifest.permission.POST_NOTIFICATIONS;
import static android.content.pm.PackageManager.PERMISSION_GRANTED;
import static app.organicmaps.sdk.location.LocationState.FOLLOW;
import static app.organicmaps.sdk.location.LocationState.FOLLOW_AND_ROTATE;
import static app.organicmaps.sdk.location.LocationState.LOCATION_TAG;
import static app.organicmaps.sdk.util.PowerManagment.POWER_MANAGEMENT_TAG;
import static app.organicmaps.sdk.util.Utils.dimen;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.app.Dialog;
import android.app.PendingIntent;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.res.Configuration;
import android.graphics.Color;
import android.location.Location;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.SystemClock;
import android.text.TextUtils;
import android.text.method.LinkMovementMethod;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.Window;
import android.widget.TextView;
import android.widget.Toast;
import androidx.activity.SystemBarStyle;
import androidx.activity.result.ActivityResult;
import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.IntentSenderRequest;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.annotation.CallSuper;
import androidx.annotation.ColorRes;
import androidx.annotation.DrawableRes;
import androidx.annotation.Keep;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.StringRes;
import androidx.annotation.UiThread;
import androidx.annotation.VisibleForTesting;
import androidx.appcompat.widget.Toolbar;
import androidx.core.app.ActivityCompat;
import androidx.core.graphics.Insets;
import androidx.core.os.BundleCompat;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.core.view.WindowInsetsControllerCompat;
import androidx.fragment.app.Fragment;
import androidx.fragment.app.FragmentManager;
import androidx.fragment.app.FragmentTransaction;
import androidx.lifecycle.ViewModelProvider;
import app.organicmaps.api.Const;
import app.organicmaps.base.BaseMwmFragmentActivity;
import app.organicmaps.bookmarks.BookmarkCategoriesActivity;
import app.organicmaps.downloader.DownloaderActivity;
import app.organicmaps.downloader.OnmapDownloader;
import app.organicmaps.editor.EditorActivity;
import app.organicmaps.editor.FeatureCategoryActivity;
import app.organicmaps.editor.OsmLoginActivity;
import app.organicmaps.journey.DriveCards;
import app.organicmaps.journey.DriveTools;
import app.organicmaps.journey.PreviewControl;
import app.organicmaps.journey.StopAdder;
import app.organicmaps.hazards.HazardIcons;
import app.organicmaps.help.HelpActivity;
import app.organicmaps.intent.Factory;
import app.organicmaps.intent.IntentProcessor;
import app.organicmaps.location.TrackRecordingService;
import app.organicmaps.maplayer.MapButtonsController;
import app.organicmaps.maplayer.MapButtonsViewModel;
import app.organicmaps.maplayer.RadarHereButton;
import app.organicmaps.maplayer.ToggleMapLayerFragment;
import app.organicmaps.routing.NavigationController;
import app.organicmaps.routing.NavigationService;
import app.organicmaps.routing.RoutePointLabels;
import app.organicmaps.routing.RoutingErrorDialogFragment;
import app.organicmaps.routing.RoutingPlanController;
import app.organicmaps.routing.RoutingPlanFragment;
import app.organicmaps.routing.RoutingPlanViewModel;
import app.organicmaps.sdk.ChoosePositionMode;
import app.organicmaps.sdk.Detail3d;
import app.organicmaps.sdk.Framework;
import app.organicmaps.sdk.Map;
import app.organicmaps.sdk.MapController;
import app.scarpirates.drive.DriveStyle;
import app.scarpirates.drive.LatLon;
import app.scarpirates.drive.RandomDrive;
import app.scarpirates.drive.RandomDriveFit;
import app.scarpirates.drive.RoundTripPlan;
import app.scarpirates.hazards.CameraCard;
import app.scarpirates.hazards.HazardMapLayer;
import app.scarpirates.hazards.HazardReporter;
import app.scarpirates.hazards.HazardSettings;
import app.scarpirates.hazards.HazardStore;
import app.scarpirates.hazards.HazardType;
import app.scarpirates.hazards.ReportPosition;
import app.scarpirates.nearby.NearbyMapLayer;
import app.scarpirates.parking.ParkingMapLayer;
import app.scarpirates.parking.ParkingSpot;
import app.scarpirates.parking.ParkingSpotManager;
import app.scarpirates.parking.SharedPrefsParkingSpotStore;
import app.scarpirates.places.PlaceButtons;
import app.scarpirates.places.PlaceKind;
import app.scarpirates.places.SavedPlace;
import app.scarpirates.places.SavedPlaceManager;
import app.scarpirates.places.SharedPrefsSavedPlaceStore;
import app.organicmaps.sdk.MapRenderingListener;
import app.organicmaps.sdk.PlacePageActivationListener;
import app.organicmaps.sdk.Router;
import app.organicmaps.sdk.bookmarks.data.BookmarkManager;
import app.organicmaps.sdk.bookmarks.data.MapObject;
import app.organicmaps.sdk.bookmarks.data.TrackRecording;
import app.organicmaps.sdk.display.DisplayChangedListener;
import app.organicmaps.sdk.display.DisplayManager;
import app.organicmaps.sdk.display.DisplayType;
import app.organicmaps.sdk.downloader.MapManager;
import app.organicmaps.sdk.downloader.UpdateInfo;
import app.organicmaps.sdk.editor.Editor;
import app.organicmaps.sdk.editor.OsmOAuth;
import app.organicmaps.sdk.location.LocationHelper;
import app.organicmaps.sdk.location.LocationListener;
import app.organicmaps.sdk.location.LocationState;
import app.organicmaps.sdk.location.LocationUtils;
import app.organicmaps.sdk.location.SensorListener;
import app.organicmaps.sdk.location.TrackRecorder;
import app.organicmaps.sdk.maplayer.isolines.IsolinesState;
import app.organicmaps.sdk.routing.ResultCodes;
import app.organicmaps.sdk.routing.RoutingController;
import app.organicmaps.sdk.routing.RoutingInfo;
import app.organicmaps.sdk.routing.RoutingOptions;
import app.organicmaps.sdk.search.SearchEngine;
import app.organicmaps.sdk.settings.RoadType;
import app.organicmaps.sdk.settings.UnitLocale;
import app.organicmaps.sdk.util.Config;
import app.organicmaps.sdk.util.Language;
import app.organicmaps.sdk.util.PowerManagment;
import app.organicmaps.sdk.util.StringUtils;
import app.organicmaps.sdk.util.log.Logger;
import app.organicmaps.sdk.widget.placepage.PlacePageData;
import app.organicmaps.search.SearchFragmentController;
import app.organicmaps.search.SearchPageViewModel;
import app.organicmaps.search.SearchRequest;
import app.organicmaps.settings.SettingsActivity;
import app.organicmaps.util.SharingUtils;
import app.organicmaps.util.ThemeSwitcher;
import app.organicmaps.util.ThemeUtils;
import app.organicmaps.util.UiUtils;
import app.organicmaps.util.Utils;
import app.organicmaps.util.WindowInsetUtils.BaselinePaddingInsetsListener;
import app.organicmaps.util.bottomsheet.MenuBottomSheetFragment;
import app.organicmaps.util.bottomsheet.MenuBottomSheetItem;
import app.organicmaps.widget.FreeDriveSpeedPanel;
import app.organicmaps.widget.RoadClosureFeeder;
import app.organicmaps.widget.placepage.PlacePageController;
import app.organicmaps.widget.placepage.PlacePageViewModel;
import com.google.android.material.bottomsheet.BottomSheetBehavior;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import java.util.ArrayList;
import java.util.Objects;
import java.util.concurrent.TimeUnit;

public class MwmActivity extends BaseMwmFragmentActivity
    implements PlacePageActivationListener, MapRenderingListener, RoutingController.Container, LocationListener,
               SensorListener, LocationState.ModeChangeListener, BookmarkManager.BookmarksLoadingListener,
               MenuBottomSheetFragment.MenuBottomSheetInterfaceWithHeader, PlacePageController.PlacePageListener,
               MapButtonsController.MapButtonClickListener, DisplayChangedListener, RoutingPlanController
{
  private static final String TAG = MwmActivity.class.getSimpleName();

  public static final String EXTRA_COUNTRY_ID = "country_id";
  public static final String EXTRA_CATEGORY_ID = "category_id";
  public static final String EXTRA_BOOKMARK_ID = "bookmark_id";
  public static final String EXTRA_TRACK_ID = "track_id";
  public static final String EXTRA_UPDATE_THEME = "update_theme";
  // Stored both in the saved instance state and, when the core restarts, in the intent itself.
  static final String EXTRA_CONSUMED = "mwm.extra.intent.processed";
  private boolean mIntentConsumed = false;
  private boolean mPreciseLocationDialogShown = false;

  private static final String MAIN_MENU_ID = "MAIN_MENU_BOTTOM_SHEET";
  private static final String LAYERS_MENU_ID = "LAYERS_MENU_BOTTOM_SHEET";
  private static final String HAZARD_REPORT_ID = "HAZARD_REPORT_BOTTOM_SHEET";
  private static final String HAZARD_REPORT_SUBTYPE_ID = "HAZARD_REPORT_SUBTYPE_BOTTOM_SHEET";
  private static final String HAZARD_REPORT_CONFIRM_ID = "HAZARD_REPORT_CONFIRM_BOTTOM_SHEET";
  private static final String PARKING_ID = "PARKING_BOTTOM_SHEET";
  private static final String SAVED_PLACES_ID = "SAVED_PLACES_BOTTOM_SHEET";
  private static final String PLACE_SETUP_KIND = "PLACE_SETUP_KIND";
  private static final String MAP_TYPE_ID = "MAP_TYPE_BOTTOM_SHEET";
  private static final String RANDOM_DRIVE_ID = "RANDOM_DRIVE_BOTTOM_SHEET";
  private static final String RANDOM_DRIVE_DURATION_ID = "RANDOM_DRIVE_DURATION_BOTTOM_SHEET";

  private static final String POWER_SAVE_DISCLAIMER_SHOWN = "POWER_SAVE_DISCLAIMER_SHOWN";

  @SuppressWarnings("NotNullFieldNotInitialized")
  @NonNull
  private MapController mMapController;

  /** Live hazard mark layer (SCA-54 wave 5); created on first use. */
  @Nullable
  private HazardMapLayer mHazardMapLayer;

  /** Live nearby fuel/SOS mark layer (SCA-149 wave 4); created on first use. */
  @Nullable
  private NearbyMapLayer mNearbyMapLayer;

  /** Remembered parking spot (SCA-149 wave 3b); created on first use. */
  @Nullable
  private ParkingSpotManager mParkingSpotManager;

  /** Saved Home/Work destinations (SCA-149 wave 3c-b); created on first use. */
  @Nullable
  private SavedPlaceManager mSavedPlaceManager;


  private View mPointChooser;
  private Toolbar mPointChooserToolbar;
  private TextView mPointChooserTitle;
  private TextView mPointChooserHint;

  private NavigationController mNavigationController;

  private final FreeDriveSpeedPanel mFreeDriveSpeedPanel = new FreeDriveSpeedPanel();

  private final RoadClosureFeeder mRoadClosureFeeder = new RoadClosureFeeder();
  @Nullable
  private OnmapDownloader mOnmapDownloader;

  private String mDonatesUrl;

  private int mNavBarHeight;

  private RoutingPlanViewModel mRoutingPlanViewModel;
  private PlacePageViewModel mPlacePageViewModel;
  private SearchPageViewModel mSearchPageViewModel;
  private MapButtonsViewModel mMapButtonsViewModel;
  private MapButtonsController.LayoutMode mPreviousMapLayoutMode;

  @Nullable
  private WindowInsetsCompat mCurrentWindowInsets;

  @Nullable
  private Dialog mLocationErrorDialog;

  @Nullable
  private Dialog mAlertDialog;

  @SuppressWarnings("NotNullFieldNotInitialized")
  private ActivityResultLauncher<String[]> mLocationPermissionRequest;
  private boolean mLocationPermissionRequestedForRecording = false;

  @SuppressWarnings("NotNullFieldNotInitialized")
  private ActivityResultLauncher<String> mPostNotificationPermissionRequest;

  @SuppressWarnings("NotNullFieldNotInitialized")
  private ActivityResultLauncher<IntentSenderRequest> mLocationResolutionRequest;
  @SuppressWarnings("NotNullFieldNotInitialized")
  @NonNull
  private ActivityResultLauncher<SharingUtils.SharingIntent> mShareLauncher;
  @SuppressWarnings("NotNullFieldNotInitialized")
  private ActivityResultLauncher<Intent> mPowerSaveSettings;
  private boolean mPowerSaveDisclaimerShown = false;

  @SuppressWarnings("NotNullFieldNotInitialized")
  @NonNull
  private DisplayManager mDisplayManager;

  private boolean mRemoveDisplayListener = true;
  private static int mLastUiMode = Configuration.UI_MODE_TYPE_UNDEFINED;

  public static Intent createShowMapIntent(@NonNull Context context, @Nullable String countryId)
  {
    return new Intent(context, DownloadResourcesLegacyActivity.class).putExtra(EXTRA_COUNTRY_ID, countryId);
  }

  @Override
  public void onRenderingCreated()
  {
    checkMeasurementSystem();
    // Wire the hazard mark layer to the live map: registers the viewport hook and
    // paints the startup (Spain) bbox so pins show before the user pans.
    hazardMapLayer().start();
    // SCA-149 wave 4 — wire the nearby fuel/SOS mark layer to the live map the same way.
    nearbyMapLayer().start();
    // SCA-149 wave 3b — re-push the remembered parking spot (if any) on start.
    renderParkingSpot();
  }

  @NonNull
  private HazardMapLayer hazardMapLayer()
  {
    if (mHazardMapLayer == null)
      mHazardMapLayer = new HazardMapLayer(this);
    return mHazardMapLayer;
  }

  @NonNull
  private NearbyMapLayer nearbyMapLayer()
  {
    if (mNearbyMapLayer == null)
      mNearbyMapLayer = new NearbyMapLayer(this);
    return mNearbyMapLayer;
  }

  @NonNull
  private ParkingSpotManager parkingSpotManager()
  {
    if (mParkingSpotManager == null)
      mParkingSpotManager = new ParkingSpotManager(new SharedPrefsParkingSpotStore(this));
    return mParkingSpotManager;
  }

  @NonNull
  private SavedPlaceManager savedPlaceManager()
  {
    if (mSavedPlaceManager == null)
      mSavedPlaceManager = new SavedPlaceManager(new SharedPrefsSavedPlaceStore(this));
    return mSavedPlaceManager;
  }

  /** SCA-149 wave 3b — push the remembered parking spot onto the map (or clear it). */
  private void renderParkingSpot()
  {
    final ParkingSpot spot = parkingSpotManager().current();
    if (spot != null)
      ParkingMapLayer.show(spot.getLatitude(), spot.getLongitude());
    else
      ParkingMapLayer.hide();
  }

  @Override
  @Keep
  public void onRenderingInitializationFinished()
  {
    ThemeSwitcher.INSTANCE.synchronizeMapStyle(this, mMapController.isRenderingActive());

    Framework.nativeRestoreDownloadQueue();

    if (RoutingController.get().isPlanning())
      restoreRoutingUI(MapButtonsController.LayoutMode.planning);
    else if (RoutingController.get().isNavigating())
      restoreRoutingUI(MapButtonsController.LayoutMode.navigation);
    else if (RoutingController.get().hasSavedRoute())
      RoutingController.get().restoreRoute();
    if (mSearchPageViewModel.getSearchEnabled().getValue() == null && mSearchPageViewModel.isSearchPersistedActive())
    {
      mSearchPageViewModel.setSearchPageLastState(mSearchPageViewModel.getPersistedSheetState());
      final SearchRequest restored = new SearchRequest(mSearchPageViewModel.getPersistedQuery(), null,
                                                       mSearchPageViewModel.getPersistedIsCategory());
      mSearchPageViewModel.setSearchEnabled(true, restored);
    }

    if (TrackRecorder.nativeIsTrackRecordingEnabled() && !startTrackRecording())
    {
      // The user has revoked location permissions in the system settings, causing the app to
      // restart while recording was active. Save the recorded data and stop the recording.
      saveAndStopTrackRecording();
    }

    processIntent();
    migrateOAuthCredentials();
  }

  /**
   * Process intents AFTER rendering is initialized.
   */
  private void processIntent()
  {
    if (!Map.isEngineCreated())
      throw new AssertionError("Must be called with initialized Drape");

    final Intent intent = getIntent();
    if (intent == null || mIntentConsumed)
      return;
    mIntentConsumed = true;

    final long categoryId = intent.getLongExtra(EXTRA_CATEGORY_ID, -1);
    final long bookmarkId = intent.getLongExtra(EXTRA_BOOKMARK_ID, -1);
    final long trackId = intent.getLongExtra(EXTRA_TRACK_ID, -1);
    if (bookmarkId != -1)
    {
      Objects.requireNonNull(BookmarkManager.INSTANCE.getBookmarkInfo(bookmarkId));
      BookmarkManager.INSTANCE.showBookmarkOnMap(bookmarkId);
      return;
    }
    else if (trackId != -1)
    {
      Objects.requireNonNull(BookmarkManager.INSTANCE.getTrack(trackId));
      Framework.nativeShowTrackRect(trackId);
      return;
    }
    else if (categoryId != -1)
    {
      BookmarkManager.INSTANCE.showBookmarkCategoryOnMap(categoryId);
      return;
    }

    final String countryId = intent.getStringExtra(EXTRA_COUNTRY_ID);
    if (countryId != null)
    {
      Framework.nativeShowCountry(countryId, false);
      return;
    }

    final IntentProcessor[] mIntentProcessors = {
        new Factory.GoggleAssistanceIntentProcessor(),
        new Factory.UrlProcessor(),
        new Factory.KmzKmlProcessor(),
    };
    for (IntentProcessor ip : mIntentProcessors)
    {
      if (ip.process(intent, this))
        break;
    }
  }

  private void migrateOAuthCredentials()
  {
    if (OsmOAuth.containsOAuth1Credentials())
    {
      // Remove old OAuth v1 secrets
      OsmOAuth.clearOAuth1Credentials();

      // Notify user to re-login
      dismissAlertDialog();
      final DialogInterface.OnClickListener navigateToLoginHandler =
          (dialog, which) -> startActivity(new Intent(MwmActivity.this, OsmLoginActivity.class));

      final int marginBase = getResources().getDimensionPixelSize(R.dimen.margin_base);
      final float textSize = getResources().getDimension(R.dimen.line_spacing_extra_1);
      final TextView text = new TextView(this);
      text.setText(getText(R.string.alert_reauth_message));
      text.setPadding(marginBase, marginBase, marginBase, marginBase);
      text.setTextSize(textSize);
      text.setMovementMethod(LinkMovementMethod.getInstance());

      mAlertDialog = new MaterialAlertDialogBuilder(this, R.style.MwmTheme_AlertDialog)
                         .setTitle(R.string.login_osm)
                         .setView(text)
                         .setPositiveButton(R.string.login, navigateToLoginHandler)
                         .setNegativeButton(R.string.cancel, null)
                         .setOnDismissListener(dialog -> mAlertDialog = null)
                         .show();
    }
  }

  private static void checkMeasurementSystem()
  {
    UnitLocale.initializeCurrentUnits();
  }

  public boolean closeSearchFragment()
  {
    Fragment f = getSupportFragmentManager().findFragmentById(R.id.search_container_fragment);
    if (f instanceof SearchFragmentController controller)
      return controller.onBackPressed();
    return false;
  }

  public void forceCloseSearchFragment()
  {
    if (mSearchPageViewModel == null)
      return;
    mSearchPageViewModel.setSearchEnabled(false, null);
  }

  private void showBookmarks()
  {
    BookmarkCategoriesActivity.start(this);
  }

  private void showHelp()
  {
    Intent intent = new Intent(this, HelpActivity.class);
    startActivity(intent);
  }

  public void showSearch(String query)
  {
    showSearch(query, null, false);
  }

  // Entry point for deep links (om://search, geo://, Google Assistant). isSearchOnMap=true runs a
  // viewport-only search that drops result pins on the map without opening the sheet; otherwise the
  // sheet is opened via the ViewModel.
  public void showSearch(String query, @Nullable String locale, boolean isSearchOnMap)
  {
    if (isSearchOnMap)
    {
      runViewportOnlySearch(query, locale);
      return;
    }
    mSearchPageViewModel.setSearchEnabled(true, new SearchRequest(query, locale));
  }

  private void runViewportOnlySearch(@NonNull String query, @Nullable String locale)
  {
    // Match the pre-refactor flow: clear any prior interactive search + API points before starting.
    SearchEngine.INSTANCE.cancel();

    final String lang = locale != null ? locale : Language.getKeyboardLocale(this);
    final Location loc = MwmApplication.from(this).getLocationHelper().getSavedLocation();
    final boolean hasLocation = loc != null;
    final double lat = hasLocation ? loc.getLatitude() : 0;
    final double lon = hasLocation ? loc.getLongitude() : 0;

    SearchEngine.INSTANCE.setQuery(query);
    SearchEngine.INSTANCE.searchInteractive(query, false /* isCategory */, lang, System.nanoTime(),
                                            false /* isMapAndTable */, hasLocation, lat, lon);
  }

  public void showEditor()
  {
    // TODO(yunikkk) think about refactoring. It probably should be called in editor.
    Editor.nativeStartEdit();
    EditorActivity.start(this);
  }

  private void shareMyLocation()
  {
    final Location loc = MwmApplication.from(this).getLocationHelper().getSavedLocation();
    if (loc != null)
    {
      SharingUtils.shareLocation(this, loc);
      return;
    }

    dismissLocationErrorDialog();
    mLocationErrorDialog = new MaterialAlertDialogBuilder(MwmActivity.this, R.style.MwmTheme_AlertDialog)
                               .setMessage(R.string.unknown_current_position)
                               .setCancelable(true)
                               .setPositiveButton(R.string.ok, null)
                               .setOnDismissListener(dialog -> mLocationErrorDialog = null)
                               .show();
  }

  private void showDownloader(boolean openDownloaded)
  {
    final Bundle args = new Bundle();
    args.putBoolean(DownloaderActivity.EXTRA_OPEN_DOWNLOADED, openDownloaded);
    startActivity(new Intent(this, DownloaderActivity.class).putExtras(args));
  }

  @Override
  public void onDisplayChangedToCar(@NonNull Runnable onTaskFinishedCallback)
  {
    mRemoveDisplayListener = false;
    startActivity(new Intent(this, MapPlaceholderActivity.class));
    mMapController.setOnDestroyListener(onTaskFinishedCallback);
    finish();
  }

  @Override
  public void onConfigurationChanged(@NonNull Configuration newConfig)
  {
    super.onConfigurationChanged(newConfig);

    final int newType = newConfig.uiMode & Configuration.UI_MODE_TYPE_MASK;
    final int oldType = mLastUiMode & Configuration.UI_MODE_TYPE_MASK;

    mLastUiMode = newConfig.uiMode;

    final boolean carModeChanged =
        newType != oldType && (newType == Configuration.UI_MODE_TYPE_CAR || oldType == Configuration.UI_MODE_TYPE_CAR);

    if (carModeChanged)
      return;

    recreate();
  }

  /**
   * The activity created once the core is up does not inherit this instance's saved state, so the
   * mark has to travel in the intent, which outlives the flag reset in {@link SplashActivity}.
   * <p>
   * The mark is written even when it is {@code false}. Its mere presence tells the splash that the
   * state of this intent is known, so a file that has not been imported yet is not written off as
   * handled by {@link SplashActivity#markIntentConsumedIfRelaunchedFromHistory}.
   */
  @Override
  protected void prepareIntentForCoreRestart(@NonNull Intent intent, @Nullable Bundle savedInstanceState)
  {
    if (savedInstanceState != null)
      intent.putExtra(EXTRA_CONSUMED, savedInstanceState.getBoolean(EXTRA_CONSUMED, false));
  }

  /**
   * Tells whether the intent this activity starts with has already been processed. A configuration
   * change restores the mark from the instance's own state, while a core restart through
   * {@link SplashActivity} re-creates the activity from scratch and only the intent survives.
   */
  @VisibleForTesting
  static boolean isIntentConsumed(@Nullable Bundle savedInstanceState, @Nullable Intent intent)
  {
    if (savedInstanceState != null)
      return savedInstanceState.getBoolean(EXTRA_CONSUMED, false);

    return intent != null && intent.getBooleanExtra(EXTRA_CONSUMED, false);
  }

  @SuppressLint("InlinedApi")
  @CallSuper
  @Override
  protected void onSafeCreate(@Nullable Bundle savedInstanceState)
  {
    super.onSafeCreate(savedInstanceState);

    // A Home/Work/Favourite set-up sheet restored after a rotation needs its place before it builds its rows.
    if (savedInstanceState != null)
      mPlaceSetupKind = PlaceButtons.kindFromSaved(savedInstanceState.getString(PLACE_SETUP_KIND));
    if (savedInstanceState != null)
      restorePendingSheets(savedInstanceState);
    mIntentConsumed = isIntentConsumed(savedInstanceState, getIntent());

    setContentView(R.layout.activity_map);
    makeNavigationBarTransparentInLightMode();

    mRoutingPlanViewModel = new ViewModelProvider(this).get(RoutingPlanViewModel.class);
    mPlacePageViewModel = new ViewModelProvider(this).get(PlacePageViewModel.class);
    mSearchPageViewModel = new ViewModelProvider(this).get(SearchPageViewModel.class);
    mMapButtonsViewModel = new ViewModelProvider(this).get(MapButtonsViewModel.class);
    TrackRecordingService.isRecording().observe(this, recording -> {
      // Recording can be stopped from the notification, tear down the UI when it happens.
      if (Boolean.FALSE.equals(recording)
          && Boolean.TRUE.equals(mMapButtonsViewModel.getTrackRecorderState().getValue()))
        stopTrackRecording();
    });
    // We don't need to manually handle removing the observers it follows the activity lifecycle
    mMapButtonsViewModel.getBottomButtonsHeight().observe(this, this::onMapBottomButtonsHeightChange);
    mMapButtonsViewModel.getLayoutMode().observe(this, this::initNavigationButtons);
    // Bridge search-active state into RoutingPlanViewModel so the routing sheet hides under the search
    // bottom sheet. RoutingPlanFragment stays decoupled from SearchPageViewModel; the activity is the
    // single place that knows about both subsystems.
    mSearchPageViewModel.getSearchEnabled().observe(this, enabled -> {
      mRoutingPlanViewModel.setIsSearchActive(Boolean.TRUE.equals(enabled));
      // A disabled search page cannot own a pending pick. The map chooser takes ownership before closing
      // search and cancels the pick when it closes; this also handles search dismissal and activity recreation.
      if (!Boolean.TRUE.equals(enabled)
          && !Boolean.TRUE.equals(mRoutingPlanViewModel.getIsPointChooserActive().getValue()))
        RoutingController.get().cancelPoiPick();
    });

    // Note: You must call registerForActivityResult() before the fragment or activity is created.
    mLocationPermissionRequest = registerForActivityResult(new ActivityResultContracts.RequestMultiplePermissions(),
                                                           this::onLocationPermissionsResult);
    mLocationResolutionRequest = registerForActivityResult(new ActivityResultContracts.StartIntentSenderForResult(),
                                                           this::onLocationResolutionResult);
    mPostNotificationPermissionRequest = registerForActivityResult(new ActivityResultContracts.RequestPermission(),
                                                                   this::onPostNotificationPermissionResult);
    mPowerSaveSettings =
        registerForActivityResult(new ActivityResultContracts.StartActivityForResult(), this::onPowerSaveResult);

    mShareLauncher = SharingUtils.RegisterLauncher(this);

    mDisplayManager = MwmApplication.from(this).getDisplayManager();
    if (mDisplayManager.isCarDisplayUsed())
    {
      mRemoveDisplayListener = false;
      startActivity(new Intent(this, MapPlaceholderActivity.class));
      finish();
      return;
    }
    mDisplayManager.addListener(DisplayType.Device, this);

    final Intent intent = getIntent();
    final boolean isLaunchByDeepLink = intent != null && !intent.hasCategory(Intent.CATEGORY_LAUNCHER);
    initViews(isLaunchByDeepLink);
    updateViewsInsets();

    if (getIntent().getBooleanExtra(EXTRA_UPDATE_THEME, false))
      ThemeSwitcher.INSTANCE.synchronizeApplicationTheme();

    ThemeSwitcher.INSTANCE.synchronizeMapStyle(this, mMapController.isRenderingActive());

    /*
     * onRenderingInitializationFinished() hook is not called when MwmActivity is recreated with the already
     * initialized Drape engine. This can happen when the activity is swiped away from the most recent app lists
     * during navigation and then restarted from the launcher. Call this hook explicitly here to run operations
     * that require initialized Drape, such as restoring navigation and processing incoming intents.
     * https://github.com/organicmaps/organicmaps/issues/6712
     */
    if (Map.isEngineCreated())
      onRenderingInitializationFinished();
    updateDrivingOptionCount();
  }

  @NonNull
  @Override
  protected SystemBarStyle getStatusBarStyle()
  {
    return SystemBarStyle.auto(Color.TRANSPARENT, Color.TRANSPARENT);
  }

  private void refreshLightStatusBar()
  {
    UiUtils.setLightStatusBar(this, !(ThemeUtils.isDarkTheme(this) || RoutingController.get().isPlanning()
                                      || ChoosePositionMode.get() != ChoosePositionMode.None));
  }

  private void updateViewsInsets()
  {
    // Global listener on the activity's semantic root, so insets are captured regardless
    // of which overlay views happen to be present at dispatch time.
    ViewCompat.setOnApplyWindowInsetsListener(findViewById(R.id.coordinator), (view, windowInsets) -> {
      final int trackRecorderOffset =
          TrackRecorder.nativeIsTrackRecordingEnabled() ? dimen(this, R.dimen.map_button_size) : 0;
      final Insets systemBars = windowInsets.getInsets(WindowInsetsCompat.Type.systemBars());
      // Drive nav-bar height from the AndroidX visibility signal — pre-R FLAG_FULLSCREEN
      // hides only the status bar, so inferring from app state misreports the nav bar.
      mNavBarHeight = windowInsets.isVisible(WindowInsetsCompat.Type.navigationBars()) ? systemBars.bottom : 0;
      // For the first loading, set compass top margin to status bar size
      // The top inset will be then be updated by the routing controller
      if (mCurrentWindowInsets == null)
        updateCompassOffset(trackRecorderOffset + systemBars.top, systemBars.right);
      refreshLightStatusBar();
      updateBottomWidgetsOffset(systemBars.left);
      mCurrentWindowInsets = windowInsets;
      return windowInsets;
    });

    // Position-chooser overlay paddings: the root takes the bottom inset, the toolbar takes
    // the side + top insets so it clears status bar and side cutouts.
    ViewCompat.setOnApplyWindowInsetsListener(mPointChooser, BaselinePaddingInsetsListener.onlyBottom());
    ViewCompat.setOnApplyWindowInsetsListener(mPointChooserToolbar, BaselinePaddingInsetsListener.excludeBottom());
  }

  private int getDownloadMapsCounter()
  {
    UpdateInfo info = MapManager.nativeGetUpdateInfo(null);
    return info == null ? 0 : info.filesCount;
  }

  private void initViews(boolean isLaunchByDeeplink)
  {
    mMapController = new MapController(findViewById(R.id.map), MwmApplication.from(this).getLocationHelper(), this,
                                       this::reportUnsupported, isLaunchByDeeplink);
    getLifecycle().addObserver(mMapController);

    initNavigationButtons();

    mNavigationController = new NavigationController(
        this, v -> onSettingsOptionSelected(), v -> openVoiceInstructionsSettings(), this::updateBottomWidgetsOffset);
    // TrafficManager.INSTANCE.attach(mNavigationController);
    initOnmapDownloader();
    initPositionChooser();
  }

  private void updateDrivingOptionCount()
  {
    mRoutingPlanViewModel.setDrivingOptionsCount(RoutingOptions.getActiveRoadTypes().size());
  }

  private void initPositionChooser()
  {
    mPointChooser = findViewById(R.id.position_chooser);
    if (mPointChooser == null)
      return;

    mPointChooserToolbar = mPointChooser.findViewById(R.id.toolbar_point_chooser);
    mPointChooserTitle = mPointChooser.findViewById(R.id.title);
    mPointChooserHint = mPointChooser.findViewById(R.id.hint);
    UiUtils.showHomeUpButton(mPointChooserToolbar);
    mPointChooserToolbar.setNavigationOnClickListener(v -> closePositionChooser());
    mPointChooser.findViewById(R.id.done).setOnClickListener(v -> {
      switch (ChoosePositionMode.get())
      {
      case Api:
        final Intent apiResult = new Intent();
        final double[] center = Framework.nativeGetScreenRectCenter();
        apiResult.putExtra(Const.EXTRA_POINT_LAT, center[0]);
        apiResult.putExtra(Const.EXTRA_POINT_LON, center[1]);
        apiResult.putExtra(Const.EXTRA_ZOOM_LEVEL, Framework.nativeGetDrawScale());
        setResult(Activity.RESULT_OK, apiResult);
        finish();
        break;
      case Editor:
        if (Framework.nativeIsDownloadedMapAtScreenCenter())
        {
          // Snapshot the position now: by the time the user picks a category the viewport may
          // have drifted (location follow, layout changes) and the recheck inside the JNI
          // create call would land on a different — possibly unloaded — MWM.
          final double[] editorCenter = Framework.nativeGetScreenRectCenter();
          FeatureCategoryActivity.start(MwmActivity.this, editorCenter[0], editorCenter[1]);
        }
        else
        {
          dismissAlertDialog();
          mAlertDialog = new MaterialAlertDialogBuilder(this, R.style.MwmTheme_AlertDialog)
                             .setTitle(R.string.message_invalid_feature_position)
                             .setPositiveButton(R.string.ok, null)
                             .setOnDismissListener(dialog -> mAlertDialog = null)
                             .show();
        }
        break;
      case Routing:
        final double[] routePoint = Framework.nativeGetScreenRectCenter();
        // An empty address is fine: the route point then falls back to formatted coordinates.
        RoutingController.get().onPoiSelected(MapObject.createMapObject(
            MapObject.POI, Framework.nativeGetAddress(routePoint[0], routePoint[1]), "", routePoint[0], routePoint[1]));
        break;
      case None: throw new IllegalStateException("Unexpected position chooser mode");
      }
      closePositionChooser();
    });
    UiUtils.hide(mPointChooser);
  }

  /**
   *Hides/shows UI while keeping state
   * @param isUiHidden True to hide the UI
   **/
  public void hideOrShowUIWithoutClosingPlacePage(boolean isUiHidden)
  {
    // Used instead of closeBottomSheet to preserve state and hide instantly
    UiUtils.showIf(!isUiHidden, findViewById(R.id.place_page_container_fragment));
    mMapButtonsViewModel.setButtonsHidden(isUiHidden);
  }

  public void showPositionChooserForAPI(@Nullable String appName)
  {
    showPositionChooser(ChoosePositionMode.Api, false, false);
    if (!TextUtils.isEmpty(appName))
    {
      setTitle(appName);
      mPointChooserTitle.setText(appName);
    }
  }

  public void showPositionChooserForEditor(boolean isBusiness, boolean applyPosition)
  {
    showPositionChooser(ChoosePositionMode.Editor, isBusiness, applyPosition);
  }

  public void showPositionChooserForRoutePoint()
  {
    // The shortcut row stays clickable while the search sheet animates away, by which time the other row or
    // a result may already have consumed the pick, leaving nothing for the crosshair to commit into.
    if (!RoutingController.get().isWaitingPoiPick())
      return;

    showPositionChooser(ChoosePositionMode.Routing, false, false);
  }

  private void showPositionChooser(ChoosePositionMode mode, boolean isBusiness, boolean applyPosition)
  {
    if (isFullscreen())
      exitFullscreen();
    // Re-entering the same mode must keep the chooser open: closing Routing would cancel the pending pick.
    // Mark the chooser active before closing panels so the routing sheet stays hidden as search closes.
    if (ChoosePositionMode.get() != mode)
      closePositionChooser();
    mRoutingPlanViewModel.setIsPointChooserActive(true);
    closeFloatingPanels();
    updatePositionChooserText(mode);
    UiUtils.show(mPointChooser);
    mMapButtonsViewModel.setButtonsHidden(true);
    ChoosePositionMode.set(mode, isBusiness, applyPosition);
    refreshLightStatusBar();
  }

  private void updatePositionChooserText(ChoosePositionMode mode)
  {
    if (mode != ChoosePositionMode.Routing)
    {
      mPointChooserTitle.setText(R.string.editor_add_select_location);
      mPointChooserHint.setText(R.string.editor_focus_map_on_location);
      return;
    }

    final RoutingController controller = RoutingController.get();
    mPointChooserTitle.setText(
        RoutePointLabels.pickTitle(controller.getWaitingPoiPickType(), controller.isPoiPickReplaceStop()));
    mPointChooserHint.setText(R.string.choose_point_on_map_hint);
  }

  private void hidePositionChooser()
  {
    UiUtils.hide(mPointChooser);
    ChoosePositionMode mode = ChoosePositionMode.get();
    ChoosePositionMode.set(ChoosePositionMode.None, false, false);
    mMapButtonsViewModel.setButtonsHidden(false);
    mRoutingPlanViewModel.setIsPointChooserActive(false);
    Framework.nativeDeactivatePopup();
    refreshLightStatusBar();
    if (mode == ChoosePositionMode.Api)
      finish();
    // No-op once Done committed the point; cancels the pick on every other way out.
    else if (mode == ChoosePositionMode.Routing)
      RoutingController.get().cancelPoiPick();
  }

  private void initNavigationButtons()
  {
    initNavigationButtons(mMapButtonsViewModel.getLayoutMode().getValue());
  }

  private void initNavigationButtons(MapButtonsController.LayoutMode layoutMode)
  {
    // Recreate the navigation buttons with the correct layout when it changes
    if (mPreviousMapLayoutMode != layoutMode)
    {
      FragmentTransaction transaction =
          getSupportFragmentManager().beginTransaction().replace(R.id.map_buttons, new MapButtonsController());
      transaction.commit();
      mPreviousMapLayoutMode = layoutMode;
    }
  }

  @Override
  public void onSearchCanceled()
  {
    mMapButtonsViewModel.setSearchOption(null);
    forceCloseSearchFragment();
  }

  @Override
  public void onMapButtonClick(MapButtonsController.MapButtons button)
  {
    switch (button)
    {
    case zoomIn -> Map.zoomIn();
    case zoomOut -> Map.zoomOut();
    case myPosition ->
    {
      Logger.i(LOCATION_TAG, "The location button pressed");
      // Calls onMyPositionModeChanged(mode + 1).
      LocationState.nativeSwitchToNextMode();
    }
    case toggleMapLayer -> toggleMapLayerBottomSheet();
    case bookmarks -> showBookmarks();
    case search -> showSearch("");
    case menu ->
    {
      closeFloatingPanels();
      MenuBottomSheetFragment.newInstanceWithMapDataCredit(MAIN_MENU_ID)
          .show(getSupportFragmentManager(), MAIN_MENU_ID);
    }
    case help -> showHelp();
    case directions -> startLocationToPoint(null);
    case trackRecordingStatus -> toggleTrackRecordingPP();
    }
  }

  private boolean closeBottomSheet(String id)
  {
    MenuBottomSheetFragment bottomSheet = (MenuBottomSheetFragment) getSupportFragmentManager().findFragmentByTag(id);
    if (bottomSheet == null || !bottomSheet.isAdded())
      return false;
    bottomSheet.dismiss();
    return true;
  }

  private void showBottomSheet(String id)
  {
    MenuBottomSheetFragment.newInstance(id).show(getSupportFragmentManager(), id);
  }

  private void toggleMapLayerBottomSheet()
  {
    if (!closeBottomSheet(LAYERS_MENU_ID))
      showBottomSheet(LAYERS_MENU_ID);
  }

  /**
   * @return False if the place page was already closed, true otherwise
   */
  public boolean closePlacePage()
  {
    if (mPlacePageViewModel.getMapObject().getValue() == null)
      return false;

    mPlacePageViewModel.setMapObject(null);
    return true;
  }

  /**
   * @return False if the navigation menu was already collapsed or hidden, true otherwise
   */
  public boolean collapseNavMenu()
  {
    if (mNavigationController.isNavMenuCollapsed() || mNavigationController.isNavMenuHidden())
      return false;
    mNavigationController.collapseNavMenu();
    return true;
  }

  /**
   * @return False if the position chooser was already closed, true otherwise
   */
  private boolean closePositionChooser()
  {
    if (UiUtils.isVisible(mPointChooser))
    {
      hidePositionChooser();
      return true;
    }
    return false;
  }

  private void closeFloatingToolbarsAndPanels()
  {
    closePositionChooser();
    closeFloatingPanels();
  }

  public void closeFloatingPanels()
  {
    closeBottomSheet(LAYERS_MENU_ID);
    closeBottomSheet(MAIN_MENU_ID);
    forceCloseSearchFragment();
    closePlacePage();
  }

  public void startLocationToPoint(final @Nullable MapObject endPoint)
  {
    closeFloatingPanels();
    if (isFullscreen())
      exitFullscreen();

    if (LocationState.getMode() == LocationState.NOT_FOLLOW_NO_POSITION)
    {
      // Calls onMyPositionModeChanged(PENDING_POSITION).
      LocationState.nativeSwitchToNextMode();
    }

    MapObject startPoint = MwmApplication.from(this).getLocationHelper().getMyPosition();
    RoutingController.get().prepare(startPoint, endPoint);
    RoutingController.get().notifyIfSamePlaceTwiceInARow();
  }

  private void initOnmapDownloader()
  {
    mOnmapDownloader = new OnmapDownloader(this, this.findViewById(R.id.onmap_downloader));
  }

  @Override
  protected void onSaveInstanceState(@NonNull Bundle outState)
  {
    RoutingController.get().onSaveState();

    Integer sheetState = mSearchPageViewModel.getSearchPageLastState().getValue();
    boolean isSearchActive = Boolean.TRUE.equals(mSearchPageViewModel.getSearchEnabled().getValue())
                          && sheetState != null && sheetState != BottomSheetBehavior.STATE_HIDDEN;
    final String query = isSearchActive ? SearchEngine.INSTANCE.getCachedSearchBarQuery() : null;
    final boolean isCategory = isSearchActive && mSearchPageViewModel.isCurrentToolbarCategorical();
    mSearchPageViewModel.persistSearchState(isSearchActive, query != null ? query : "",
                                            isSearchActive ? sheetState : BottomSheetBehavior.STATE_HIDDEN, isCategory);

    if (!isChangingConfigurations())
      RoutingController.get().saveRoute();
    else
      // We no longer need in a saved route if it's a configuration changing: theme switching,
      // orientation changing, etc. Otherwise, the saved route might be restored at undesirable moment.
      RoutingController.get().deleteSavedRoute();

    outState.putBoolean(POWER_SAVE_DISCLAIMER_SHOWN, mPowerSaveDisclaimerShown);
    outState.putBoolean(EXTRA_CONSUMED, mIntentConsumed);
    if (mPlaceSetupKind != null)
      outState.putString(PLACE_SETUP_KIND, mPlaceSetupKind.name());
    savePendingSheets(outState);
    super.onSaveInstanceState(outState);
  }

  @Override
  protected void onRestoreInstanceState(@NonNull Bundle savedInstanceState)
  {
    super.onRestoreInstanceState(savedInstanceState);
    // The routing plan fragment is restored by the FragmentManager and re-applies its own saved sheet state,
    // so there is nothing routing-related to restore here.
    mPowerSaveDisclaimerShown = savedInstanceState.getBoolean(POWER_SAVE_DISCLAIMER_SHOWN, false);
  }

  private void rebuildLastRoute()
  {
    RoutingController.get().attach(this);
    RoutingController.get().rebuildLastRoute();
  }

  private void onIsolinesStateChanged(@NonNull IsolinesState type)
  {
    if (type == IsolinesState.NODATA)
    {
      Toast.makeText(this, R.string.isolines_location_error_dialog, Toast.LENGTH_SHORT).show();
    }

    if (type == IsolinesState.EXPIREDDATA)
    {
      mAlertDialog = new MaterialAlertDialogBuilder(this, R.style.MwmTheme_AlertDialog)
                         .setTitle(R.string.downloader_update_maps)
                         .setMessage(R.string.isolines_activation_error_dialog)
                         .setPositiveButton(
                             R.string.ok, (dialog, which) -> startActivity(new Intent(this, DownloaderActivity.class)))
                         .setNegativeButton(R.string.cancel, null)
                         .setOnDismissListener(dialog -> mAlertDialog = null)
                         .show();
    }
  }

  @Override
  protected void onNewIntent(Intent intent)
  {
    setIntent(intent);
    mIntentConsumed = false;
    super.onNewIntent(intent);
    if (mMapController.isRenderingActive())
      processIntent();
  }

  @CallSuper
  @Override
  protected void onResume()
  {
    super.onResume();
    ThemeSwitcher.INSTANCE.synchronizeApplicationTheme();
    ThemeSwitcher.INSTANCE.synchronizeMapStyle(this, mMapController.isRenderingActive());
    makeNavigationBarTransparentInLightMode();
    // The pick lives in RoutingController, which clears it without touching the chooser, and can do so while
    // this Activity is stopped and detached from it. Only the mode survives, so re-check it on the way in.
    ChoosePositionMode mode = ChoosePositionMode.get();
    if (mode == ChoosePositionMode.Routing && !RoutingController.get().isWaitingPoiPick())
    {
      hidePositionChooser();
      mode = ChoosePositionMode.None;
    }

    if (mode != ChoosePositionMode.None)
    {
      // Only the routing title is derived from state that outlives the view; Editor and Api use the layout default.
      if (mode == ChoosePositionMode.Routing)
        updatePositionChooserText(ChoosePositionMode.Routing);
      UiUtils.show(mPointChooser);
      mMapButtonsViewModel.setButtonsHidden(true);
      mRoutingPlanViewModel.setIsPointChooserActive(true);
    }
    else if (isFullscreen())
      setFullscreen(true);
    else
      exitFullscreen();
    if (mOnmapDownloader != null)
      mOnmapDownloader.onResume();

    mNavigationController.refresh();
    refreshLightStatusBar();

    // onRenderingCreated() comes only with a new map engine. This screen may as well get the one that is
    // running already (the map was on the car's display, or the screen was closed and opened again).
    if (app.organicmaps.sdk.Map.isEngineCreated())
    {
      hazardMapLayer().start();
      nearbyMapLayer().start();
    }
    // Re-render hazard pins on app resume (the store may have changed while stopped).
    hazardMapLayer().refresh();
    // SCA-149 wave 4 — same for the nearby fuel/SOS pins.
    nearbyMapLayer().refresh();

    MwmApplication.from(this).getSensorHelper().addListener(this);
  }

  @Override
  protected void onResumeFragments()
  {
    super.onResumeFragments();
    RoutingController.get().restore();
    // A random drive that was found while the app was away.
    if (mRandomDriveFit != null)
      fitRandomDrive();
  }

  @Override
  protected void onPause()
  {
    if (mOnmapDownloader != null)
      mOnmapDownloader.onPause();
    MwmApplication.from(this).getSensorHelper().removeListener(this);
    dismissLocationErrorDialog();
    dismissAlertDialog();
    super.onPause();
  }

  @Override
  protected void onStart()
  {
    RoutingController.get().attach(this);
    super.onStart();

    Framework.nativePlacePageActivationListener(this);
    Framework.nativeSetHasCameraCards(true);
    BookmarkManager.INSTANCE.addLoadingListener(this);
    MwmApplication.from(getApplicationContext()).getIsolinesManager().attach(this::onIsolinesStateChanged);
    updateDrivingOptionCount();
    RoutingController.get().applyPendingRoutingOptions();
    LocationState.nativeSetListener(this);
    MwmApplication.from(this).getLocationHelper().addListener(this);
    mRoadClosureFeeder.refresh(this);
    Utils.keepScreenOn(Config.isKeepScreenOnEnabled() || RoutingController.get().isNavigating(), getWindow());
  }

  @Override
  protected void onStop()
  {
    super.onStop();

    Framework.nativeRemovePlacePageActivationListener(this);
    Framework.nativeSetHasCameraCards(false);
    BookmarkManager.INSTANCE.removeLoadingListener(this);
    MwmApplication.from(this).getLocationHelper().removeListener(this);
    if (mDisplayManager.isDeviceDisplayUsed() && !RoutingController.get().isNavigating())
      LocationState.nativeRemoveListener();
    // Attached unconditionally in onStart()
    RoutingController.get().detach();
    MwmApplication.from(getApplicationContext()).getIsolinesManager().detach();
    Utils.keepScreenOn(false, getWindow());

    final String backUrl = Framework.nativeGetParsedBackUrl();
    if (!TextUtils.isEmpty(backUrl))
      Utils.openUri(this, Uri.parse(backUrl), null);
  }

  @CallSuper
  @Override
  protected void onSafeDestroy()
  {
    super.onSafeDestroy();
    mFreeDriveSpeedPanel.release();
    mLocationPermissionRequest.unregister();
    mLocationPermissionRequest = null;
    mLocationResolutionRequest.unregister();
    mLocationResolutionRequest = null;
    mPostNotificationPermissionRequest.unregister();
    mPostNotificationPermissionRequest = null;
    mPowerSaveSettings.unregister();
    mPowerSaveSettings = null;
    if (mRemoveDisplayListener && !isChangingConfigurations())
      mDisplayManager.removeListener(DisplayType.Device);

    if (mHazardMapLayer != null)
      mHazardMapLayer.stop();
    if (mNearbyMapLayer != null)
      mNearbyMapLayer.stop();
  }

  @Override
  public void onBackPressed()
  {
    if (!handleBackPress())
    {
      try
      {
        super.onBackPressed();
      }
      catch (IllegalStateException e)
      {
        // Sometimes this can be called after onSaveState() for unknown reason.
      }
    }
  }

  /** @return true if the back press was consumed by closing an open panel, menu, or route. */
  @Override
  public boolean handleBackPress()
  {
    final RoutingController routingController = RoutingController.get();
    return (closeBottomSheet(MAIN_MENU_ID) || closeBottomSheet(LAYERS_MENU_ID) || collapseNavMenu() || closePlacePage()
            || closePositionChooser() || closeSearchFragment() || PreviewControl.stop()
            || routingController.resetToPlanningStateIfNavigating()
            || routingController.cancel());
  }

  @Override
  public void onPlacePageActivated(@NonNull PlacePageData data)
  {
    // This will open the place page
    final MapObject mapObject = (MapObject) data;
    CameraCard.separateId(mapObject);
    // A pending "Search an address" / "Pick on map" for Home, Work or Favourite takes this place.
    maybeSavePickedPlace(mapObject);
    mPlacePageViewModel.setMapObject(mapObject);
  }

  @Override
  public void onPlacePageDeactivated()
  {
    if (mPlacePageViewModel.getMapObject().getValue() == null
        || mPlacePageViewModel.getMapObject().getValue().isTrackRecording())
      return;
    closePlacePage();
  }

  @Override
  public void onSwitchFullScreenMode()
  {
    if (mSearchPageViewModel.getSearchEnabled().getValue() == Boolean.TRUE)
      return;

    if (isFullscreen())
      exitFullscreen();
    else
      setFullscreen(true);

    if (isFullscreen())
    {
      closePlacePage();
      // Show the toast every time so that users don't forget and don't get trapped in the FS mode.
      // TODO(pastk): there are better solutions, see https://github.com/organicmaps/organicmaps/issues/9344
      Toast.makeText(this, R.string.long_tap_toast, Toast.LENGTH_LONG).show();
    }
  }

  public void setFullscreen(boolean isFullscreen)
  {
    final RoutingController rc = RoutingController.get();
    if (rc.isNavigating() || rc.isBuilding() || rc.isPlanning())
      return;

    mMapButtonsViewModel.setFullscreen(isFullscreen);
    mMapButtonsViewModel.setButtonsHidden(isFullscreen);
    UiUtils.setFullscreen(this, isFullscreen);
  }

  private void exitFullscreen()
  {
    mMapButtonsViewModel.setFullscreen(false);
    mMapButtonsViewModel.setButtonsHidden(false);
    UiUtils.setFullscreen(this, false);
  }

  private boolean isFullscreen()
  {
    return Boolean.TRUE.equals(mMapButtonsViewModel.getFullscreen().getValue());
  }

  // Light navigation-bar icons can only be requested from API 26 (O). Below that, a transparent bar
  // would leave the default light icons invisible over a light map, so keep the system default there
  // (EdgeToEdge's scrim). From API 26 the bar is transparent and its icons follow the theme.
  private void makeNavigationBarTransparentInLightMode()
  {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O)
      return;
    final boolean isLightMode = !app.organicmaps.sdk.util.Utils.isDarkMode(this);
    final Window window = getWindow();
    window.setNavigationBarColor(Color.TRANSPARENT);
    new WindowInsetsControllerCompat(window, window.getDecorView()).setAppearanceLightNavigationBars(isLightMode);
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q)
      window.setNavigationBarContrastEnforced(false);
  }

  @Override
  public boolean dispatchGenericMotionEvent(MotionEvent event)
  {
    if (event.getActionMasked() == MotionEvent.ACTION_SCROLL)
    {
      int exponent = event.getAxisValue(MotionEvent.AXIS_VSCROLL) < 0 ? -1 : 1;
      Map.onScale(Math.pow(1.7f, exponent), event.getX(), event.getY(), true);
      return true;
    }
    return super.onGenericMotionEvent(event);
  }

  public void customOnNavigateUp()
  {
    // The map screen has no docked side panel to pop, so up-navigation is a no-op here.
  }

  void updateCompassOffset(int offsetY)
  {
    updateCompassOffset(offsetY, -1);
  }

  void updateCompassOffset(int offsetY, int offsetX)
  {
    mMapController.updateCompassOffset(offsetX, offsetY);

    final double north = MwmApplication.from(this).getSensorHelper().getSavedNorth();
    if (!Double.isNaN(north))
      Map.onCompassUpdated(north, true);
  }

  public void onMapBottomButtonsHeightChange(float height)
  {
    updateBottomWidgetsOffset();
  }

  public void updateBottomWidgetsOffset()
  {
    updateBottomWidgetsOffset(-1);
  }

  public void updateBottomWidgetsOffset(int offsetX)
  {
    int offsetY = mNavBarHeight;
    final Float bottomButtonHeight = mMapButtonsViewModel.getBottomButtonsHeight().getValue();
    if (bottomButtonHeight != null)
      offsetY = Math.max(offsetY, bottomButtonHeight.intValue() + mNavBarHeight);
    final View navBottomSheetLineFrame = findViewById(R.id.line_frame);
    final View navBottomSheetNavBar = findViewById(R.id.nav_bottom_sheet_nav_bar);
    if (navBottomSheetLineFrame != null)
      offsetY = Math.max(offsetY, navBottomSheetLineFrame.getHeight() + navBottomSheetNavBar.getHeight());
    if (mDisplayManager.isDeviceDisplayUsed())
    {
      mMapController.updateBottomWidgetsOffset(offsetX, offsetY);
      // The own car stays above the "Radar here" button, which is always over the menu while navigating.
      final int navMenuHeight = getResources().getDimensionPixelSize(R.dimen.nav_menu_height) + mNavBarHeight;
      mMapController.updateMyPositionRoutingOffset(Math.max(offsetY, navMenuHeight)
                                                   + RadarHereButton.getRoomOverNavMenu(getResources()));
    }
  }

  @Override
  public void updateMenu()
  {
    final RoutingController controller = RoutingController.get();

    if (controller.isNavigating())
    {
      mNavigationController.show(true);
      mMapButtonsViewModel.setBottomButtonsHidden(true);
      return;
    }

    if (controller.isPlanning())
    {
      mMapButtonsViewModel.setBottomButtonsHidden(true);
      if (getSupportFragmentManager().findFragmentByTag(RoutingPlanFragment.TAG) == null)
      {
        setRoutingBottomSheetActive(true);
        return;
      }
      mRoutingPlanViewModel.triggerMenuUpdate();
    }
    else
    {
      mMapButtonsViewModel.setBottomButtonsHidden(false);
    }
  }

  public void setRoutingBottomSheetActive(boolean active)
  {
    final FragmentManager fm = getSupportFragmentManager();
    if (active)
    {
      if (fm.findFragmentByTag(RoutingPlanFragment.TAG) == null)
      {
        fm.beginTransaction()
            .replace(R.id.routing_container, new RoutingPlanFragment(), RoutingPlanFragment.TAG)
            .commitNowAllowingStateLoss();
        updateMenu();
      }
    }
    else
    {
      Fragment fragment = fm.findFragmentByTag(RoutingPlanFragment.TAG);
      if (fragment != null)
      {
        fm.beginTransaction().remove(fragment).commitNowAllowingStateLoss();
      }
    }
  }

  @Override
  public void showRoutePlan(boolean show, @Nullable Runnable completionListener)
  {
    if (show)
    {
      setRoutingBottomSheetActive(true);
      if (completionListener != null)
        completionListener.run();
    }
    else
    {
      setRoutingBottomSheetActive(false);
      mRoutingPlanViewModel.setShowRoutingBottomSheet(false);
      if (completionListener != null)
        completionListener.run();
    }
  }

  @Override
  public void showNavigation(boolean show)
  {
    // TODO:
    // mPlacePage.refreshViews();
    mNavigationController.show(show);
    if (mOnmapDownloader != null)
      mOnmapDownloader.updateState(false);
  }

  @Override
  public void updateBuildProgress(int progress, Router router)
  {
    mRoutingPlanViewModel.setBuildProgress(progress, router.ordinal());
  }

  @Override
  public void onStartRouteBuilding()
  {
    closeRouteErrorDialogs();
    Fragment fragment = getSupportFragmentManager().findFragmentByTag(RoutingPlanFragment.TAG);
    if (fragment instanceof RoutingPlanFragment plan)
      plan.onBuildStarted();
  }

  @Override
  public void onNavigationCancelled()
  {
    closeFloatingToolbarsAndPanels();
    ThemeSwitcher.INSTANCE.synchronizeApplicationTheme();
    ThemeSwitcher.INSTANCE.synchronizeMapStyle(this, mMapController.isRenderingActive());
    NavigationService.stopService(this);
    mMapButtonsViewModel.setSearchOption(null);
    mMapButtonsViewModel.setLayoutMode(MapButtonsController.LayoutMode.regular);
    refreshLightStatusBar();
    Utils.keepScreenOn(Config.isKeepScreenOnEnabled(), getWindow());
    // Route cleared -> the hazard layer falls back to showing all radars/cameras in view.
    HazardMapLayer.requestRefresh();
  }

  private void restoreRoutingUI(@NonNull MapButtonsController.LayoutMode layoutMode)
  {
    if (layoutMode == MapButtonsController.LayoutMode.navigation)
    {
      ThemeSwitcher.INSTANCE.synchronizeApplicationTheme();
      ThemeSwitcher.INSTANCE.synchronizeMapStyle(this, mMapController.isRenderingActive());
      Utils.keepScreenOn(true, getWindow());
    }
    mMapButtonsViewModel.setLayoutMode(layoutMode);
    refreshLightStatusBar();
  }

  @Override
  public void onNavigationStarted()
  {
    closeFloatingToolbarsAndPanels();
    ThemeSwitcher.INSTANCE.synchronizeApplicationTheme();
    ThemeSwitcher.INSTANCE.synchronizeMapStyle(this, mMapController.isRenderingActive());
    mMapButtonsViewModel.setLayoutMode(MapButtonsController.LayoutMode.navigation);
    refreshLightStatusBar();

    // Don't start the background navigation service without fine location.
    if (!LocationUtils.checkFineLocationPermission(this))
    {
      Logger.w(LOCATION_TAG, "Permission ACCESS_FINE_LOCATION is not granted, skipping NavigationService");
      return;
    }

    requestPostNotificationsPermission();
    NavigationService.startForegroundService(this);
    Utils.keepScreenOn(true, getWindow());
  }

  @Override
  public void onPlanningCancelled()
  {
    StopAdder.forget();
    closeFloatingToolbarsAndPanels();
    mMapButtonsViewModel.setLayoutMode(MapButtonsController.LayoutMode.regular);
    refreshLightStatusBar();
  }

  @Override
  public void onPlanningStarted()
  {
    closeFloatingToolbarsAndPanels();
    mMapButtonsViewModel.setLayoutMode(MapButtonsController.LayoutMode.planning);
    refreshLightStatusBar();
  }

  @Override
  public void onResetToPlanningState()
  {
    closeFloatingToolbarsAndPanels();
    ThemeSwitcher.INSTANCE.synchronizeApplicationTheme();
    ThemeSwitcher.INSTANCE.synchronizeMapStyle(this, mMapController.isRenderingActive());
    NavigationService.stopService(this);
    mMapButtonsViewModel.setSearchOption(null);
    mMapButtonsViewModel.setLayoutMode(MapButtonsController.LayoutMode.planning);
    refreshLightStatusBar();
    // Back to planning (no active route) -> show all radars/cameras in view.
    HazardMapLayer.requestRefresh();
  }

  @Override
  public void onAddedStop()
  {
    forceCloseSearchFragment();
    closePlacePage();
  }

  @Override
  public void onRemovedStop()
  {
    forceCloseSearchFragment();
    closePlacePage();
  }

  @Override
  public void onStopPointLimitReached()
  {
    Toast.makeText(this, R.string.routing_max_stops_reached, Toast.LENGTH_LONG).show();
  }

  @Override
  public void onPoiPickCompleted()
  {
    forceCloseSearchFragment();
    closePlacePage();
  }

  @Override
  public void onSamePlaceTwiceInARow(boolean hasStops)
  {
    final int message = hasStops ? R.string.scar_plan_route_same_neighbours : R.string.scar_plan_route_same_place;
    Toast.makeText(this, message, Toast.LENGTH_LONG).show();
  }

  @Override
  public void onBuiltRoute()
  {
    // Route (re)built, including a swap of the active alternative. Let the plan screen refresh its ETA bar
    // and route-alternatives row from the newly cached route info.
    Fragment fragment = getSupportFragmentManager().findFragmentByTag(RoutingPlanFragment.TAG);
    if (fragment instanceof RoutingPlanFragment plan)
      plan.onRouteBuilt();
    DriveTools.onRouteBuilt(this);
    if (StopAdder.takeResume())
      // The controller has to finish with this route first.
      app.organicmaps.sdk.util.concurrency.UiThread.runLater(this::resumeAfterAddedStop);
    // Route-aware hazard layer: a route now exists, so restrict radars/cameras to the route.
    HazardMapLayer.requestRefresh();
    // Corridor tiles our backend has no fresh bundle for: get the open radar data directly.
    // A random drive may still be replaced, and not from inside this callback.
    if (mRandomDriveFit == null)
      app.scarpirates.hazards.OpenAreaWorker.fetchRoute(this);
    else
      app.organicmaps.sdk.util.concurrency.UiThread.runLater(this::fitRandomDrive);
  }

  /** A stop added on the way with one tap: nobody should have to press Start again at the wheel. */
  private void resumeAfterAddedStop()
  {
    final RoutingController controller = RoutingController.get();
    if (!controller.isPlanning() || controller.getStartBlocker() != null)
      return;
    closeFloatingPanels();
    setFullscreen(false);
    controller.start();
  }

  @Override
  public void onExtraRouteAdded()
  {
    if (getSupportFragmentManager().findFragmentByTag(RoutingPlanFragment.TAG) instanceof RoutingPlanFragment plan)
      plan.onExtraRouteAdded();
  }

  @Override
  public void onRouteTimesChanged()
  {
    if (getSupportFragmentManager().findFragmentByTag(RoutingPlanFragment.TAG) instanceof RoutingPlanFragment plan)
      plan.onRouteBuilt();
  }

  @Override
  public void onRouteHeightsReady()
  {
    if (getSupportFragmentManager().findFragmentByTag(RoutingPlanFragment.TAG) instanceof RoutingPlanFragment plan)
      plan.onRouteHeightsReady();
  }

  /** A question about an earlier route has no meaning any more, and answering it could cancel the new one. */
  private void closeRouteErrorDialogs()
  {
    for (final Fragment fragment : getSupportFragmentManager().getFragments())
      if (fragment instanceof RoutingErrorDialogFragment dialog)
        dialog.dismissAllowingStateLoss();
  }

  @Override
  public void onCommonBuildError(int lastResultCode, @NonNull String[] lastMissingMaps)
  {
    StopAdder.forget();
    // Missing maps are also told of after a route that was found; that one stays.
    final boolean isRouteFound = lastResultCode == ResultCodes.NEED_MORE_MAPS && RoutingController.get().isBuilt();
    if (!isRouteFound && undoRandomDriveCorrection())
      return;
    closeRouteErrorDialogs();
    RoutingErrorDialogFragment fragment = RoutingErrorDialogFragment.create(
        getSupportFragmentManager().getFragmentFactory(), getApplicationContext(), lastResultCode, lastMissingMaps);
    fragment.show(getSupportFragmentManager(), RoutingErrorDialogFragment.class.getSimpleName());
  }

  @Override
  public void onDrivingOptionsBuildError()
  {
    StopAdder.forget();
    if (undoRandomDriveCorrection())
      return;
    mRoutingPlanViewModel.triggerDrivingOptionsError();
  }
  @Override
  public void onDrivingOptionsWarning()
  {
    // The route built, but the engine flagged roads the user may want to avoid (tolls, ferries, etc.).
    Logger.i(TAG, "Driving options warning: the built route uses roads that could be avoided");
  }

  public boolean showRoutingDisclaimer()
  {
    if (Config.isRoutingDisclaimerAccepted())
      return true;

    final StringBuilder builder = new StringBuilder();
    for (int resId :
         new int[] {R.string.dialog_routing_disclaimer_priority, R.string.dialog_routing_disclaimer_precision,
                    R.string.dialog_routing_disclaimer_recommendations, R.string.dialog_routing_disclaimer_borders,
                    R.string.dialog_routing_disclaimer_beware})
      builder.append(getString(resId)).append("\n\n");

    dismissAlertDialog();
    mAlertDialog = new MaterialAlertDialogBuilder(this, R.style.MwmTheme_AlertDialog)
                       .setTitle(R.string.dialog_routing_disclaimer_title)
                       .setMessage(builder.toString())
                       .setCancelable(false)
                       .setNegativeButton(R.string.decline, null)
                       .setPositiveButton(R.string.accept,
                                          (dlg, which) -> {
                                            Config.acceptRoutingDisclaimer();
                                            closeFloatingPanels();
                                            setFullscreen(false);
                                            RoutingController.get().start();
                                          })
                       .setOnDismissListener(dialog -> mAlertDialog = null)
                       .show();

    return false;
  }

  @Override
  public boolean showStartPointNotice()
  {
    final RoutingController controller = RoutingController.get();

    // S - start, F - finish, L - my position
    // -S-F-L -> Start
    // -S-F+L -> Finish
    // -S+F-L -> Start
    // -S+F+L -> Start + Use
    // +S-F-L -> Finish
    // +S-F+L -> Finish
    // +S+F-L -> Hide
    // +S+F+L -> Hide
    final MapObject myPosition = MwmApplication.from(this).getLocationHelper().getMyPosition();
    if (myPosition != null && controller.getEndPoint() == null)
      return false;
    if (controller.getStartPoint() == null)
      return false;
    if (controller.getEndPoint() == null)
      return false;

    final MapObject startPoint = Objects.requireNonNull(controller.getStartPoint());
    if (startPoint.isMyPosition())
      return true;

    final MapObject endPoint = Objects.requireNonNull(controller.getEndPoint());
    final MaterialAlertDialogBuilder builder = new MaterialAlertDialogBuilder(this, R.style.MwmTheme_AlertDialog)
        .setTitle(R.string.p2p_only_from_current)
        .setMessage(R.string.p2p_reroute_from_current)
        .setCancelable(false)
        .setNegativeButton(R.string.cancel, null)
        .setPositiveButton(R.string.ok, endPoint.isMyPosition() ?
            (dialog, which) -> controller.swapPoints() :
            (dialog, which) -> {
              // The current location may change, or first become known, while this dialog is still shown on the screen.
              final MapObject currentPosition = MwmApplication.from(this).getLocationHelper().getMyPosition();
              if (currentPosition == null)
                Toast.makeText(this, R.string.scar_places_no_location, Toast.LENGTH_SHORT).show();
              else
                controller.setStartPoint(currentPosition);
            }
        )
        .setOnDismissListener(dialog -> mAlertDialog = null);
    dismissAlertDialog();
    mAlertDialog = builder.show();
    return false;
  }

  @Override
  public void onMyPositionModeChanged(int newMode)
  {
    Logger.d(LOCATION_TAG, "newMode = " + LocationState.nameOf(newMode));
    mMapButtonsViewModel.setMyPositionMode(newMode);
    RoutingController controller = RoutingController.get();
    if (controller.isPlanning() || controller.isBuilding() || controller.isErrorEncountered())
      mRoutingPlanViewModel.triggerMenuUpdate();

    final LocationHelper locationHelper = MwmApplication.from(this).getLocationHelper();

    // Check if location was disabled by the user.
    if (LocationState.getMode() == LocationState.NOT_FOLLOW_NO_POSITION)
    {
      Logger.i(LOCATION_TAG, "Location updates are stopped by the user manually.");
      if (locationHelper.isActive())
        locationHelper.stop();
      return;
    }

    // Check for any location permissions.
    if (!LocationUtils.checkLocationPermission(this))
    {
      Logger.w(LOCATION_TAG, "Permissions ACCESS_COARSE_LOCATION and ACCESS_FINE_LOCATION are not granted");
      // Calls onMyPositionModeChanged(NOT_FOLLOW_NO_POSITION).
      LocationState.nativeOnLocationError(LocationState.ERROR_DENIED);

      Logger.i(LOCATION_TAG, "Requesting ACCESS_FINE_LOCATION + ACCESS_FINE_LOCATION permissions");
      dismissLocationErrorDialog();
      mLocationPermissionRequest.launch(new String[] {ACCESS_COARSE_LOCATION, ACCESS_FINE_LOCATION});
      return;
    }

    locationHelper.restartWithNewMode();

    if ((newMode == FOLLOW || newMode == FOLLOW_AND_ROTATE) && !LocationUtils.checkFineLocationPermission(this))
    {
      // Try to optimistically request FINE permission for FOLLOW and FOLLOW_AND_ROTATE modes.
      Logger.i(LOCATION_TAG, "Requesting ACCESS_FINE_LOCATION permission for " + LocationState.nameOf(newMode));
      dismissLocationErrorDialog();
      mLocationPermissionRequest.launch(new String[] {ACCESS_COARSE_LOCATION, ACCESS_FINE_LOCATION});
    }
  }

  /**
   * Dismiss the active modal dialog from the screen, if any.
   */
  private void dismissAlertDialog()
  {
    if (mAlertDialog != null && mAlertDialog.isShowing())
      mAlertDialog.dismiss();
    mAlertDialog = null;
  }

  /**
   * Dismiss location error dialog from the screen, if any.
   */
  private void dismissLocationErrorDialog()
  {
    if (mLocationErrorDialog != null && mLocationErrorDialog.isShowing())
      mLocationErrorDialog.dismiss();
    mLocationErrorDialog = null;
  }

  /**
   * Called when location is updated.
   * @param location new location
   */
  @Override
  @UiThread
  public void onLocationUpdated(@NonNull Location location)
  {
    dismissLocationErrorDialog();

    final RoutingController routing = RoutingController.get();
    mFreeDriveSpeedPanel.update(findViewById(R.id.free_drive_speed), location, routing.isNavigating(),
                                new HazardSettings(this).isVoiceEnabled());
    mRoadClosureFeeder.onLocationUpdated(this);
    DriveCards.onLocation(this, location);
    if (!routing.isNavigating())
      return;

    mNavigationController.update(Framework.nativeGetRouteFollowingInfo());
  }

  @Override
  @UiThread
  public void onLocationUpdateTimeout()
  {
    requestBatterySaverPermission();
  }

  /**
   * Called when compass data is updated.
   * @param north offset from the north
   */
  @Override
  @UiThread
  public void onCompassUpdated(double north)
  {
    Map.onCompassUpdated(north, false);
  }

  @Override
  @UiThread
  public void onCompassCalibrationRecommended()
  {
    Toast.makeText(this, getString(R.string.compass_calibration_recommended), Toast.LENGTH_LONG).show();
  }

  @Override
  @UiThread
  public void onCompassCalibrationRequired()
  {
    Toast.makeText(this, getString(R.string.compass_calibration_required), Toast.LENGTH_LONG).show();
  }

  /**
   * Request POST_NOTIFICATIONS permission.
   */
  public void requestPostNotificationsPermission()
  {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU
        || ActivityCompat.checkSelfPermission(this, POST_NOTIFICATIONS) == PERMISSION_GRANTED)
    {
      Logger.i(TAG, "Permissions POST_NOTIFICATIONS is granted");
      return;
    }

    Logger.i(TAG, "Requesting POST_NOTIFICATIONS permission");
    mPostNotificationPermissionRequest.launch(POST_NOTIFICATIONS);
  }

  /**
   * Called on the result of the system location dialog.
   * @param permissions permissions granted or refused.
   */
  @UiThread
  private void onLocationPermissionsResult(java.util.Map<String, Boolean> permissions)
  {
    // Print permissions that have been granted or refused.
    for (java.util.Map.Entry<String, Boolean> entry : permissions.entrySet())
    {
      final String permission = entry.getKey().substring(entry.getKey().lastIndexOf('.') + 1);
      if (entry.getValue())
        Logger.i(LOCATION_TAG, "Permission " + permission + " has been granted");
      else
        Logger.w(LOCATION_TAG, "Permission " + permission + " has been refused");
    }

    boolean requestedForRecording = mLocationPermissionRequestedForRecording;
    mLocationPermissionRequestedForRecording = false;
    if (LocationUtils.checkLocationPermission(this))
    {
      final boolean hasFineLocationPermission = LocationUtils.checkFineLocationPermission(this);

      if (LocationState.getMode() == LocationState.NOT_FOLLOW_NO_POSITION)
        LocationState.nativeSwitchToNextMode();

      if (requestedForRecording && hasFineLocationPermission)
        startTrackRecording();

      if (hasFineLocationPermission)
      {
        Logger.i(LOCATION_TAG, "ACCESS_FINE_LOCATION permission granted");
      }
      else
      {
        Logger.w(LOCATION_TAG, "Only ACCESS_COARSE_LOCATION permission granted");
        if (mLocationErrorDialog != null && mLocationErrorDialog.isShowing())
        {
          Logger.w(LOCATION_TAG, "Don't show 'Precise Location denied' dialog because another dialog is in progress");
          return;
        }
        if (!mPreciseLocationDialogShown)
        {
          mPreciseLocationDialogShown = true;
          final MaterialAlertDialogBuilder builder =
              new MaterialAlertDialogBuilder(this, R.style.MwmTheme_AlertDialog)
                  .setTitle("⚠ " + getString(R.string.limited_accuracy))
                  .setMessage(R.string.precise_location_is_disabled_long_text)
                  .setNegativeButton(R.string.close, (dialog, which) -> dialog.dismiss())
                  .setCancelable(true)
                  .setOnDismissListener(dialog -> mLocationErrorDialog = null);
          final Intent intent = Utils.makeSystemLocationSettingIntent(this);
          if (intent != null)
          {
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            intent.addFlags(Intent.FLAG_ACTIVITY_NO_HISTORY);
            intent.addFlags(Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS);
            builder.setPositiveButton(R.string.location_settings, (dialog, which) -> startActivity(intent));
          }
          mLocationErrorDialog = builder.show();
        }
        else
        {
          Toast.makeText(this, R.string.precise_location_is_disabled_long_text, Toast.LENGTH_LONG).show();
        }
      }
      return;
    }

    Logger.w(LOCATION_TAG, "Permissions ACCESS_COARSE_LOCATION and ACCESS_FINE_LOCATION have been refused");
    // Calls onMyPositionModeChanged(NOT_FOLLOW_NO_POSITION).
    LocationState.nativeOnLocationError(LocationState.ERROR_DENIED);

    if (mLocationErrorDialog != null && mLocationErrorDialog.isShowing())
    {
      Logger.w(LOCATION_TAG, "Don't show 'location denied' error dialog because another dialog is in progress");
      return;
    }

    mLocationErrorDialog = new MaterialAlertDialogBuilder(this, R.style.MwmTheme_AlertDialog)
                               .setTitle(R.string.enable_location_services)
                               .setMessage(R.string.location_is_disabled_long_text)
                               .setOnDismissListener(dialog -> mLocationErrorDialog = null)
                               .setNegativeButton(R.string.close, null)
                               .show();
  }

  /**
   * Called on the result of the POST_NOTIFICATIONS request.
   * @param granted true if permission has been granted.
   */
  @UiThread
  private void onPostNotificationPermissionResult(boolean granted)
  {
    if (granted)
      Logger.i(TAG, "Permission POST_NOTIFICATIONS has been granted");
    else
      Logger.w(TAG, "Permission POST_NOTIFICATIONS has been refused");
  }

  @UiThread
  private void onPowerSaveResult(@NonNull ActivityResult result)
  {
    if (!PowerManagment.isSystemPowerSaveMode(this))
      Logger.i(POWER_MANAGEMENT_TAG, "Power Save mode has been disabled on the device");
    else
      Logger.w(POWER_MANAGEMENT_TAG, "Power Save mode wasn't disabled on the device");
  }

  /**
   * Called by GoogleFusedLocationProvider to request to GPS and/or Wi-Fi.
   * @param pendingIntent an intent to launch.
   */
  @Override
  @UiThread
  public void onLocationResolutionRequired(@NonNull PendingIntent pendingIntent)
  {
    Logger.d(LOCATION_TAG);

    // Cancel our dialog in favor of system dialog.
    dismissLocationErrorDialog();

    // Launch system permission resolution dialog.
    Logger.i(LOCATION_TAG, "Starting location resolution dialog");
    IntentSenderRequest intentSenderRequest = new IntentSenderRequest.Builder(pendingIntent.getIntentSender()).build();
    mLocationResolutionRequest.launch(intentSenderRequest);
  }

  /**
   * Triggered by onLocationResolutionRequired().
   * @param result invocation result.
   */
  @UiThread
  private void onLocationResolutionResult(@NonNull ActivityResult result)
  {
    final int resultCode = result.getResultCode();
    Logger.d(LOCATION_TAG, "resultCode = " + resultCode);

    if (resultCode != Activity.RESULT_OK)
    {
      Logger.w(LOCATION_TAG, "Location resolution has been refused");
      // Calls onMyPositionModeChanged(NOT_FOLLOW_NO_POSITION).
      LocationState.nativeOnLocationError(LocationState.ERROR_GPS_OFF);
      return;
    }

    Logger.i(LOCATION_TAG, "Location resolution has been granted, restarting location");
    if (LocationState.getMode() == LocationState.NOT_FOLLOW_NO_POSITION)
    {
      // Calls onMyPositionModeChanged(PENDING_POSITION).
      LocationState.nativeSwitchToNextMode();
    }
  }

  /**
   * Called by AndroidNativeLocationProvider when no suitable location methods are available.
   */
  @Override
  @UiThread
  public void onLocationDisabled()
  {
    Logger.d(LOCATION_TAG, "settings = " + LocationUtils.areLocationServicesTurnedOn(this));

    // Calls onMyPositionModeChanged(NOT_FOLLOW_NO_POSITION).
    LocationState.nativeOnLocationError(LocationState.ERROR_GPS_OFF);

    if (mLocationErrorDialog != null && mLocationErrorDialog.isShowing())
    {
      Logger.d(LOCATION_TAG, "Don't show 'location disabled' error dialog because another dialog is in progress");
      return;
    }

    final MaterialAlertDialogBuilder builder = new MaterialAlertDialogBuilder(this, R.style.MwmTheme_AlertDialog)
                                                   .setTitle(R.string.enable_location_services)
                                                   .setMessage(R.string.location_is_disabled_long_text)
                                                   .setOnDismissListener(dialog -> mLocationErrorDialog = null)
                                                   .setNegativeButton(R.string.close, null);
    final Intent intent = Utils.makeSystemLocationSettingIntent(this);
    if (intent != null)
    {
      intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
      intent.addFlags(Intent.FLAG_ACTIVITY_NO_HISTORY);
      intent.addFlags(Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS);
      builder.setPositiveButton(R.string.location_settings, (dialog, which) -> startActivity(intent));
    }
    mLocationErrorDialog = builder.show();
  }

  private boolean requestBatterySaverPermission()
  {
    if (!PowerManagment.isSystemPowerSaveMode(this))
    {
      Logger.i(POWER_MANAGEMENT_TAG, "Power Save mode is disabled on the device");
      return true;
    }
    Logger.w(POWER_MANAGEMENT_TAG, "Power Save mode is enabled on the device");

    if (mPowerSaveDisclaimerShown)
    {
      Logger.i(POWER_MANAGEMENT_TAG, "The Power Save disclaimer has been already shown in this session");
      return true;
    }

    // TODO (rtsisyk): re-enable this new dialog for all cases after testing on the track recorder.
    if (!TrackRecorder.nativeIsTrackRecordingEnabled())
      return true;

    final Intent intent = PowerManagment.makeSystemPowerSaveSettingIntent(this);
    if (intent == null)
    {
      Logger.w(POWER_MANAGEMENT_TAG, "No known way to launch the system Power Save settings");
      return true;
    }

    dismissAlertDialog();
    final MaterialAlertDialogBuilder builder =
        new MaterialAlertDialogBuilder(this, R.style.MwmTheme_AlertDialog)
            .setTitle(R.string.current_location_unknown_error_title)
            .setCancelable(true)
            .setMessage(R.string.power_save_dialog_summary)
            .setNegativeButton(R.string.not_now,
                               (dialog, which) -> {
                                 Logger.d(POWER_MANAGEMENT_TAG, "The Power Save disclaimer was ignored");
                                 mPowerSaveDisclaimerShown = true;
                               })
            .setOnDismissListener(dialog -> mAlertDialog = null)
            .setPositiveButton(R.string.settings, (dlg, which) -> {
              Logger.d(POWER_MANAGEMENT_TAG, "Launching the system Power Save settings");
              mPowerSaveDisclaimerShown = true;
              mPowerSaveSettings.launch(intent);
            });
    Logger.d(POWER_MANAGEMENT_TAG, "Displaying the Power Save disclaimer");
    mAlertDialog = builder.show();
    return false;
  }

  private void showBookmarksFileError(@NonNull String message)
  {
    dismissAlertDialog();
    final String title = getString(R.string.load_kmz_title);
    final MaterialAlertDialogBuilder builder = new MaterialAlertDialogBuilder(this, R.style.MwmTheme_AlertDialog)
                                                   .setTitle(title)
                                                   .setMessage(message)
                                                   .setPositiveButton(R.string.ok, null)
                                                   .setOnDismissListener(dialog -> mAlertDialog = null);
    if (!BuildConfig.SUPPORT_MAIL.isEmpty())
      builder.setNegativeButton(R.string.report_a_bug,
                                (dialog, which) -> Utils.sendBugReport(mShareLauncher, this, title, message));
    mAlertDialog = builder.show();
  }

  @Override
  public void onBookmarksFileUnsupported(@NonNull Uri uri)
  {
    showBookmarksFileError(getString(R.string.unknown_file_type, uri));
  }

  @Override
  public void onBookmarksFileDownloadFailed(@NonNull Uri uri, @NonNull String error)
  {
    showBookmarksFileError(getString(R.string.failed_to_open_file, uri, error));
  }

  @Override
  public void onBookmarksFileImportSuccessful()
  {
    Utils.showSnackbar(this, findViewById(R.id.coordinator), R.string.load_kmz_successful);
  }

  @Override
  public void onBookmarksFileImportFailed()
  {
    dismissAlertDialog();
    mAlertDialog = new MaterialAlertDialogBuilder(this, R.style.MwmTheme_AlertDialog)
                       .setTitle(R.string.load_kmz_title)
                       .setMessage(R.string.load_kmz_failed)
                       .setPositiveButton(R.string.ok, null)
                       .setOnDismissListener(dialog -> mAlertDialog = null)
                       .show();
  }

  @Override
  public boolean onKeyUp(int keyCode, KeyEvent event)
  {
    switch (keyCode)
    {
    case KeyEvent.KEYCODE_DPAD_DOWN: Map.zoomOut(); return true;
    case KeyEvent.KEYCODE_DPAD_UP: Map.zoomIn(); return true;
    case KeyEvent.KEYCODE_ESCAPE:
      final Intent currIntent = getIntent();
      final String backUrl = Framework.nativeGetParsedBackUrl();
      if (TextUtils.isEmpty(backUrl) || (currIntent != null && Factory.isStartedForApiResult(currIntent)))
      {
        finish();
        return true;
      }
      return super.onKeyUp(keyCode, event);
    default: return super.onKeyUp(keyCode, event);
    }
  }

  public void onAddPlaceOptionSelected()
  {
    closeFloatingPanels();
    showPositionChooserForEditor(false, false);
  }

  public void onDownloadMapsOptionSelected()
  {
    RoutingController.get().cancel();
    closeFloatingPanels();
    showDownloader(false);
  }

  public void onDonateOptionSelected()
  {
    Utils.openUrl(this, mDonatesUrl);
    Framework.nativeDidShowDonationPage();
  }

  public void onSettingsOptionSelected()
  {
    Intent intent = new Intent(this, SettingsActivity.class);
    closeFloatingPanels();
    startActivity(intent);
  }

  private void openVoiceInstructionsSettings()
  {
    SettingsActivity.startForVoiceInstructions(this);
  }

  private boolean startTrackRecording()
  {
    if (!LocationUtils.checkFineLocationPermission(this))
    {
      Logger.i(TAG, "Location permission not granted");
      // This variable is a simple hack to re initiate the flow
      // according to action of user. Calling it hack because we are avoiding
      // creation of new methods by using this variable.
      mLocationPermissionRequestedForRecording = true;
      mLocationPermissionRequest.launch(new String[] {ACCESS_COARSE_LOCATION, ACCESS_FINE_LOCATION});
      return false;
    }

    requestPostNotificationsPermission();

    if (mCurrentWindowInsets != null)
    {
      final int offset = mCurrentWindowInsets.getInsets(WindowInsetsCompat.Type.systemBars()).top;
      updateCompassOffset(offset + dimen(this, R.dimen.map_button_size));
    }
    Toast.makeText(this, R.string.track_recording, Toast.LENGTH_SHORT).show();
    TrackRecordingService.startForegroundService(getApplicationContext());
    mMapButtonsViewModel.setTrackRecorderState(true);
    return true;
  }

  private void stopTrackRecording()
  {
    if (mCurrentWindowInsets != null)
    {
      final int offsetY = mCurrentWindowInsets.getInsets(WindowInsetsCompat.Type.systemBars()).top;
      final int offsetX = mCurrentWindowInsets.getInsets(WindowInsetsCompat.Type.systemBars()).right;
      updateCompassOffset(offsetY, offsetX);
    }
    // Reset the state before stopping the service: its observer re-enters this method while the state is on.
    mMapButtonsViewModel.setTrackRecorderState(false);
    TrackRecordingService.stopService(getApplicationContext());
    closeBottomSheet(MAIN_MENU_ID);
    if (mPlacePageViewModel.getMapObject().getValue() != null
        && mPlacePageViewModel.getMapObject().getValue().isTrackRecording())
      closePlacePage();
  }

  private void saveAndStopTrackRecording()
  {
    TrackRecorder.saveAndStop();
    stopTrackRecording();
  }

  private void onTrackRecordingOptionSelected()
  {
    if (TrackRecorder.nativeIsTrackRecordingEnabled())
      toggleTrackRecordingPP();
    else
      startTrackRecording();
  }

  private void toggleTrackRecordingPP()
  {
    if (mPlacePageViewModel.getMapObject().getValue() != null
        && mPlacePageViewModel.getMapObject().getValue().isTrackRecording())
      mPlacePageViewModel.setMapObject(null);
    else
    {
      String title = StringUtils.nativeFormatDistance(0).toString(this) + " • "
                   + Utils.formatRoutingTime(this, 0, R.dimen.text_size_body_3);
      mPlacePageViewModel.setMapObject(new TrackRecording(title, getString(R.string.track_recording_title)));
    }
  }

  public void onShareLocationOptionSelected()
  {
    closeFloatingPanels();
    shareMyLocation();
  }

  /** SCA-54 Rev 3 §3.4 — the "Map layers" menu row opens the layers sheet. */
  public void onMapLayersOptionSelected()
  {
    closeFloatingPanels();
    toggleMapLayerBottomSheet();
  }

  @Override
  @Nullable
  public ArrayList<MenuBottomSheetItem> getMenuBottomSheetItems(String id)
  {
    if (id.equals(MAIN_MENU_ID))
    {
      ArrayList<MenuBottomSheetItem> items = new ArrayList<>();
      // Plan a route between any two places: neither end has to be the current position.
      items.add(new MenuBottomSheetItem(R.string.scar_plan_route, R.drawable.ic_manage_route,
                                        this::onPlanRouteOptionSelected));
      items.add(new MenuBottomSheetItem(R.string.placepage_add_place_button, R.drawable.ic_plus,
                                        this::onAddPlaceOptionSelected));
      items.add(new MenuBottomSheetItem(R.string.download_maps, R.drawable.ic_download, getDownloadMapsCounter(),
                                        this::onDownloadMapsOptionSelected));
      mDonatesUrl = Utils.getDonateUrl(getApplicationContext());
      if (!TextUtils.isEmpty(mDonatesUrl))
        items.add(new MenuBottomSheetItem(R.string.donate, R.drawable.ic_donate, this::onDonateOptionSelected));
      items.add(new MenuBottomSheetItem(R.string.settings, R.drawable.ic_settings, this::onSettingsOptionSelected));
      items.add(new MenuBottomSheetItem(R.string.start_track_recording, R.drawable.ic_track_recording_off, -1,
                                        this::onTrackRecordingOptionSelected));
      items.add(new MenuBottomSheetItem(R.string.share_my_location, R.drawable.ic_share,
                                        this::onShareLocationOptionSelected));
      // SCA-54 Rev 3 §3.4 — the layers FAB has moved off the map into the menu.
      items.add(new MenuBottomSheetItem(R.string.scar_map_layers, R.drawable.ic_layers,
                                        this::onMapLayersOptionSelected));
      // SCA-180 Rev 3 §R6 — the map type (Auto/Day/Night) control.
      items.add(new MenuBottomSheetItem(R.string.scar_map_type, R.drawable.ic_scar_dark_mode,
                                        this::onMapTypeOptionSelected));
      // SCA-306 / SCA-309 — Random Drive: a Fun/Relaxing round-trip loop from the current position.
      items.add(new MenuBottomSheetItem(R.string.scar_random_drive, R.drawable.ic_scar_random_drive,
                                        this::onRandomDriveOptionSelected));
      return items;
    }
    if (id.equals(HAZARD_REPORT_ID))
      return buildHazardCategoryItems();
    if (id.equals(HAZARD_REPORT_SUBTYPE_ID))
      return buildHazardSubtypeItems();
    if (id.equals(HAZARD_REPORT_CONFIRM_ID))
      return buildHazardConfirmItems();
    if (id.equals(PARKING_ID))
      return buildParkingItems();
    if (id.equals(SAVED_PLACES_ID))
      return buildSavedPlacesItems();
    if (id.equals(MAP_TYPE_ID))
      return buildMapTypeItems();
    if (id.equals(RANDOM_DRIVE_ID))
      return buildRandomDriveStyleItems();
    if (id.equals(RANDOM_DRIVE_DURATION_ID))
      return buildRandomDriveDurationItems();
    return null;
  }

  /**
   * Opens the route plan with both the start and the destination empty, so the driver can pick each
   * of them (search, saved place, point on the map or the current location).
   */
  public void onPlanRouteOptionSelected()
  {
    planRoute(null, null);
  }

  /** Opens the route plan with the given ends. Navigation is started by the driver only. */
  public void planRoute(@Nullable MapObject start, @Nullable MapObject finish)
  {
    closeFloatingPanels();
    if (isFullscreen())
      exitFullscreen();
    RoutingController.get().prepare(start, finish, Router.Vehicle);
  }

  /** SCA-180 Rev 3 §R6 — opens the map type (Auto/Day/Night) sheet. */
  public void onMapTypeOptionSelected()
  {
    closeFloatingPanels();
    showBottomSheet(MAP_TYPE_ID);
  }

  /** SCA-180 Rev 3 §R6 — Auto/Day/Night rows wired to {@link ThemeSwitcher} via Config.UiTheme. */
  @NonNull
  private ArrayList<MenuBottomSheetItem> buildMapTypeItems()
  {
    final ArrayList<MenuBottomSheetItem> items = new ArrayList<>();
    items.add(new MenuBottomSheetItem(R.string.scar_map_type_auto, R.drawable.ic_scar_theme_auto,
                                      () -> applyMapType(Config.UiTheme.SYSTEM)));
    items.add(new MenuBottomSheetItem(R.string.scar_map_type_day, R.drawable.ic_scar_light_mode,
                                      () -> applyMapType(Config.UiTheme.LIGHT)));
    items.add(new MenuBottomSheetItem(R.string.scar_map_type_night, R.drawable.ic_scar_dark_mode,
                                      () -> applyMapType(Config.UiTheme.DARK)));
    return items;
  }

  /** Persists the chosen map type and re-applies the application + map theme immediately. */
  private void applyMapType(@NonNull Config.UiTheme theme)
  {
    Config.UiTheme.setUiThemePreference(theme);
    ThemeSwitcher.INSTANCE.synchronizeApplicationTheme();
    ThemeSwitcher.INSTANCE.synchronizeMapStyle(this, mMapController.isRenderingActive());
    final int labelRes = switch (theme)
    {
      case LIGHT -> R.string.scar_map_type_day;
      case DARK -> R.string.scar_map_type_night;
      default -> R.string.scar_map_type_auto;
    };
    closeFloatingPanels();
    Toast.makeText(this, getString(R.string.scar_map_type_applied, getString(labelRes)), Toast.LENGTH_SHORT).show();
  }

  /** SCA-149 wave 3b — the parking sheet: save a spot, or go to / clear the remembered one. */
  @NonNull
  private ArrayList<MenuBottomSheetItem> buildParkingItems()
  {
    final ArrayList<MenuBottomSheetItem> items = new ArrayList<>();
    final ParkingSpot spot = parkingSpotManager().current();
    if (spot == null)
      items.add(new MenuBottomSheetItem(R.string.scar_parking_save, R.drawable.ic_scar_parking,
                                        this::saveParkingSpotHere));
    else
    {
      items.add(new MenuBottomSheetItem(R.string.scar_parking_go, R.drawable.ic_scar_parking,
                                        () -> showParkingSpotOnMap(spot)));
      items.add(new MenuBottomSheetItem(R.string.scar_parking_clear, R.drawable.ic_delete,
                                        this::clearParkingSpot));
    }
    return items;
  }

  /** Opens the parking save/clear sheet (the blue parking FAB). */
  public void showParkingSheet()
  {
    closeFloatingPanels();
    showBottomSheet(PARKING_ID);
  }

  /** Remembers the current position as the parking spot and drops a marker on the map. */
  private void saveParkingSpotHere()
  {
    final LocationHelper locationHelper = MwmApplication.from(this).getLocationHelper();
    final Location loc = locationHelper.getSavedLocation();
    final double lat;
    final double lon;
    if (loc != null)
    {
      lat = loc.getLatitude();
      lon = loc.getLongitude();
    }
    else
    {
      final MapObject myPosition = locationHelper.getMyPosition();
      if (myPosition == null)
      {
        // No fix yet: inventing a position would remember the wrong place.
        Toast.makeText(this, R.string.scar_parking_no_location, Toast.LENGTH_SHORT).show();
        return;
      }
      lat = myPosition.getLat();
      lon = myPosition.getLon();
    }
    parkingSpotManager().remember(lat, lon);
    ParkingMapLayer.show(lat, lon);
    Toast.makeText(this, R.string.scar_parking_saved, Toast.LENGTH_SHORT).show();
  }

  /** Forgets the parking spot and removes its marker. */
  private void clearParkingSpot()
  {
    parkingSpotManager().clear();
    ParkingMapLayer.hide();
    Toast.makeText(this, R.string.scar_parking_cleared, Toast.LENGTH_SHORT).show();
  }

  /** Recenters the map on the remembered parking spot. */
  private void showParkingSpotOnMap(@NonNull ParkingSpot spot)
  {
    Framework.nativeZoomToPoint(spot.getLatitude(), spot.getLongitude(), 16, true);
  }

  // ---- SCA-149 wave 3c-b: Home/Work saved places --------------------------------------------

  /** The place whose set-up sheet is open (or whose address/map pick is pending). */
  @Nullable
  private PlaceKind mPlaceSetupKind;
  /** The place the next chosen search result or map place becomes, and when that was armed. */
  @Nullable
  private PlaceKind mPendingPlacePick;
  private long mPendingPlacePickAt;

  /**
   * A tap on the Home, Work or Favourite button: route there at once from the current position,
   * or open the set-up when the place is not set yet.
   */
  public void onPlaceButtonTap(@NonNull PlaceKind kind)
  {
    final SavedPlace place = savedPlaceManager().get(kind);
    if (PlaceButtons.onTap(place) == PlaceButtons.TapAction.ROUTE)
      navigateToPlace(kind);
    else
      showPlaceSetup(kind);
  }

  /** A long press: change the place's address or remove it. */
  public void showPlaceSetup(@NonNull PlaceKind kind)
  {
    closeFloatingPanels();
    mPlaceSetupKind = kind;
    final boolean isSet = savedPlaceManager().has(kind);
    final String title = getString(isSet ? R.string.scar_place_change_title : R.string.scar_place_setup_title,
                                   placeName(kind));
    MenuBottomSheetFragment.newInstance(SAVED_PLACES_ID, title).show(getSupportFragmentManager(), SAVED_PLACES_ID);
  }

  /** The set-up sheet: search an address, use the current location, pick on the map (and remove). */
  @NonNull
  private ArrayList<MenuBottomSheetItem> buildSavedPlacesItems()
  {
    final ArrayList<MenuBottomSheetItem> items = new ArrayList<>();
    final PlaceKind kind = mPlaceSetupKind;
    if (kind == null)
      return items;
    for (PlaceButtons.Option option : PlaceButtons.options(savedPlaceManager().get(kind)))
    {
      switch (option)
      {
      case SEARCH_ADDRESS ->
        items.add(new MenuBottomSheetItem(R.string.scar_place_search_address, R.drawable.ic_search,
                                          () -> armPlacePick(kind, true)));
      case CURRENT_LOCATION ->
        items.add(new MenuBottomSheetItem(R.string.scar_place_use_current, R.drawable.ic_location_crosshair,
                                          () -> savePlaceHere(kind)));
      case PICK_ON_MAP ->
        items.add(new MenuBottomSheetItem(R.string.scar_place_pick_on_map, R.drawable.ic_scar_pick_on_map,
                                          () -> armPlacePick(kind, false)));
      case REMOVE ->
        items.add(new MenuBottomSheetItem(R.string.scar_place_remove, R.drawable.ic_delete, () -> clearPlace(kind)));
      }
    }
    return items;
  }

  /** The next search result or map place the driver chooses becomes [kind]. */
  private void armPlacePick(@NonNull PlaceKind kind, boolean openSearch)
  {
    mPendingPlacePick = kind;
    mPendingPlacePickAt = System.currentTimeMillis();
    Toast.makeText(this, getString(R.string.scar_place_pick_prompt, placeName(kind)), Toast.LENGTH_LONG).show();
    if (openSearch)
      showSearch("");
  }

  /** Called when a place is selected on the map; saves it if an address/map pick is pending. */
  private void maybeSavePickedPlace(@NonNull MapObject mapObject)
  {
    final PlaceKind kind = mPendingPlacePick;
    if (kind == null || mapObject.isMyPosition())
      return;
    mPendingPlacePick = null;
    if (!PlaceButtons.pickStillPending(mPendingPlacePickAt, System.currentTimeMillis()))
      return;
    String label = mapObject.getTitle();
    if (TextUtils.isEmpty(label))
      label = mapObject.getAddress();
    if (TextUtils.isEmpty(label))
      label = mapObject.getSubtitle();
    label = PlaceButtons.shortLabel(label == null ? "" : label);
    savedPlaceManager().set(kind, mapObject.getLat(), mapObject.getLon(), label);
    Toast.makeText(this, getString(R.string.scar_place_saved, placeName(kind),
                                   label.isEmpty() ? placeName(kind) : label), Toast.LENGTH_LONG).show();
  }

  /** Saves the current position as [kind]. Inventing a position is refused (still waiting for a fix). */
  private void savePlaceHere(@NonNull PlaceKind kind)
  {
    mPendingPlacePick = null;
    final LocationHelper locationHelper = MwmApplication.from(this).getLocationHelper();
    final Location loc = locationHelper.getSavedLocation();
    final SavedPlace saved;
    if (loc != null)
      saved = savedPlaceManager().set(kind, loc.getLatitude(), loc.getLongitude());
    else
    {
      final MapObject myPosition = locationHelper.getMyPosition();
      saved = myPosition != null
          ? savedPlaceManager().set(kind, myPosition.getLat(), myPosition.getLon())
          : null;
    }
    if (saved == null)
      Toast.makeText(this, R.string.scar_places_no_location, Toast.LENGTH_SHORT).show();
    else
      Toast.makeText(this, getString(R.string.scar_place_saved_here, placeName(kind)), Toast.LENGTH_SHORT).show();
  }

  /**
   * One-tap navigation to [kind]. Builds the route from the current position via
   * [startLocationToPoint] (the same current-position origin the `om://route` placeholder path
   * resolves), never from (0,0), which the native router rejects as an open-ocean start.
   */
  private void navigateToPlace(@NonNull PlaceKind kind)
  {
    final SavedPlace place = savedPlaceManager().get(kind);
    if (place == null)
      return;
    closeFloatingPanels();
    final String title = PlaceButtons.routeTitle(place, placeName(kind));
    startLocationToPoint(MapObject.createMapObject(MapObject.API_POINT, title, "",
                                                   place.getLatitude(), place.getLongitude()));
  }

  private void clearPlace(@NonNull PlaceKind kind)
  {
    mPendingPlacePick = null;
    savedPlaceManager().clear(kind);
    Toast.makeText(this, getString(R.string.scar_place_removed, placeName(kind)), Toast.LENGTH_SHORT).show();
  }

  @NonNull
  private String placeName(@NonNull PlaceKind kind)
  {
    return getString(switch (kind)
    {
      case HOME -> R.string.scar_home;
      case WORK -> R.string.scar_work;
      case FAVOURITE -> R.string.scar_favourite;
    });
  }

  // ---- SCA-180 Rev 3 §R5: search-screen quick cells (Home / Work / Add a stop) ---------------

  /** R5 — the Home quick cell on the search screen: navigate home, or offer to set it. */
  public void onSearchQuickCellHome()
  {
    onSearchQuickCellPlace(PlaceKind.HOME);
  }

  /** R5 — the Work quick cell on the search screen: navigate work, or offer to set it. */
  public void onSearchQuickCellWork()
  {
    onSearchQuickCellPlace(PlaceKind.WORK);
  }

  /** The Favourite quick cell on the search screen: same as Home and Work, it can fill a pending route slot. */
  public void onSearchQuickCellFavourite()
  {
    onSearchQuickCellPlace(PlaceKind.FAVOURITE);
  }

  private void onSearchQuickCellPlace(@NonNull PlaceKind kind)
  {
    // The cells stay clickable while the search sheet slides away. The first tap has already filled the route slot,
    // so a second one would replace the plan with a route from the current position.
    if (mSearchPageViewModel.isSearchClosed())
      return;

    // While the route plan waits for a start, destination or stop, a saved place fills that slot
    // instead of starting a new route from the current position.
    final RoutingController controller = RoutingController.get();
    final SavedPlace place = savedPlaceManager().get(kind);
    if (place != null
        && PlaceButtons.onSearchCellTap(place, controller.isWaitingPoiPick())
               == PlaceButtons.SearchCellAction.FILL_ROUTE_SLOT)
    {
      final String title = PlaceButtons.routeTitle(place, placeName(kind));
      controller.onPoiSelected(MapObject.createMapObject(MapObject.API_POINT, title, "",
                                                         place.getLatitude(), place.getLongitude()));
      // Only a route build refits the viewport, and it needs both ends.
      if (controller.getStartPoint() == null || controller.getEndPoint() == null)
        Framework.nativeSetViewportCenter(place.getLatitude(), place.getLongitude(), 15);
      return;
    }
    onPlaceButtonTap(kind);
  }

  /**
   * R5 — the Add-a-stop quick cell: arm a stop POI pick on the active route so the next search
   * result (or map tap) is appended as an intermediate stop. With no route yet there is nothing
   * to attach a stop to, so we tell the user instead of silently doing nothing.
   */
  public void onSearchQuickCellAddStop()
  {
    // Closing the search cancels its pending pick. One armed while the sheet still slides away would outlive it.
    if (mSearchPageViewModel.isSearchClosed())
      return;

    final RoutingController controller = RoutingController.get();
    if (controller.getStartPoint() == null || controller.getEndPoint() == null)
    {
      Toast.makeText(this, R.string.scar_add_stop_no_route, Toast.LENGTH_SHORT).show();
      return;
    }
    if (Framework.nativeIsRoutePointsLimitReached())
    {
      onStopPointLimitReached();
      return;
    }
    controller.waitForPoiPickToAppend();
    Toast.makeText(this, R.string.scar_add_a_stop, Toast.LENGTH_SHORT).show();
  }

  /** R2 — the chosen report category/sub-type carried across the two sheet steps. */
  @Nullable
  private HazardReportCategory mPendingCategory;
  @Nullable
  private HazardType mPendingType;

  /** Where the driver was when the report sheet was opened: by the last tap the car is some way on. */
  @Nullable
  private double[] mReportPosition;
  /** When that fix came, and when the sheet was opened, since the phone was started. */
  private long mReportFixAtMs;
  private long mReportOpenedAtMs;

  private static final String PENDING_CATEGORY = "PENDING_REPORT_CATEGORY";
  private static final String PENDING_TYPE = "PENDING_REPORT_TYPE";
  private static final String PENDING_POSITION = "PENDING_REPORT_POSITION";
  private static final String PENDING_TIMES = "PENDING_REPORT_TIMES";
  private static final String PENDING_DRIVE_STYLE = "PENDING_DRIVE_STYLE";

  /** The report and random drive sheets come back after a rotation: keep what was picked in the steps before. */
  private void savePendingSheets(@NonNull Bundle outState)
  {
    outState.putSerializable(PENDING_CATEGORY, mPendingCategory);
    outState.putSerializable(PENDING_TYPE, mPendingType);
    outState.putDoubleArray(PENDING_POSITION, mReportPosition);
    outState.putLongArray(PENDING_TIMES, new long[] {mReportFixAtMs, mReportOpenedAtMs});
    outState.putSerializable(PENDING_DRIVE_STYLE, mPendingDriveStyle);
  }

  private void restorePendingSheets(@NonNull Bundle state)
  {
    mPendingCategory = BundleCompat.getSerializable(state, PENDING_CATEGORY, HazardReportCategory.class);
    mPendingType = BundleCompat.getSerializable(state, PENDING_TYPE, HazardType.class);
    final long[] times = state.getLongArray(PENDING_TIMES);
    if (times != null && times.length == 2)
    {
      mReportPosition = state.getDoubleArray(PENDING_POSITION);
      mReportFixAtMs = times[0];
      mReportOpenedAtMs = times[1];
    }
    mPendingDriveStyle = BundleCompat.getSerializable(state, PENDING_DRIVE_STYLE, DriveStyle.class);
  }

  // ---- SCA-306 / SCA-309: Random Drive (Fun / Relaxing round-trip loops) -----------------------

  /** The drive flavour carried from the style sheet to the duration sheet. */
  @Nullable
  private DriveStyle mPendingDriveStyle;

  /** The random drive on screen while its length is still being brought to the time asked for. */
  @Nullable
  private RandomDriveFit mRandomDriveFit;

  /** Duration choices (minutes) offered by the Random Drive duration sheet. */
  private static final int[] RANDOM_DRIVE_DURATION_MINUTES = { 15, 30, 45, 60 };
  /** Matching labels, index-aligned with {@link #RANDOM_DRIVE_DURATION_MINUTES}. */
  private static final int[] RANDOM_DRIVE_DURATION_LABELS = {
      R.string.scar_random_drive_min_15, R.string.scar_random_drive_min_30,
      R.string.scar_random_drive_min_45, R.string.scar_random_drive_min_60 };

  /** Opens the Random Drive style chooser (the menu row). */
  public void onRandomDriveOptionSelected()
  {
    closeFloatingPanels();
    mPendingDriveStyle = null;
    showBottomSheet(RANDOM_DRIVE_ID);
  }

  /** Random Drive step 1 — pick the drive flavour. */
  @NonNull
  private ArrayList<MenuBottomSheetItem> buildRandomDriveStyleItems()
  {
    final ArrayList<MenuBottomSheetItem> items = new ArrayList<>();
    items.add(new MenuBottomSheetItem(R.string.scar_random_drive_fun, R.drawable.ic_scar_random_drive,
                                      () -> onRandomDriveStyleSelected(DriveStyle.FUN)));
    items.add(new MenuBottomSheetItem(R.string.scar_random_drive_relaxing, R.drawable.ic_scar_random_drive,
                                      () -> onRandomDriveStyleSelected(DriveStyle.RELAXING)));
    return items;
  }

  private void onRandomDriveStyleSelected(@NonNull DriveStyle style)
  {
    mPendingDriveStyle = style;
    showBottomSheet(RANDOM_DRIVE_DURATION_ID);
  }

  /** Random Drive step 2 — pick the approximate duration; the target loop length follows from it. */
  @NonNull
  private ArrayList<MenuBottomSheetItem> buildRandomDriveDurationItems()
  {
    final ArrayList<MenuBottomSheetItem> items = new ArrayList<>();
    if (mPendingDriveStyle == null)
      return items;
    for (int i = 0; i < RANDOM_DRIVE_DURATION_MINUTES.length; ++i)
    {
      final int minutes = RANDOM_DRIVE_DURATION_MINUTES[i];
      items.add(new MenuBottomSheetItem(RANDOM_DRIVE_DURATION_LABELS[i], R.drawable.ic_scar_random_drive,
                                        () -> startRandomDrive(minutes)));
    }
    return items;
  }

  /**
   * SCA-306 / SCA-309 — builds the chosen loop. The native round-trip planner proposes the via-points
   * for a loop that starts and finishes at the current position; the ordinary router then builds
   * start -> vias -> start, so every routing preference (tolls/highways/eco/vehicle) and offline
   * behaviour is preserved by the engine itself.
   */
  private void startRandomDrive(final int durationMinutes)
  {
    final DriveStyle style = mPendingDriveStyle != null ? mPendingDriveStyle : DriveStyle.FUN;
    mPendingDriveStyle = null;

    final LocationHelper locationHelper = MwmApplication.from(this).getLocationHelper();
    final Location loc = locationHelper.getSavedLocation();
    final MapObject myPosition = locationHelper.getMyPosition();
    final double lat;
    final double lon;
    if (loc != null)
    {
      lat = loc.getLatitude();
      lon = loc.getLongitude();
    }
    else if (myPosition != null)
    {
      lat = myPosition.getLat();
      lon = myPosition.getLon();
    }
    else
    {
      // No fix yet: inventing a start would route from the wrong place.
      Toast.makeText(this, R.string.scar_places_no_location, Toast.LENGTH_SHORT).show();
      return;
    }

    final RoundTripPlan plan = RandomDrive.plan(new LatLon(lat, lon), style, durationMinutes,
                                                System.currentTimeMillis());
    if (plan == null || !plan.isUsable())
    {
      Toast.makeText(this, R.string.scar_random_drive_failed, Toast.LENGTH_SHORT).show();
      return;
    }

    closeFloatingPanels();
    final String title = getString(R.string.scar_random_drive);
    final MapObject start = MapObject.createMapObject(MapObject.API_POINT, title, "", lat, lon);
    final MapObject finish = MapObject.createMapObject(MapObject.API_POINT, title, "", lat, lon);
    final RoutingController controller = RoutingController.get();
    // A car loop, regardless of the point-pair heuristic (start and finish share coordinates here).
    controller.prepare(start, finish, Router.Vehicle);
    for (final LatLon via : plan.getWaypoints())
      controller.addStop(MapObject.createMapObject(MapObject.API_POINT, title, "", via.getLat(), via.getLon()));
    mRandomDriveFit = new RandomDriveFit(new LatLon(lat, lon), durationMinutes, controller.getStopPositions());
  }

  /** How long a loop takes only the finished route tells: a loop far from the time asked for is resized and built again. */
  private void fitRandomDrive()
  {
    final RoutingController controller = RoutingController.get();
    final RoutingInfo info = controller.getCachedRoutingInfo();
    // Still building: this comes again with that route.
    if (mRandomDriveFit == null || controller.isBuilding())
      return;
    final double[] stops = isRandomDrivePlanned() && controller.isBuilt() && info != null
                             ? mRandomDriveFit.nextStops(controller.getStopPositions(), info.totalTimeInSeconds)
                             : null;
    if (stops != null)
    {
      controller.moveStops(stops);
      return;
    }
    mRandomDriveFit = null;
    if (controller.isBuilt())
      app.scarpirates.hazards.OpenAreaWorker.fetchRoute(this);
  }

  /** False once the user has planned something else: another start or destination, or on foot. */
  private boolean isRandomDrivePlanned()
  {
    final RoutingController controller = RoutingController.get();
    final MapObject start = controller.getStartPoint();
    final MapObject finish = controller.getEndPoint();
    return mRandomDriveFit != null && controller.isPlanning() && controller.isVehicleRouterType() && start != null
 && finish != null && mRandomDriveFit.isAtStart(start.getLat(), start.getLon())
 && mRandomDriveFit.isAtStart(finish.getLat(), finish.getLon());
  }

  /** A resized loop may lead nowhere, into the sea for one: then the loop before it was better than an error. */
  private boolean undoRandomDriveCorrection()
  {
    if (!isRandomDrivePlanned())
    {
      mRandomDriveFit = null;
      return false;
    }
    final double[] stops = mRandomDriveFit.stopsBefore(RoutingController.get().getStopPositions());
    // The first loop: its length is still to be fitted once the missing map is there.
    if (stops == null)
      return false;
    mRandomDriveFit = null;
    app.organicmaps.sdk.util.concurrency.UiThread.runLater(() -> RoutingController.get().moveStops(stops));
    return true;
  }

  /**
   * R2 — the report flow groups the reportable hazard types into categories (never a
   * new type): the FAB opens the category chooser, then a sub-type chooser, then a confirm.
   */
  private enum HazardReportCategory
  {
    CAMERAS(R.string.scar_report_category_cameras, R.drawable.ic_scar_type_fixed_camera),
    POLICE(R.string.scar_report_category_police, R.drawable.ic_scar_type_police),
    ROAD(R.string.scar_report_category_road, R.drawable.ic_scar_type_accident),
    TRAFFIC(R.string.scar_report_category_traffic, R.drawable.ic_scar_type_traffic_jam);

    final int titleRes;
    final int iconRes;

    HazardReportCategory(int titleRes, int iconRes)
    {
      this.titleRes = titleRes;
      this.iconRes = iconRes;
    }
  }

  @NonNull
  private static HazardType[] subtypesOf(@NonNull HazardReportCategory category)
  {
    return switch (category)
    {
      case CAMERAS -> new HazardType[] { HazardType.FIXED_CAMERA, HazardType.MOBILE_CAMERA };
      case POLICE -> new HazardType[] { HazardType.POLICE };
      case ROAD -> new HazardType[] { HazardType.ACCIDENT, HazardType.HAZARD, HazardType.CLOSURE, HazardType.ROADWORKS };
      case TRAFFIC -> new HazardType[] { HazardType.TRAFFIC_JAM };
    };
  }

  /** R2 step 1 — the category chooser (the blue Report-hazard FAB opens this). */
  @NonNull
  private ArrayList<MenuBottomSheetItem> buildHazardCategoryItems()
  {
    final ArrayList<MenuBottomSheetItem> items = new ArrayList<>();
    for (final HazardReportCategory category : HazardReportCategory.values())
      items.add(MenuBottomSheetItem.withChip(category.titleRes, category.iconRes,
                                             categoryChipRes(category), categoryChipFillRes(category),
                                             () -> onHazardCategorySelected(category)));
    return items;
  }

  private void onHazardCategorySelected(@NonNull HazardReportCategory category)
  {
    mPendingCategory = category;
    mPendingType = null;
    showBottomSheet(HAZARD_REPORT_SUBTYPE_ID);
  }

  /** R2 step 2 — the sub-type chooser for the selected category. */
  @NonNull
  private ArrayList<MenuBottomSheetItem> buildHazardSubtypeItems()
  {
    final ArrayList<MenuBottomSheetItem> items = new ArrayList<>();
    if (mPendingCategory == null)
      return items;
    for (final HazardType type : subtypesOf(mPendingCategory))
      items.add(MenuBottomSheetItem.withChip(reportTitleRes(type), hazardIconRes(type),
                                             hazardReportChipRes(type), hazardReportChipFillRes(type),
                                             () -> onHazardSubtypeSelected(type)));
    return items;
  }

  private void onHazardSubtypeSelected(@NonNull HazardType type)
  {
    mPendingType = type;
    showBottomSheet(HAZARD_REPORT_CONFIRM_ID);
  }

  /** R2 step 3 — confirm the chosen sub-type, or cancel the whole flow. */
  @NonNull
  private ArrayList<MenuBottomSheetItem> buildHazardConfirmItems()
  {
    final ArrayList<MenuBottomSheetItem> items = new ArrayList<>();
    if (mPendingType == null)
      return items;
    items.add(MenuBottomSheetItem.primary(R.string.scar_report_send, hazardIconRes(mPendingType),
                                          this::confirmHazardReport));
    items.add(new MenuBottomSheetItem(R.string.cancel, R.drawable.ic_close, this::cancelHazardReport));
    return items;
  }

  private void confirmHazardReport()
  {
    final HazardType type = mPendingType;
    if (type == null)
      return;
    final double[] opened = ReportPosition.atOpening(mReportPosition, mReportFixAtMs, mReportOpenedAtMs,
                                                     SystemClock.elapsedRealtime());
    final double[] position = opened != null ? opened : currentReportPosition();
    if (position == null)
    {
      // No fix yet: say so and keep the confirm sheet up so the driver can send again in a moment.
      Toast.makeText(this, R.string.scar_report_no_position, Toast.LENGTH_LONG).show();
      showBottomSheet(HAZARD_REPORT_CONFIRM_ID);
      return;
    }
    mPendingCategory = null;
    mPendingType = null;
    mReportPosition = null;
    reportHazard(type, position[0], position[1]);
  }

  @Nullable
  private double[] currentReportPosition()
  {
    final LocationHelper locationHelper = MwmApplication.from(this).getLocationHelper();
    final Location loc = locationHelper.getSavedLocation();
    final MapObject myPosition = loc == null ? locationHelper.getMyPosition() : null;
    return ReportPosition.pick(loc == null ? null : loc.getLatitude(), loc == null ? null : loc.getLongitude(),
                               myPosition == null ? null : myPosition.getLat(),
                               myPosition == null ? null : myPosition.getLon());
  }

  private void cancelHazardReport()
  {
    mReportPosition = null;
    mPendingCategory = null;
    mPendingType = null;
  }

  /** Opens the report category chooser (the blue Report-hazard FAB). */
  public void showHazardReportSheet()
  {
    closeFloatingPanels();
    mPendingCategory = null;
    mPendingType = null;
    final Location fix = MwmApplication.from(this).getLocationHelper().getSavedLocation();
    mReportPosition = fix == null ? null : new double[] {fix.getLatitude(), fix.getLongitude()};
    mReportFixAtMs = fix == null ? 0 : TimeUnit.NANOSECONDS.toMillis(fix.getElapsedRealtimeNanos());
    mReportOpenedAtMs = SystemClock.elapsedRealtime();
    showBottomSheet(HAZARD_REPORT_ID);
  }

  private void reportHazard(@NonNull HazardType type, double lat, double lon)
  {
    final HazardStore store = new HazardStore(this);
    try
    {
      new HazardReporter(this, store).report(type, lat, lon, null);
    }
    finally
    {
      store.close();
    }
    if (type == HazardType.CLOSURE || type == HazardType.TRAFFIC_JAM)
      mRoadClosureFeeder.refresh(this);
    Toast.makeText(this, HazardReporter.queuesForUpload(type) ? R.string.scar_report_queued : R.string.scar_report_saved_local,
                   Toast.LENGTH_SHORT)
        .show();
  }

  /** The report sheet names one thing the driver sees ("Road closed"), not a settings category. */
  @StringRes
  private static int reportTitleRes(@NonNull HazardType type)
  {
    return switch (type)
    {
      case CLOSURE -> R.string.scar_report_closure;
      case ROADWORKS -> R.string.scar_report_roadworks;
      default -> hazardTitleRes(type);
    };
  }

  @StringRes
  private static int hazardTitleRes(@NonNull HazardType type)
  {
    return switch (type)
    {
      case FIXED_CAMERA -> R.string.pref_hazards_fixed_camera;
      case MOBILE_CAMERA -> R.string.pref_hazards_mobile_camera;
      case POLICE -> R.string.pref_hazards_police;
      case ACCIDENT -> R.string.pref_hazards_accident;
      case HAZARD -> R.string.pref_hazards_hazard;
      case TRAFFIC_JAM -> R.string.pref_hazards_traffic_jam;
      case RED_LIGHT_CAMERA -> R.string.pref_hazards_red_light_camera;
      case ROADWORKS -> R.string.pref_hazards_roadworks;
      case CLOSURE -> R.string.pref_hazards_closure;
      case WEATHER -> R.string.pref_hazards_weather;
      case OBSTACLE -> R.string.pref_hazards_obstacle;
      case DANGER_ZONE -> R.string.pref_hazards_danger_zone;
      case SURVEILLANCE_CAMERA -> R.string.pref_hazards_surveillance_camera;
      case POSSIBLE_RADAR -> R.string.hazard_possible_radar;
    };
  }

  @DrawableRes
  private static int hazardIconRes(@NonNull HazardType type)
  {
    return HazardIcons.report(type);
  }

  /**
   * R2 — the per-type report-chip glyph colour from the SCA-180 visual board: cameras and
   * police are report_police (Blue400), accident is report_closure (Orange300), hazardous is
   * report_hazard (Yellow500), traffic is report_jam (Red500).
   */
  @ColorRes
  private static int hazardReportChipRes(@NonNull HazardType type)
  {
    return switch (type)
    {
      case FIXED_CAMERA, MOBILE_CAMERA, POLICE -> R.color.scar_report_police;
      case RED_LIGHT_CAMERA -> R.color.scar_report_police;
      case ACCIDENT -> R.color.scar_report_closure;
      case HAZARD -> R.color.scar_report_hazard;
      case TRAFFIC_JAM -> R.color.scar_report_jam;
      case ROADWORKS -> R.color.scar_report_closure;
      case CLOSURE -> R.color.scar_report_jam;
      case WEATHER -> R.color.scar_report_hazard;
      case OBSTACLE -> R.color.scar_report_hazard;
      case DANGER_ZONE -> R.color.scar_report_hazard;
      case SURVEILLANCE_CAMERA -> R.color.scar_report_police;
      case POSSIBLE_RADAR -> R.color.scar_marker_possible_radar;
    };
  }

  /** R2 — the matching low-alpha chip fill token for a hazard type. */
  @ColorRes
  private static int hazardReportChipFillRes(@NonNull HazardType type)
  {
    return switch (type)
    {
      case FIXED_CAMERA, MOBILE_CAMERA, POLICE -> R.color.scar_report_chip_police;
      case RED_LIGHT_CAMERA -> R.color.scar_report_chip_police;
      case ACCIDENT -> R.color.scar_report_chip_closure;
      case HAZARD -> R.color.scar_report_chip_hazard;
      case TRAFFIC_JAM -> R.color.scar_report_chip_jam;
      case ROADWORKS -> R.color.scar_report_chip_closure;
      case CLOSURE -> R.color.scar_report_chip_jam;
      case WEATHER -> R.color.scar_report_chip_hazard;
      case OBSTACLE -> R.color.scar_report_chip_hazard;
      case DANGER_ZONE -> R.color.scar_report_chip_hazard;
      case SURVEILLANCE_CAMERA -> R.color.scar_report_chip_police;
      case POSSIBLE_RADAR -> R.color.scar_report_chip_possible_radar;
    };
  }

  /** R2 — the category chip glyph colour (a member of the category sets the hue). */
  @ColorRes
  private static int categoryChipRes(@NonNull HazardReportCategory category)
  {
    return switch (category)
    {
      case CAMERAS, POLICE -> R.color.scar_report_police;
      case ROAD -> R.color.scar_report_closure;
      case TRAFFIC -> R.color.scar_report_jam;
    };
  }

  /** R2 — the matching low-alpha chip fill token for a report category. */
  @ColorRes
  private static int categoryChipFillRes(@NonNull HazardReportCategory category)
  {
    return switch (category)
    {
      case CAMERAS, POLICE -> R.color.scar_report_chip_police;
      case ROAD -> R.color.scar_report_chip_closure;
      case TRAFFIC -> R.color.scar_report_chip_jam;
    };
  }

  @Override
  @Nullable
  public Fragment getMenuBottomSheetFragment(String id)
  {
    if (id.equals(LAYERS_MENU_ID))
      return new ToggleMapLayerFragment();
    return null;
  }

  @Override
  public void onPlacePageRequestToggleRouteSettings(@NonNull RoadType roadType)
  {
    forceCloseSearchFragment();
    closePlacePage();
    RoutingOptions.addOption(roadType);
    rebuildLastRoute();
    updateDrivingOptionCount();
  }

  @Override
  public void onTrackRecordingSaved()
  {
    saveAndStopTrackRecording();
  }

  public void onTrackRecordingCancelled()
  {
    stopTrackRecording();
  }

  @Override
  public void onPlacePageActiveChanged(boolean active)
  {
    mRoutingPlanViewModel.setIsPlacePageActive(active);
  }

  @Override
  public void onTrimMemory(int level)
  {
    super.onTrimMemory(level);

    Logger.d(TAG, "Trim memory, level = " + level);
    if (level >= TRIM_MEMORY_RUNNING_LOW && level != TRIM_MEMORY_UI_HIDDEN)
      Framework.nativeMemoryWarning();
    // Not sent from Android 14 on: there only the size of the memory limits the 3D detail.
    if (level == TRIM_MEMORY_RUNNING_CRITICAL)
      Detail3d.onMemoryCritical();
  }

  private void reportUnsupported()
  {
    new MaterialAlertDialogBuilder(this, R.style.MwmTheme_AlertDialog)
        .setMessage(R.string.unsupported_phone)
        .setCancelable(false)
        .setPositiveButton(R.string.close, (dlg, which) -> this.moveTaskToBack(true))
        .show();
  }
}
