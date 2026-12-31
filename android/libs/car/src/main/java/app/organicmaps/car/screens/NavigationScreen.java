package app.organicmaps.car.screens;

import android.content.Context;
import android.graphics.Bitmap;
import android.location.Location;
import android.text.format.DateFormat;
import androidx.annotation.DrawableRes;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.VisibleForTesting;
import androidx.car.app.CarContext;
import androidx.car.app.CarToast;
import androidx.car.app.model.Action;
import androidx.car.app.model.ActionStrip;
import androidx.car.app.model.CarColor;
import androidx.car.app.model.CarIcon;
import androidx.car.app.model.Template;
import androidx.car.app.navigation.NavigationManager;
import androidx.car.app.navigation.NavigationManagerCallback;
import androidx.car.app.navigation.model.NavigationTemplate;
import androidx.car.app.navigation.model.Step;
import androidx.car.app.navigation.model.TravelEstimate;
import androidx.car.app.navigation.model.Trip;
import androidx.core.graphics.drawable.IconCompat;
import androidx.lifecycle.Lifecycle;
import androidx.lifecycle.LifecycleOwner;
import app.organicmaps.car.R;
import app.organicmaps.car.screens.settings.DrivingOptionsScreen;
import app.organicmaps.car.util.Colors;
import app.organicmaps.car.util.ThemeUtils;
import app.organicmaps.car.util.UiHelpers;
import app.organicmaps.routing.NavigationService;
import app.organicmaps.sdk.Framework;
import app.organicmaps.sdk.OrganicMaps;
import app.organicmaps.sdk.car.RoutingUtils;
import app.organicmaps.sdk.car.renderer.DrivePanel;
import app.organicmaps.sdk.car.renderer.Renderer;
import app.organicmaps.sdk.car.screens.BaseMapScreen;
import app.organicmaps.sdk.downloader.MapManager;
import app.organicmaps.sdk.location.LocationListener;
import app.organicmaps.sdk.location.LocationUtils;
import app.organicmaps.sdk.routing.JunctionInfo;
import app.organicmaps.sdk.routing.RoutingController;
import app.organicmaps.sdk.routing.RoutingInfo;
import app.organicmaps.sdk.sound.TtsPlayer;
import app.organicmaps.sdk.util.StringUtils;
import app.organicmaps.sdk.util.log.Logger;
import app.scarpirates.journey.AvoidRoad;
import app.scarpirates.journey.DriveCards;
import app.scarpirates.journey.JourneySettings;
import java.util.Date;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.TimeUnit;

public class NavigationScreen extends BaseMapScreen implements RoutingController.Container, NavigationManagerCallback
{
  private static final String TAG = NavigationScreen.class.getSimpleName();

  public static final String MARKER = NavigationScreen.class.getSimpleName();

  @NonNull
  private final RoutingController mRoutingController;
  @NonNull
  private final NavigationManager mNavigationManager;
  @NonNull
  private final LocationListener mLocationListener = this::updateTrip;
  @NonNull
  private final Runnable mTtsStateListener = this::invalidate;
  @NonNull
  private final RadarHereCarButton mRadarHere = new RadarHereCarButton(this, /* isAnywhere */ true, this::refresh);

  @NonNull
  private Trip mTrip = new Trip.Builder().setLoading(true).build();
  @Nullable
  private RoutingInfo mRoutingInfo;
  @NonNull
  private final JunctionImage mJunctionImage = new JunctionImage();
  @Nullable
  private Bitmap mJunction;

  // This value is used to decide whether to display the "trip finished" toast or not
  // False: trip is finished -> show toast
  // True: navigation is cancelled by the user or host -> don't show toast
  private boolean mNavigationCancelled = false;

  // Set while the host simulates route following, see onAutoDriveEnabled()
  private boolean mRouteSimulationEnabled = false;

  private NavigationScreen(@NonNull Builder builder)
  {
    super(builder.mCarContext, builder.mOrganicMapsContext, builder.mSurfaceRenderer);
    mRoutingController = RoutingController.get();
    mNavigationManager = builder.mCarContext.getCarService(NavigationManager.class);
    setMarker(MARKER);
    new TruckWarningAlert(this);
    new DriveCardAlert(this, getLocationHelper(), this::openParking);
  }

  @NonNull
  @Override
  protected Template onGetTemplateImpl()
  {
    if (ThemeUtils.isCleanView(getCarContext()))
      return createCleanTemplate(getCarContext(), () -> setCleanView(false));

    final NavigationTemplate.Builder builder = new NavigationTemplate.Builder();
    builder.setBackgroundColor(Colors.NAVIGATION_TEMPLATE_BACKGROUND);
    builder.setActionStrip(createActionStrip());
    builder.setMapActionStrip(
        UiHelpers.createMapActionStrip(getCarContext(), getSurfaceRenderer(), getLocationHelper()));

    final TravelEstimate destinationTravelEstimate = getDestinationTravelEstimate();
    if (destinationTravelEstimate != null)
      builder.setDestinationTravelEstimate(destinationTravelEstimate);

    builder.setNavigationInfo(getNavigationInfo());
    return builder.build();
  }

  /** No cards: the host draws them solid, so the app draws the directions, the time and "Radar here" itself. */
  @VisibleForTesting
  @NonNull
  static NavigationTemplate createCleanTemplate(@NonNull Context context, @NonNull Runnable onShow)
  {
    return new NavigationTemplate.Builder()
        .setActionStrip(new ActionStrip.Builder()
                            .addAction(UiHelpers.createCleanViewAction(context, /* isClean */ true, onShow))
                            .build())
        .setMapActionStrip(UiHelpers.createGesturesOnlyMapActionStrip())
        .build();
  }

  private void setCleanView(boolean isClean)
  {
    ThemeUtils.setCleanView(getCarContext(), isClean);
    if (isClean)
      CarToast.makeText(getCarContext(), R.string.car_buttons_hidden, CarToast.LENGTH_LONG).show();
    refresh();
  }

  private void refresh()
  {
    updateDrivePanel();
    invalidate();
  }

  private boolean isVisible()
  {
    return getLifecycle().getCurrentState().isAtLeast(Lifecycle.State.STARTED);
  }

  /** The panel has the colours of the map. */
  public void onThemeChanged()
  {
    updateDrivePanel();
  }

  private void updateDrivePanel()
  {
    // Another screen may be on top, with the host's own cards.
    if (!isVisible() || !ThemeUtils.isCleanView(getCarContext()))
    {
      getSurfaceRenderer().setDrivePanel(null);
      return;
    }
    getSurfaceRenderer().setDrivePanel(new DrivePanel(
        ThemeUtils.isNight(getCarContext()),
        mTrip.isLoading() || mRoutingInfo == null ? null : createDirections(getCarContext(), mRoutingInfo, mJunction),
        mRadarHere.createPanelButton()));
  }

  @VisibleForTesting
  @NonNull
  static DrivePanel.Directions createDirections(@NonNull Context context, @NonNull RoutingInfo info,
                                                @Nullable Bitmap junction)
  {
    final long arrivalMs = System.currentTimeMillis() + TimeUnit.SECONDS.toMillis(info.totalTimeInSeconds);
    final String arrival = DateFormat.getTimeFormat(context).format(new Date(arrivalMs));
    return new DrivePanel.Directions(info.carDirection.getTurnRes(info.exitNum), info.distToTurn.toString(context),
                                     info.nextStreet, info.hasNextNextTurn() ? info.nextCarDirection.getTurnRes() : 0,
                                     info.lanes, junction, formatDuration(context, info.totalTimeInSeconds),
                                     arrival + " • " + info.distToTarget.toString(context));
  }

  @VisibleForTesting
  @NonNull
  static String formatDuration(@NonNull Context context, int seconds)
  {
    final long hours = TimeUnit.SECONDS.toHours(seconds);
    final String minutes = TimeUnit.SECONDS.toMinutes(seconds) % 60 + "\u00A0" + context.getString(R.string.minute);
    return hours == 0 ? minutes : hours + "\u00A0" + context.getString(R.string.hour) + " " + minutes;
  }

  @Override
  public void onStopNavigation()
  {
    getLocationHelper().removeListener(mLocationListener);
    mNavigationCancelled = true;
    // On our screen it's the driver, with the X of the host's time card: the route must not come back at the next
    // start. Otherwise another app took over, and the route stays saved.
    mRoutingController.cancel(/* deleteSavedRoute */ isVisible());
  }

  /**
   * To verify your app's navigation functionality when you submit it to the Google Play Store, your app must implement
   * the NavigationManagerCallback.onAutoDriveEnabled callback. When this callback is called, your app must simulate
   * navigation to the chosen destination when the user begins navigation. Your app can exit this mode whenever
   * the lifecycle of the current Session reaches the Lifecycle.Event.ON_DESTROY state.
   * <a href="https://developer.android.com/training/cars/apps/navigation#simulating-navigation">More info</a>
   */
  @Override
  public void onAutoDriveEnabled()
  {
    Logger.i(TAG);

    /// @todo Pass maxDistM from RouteSimulationProvider?
    /// Result speed between points will be in range (25, 50] km/h (for 1 second update interval).
    final double kMaxDistM = 13.9; // 13.9 m/s == 50 km/h
    final JunctionInfo[] points = Framework.nativeGetRouteJunctionPoints(kMaxDistM);
    if (points == null)
    {
      Logger.w(TAG, "Navigation has not started yet");
      return;
    }

    getLocationHelper().startNavigationSimulation(points);
    mRouteSimulationEnabled = true;
  }

  private void onAutodriveDisabled()
  {
    Logger.i(TAG);
    getLocationHelper().stopNavigationSimulation();
    mRouteSimulationEnabled = false;
  }

  @Override
  public void onNavigationCancelled()
  {
    if (!mNavigationCancelled)
      CarToast.makeText(getCarContext(), getCarContext().getString(R.string.trip_finished), CarToast.LENGTH_LONG)
          .show();
    // The menu of the drive and what it opened end with the drive.
    if (getScreenManager().getTop() != this && getScreenManager().getScreenStack().contains(this))
      getScreenManager().popTo(MARKER);
    finish();
  }

  @Override
  public void onCreate(@NonNull LifecycleOwner owner)
  {
    super.onCreate(owner);
    mRoutingController.attach(this);
    ThemeUtils.update(getCarContext(), getSurfaceRenderer().isRenderingActive());
    mNavigationManager.setNavigationManagerCallback(this);
    mNavigationManager.navigationStarted();

    getLocationHelper().addListener(mLocationListener);
    TtsPlayer.addStateChangedListener(mTtsStateListener);
    if (LocationUtils.checkFineLocationPermission(getCarContext()))
      NavigationService.startForegroundService(getCarContext());
    updateTrip(/* location */ null);
  }

  @Override
  public void onStart(@NonNull LifecycleOwner owner)
  {
    super.onStart(owner);
    // It may have been switched off in the settings just now.
    updateJunction();
    updateDrivePanel();
  }

  @Override
  public void onStop(@NonNull LifecycleOwner owner)
  {
    super.onStop(owner);
    getSurfaceRenderer().setDrivePanel(null);
  }

  @Override
  public void onResume(@NonNull LifecycleOwner owner)
  {
    super.onResume(owner);
    mRoutingController.attach(this);
  }

  @Override
  public void onDestroy(@NonNull LifecycleOwner owner)
  {
    super.onDestroy(owner);
    if (mRouteSimulationEnabled)
      onAutodriveDisabled();
    NavigationService.stopService(getCarContext());
    getLocationHelper().removeListener(mLocationListener);
    TtsPlayer.removeStateChangedListener(mTtsStateListener);

    if (mRoutingController.isNavigating())
      mRoutingController.onSaveState();
    mRoutingController.detach();
    ThemeUtils.update(getCarContext(), getSurfaceRenderer().isRenderingActive());
    mNavigationManager.navigationEnded();
    mNavigationManager.clearNavigationManagerCallback();
    getSurfaceRenderer().hideSpeedLimit();
  }

  @NonNull
  private ActionStrip createActionStrip()
  {
    return createActionStrip(
        mRadarHere.createAction(), createTtsAction(),
        UiHelpers.createDriveMenuAction(this, getSurfaceRenderer(), this::onSettingsResult),
        // The host's time card has its own button to stop the navigation; before that card comes, ours is needed.
        mTrip.isLoading()
            ? createStopAction()
            : UiHelpers.createCleanViewAction(getCarContext(), /* isClean */ false, () -> setCleanView(true)));
  }

  @NonNull
  private Action createStopAction()
  {
    final Action.Builder stopActionBuilder = new Action.Builder();
    stopActionBuilder.setIcon(
        new CarIcon.Builder(IconCompat.createWithResource(getCarContext(), R.drawable.ic_close)).build());
    stopActionBuilder.setOnClickListener(() -> {
      mNavigationCancelled = true;
      mRoutingController.cancel();
    });
    return stopActionBuilder.build();
  }

  /** Four buttons is the template's maximum. */
  @VisibleForTesting
  @NonNull
  static ActionStrip createActionStrip(@Nullable Action radarHere, @NonNull Action tts, @NonNull Action settings,
                                       @NonNull Action last)
  {
    final ActionStrip.Builder builder = new ActionStrip.Builder();
    if (radarHere != null)
      builder.addAction(radarHere);
    return builder.addAction(tts).addAction(settings).addAction(last).build();
  }

  @Nullable
  private TravelEstimate getDestinationTravelEstimate()
  {
    if (mTrip.isLoading())
      return null;

    List<TravelEstimate> travelEstimates = mTrip.getDestinationTravelEstimates();
    if (travelEstimates.size() != 1)
      throw new RuntimeException("TravelEstimates size must be 1");

    return travelEstimates.get(0);
  }

  @NonNull
  private NavigationTemplate.NavigationInfo getNavigationInfo()
  {
    final androidx.car.app.navigation.model.RoutingInfo.Builder builder =
        new androidx.car.app.navigation.model.RoutingInfo.Builder();

    if (mTrip.isLoading())
    {
      builder.setLoading(true);
      return builder.build();
    }

    final List<Step> steps = mTrip.getSteps();
    final List<TravelEstimate> stepsEstimates = mTrip.getStepTravelEstimates();
    if (steps.isEmpty())
      throw new RuntimeException("Steps size must be at least 1");

    builder.setCurrentStep(steps.get(0), Objects.requireNonNull(stepsEstimates.get(0).getRemainingDistance()));
    if (steps.size() > 1)
      builder.setNextStep(steps.get(1));
    if (mJunction != null)
      builder.setJunctionImage(new CarIcon.Builder(IconCompat.createWithBitmap(mJunction)).build());

    return builder.build();
  }

  private void onSettingsResult(@Nullable Object result)
  {
    if (result == null || result != DrivingOptionsScreen.DRIVING_OPTIONS_RESULT_CHANGED)
      return;

    // TODO (AndrewShkrob): Need to rebuild the route with updated driving options
    Logger.d(TAG, "Driving options changed");
  }

  @NonNull
  private Action createTtsAction()
  {
    final TtsPlayer.State state = TtsPlayer.getState();

    @DrawableRes
    final int imgRes = state == TtsPlayer.State.READY_ON ? R.drawable.ic_voice_on : R.drawable.ic_voice_off;
    final CarIcon.Builder iconBuilder = new CarIcon.Builder(IconCompat.createWithResource(getCarContext(), imgRes));
    if (!state.isReady())
      iconBuilder.setTint(CarColor.SECONDARY);

    return new Action.Builder().setIcon(iconBuilder.build()).setOnClickListener(this::onTtsActionClicked).build();
  }

  private void onTtsActionClicked()
  {
    switch (TtsPlayer.getState())
    {
    case READY_ON:
    case READY_OFF: TtsPlayer.setEnabled(!TtsPlayer.isEnabled()); return;
    case UNAVAILABLE:
    case NEEDS_LANGUAGE: showVoiceUnavailableToast(); return;
    default:
      // INITIALIZING — transient, silent.
    }
  }

  // The car can't open phone settings, so surface the recovery hint as a toast.
  private void showVoiceUnavailableToast()
  {
    CarToast.makeText(getCarContext(), R.string.pref_tts_unavailable, CarToast.LENGTH_SHORT).show();
  }

  private void updateTrip(@Nullable Location location)
  {
    final RoutingInfo info = Framework.nativeGetRouteFollowingInfo();
    mTrip = RoutingUtils.createTrip(getCarContext(), info, RoutingController.get().getEndPoint(), Colors.DISTANCE);
    mNavigationManager.updateTrip(mTrip);
    mRoutingInfo = info;
    updateJunction();
    if (info != null)
    {
      DriveCards.onRemaining(info.distToTarget);
      updateSpeedLimit(info, location);
    }
    refresh();
  }

  private void updateJunction()
  {
    final boolean isShown = new JourneySettings(getCarContext()).getHasJunctionView();
    mJunction = mJunctionImage.of(getCarContext(), isShown ? mRoutingInfo : null, ThemeUtils.isNight(getCarContext()),
                                  this::getRegion);
  }

  /** The map region the car is in, or an empty text. */
  @NonNull
  private String getRegion()
  {
    final Location location = getLocationHelper().getSavedLocation();
    final String region =
        location == null ? null : MapManager.nativeFindCountry(location.getLatitude(), location.getLongitude());
    return region == null ? "" : region;
  }

  private void openParking(double lat, double lon)
  {
    // Details in UiHelpers.createSettingsAction()
    if (getScreenManager().getTop() == this)
      getScreenManager().push(
          StopsScreen.parking(getCarContext(), getOrganicMapsContext(), getSurfaceRenderer(), lat, lon));
  }

  @Override
  public void onBuiltRoute()
  {
    AvoidRoad.onRouteBuilt(message -> AvoidRoadScreen.tell(getCarContext(), message));
  }

  private void updateSpeedLimit(@NonNull final RoutingInfo info, @Nullable Location location)
  {
    final boolean speedLimitExceeded =
        location != null && info.speedLimitMps > 0 && info.speedLimitMps < location.getSpeed();
    getSurfaceRenderer().setSpeedLimit(StringUtils.nativeFormatSpeed(info.speedLimitMps), speedLimitExceeded);
  }

  /**
   * A builder of {@link NavigationScreen}.
   */
  public static final class Builder
  {
    @NonNull
    private final CarContext mCarContext;
    @NonNull
    private final OrganicMaps mOrganicMapsContext;
    @NonNull
    private final Renderer mSurfaceRenderer;

    public Builder(@NonNull final CarContext carContext, @NonNull OrganicMaps organicMapsContext,
                   @NonNull final Renderer surfaceRenderer)
    {
      mCarContext = carContext;
      mOrganicMapsContext = organicMapsContext;
      mSurfaceRenderer = surfaceRenderer;
    }

    @NonNull
    public NavigationScreen build()
    {
      return new NavigationScreen(this);
    }
  }
}
