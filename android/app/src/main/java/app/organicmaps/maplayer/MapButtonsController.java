package app.organicmaps.maplayer;

import android.animation.ArgbEvaluator;
import android.animation.ObjectAnimator;
import android.app.AlertDialog;
import android.content.Context;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.graphics.drawable.Drawable;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewTreeObserver;
import android.widget.ImageView;
import android.widget.RelativeLayout;
import android.widget.TextView;
import android.widget.Toast;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.VisibleForTesting;
import androidx.annotation.OptIn;
import androidx.appcompat.widget.TooltipCompat;
import androidx.constraintlayout.widget.ConstraintLayout;
import androidx.core.content.ContextCompat;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.fragment.app.Fragment;
import androidx.fragment.app.FragmentActivity;
import androidx.lifecycle.Observer;
import androidx.lifecycle.ViewModelProvider;
import app.organicmaps.MwmActivity;
import app.organicmaps.R;
import app.organicmaps.hazards.HazardLegendBottomSheetFragment;
import app.organicmaps.journey.DriveCardView;
import app.organicmaps.journey.PreviewBar;
import app.organicmaps.journey.RouteBarController;
import app.organicmaps.routing.RoutingPlanViewModel;
import app.organicmaps.settings.SettingsActivity;
import app.organicmaps.sdk.Framework;
import app.organicmaps.sdk.bookmarks.data.MapObject;
import app.organicmaps.sdk.downloader.MapManager;
import app.organicmaps.sdk.downloader.UpdateInfo;
import app.organicmaps.sdk.location.TrackRecorder;
import app.organicmaps.sdk.maplayer.isolines.IsolinesManager;
import app.organicmaps.sdk.maplayer.subway.SubwayManager;
import app.organicmaps.sdk.maplayer.traffic.TrafficManager;
import app.organicmaps.sdk.routing.RoutingController;
import app.organicmaps.sdk.util.Config;
import app.organicmaps.search.SearchPageViewModel;
import app.organicmaps.util.BuildVersion;
import app.organicmaps.util.ThemeUtils;
import app.organicmaps.util.UiUtils;
import app.organicmaps.util.Utils;
import app.organicmaps.util.WindowInsetUtils;
import app.scarpirates.fuel.FuelActivity;
import app.scarpirates.hazards.Hazard;
import app.scarpirates.hazards.HazardAlert;
import app.scarpirates.hazards.HazardAlertService;
import app.scarpirates.hazards.HazardDirectionStore;
import app.scarpirates.hazards.HazardRouteFilter;
import app.scarpirates.hazards.HazardMapLayer;
import app.scarpirates.hazards.HazardReporter;
import app.scarpirates.hazards.HazardSettings;
import app.scarpirates.hazards.HazardStore;
import app.scarpirates.hazards.HazardTimes;
import app.scarpirates.hazards.HazardType;
import app.scarpirates.hazards.UserDirection;
import app.scarpirates.hazards.WatchedZone;
import app.organicmaps.widget.menu.MyPositionButton;
import app.organicmaps.widget.placepage.PlacePageViewModel;
import app.scarpirates.places.PlaceKind;
import com.google.android.material.badge.BadgeDrawable;
import com.google.android.material.badge.BadgeUtils;
import com.google.android.material.badge.ExperimentalBadgeUtils;
import com.google.android.material.floatingactionbutton.FloatingActionButton;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

public class MapButtonsController extends Fragment
{
  private static final int[] BOTTOM_BUTTONS = {R.id.btn_directions, R.id.help_button, R.id.btn_search,
                                               R.id.btn_bookmarks, R.id.menu_button};

  Map<MapButtons, View> mButtonsMap;
  private View mFrame;
  private View mInnerLeftButtonsFrame;
  private View mInnerRightButtonsFrame;
  @Nullable
  private View mBottomButtonsFrame;
  // The build version, in the regular layout only: the navigation panel has no room for it.
  @Nullable
  private TextView mBuildVersion;
  private boolean mBottomButtonsHidden;
  @Nullable
  private LayersButton mToggleMapLayerButton;
  @Nullable
  FloatingActionButton mTrackRecordingStatusButton;
  @Nullable
  private MyPositionButton mNavMyPosition;
  private SearchWheel mSearchWheel;
  private BadgeDrawable mBadgeDrawable;
  @Nullable
  private ObjectAnimator mBlinkingAnimator;
  private float mContentHeight;
  private float mContentWidth;

  // SCA-54 Rev 3 §3.2/§3.3 — the green Report-hazard FAB and the hazard status capsule.
  @Nullable
  private View mHazardCapsule;
  @Nullable
  private TextView mCapsuleText;
  @Nullable
  // A plain <View> dot in the capsule layout; tinted per severity.
  private View mCapsuleDot;
  private final HazardAlertService.Listener mHazardAlertListener = this::onHazardAlert;
  private final Handler mCapsuleHandler = new Handler(Looper.getMainLooper());
  private static final long CAPSULE_ACTIVE_MS = 8000L;

  // Icon display-mode chip (minimized/route-only <-> show-all), under the status capsule.
  @Nullable
  private View mHazardModeChip;
  @Nullable
  private TextView mHazardModeLabel;

  // SCA-180 Rev 3 §R3 — optional hazard alerter card (Still there / Not there), shown with the capsule.
  @Nullable
  private View mAlertCard;
  @Nullable
  private HazardAlert mAlertCardHazard;
  private final Handler mAlerterHandler = new Handler(Looper.getMainLooper());
  private static final long ALERTER_ACTIVE_MS = 10000L;

  // Direction card: asks the driver which side a camera with an unknown direction enforces.
  @Nullable
  private View mDirectionCard;
  @Nullable
  private Hazard mDirectionCardHazard;
  @Nullable
  private HazardDirectionStore mDirectionStore;
  private final Handler mDirectionHandler = new Handler(Looper.getMainLooper());
  private static final long DIRECTION_ACTIVE_MS = 15000L;

  /** One tap declares the radar of the zone being driven. */
  @Nullable
  private RadarHereButton mRadarHere;
  @Nullable
  private TruckWarningCard mTruckWarning;
  @Nullable
  private DrivingNicknameCard mNicknameCard;
  /** The rules at a border, the car parks near the destination. */
  @Nullable
  private DriveCardView mDriveCard;
  @Nullable
  private RouteBarController mRouteBar;
  @Nullable
  private PreviewBar mPreviewBar;
  private final Observer<LayoutMode> mNicknameLayoutObserver = mode ->
  {
    if (mNicknameCard != null)
      mNicknameCard.update();
  };

  private MapButtonClickListener mMapButtonClickListener;
  private PlacePageViewModel mPlacePageViewModel;
  private RoutingPlanViewModel mRoutingPlanViewModel;
  private MapButtonsViewModel mMapButtonsViewModel;
  private SearchPageViewModel mSearchPageViewModel;

  private final Observer<Integer> mPlacePageDistanceToTopObserver = translationY -> move(translationY, true);
  private final Observer<Integer> mRoutingBottomDistanceToTopObserver = translationY -> move(translationY, false);
  private final Observer<Boolean> mBottomButtonHiddenObserver = this::setBottomButtonsHidden;
  private final Observer<Integer> mSearchPageDistanceToTopObserver = this::moveForSearch;
  private final Observer<MapObject> mMapObjectObserver = mapObject -> updateBuildVersion();
  private final Observer<Boolean> mSearchEnabledObserver = enabled -> updateBuildVersion();
  private final Observer<Boolean> mButtonHiddenObserver = this::setButtonsHidden;
  private final Observer<Integer> mMyPositionModeObserver = this::updateNavMyPositionButton;
  private final Observer<SearchWheel.SearchOption> mSearchOptionObserver = this::onSearchOptionChange;
  private final Observer<Boolean> mTrackRecorderObserver = (enable) ->
  {
    updateMenuBadge(enable);
    showButton(enable, MapButtons.trackRecordingStatus);
  };
  private final Observer<Integer> mTopButtonMarginObserver = this::updateTopButtonsMargin;

  @Nullable
  @Override
  public View onCreateView(@NonNull LayoutInflater inflater, @Nullable ViewGroup container,
                           @Nullable Bundle savedInstanceState)
  {
    final FragmentActivity activity = requireActivity();
    mMapButtonClickListener = (MwmActivity) activity;
    mRoutingPlanViewModel = new ViewModelProvider(activity).get(RoutingPlanViewModel.class);
    mPlacePageViewModel = new ViewModelProvider(activity).get(PlacePageViewModel.class);
    mMapButtonsViewModel = new ViewModelProvider(activity).get(MapButtonsViewModel.class);
    mSearchPageViewModel = new ViewModelProvider(activity).get(SearchPageViewModel.class);
    if (mMapButtonsViewModel.getLayoutMode().getValue() == LayoutMode.navigation)
      mFrame = inflater.inflate(R.layout.map_buttons_layout_navigation, container, false);
    else
      mFrame = inflater.inflate(R.layout.map_buttons_layout_regular, container, false);

    mAlertCard = null;
    mDirectionCard = null;
    mRadarHere = RadarHereButton.create(mFrame, this::updateBuildVersion);
    mTruckWarning = TruckWarningCard.create(mFrame);
    mNicknameCard = DrivingNicknameCard.create(mFrame, cardBottomMargin(), () -> {
      keepRadarHereClear();
      updateBuildVersion();
    });

    mDriveCard = DriveCardView.create(activity, mFrame, cardBottomMargin(), () -> {
      keepRadarHereClear();
      updateBuildVersion();
    });
    mRouteBar = RouteBarController.create(mFrame);
    mPreviewBar = PreviewBar.create(mFrame, () -> {
      if (mRadarHere != null)
        mRadarHere.setHidden(RoutingController.get().isPreview());
    });

    mInnerLeftButtonsFrame = mFrame.findViewById(R.id.map_buttons_inner_left);
    mInnerRightButtonsFrame = mFrame.findViewById(R.id.map_buttons_inner_right);
    mBottomButtonsFrame = mFrame.findViewById(R.id.map_buttons_bottom);
    mBuildVersion = mFrame.findViewById(R.id.build_version);
    if (mBuildVersion != null)
      mBuildVersion.setText(BuildVersion.label());

    final FloatingActionButton helpButton = mFrame.findViewById(R.id.help_button);
    // Portrait dock: the first slot is Directions (route planning), not the upstream Help button.
    final View directionsButton = mFrame.findViewById(R.id.btn_directions);
    final View zoomFrame = mFrame.findViewById(R.id.zoom_buttons_container);
    mFrame.findViewById(R.id.nav_zoom_in)
        .setOnClickListener((v) -> mMapButtonClickListener.onMapButtonClick(MapButtons.zoomIn));
    mFrame.findViewById(R.id.nav_zoom_out)
        .setOnClickListener((v) -> mMapButtonClickListener.onMapButtonClick(MapButtons.zoomOut));
    final View bookmarksButton = mFrame.findViewById(R.id.btn_bookmarks);
    bookmarksButton.setOnClickListener((v) -> mMapButtonClickListener.onMapButtonClick(MapButtons.bookmarks));
    final View myPosition = mFrame.findViewById(R.id.my_position);
    mNavMyPosition =
        new MyPositionButton(myPosition, (v) -> mMapButtonClickListener.onMapButtonClick(MapButtons.myPosition));

    // Some buttons do not exist in navigation mode
    mToggleMapLayerButton = mFrame.findViewById(R.id.layers_button);
    if (mToggleMapLayerButton != null)
    {
      mToggleMapLayerButton.setOnClickListener(
          view -> mMapButtonClickListener.onMapButtonClick(MapButtons.toggleMapLayer));
      mToggleMapLayerButton.setVisibility(View.VISIBLE);
    }
    mMapButtonsViewModel.setTopButtonsMarginTop(-1);
    mTrackRecordingStatusButton = mFrame.findViewById(R.id.track_recording_status);
    if (mTrackRecordingStatusButton != null)
      mTrackRecordingStatusButton.setOnClickListener(
          view -> mMapButtonClickListener.onMapButtonClick(MapButtons.trackRecordingStatus));
    final View menuButton = mFrame.findViewById(R.id.menu_button);
    if (menuButton != null)
    {
      menuButton.setOnClickListener((v) -> mMapButtonClickListener.onMapButtonClick(MapButtons.menu));
      // This hack is needed to show the badge on the initial startup. For some reason, updateMenuBadge does not work
      // from onResume() there.
      menuButton.getViewTreeObserver().addOnGlobalLayoutListener(new ViewTreeObserver.OnGlobalLayoutListener() {
        @Override
        public void onGlobalLayout()
        {
          updateMenuBadge();
          menuButton.getViewTreeObserver().removeOnGlobalLayoutListener(this);
        }
      });
    }
    if (helpButton != null)
      helpButton.setOnClickListener((v) -> mMapButtonClickListener.onMapButtonClick(MapButtons.help));
    if (directionsButton != null)
      directionsButton.setOnClickListener((v) -> mMapButtonClickListener.onMapButtonClick(MapButtons.directions));

    mSearchWheel =
        new SearchWheel(mFrame,
                        (v)
                            -> mMapButtonClickListener.onMapButtonClick(MapButtons.search),
                        (v) -> mMapButtonClickListener.onSearchCanceled(), mMapButtonsViewModel, mSearchPageViewModel);
    final View searchButton = mFrame.findViewById(R.id.btn_search);

    setupBottomButtonTooltips();

    // Used to get the maximum height the buttons will evolve in
    mFrame.addOnLayoutChangeListener(new MapButtonsController.ContentViewLayoutChangeListener(mFrame));

    mButtonsMap = new HashMap<>();
    mButtonsMap.put(MapButtons.zoom, zoomFrame);
    mButtonsMap.put(MapButtons.myPosition, myPosition);
    mButtonsMap.put(MapButtons.bookmarks, bookmarksButton);
    mButtonsMap.put(MapButtons.search, searchButton);

    if (mToggleMapLayerButton != null)
      mButtonsMap.put(MapButtons.toggleMapLayer, mToggleMapLayerButton);
    if (menuButton != null)
      mButtonsMap.put(MapButtons.menu, menuButton);
    if (helpButton != null)
      mButtonsMap.put(MapButtons.help, helpButton);
    if (directionsButton != null)
      mButtonsMap.put(MapButtons.directions, directionsButton);
    if (mTrackRecordingStatusButton != null)
      mButtonsMap.put(MapButtons.trackRecordingStatus, mTrackRecordingStatusButton);
    showButton(false, MapButtons.trackRecordingStatus);
    setupReportHazardFab();
    setupHazardCapsule();
    setupHazardModeChip();
    setupParkingFab();
    setupPlacesFab();
    setupNearbyFab();
    return mFrame;
  }

  /** The bottom buttons are icons only: a long press shows the name that TalkBack reads. */
  private void setupBottomButtonTooltips()
  {
    if (mBottomButtonsFrame == null)
      return;
    for (int id : BOTTOM_BUTTONS)
    {
      final View button = mBottomButtonsFrame.findViewById(id);
      if (button != null)
        TooltipCompat.setTooltipText(button, button.getContentDescription());
    }
  }

  /** SCA-149 wave 3b — the parking FAB opens the save/clear sheet. */
  private void setupParkingFab()
  {
    final View fab = mFrame.findViewById(R.id.parking_fab);
    if (fab == null)
      return;
    fab.setOnClickListener(v -> ((MwmActivity) requireActivity()).showParkingSheet());
    mButtonsMap.put(MapButtons.parking, fab);
  }

  /**
   * The Home, Work and Favourite buttons: a tap routes to the place (or sets it up when unset), a
   * long press changes or removes it.
   */
  private void setupPlacesFab()
  {
    final View group = mFrame.findViewById(R.id.places_fab);
    if (group == null)
      return;
    setupPlaceButton(R.id.place_home_fab, PlaceKind.HOME);
    setupPlaceButton(R.id.place_work_fab, PlaceKind.WORK);
    setupPlaceButton(R.id.place_favourite_fab, PlaceKind.FAVOURITE);
    mButtonsMap.put(MapButtons.places, group);
  }

  private void setupPlaceButton(int id, @NonNull PlaceKind kind)
  {
    final View button = mFrame.findViewById(id);
    if (button == null)
      return;
    button.setOnClickListener(v -> ((MwmActivity) requireActivity()).onPlaceButtonTap(kind));
    button.setOnLongClickListener(v -> {
      ((MwmActivity) requireActivity()).showPlaceSetup(kind);
      return true;
    });
  }

  private static final int[] FUEL_PAGES = {FuelActivity.PAGE_STATIONS, FuelActivity.PAGE_SOS, FuelActivity.PAGE_CAR,
                                           FuelActivity.PAGE_SETTINGS};

  /** The Nearby FAB opens a chooser: fuel stations, emergency numbers, car data, fuel settings. */
  private void setupNearbyFab()
  {
    final View fab = mFrame.findViewById(R.id.nearby_fab);
    if (fab == null)
      return;
    mButtonsMap.put(MapButtons.nearby, fab);
    fab.setOnClickListener(v -> new AlertDialog.Builder(requireContext())
        .setTitle(R.string.scar_nearby)
        .setItems(new CharSequence[] { getString(R.string.scar_nearby_fuel), getString(R.string.scar_nearby_sos),
                                       getString(app.scarpirates.fuel.R.string.fuel_title_car),
                                       getString(app.scarpirates.fuel.R.string.fuel_title_settings) },
            // Item order matches FuelActivity.PAGE_STATIONS, PAGE_SOS, PAGE_CAR, PAGE_SETTINGS.
            (dialog, which) -> FuelActivity.open(requireContext(), FUEL_PAGES[which]))
        .show());
  }

  /** SCA-54 Rev 3 §3.2 — the single green Report-hazard FAB opens the type chooser. */
  private void setupReportHazardFab()
  {
    final View fab = mFrame.findViewById(R.id.report_hazard_fab);
    if (fab == null)
      return;
    fab.setOnClickListener(v -> ((MwmActivity) requireActivity()).showHazardReportSheet());
    // The rail FABs are tracked like the upstream rail buttons, so they hide when the search
    // sheet lifts the rail instead of floating over the sheet at the top of the screen.
    mButtonsMap.put(MapButtons.reportHazard, fab);
  }

  /** SCA-54 Rev 3 §3.3 — idle "All clear"; tap → Hazards settings; ⓘ → the legend sheet. */
  private void setupHazardCapsule()
  {
    mHazardCapsule = mFrame.findViewById(R.id.scar_hazard_capsule);
    if (mHazardCapsule == null)
      return;
    mCapsuleText = mHazardCapsule.findViewById(R.id.scar_capsule_text);
    mCapsuleDot = mHazardCapsule.findViewById(R.id.scar_capsule_dot);
    mHazardCapsule.setOnClickListener(v -> SettingsActivity.startForHazards(requireContext()));
    final View info = mHazardCapsule.findViewById(R.id.scar_capsule_info);
    if (info != null)
      info.setOnClickListener(v -> HazardLegendBottomSheetFragment.show(getParentFragmentManager()));
  }

  /**
   * Icon display-mode chip, right under the status capsule: tap to switch between
   * "minimized / route only" (icons appear only along a set route, or near the user without one) and "show all"
   * (every camera in view). The choice is persisted in {@link HazardSettings}.
   */
  private void setupHazardModeChip()
  {
    mHazardModeChip = mFrame.findViewById(R.id.scar_hazard_mode_chip);
    if (mHazardModeChip == null)
      return;
    mHazardModeLabel = mHazardModeChip.findViewById(R.id.scar_hazard_mode_label);
    mHazardModeChip.setOnClickListener(v -> toggleHazardDisplayMode());
    updateHazardModeChip();
  }

  private void toggleHazardDisplayMode()
  {
    final HazardSettings settings = new HazardSettings(requireContext());
    final boolean routeOnly = !settings.isRouteOnlyDisplay();
    settings.setRouteOnlyDisplay(routeOnly);
    updateHazardModeChip();
    // Repaint at once: hides the carpet (route-only) or brings every camera back.
    HazardMapLayer.requestRefresh();
    Toast.makeText(requireContext(),
                   routeOnly ? R.string.scar_hazard_mode_route_only_toast : R.string.scar_hazard_mode_all_toast,
                   Toast.LENGTH_SHORT)
        .show();
  }

  /** Keeps the chip's label / accessibility text in sync with the stored mode. */
  private void updateHazardModeChip()
  {
    if (mHazardModeChip == null)
      return;
    final boolean routeOnly = new HazardSettings(requireContext()).isRouteOnlyDisplay();
    if (mHazardModeLabel != null)
      mHazardModeLabel.setText(routeOnly ? R.string.scar_hazard_mode_route_only : R.string.scar_hazard_mode_all);
    final ImageView icon = mHazardModeChip.findViewById(R.id.scar_hazard_mode_icon);
    if (icon != null)
      icon.setImageResource(R.drawable.ic_scar_type_fixed_camera);
    mHazardModeChip.setContentDescription(
        getString(routeOnly ? R.string.scar_hazard_mode_route_only_cd : R.string.scar_hazard_mode_all_cd));
  }

  private void onHazardAlert(@NonNull HazardAlert alert)
  {
    // The capsule is free-driving chrome only; the direction question is asked in both layouts.
    if (mCapsuleText != null && mCapsuleDot != null)
    {
      final HazardType type = WatchedZone.shownType(alert.getHazard());
      mCapsuleText.setText(alertText(requireContext(), alert));
      // R8 — keep the clickable capsule's accessibility label in sync with what it announces.
      mHazardCapsule.setContentDescription(mCapsuleText.getText());
      mCapsuleDot.setBackgroundTintList(
          ColorStateList.valueOf(ContextCompat.getColor(requireContext(), dotColorRes(type))));
      mCapsuleHandler.removeCallbacksAndMessages(null);
      mCapsuleHandler.postDelayed(this::resetHazardCapsule, CAPSULE_ACTIVE_MS);
    }
    // Nobody is there to see it in a preview of the drive.
    if (RoutingController.get().isPreview())
      return;
    // A camera with an unknown direction gets the direction question; otherwise the alerter.
    if (!maybeAskDirection(alert) && HazardReporter.asksToConfirm(alert.getHazard()))
      showHazardAlerter(alert);
  }

  /** SCA-180 Rev 3 §R3 — show the optional Still-there / Not-there card alongside the capsule. */
  private void showHazardAlerter(@NonNull HazardAlert alert)
  {
    final View card = ensureAlerterCard();
    if (card == null)
      return;
    mAlertCardHazard = alert;
    final TextView text = card.findViewById(R.id.scar_alerter_text);
    if (text != null)
      text.setText(alertText(requireContext(), alert));
    card.setVisibility(View.VISIBLE);
    keepRadarHereClear();
    updateBuildVersion();
    mAlerterHandler.removeCallbacksAndMessages(null);
    mAlerterHandler.postDelayed(this::hideHazardAlerter, ALERTER_ACTIVE_MS);
  }

  @Nullable
  private View ensureAlerterCard()
  {
    if (mAlertCard != null)
      return mAlertCard;
    // The alerter belongs to the free-driving (regular) chrome; the navigation layout has its own.
    if (!(mFrame instanceof RelativeLayout))
      return null;
    final View card = LayoutInflater.from(requireContext())
                       .inflate(R.layout.scar_hazard_alerter_card, (ViewGroup) mFrame, false);
    final RelativeLayout.LayoutParams lp =
        new RelativeLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
    lp.addRule(RelativeLayout.CENTER_HORIZONTAL);
    lp.addRule(RelativeLayout.ALIGN_PARENT_BOTTOM);
    lp.bottomMargin = cardBottomMargin();
    final View still = card.findViewById(R.id.scar_alerter_still);
    if (still != null)
      still.setOnClickListener(v -> onHazardVote(true));
    final View notThere = card.findViewById(R.id.scar_alerter_not);
    if (notThere != null)
      notThere.setOnClickListener(v -> onHazardVote(false));
    ((ViewGroup) mFrame).addView(card, lp);
    mAlertCard = card;
    return card;
  }

  /** The hazard cards sit just above the bottom buttons. */
  private int cardBottomMargin()
  {
    return getResources().getDimensionPixelSize(R.dimen.scar_dock_height)
        + getResources().getDimensionPixelSize(R.dimen.scar_space_4);
  }

  private void hideHazardAlerter()
  {
    if (mAlertCard != null)
      mAlertCard.setVisibility(View.GONE);
    updateBuildVersion();
    mAlertCardHazard = null;
    keepRadarHereClear();
    mAlerterHandler.removeCallbacksAndMessages(null);
  }

  /** The "Radar here" button never covers a warning card: the one on screen stands above it. */
  private void keepRadarHereClear()
  {
    final View warning = mDirectionCard != null && UiUtils.isVisible(mDirectionCard) ? mDirectionCard
                       : mAlertCard != null && UiUtils.isVisible(mAlertCard)         ? mAlertCard
                                                                                     : null;
    // The nickname has the same place and gives way to a warning.
    if (mNicknameCard != null)
      mNicknameCard.setCovered(warning != null);
    final View nickname = mNicknameCard != null ? mNicknameCard.getShown() : null;
    if (mDriveCard != null)
      mDriveCard.setCovered(warning != null || nickname != null);
    final View card = warning != null ? warning : nickname;
    if (mRadarHere != null && mFrame instanceof RelativeLayout)
      mRadarHere.setCard(card == null && mDriveCard != null ? mDriveCard.getShown() : card);
  }

  /**
   * Ask the driver which side a camera enforces whenever the data cannot say: a camera with no
   * heading, asked on EVERY approach until the answer is "My side". A camera marked "Other
   * side" (drawn green) is asked again too, so a wrong answer can be taken back. Returns true
   * when the direction card was shown (it then takes the place of the still-there alerter).
   */
  private boolean maybeAskDirection(@NonNull HazardAlert alert)
  {
    final Hazard hazard = alert.getHazard();
    final java.util.Map<String, UserDirection> answers = directionStore().all();
    if (!HazardRouteFilter.needsDirectionAnswer(hazard, answers))
      return false;
    showDirectionCard(alert, answers.get(hazard.getId()) == UserDirection.OPPOSITE);
    return true;
  }

  private HazardDirectionStore directionStore()
  {
    if (mDirectionStore == null)
      mDirectionStore = new HazardDirectionStore(requireContext());
    return mDirectionStore;
  }

  private void showDirectionCard(@NonNull HazardAlert alert, boolean markedOtherSide)
  {
    final View card = ensureDirectionCard();
    if (card == null)
      return;
    mDirectionCardHazard = alert.getHazard();
    final TextView question = card.findViewById(R.id.scar_direction_question);
    if (question != null)
      question.setText(markedOtherSide ? R.string.scar_direction_question_recheck
                                       : R.string.scar_direction_question);
    final TextView text = card.findViewById(R.id.scar_direction_text);
    if (text != null)
      text.setText(alertText(requireContext(), alert));
    card.setVisibility(View.VISIBLE);
    keepRadarHereClear();
    updateBuildVersion();
    mDirectionHandler.removeCallbacksAndMessages(null);
    mDirectionHandler.postDelayed(this::hideDirectionCard, DIRECTION_ACTIVE_MS);
  }

  @Nullable
  private View ensureDirectionCard()
  {
    if (mDirectionCard != null)
      return mDirectionCard;
    // Free driving (RelativeLayout) and navigation (ConstraintLayout): bottom centre, above the
    // navigation menu in the latter.
    final ViewGroup.MarginLayoutParams lp;
    if (mFrame instanceof RelativeLayout)
    {
      final RelativeLayout.LayoutParams rlp =
          new RelativeLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
      rlp.addRule(RelativeLayout.CENTER_HORIZONTAL);
      rlp.addRule(RelativeLayout.ALIGN_PARENT_BOTTOM);
      rlp.bottomMargin = cardBottomMargin();
      lp = rlp;
    }
    else if (mFrame instanceof ConstraintLayout)
    {
      final ConstraintLayout.LayoutParams clp =
          new ConstraintLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
      clp.startToStart = ConstraintLayout.LayoutParams.PARENT_ID;
      clp.endToEnd = ConstraintLayout.LayoutParams.PARENT_ID;
      clp.bottomToBottom = ConstraintLayout.LayoutParams.PARENT_ID;
      clp.bottomMargin = getResources().getDimensionPixelSize(R.dimen.nav_menu_height)
                         + (int) (16 * getResources().getDisplayMetrics().density);
      lp = clp;
    }
    else
      return null;
    final View card = LayoutInflater.from(requireContext())
                       .inflate(R.layout.scar_hazard_direction_card, (ViewGroup) mFrame, false);
    bindDirection(card, R.id.scar_direction_ours, UserDirection.OURS);
    bindDirection(card, R.id.scar_direction_opposite, UserDirection.OPPOSITE);
    bindDirection(card, R.id.scar_direction_unsure, UserDirection.UNSURE);
    ((ViewGroup) mFrame).addView(card, lp);
    mDirectionCard = card;
    return card;
  }

  private void bindDirection(@NonNull View card, int id, @NonNull UserDirection direction)
  {
    final View button = card.findViewById(id);
    if (button != null)
      button.setOnClickListener(v -> onDirectionAnswer(direction));
  }

  /** Store the driver's answer for this camera and repaint so the filter picks it up at once. */
  private void onDirectionAnswer(@NonNull UserDirection direction)
  {
    final Hazard hazard = mDirectionCardHazard;
    hideDirectionCard();
    if (hazard == null)
      return;
    directionStore().set(hazard.getId(), direction);
    HazardMapLayer.requestRefresh();
    Toast.makeText(requireContext(), R.string.scar_direction_thanks, Toast.LENGTH_SHORT).show();
  }

  private void hideDirectionCard()
  {
    if (mDirectionCard != null)
      mDirectionCard.setVisibility(View.GONE);
    updateBuildVersion();
    mDirectionCardHazard = null;
    keepRadarHereClear();
    mDirectionHandler.removeCallbacksAndMessages(null);
  }

  /**
   * SCA-180 Rev 3 §R3 — a local confirm/dismiss vote. Optional and offline-first: it writes the
   * on-device store only, so it never blocks on the backend and never surfaces an error when the
   * backend is unreachable.
   */
  private void onHazardVote(boolean confirm)
  {
    final HazardAlert alert = mAlertCardHazard;
    hideHazardAlerter();
    if (alert == null)
      return;
    if (!confirm)
      HazardAlertService.dismissWarning(alert.getHazard().getId());
    HazardStore store = null;
    try
    {
      store = new HazardStore(requireContext());
      store.recordVote(alert.getHazard().getId(), HazardTimes.nowUtc(System.currentTimeMillis()), confirm);
    }
    catch (Exception ignored)
    {
      // Local persistence is best-effort: a locked store must never break the map.
    }
    finally
    {
      if (store != null)
        store.close();
    }
    Toast.makeText(requireContext(),
                   confirm ? R.string.scar_alert_thanks_still : R.string.scar_alert_thanks_gone,
                   Toast.LENGTH_SHORT).show();
  }

  private void resetHazardCapsule()
  {
    if (mCapsuleText == null || mCapsuleDot == null)
      return;
    mCapsuleText.setText(R.string.scar_capsule_all_clear);
    mHazardCapsule.setContentDescription(requireContext().getString(R.string.scar_capsule_content_description));
    mCapsuleDot.setBackgroundTintList(
        ColorStateList.valueOf(ContextCompat.getColor(requireContext(), R.color.scar_severity_neutral)));
  }

  private static String shortLabel(@NonNull Context context, @NonNull HazardType type)
  {
    return context.getString(switch (type)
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
    });
  }

  /** "Speed cameras · 400 m", or for a zone its length (what is left of it): "Possible radar · next 7 km". */
  @VisibleForTesting
  static String alertText(@NonNull Context context, @NonNull HazardAlert alert)
  {
    final Integer zoneKm = alert.getZoneKm();
    return shortLabel(context, WatchedZone.shownType(alert.getHazard())) + " · "
           + (alert.getHazard().isApproximate() ? context.getString(R.string.hazard_zone_approximate) + " · " : "")
           + (zoneKm != null ? context.getString(R.string.hazard_zone_next_km, zoneKm) : distanceText(alert.getDistanceM()));
  }

  private static String distanceText(double meters)
  {
    return meters < 1000 ? Math.round(meters) + " m" : String.format(Locale.getDefault(), "%.1f km", meters / 1000.0);
  }

  private static int dotColorRes(@NonNull HazardType type)
  {
    return switch (type)
    {
      case FIXED_CAMERA -> R.color.scar_severity_caution;
      case MOBILE_CAMERA -> R.color.scar_marker_camera;
      case POLICE -> R.color.scar_severity_warning;
      case ACCIDENT -> R.color.scar_severity_critical;
      case HAZARD -> R.color.scar_severity_neutral;
      case TRAFFIC_JAM -> R.color.scar_severity_info;
      case RED_LIGHT_CAMERA -> R.color.scar_marker_red_light;
      case ROADWORKS -> R.color.scar_severity_caution;
      case CLOSURE -> R.color.scar_severity_critical;
      case WEATHER -> R.color.scar_severity_info;
      case OBSTACLE -> R.color.scar_severity_warning;
      case DANGER_ZONE -> R.color.scar_severity_warning;
      case SURVEILLANCE_CAMERA -> R.color.scar_severity_info;
      case POSSIBLE_RADAR -> R.color.scar_marker_possible_radar;
    };
  }
  // For disabling bottom buttons which are visible in tablets
  private void setBottomButtonsHidden(boolean hide)
  {
    if (mBottomButtonsFrame != null)
      UiUtils.showIf(!hide, mBottomButtonsFrame);
    mBottomButtonsHidden = hide;
    updateBuildVersion();
  }

  /** The build version gives way to the route plan, the place page, the search and the hazard cards. */
  private void updateBuildVersion()
  {
    if (mBuildVersion == null)
      return;
    final boolean sheetOpen = mPlacePageViewModel.getMapObject().getValue() != null
                           || Boolean.TRUE.equals(mSearchPageViewModel.getSearchEnabled().getValue());
    final boolean cardShown = (mAlertCard != null && UiUtils.isVisible(mAlertCard))
                           || (mDirectionCard != null && UiUtils.isVisible(mDirectionCard))
                           || (mNicknameCard != null && mNicknameCard.getShown() != null);
    // "Radar here" takes the label's corner.
    final boolean radarHereShown = mRadarHere != null && mRadarHere.isShown();
    UiUtils.showIf(!mBottomButtonsHidden && !sheetOpen && !cardShown && !radarHereShown, mBuildVersion);
  }

  public void showButton(boolean show, MapButtonsController.MapButtons button)
  {
    // TODO(AB): Why do we need this check? Isn't it better to crash and fix the wrong logic ASAP?
    final View buttonView = mButtonsMap.get(button);
    if (buttonView == null)
      return;
    switch (button)
    {
    case zoom: UiUtils.showIf(show && Config.showZoomButtons(), buttonView); break;
    case toggleMapLayer:
      if (mToggleMapLayerButton != null)
        UiUtils.showIf(show && !isInNavigationMode(), mToggleMapLayerButton);
      break;
    case myPosition:
      if (mNavMyPosition != null)
        mNavMyPosition.showButton(show);
      break;
    case search: mSearchWheel.show(show);
    case bookmarks:
    case reportHazard:
    case parking:
    case places:
    case nearby:
    case menu: UiUtils.showIf(show, buttonView); break;
    case trackRecordingStatus:
      UiUtils.showIf(show, buttonView);
      animateIconBlinking(show, (FloatingActionButton) buttonView);
    }
  }

  void animateIconBlinking(boolean show, @NonNull FloatingActionButton button)
  {
    if (mBlinkingAnimator != null)
    {
      mBlinkingAnimator.cancel();
      mBlinkingAnimator = null;
    }
    if (show)
    {
      Drawable drawable = button.getDrawable();
      mBlinkingAnimator = ObjectAnimator.ofArgb(drawable, "tint", 0xFF757575, 0xFFFF0000);
      mBlinkingAnimator.setDuration(2500);
      mBlinkingAnimator.setEvaluator(new ArgbEvaluator());
      mBlinkingAnimator.setRepeatCount(ObjectAnimator.INFINITE);
      mBlinkingAnimator.setRepeatMode(ObjectAnimator.REVERSE);
      mBlinkingAnimator.start();
    }
  }

  private static int dpToPx(float dp, Context context)
  {
    return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, dp, context.getResources().getDisplayMetrics());
  }

  private void updateTopButtonsMargin(int margin)
  {
    if (margin == -1 || mTrackRecordingStatusButton == null)
      return;
    ViewGroup.MarginLayoutParams params = (ViewGroup.MarginLayoutParams) mTrackRecordingStatusButton.getLayoutParams();
    params.topMargin = margin;
    mTrackRecordingStatusButton.setLayoutParams(params);
  }

  @OptIn(markerClass = ExperimentalBadgeUtils.class)
  private void updateMenuBadge(Boolean enable)
  {
    final View menuButton = mButtonsMap.get(MapButtons.menu);
    final Context context = getContext();
    // Sometimes the global layout listener fires when the fragment is not attached to a context
    if (menuButton == null || context == null)
      return;
    final UpdateInfo info = MapManager.nativeGetUpdateInfo(null);
    final int count = (info == null ? 0 : info.filesCount);
    final int verticalOffset = dpToPx(8, context) + dpToPx(Integer.toString(0).length() * 5, context);

    if (count == 0)
    {
      BadgeUtils.detachBadgeDrawable(mBadgeDrawable, menuButton);
      mBadgeDrawable = BadgeDrawable.create(context);
      mBadgeDrawable.setMaxCharacterCount(0);
      mBadgeDrawable.setHorizontalOffset(verticalOffset);
      mBadgeDrawable.setVerticalOffset(dpToPx(9, context));
      mBadgeDrawable.setBackgroundColor(getResources().getColor(R.color.base_accent));
      mBadgeDrawable.setVisible(enable);
      BadgeUtils.attachBadgeDrawable(mBadgeDrawable, menuButton);
    }
  }

  @OptIn(markerClass = com.google.android.material.badge.ExperimentalBadgeUtils.class)
  public void updateMenuBadge()
  {
    final View menuButton = mButtonsMap.get(MapButtons.menu);
    final Context context = getContext();
    // Sometimes the global layout listener fires when the fragment is not attached to a context
    if (menuButton == null || context == null)
      return;
    final UpdateInfo info = MapManager.nativeGetUpdateInfo(null);
    final int count = (info == null ? 0 : info.filesCount);
    final int verticalOffset = dpToPx(8, context) + dpToPx(Integer.toString(0).length() * 5, context);
    BadgeUtils.detachBadgeDrawable(mBadgeDrawable, menuButton);
    mBadgeDrawable = BadgeDrawable.create(context);
    mBadgeDrawable.setMaxCharacterCount(3);
    mBadgeDrawable.setHorizontalOffset(verticalOffset);
    mBadgeDrawable.setVerticalOffset(dpToPx(9, context));
    mBadgeDrawable.setNumber(count);
    mBadgeDrawable.setVisible(count > 0);
    BadgeUtils.attachBadgeDrawable(mBadgeDrawable, menuButton);

    updateMenuBadge(TrackRecorder.nativeIsTrackRecordingEnabled());
  }

  public void updateHelpButtonIcon()
  {
    final View view = mButtonsMap.get(MapButtons.help);
    if (!(view instanceof FloatingActionButton helpButton))
      return;

    if (Framework.nativeCanShowCrowdfundingPromo() && !TextUtils.isEmpty(Utils.getDonateUrl(requireContext())))
    {
      helpButton.setImageResource(R.drawable.ic_crowdfunding);
      helpButton.getDrawable().setTintList(null);
    }
    else if (Config.isNY() && !TextUtils.isEmpty(Utils.getDonateUrl(requireContext())))
    {
      helpButton.setImageResource(R.drawable.ic_christmas_tree);
      helpButton.getDrawable().setTintList(null);
    }
    else
    {
      helpButton.setImageResource(app.organicmaps.branding.R.drawable.logo);
      // Scar Hazard Maps: the radar-scope logo is full colour in both themes.
      helpButton.getDrawable().setTintList(null);
    }
  }

  public void updateLayerButton()
  {
    if (mToggleMapLayerButton == null)
      return;
    final boolean buttonSelected = TrafficManager.INSTANCE.isEnabled() || IsolinesManager.isEnabled()
                                || SubwayManager.isEnabled() || Framework.nativeIsOutdoorsLayerEnabled()
                                || Framework.nativeIsHikingLayerEnabled() || Framework.nativeIsCyclingLayerEnabled()
                                || Framework.nativeIsBackgroundTilesEnabled();
    mToggleMapLayerButton.setHasActiveLayers(buttonSelected);
  }

  private boolean isBehindPlacePage(View v)
  {
    if (mPlacePageViewModel == null)
      return false;
    final Integer placePageWidth = mPlacePageViewModel.getPlacePageWidth().getValue();
    if (placePageWidth != null)
      return !(mContentWidth / 2 > (placePageWidth.floatValue() / 2.0) + v.getWidth());
    return true;
  }

  private boolean isBehindSearchSheet(View v)
  {
    if (mSearchPageViewModel == null)
      return false;
    final Integer searchPageWidth = mSearchPageViewModel.getSearchPageWidth().getValue();
    if (searchPageWidth != null)
      return !(mContentWidth / 2 > (searchPageWidth.floatValue() / 2.0) + v.getWidth());
    return true;
  }

  private boolean isMoving(View v)
  {
    return v.getTranslationY() < 0;
  }

  public void move(float translationY, boolean shouldActivate)
  {
    if (RoutingController.get().isNavigating() || mContentHeight == 0)
      return;
    final boolean pp = Boolean.TRUE.equals(mRoutingPlanViewModel.getIsPlacePageActive().getValue());
    // don't apply move in landscape
    if (!shouldActivate == pp || getResources().getConfiguration().orientation == Configuration.ORIENTATION_LANDSCAPE)
      return;
    if (mInnerRightButtonsFrame != null)
      applyMove(mInnerRightButtonsFrame, translationY);
  }

  private void moveForSearch(float translationY)
  {
    if (mContentHeight == 0)
      return;

    if (mInnerRightButtonsFrame != null
        && (isBehindSearchSheet(mInnerRightButtonsFrame) || isMoving(mInnerRightButtonsFrame)))
      applyMove(mInnerRightButtonsFrame, translationY);
    if (mInnerLeftButtonsFrame != null
        && (isBehindSearchSheet(mInnerLeftButtonsFrame) || isMoving(mInnerLeftButtonsFrame)))
      applyMove(mInnerLeftButtonsFrame, translationY);
  }

  private void applyMove(View frame, float translationY)
  {
    final float rightTranslation = translationY - frame.getBottom();
    final float appliedTranslation = rightTranslation <= 0 ? rightTranslation : 0;
    frame.setTranslationY(appliedTranslation);
    updateButtonsVisibility(appliedTranslation, frame);
  }

  public void updateButtonsVisibility()
  {
    if (mInnerLeftButtonsFrame != null)
      updateButtonsVisibility(mInnerLeftButtonsFrame.getTranslationY(), mInnerLeftButtonsFrame);
    if (mInnerRightButtonsFrame != null)
      updateButtonsVisibility(mInnerRightButtonsFrame.getTranslationY(), mInnerRightButtonsFrame);
  }

  private void updateButtonsVisibility(final float translation, @Nullable View parent)
  {
    if (parent == null)
      return;
    for (Map.Entry<MapButtons, View> entry : mButtonsMap.entrySet())
    {
      final View button = entry.getValue();
      if (button.getParent() == parent)
      {
        int toleranceOffset = 0;
        // Allow offset tolerance for zoom buttons
        switch (entry.getKey())
        {
        case zoomIn:
        case zoomOut:
        case zoom: toleranceOffset = -140; break;
        }
        showButton(getViewTopOffset(translation, button) >= toleranceOffset, entry.getKey());
      }
    }
  }

  private float getBottomButtonsHeight()
  {
    if (mBottomButtonsFrame != null && mFrame != null && UiUtils.isVisible(mFrame))
      return mBottomButtonsFrame.getMeasuredHeight();
    else
      return 0;
  }

  public void setButtonsHidden(boolean buttonHidden)
  {
    UiUtils.showIf(!buttonHidden, mFrame);
    if (!buttonHidden)
      updateButtonsVisibility();
    mMapButtonsViewModel.setBottomButtonsHeight(getBottomButtonsHeight());
  }

  private boolean isInNavigationMode()
  {
    return RoutingController.get().isPlanning() || RoutingController.get().isNavigating();
  }

  public void updateNavMyPositionButton(int newMode)
  {
    if (mNavMyPosition != null)
      mNavMyPosition.update(newMode);
  }

  private int getViewTopOffset(float translation, View v)
  {
    return (int) (translation + v.getTop());
  }

  @Override
  public void onViewCreated(@NonNull View view, @Nullable Bundle savedInstanceState)
  {
    super.onViewCreated(view, savedInstanceState);
    // FragmentStateManager requests insets for the frame before onViewCreated(), but the dispatch
    // itself only happens on the next layout pass — so a listener attached here still receives it.
    // Attaching in onResume() is too late: the dispatch has already run and nothing re-requests
    // insets for an already attached view, leaving the padding at zero.
    ViewCompat.setOnApplyWindowInsetsListener(
        view, WindowInsetUtils.PaddingInsetsListener.allSides(WindowInsetsCompat.Type.systemBars()
                                                              | WindowInsetsCompat.Type.displayCutout()));
  }

  @Override
  public void onStart()
  {
    super.onStart();
    final var viewLifecycleOwner = getViewLifecycleOwner();
    mRoutingPlanViewModel.getRoutingBottomDistanceToTop().observe(viewLifecycleOwner,
                                                                  mRoutingBottomDistanceToTopObserver);
    mPlacePageViewModel.getPlacePageDistanceToTop().observe(viewLifecycleOwner, mPlacePageDistanceToTopObserver);
    mMapButtonsViewModel.getBottomButtonsHidden().observe(viewLifecycleOwner, mBottomButtonHiddenObserver);
    mMapButtonsViewModel.getButtonsHidden().observe(viewLifecycleOwner, mButtonHiddenObserver);
    mSearchPageViewModel.getSearchPageDistanceToTop().observe(viewLifecycleOwner, mSearchPageDistanceToTopObserver);
    mPlacePageViewModel.getMapObject().observe(viewLifecycleOwner, mMapObjectObserver);
    mSearchPageViewModel.getSearchEnabled().observe(viewLifecycleOwner, mSearchEnabledObserver);
    mMapButtonsViewModel.getMyPositionMode().observe(viewLifecycleOwner, mMyPositionModeObserver);
    mMapButtonsViewModel.getSearchOption().observe(viewLifecycleOwner, mSearchOptionObserver);
    mMapButtonsViewModel.getTrackRecorderState().observe(viewLifecycleOwner, mTrackRecorderObserver);
    mMapButtonsViewModel.getTopButtonsMarginTop().observe(viewLifecycleOwner, mTopButtonMarginObserver);
    HazardAlertService.addListener(mHazardAlertListener);
    if (mRadarHere != null)
      mRadarHere.start();
    if (mTruckWarning != null)
      mTruckWarning.start();
    if (mDriveCard != null)
      mDriveCard.start();
    if (mRouteBar != null)
      mRouteBar.start();
    if (mPreviewBar != null)
      mPreviewBar.start();
    if (mNicknameCard != null)
    {
      mNicknameCard.start();
      mMapButtonsViewModel.getLayoutMode().observe(viewLifecycleOwner, mNicknameLayoutObserver);
    }
  }

  @Override
  public void onResume()
  {
    super.onResume();
    if (mMapButtonsViewModel.getLayoutMode().getValue() == LayoutMode.navigation)
      mSearchWheel.onResume();
    updateMenuBadge();
    updateLayerButton();
    updateHelpButtonIcon();
    updateHazardModeChip();
  }

  @Override
  public void onStop()
  {
    super.onStop();
    HazardAlertService.removeListener(mHazardAlertListener);
    if (mRadarHere != null)
      mRadarHere.stop();
    if (mTruckWarning != null)
      mTruckWarning.stop();
    if (mDriveCard != null)
      mDriveCard.stop();
    if (mRouteBar != null)
      mRouteBar.stop();
    if (mPreviewBar != null)
      mPreviewBar.stop();
    if (mNicknameCard != null)
      mNicknameCard.stop();
    // The timer that ends the warning goes with it, or it would still stand there when the map comes back.
    mCapsuleHandler.removeCallbacksAndMessages(null);
    resetHazardCapsule();
    hideHazardAlerter();
    hideDirectionCard();
    if (mBlinkingAnimator != null)
    {
      mBlinkingAnimator.cancel();
      mBlinkingAnimator = null;
    }
  }

  public void onSearchOptionChange(@Nullable SearchWheel.SearchOption searchOption)
  {
    if (searchOption == null && mMapButtonsViewModel.getLayoutMode().getValue() == LayoutMode.navigation)
      mSearchWheel.reset();
  }

  public enum LayoutMode
  {
    regular,
    planning,
    navigation
  }

  public enum MapButtons
  {
    myPosition,
    toggleMapLayer,
    zoomIn,
    zoomOut,
    zoom,
    search,
    bookmarks,
    menu,
    help,
    directions,
    reportHazard,
    parking,
    places,
    nearby,
    trackRecordingStatus
  }

  public interface MapButtonClickListener
  {
    void onMapButtonClick(MapButtons button);

    void onSearchCanceled();
  }

  private class ContentViewLayoutChangeListener implements View.OnLayoutChangeListener
  {
    @NonNull
    private final View mContentView;

    public ContentViewLayoutChangeListener(@NonNull View contentView)
    {
      mContentView = contentView;
    }

    @Override
    public void onLayoutChange(View v, int left, int top, int right, int bottom, int oldLeft, int oldTop, int oldRight,
                               int oldBottom)
    {
      mContentHeight = bottom - top;
      mContentWidth = right - left;
      mMapButtonsViewModel.setBottomButtonsHeight(getBottomButtonsHeight());
      mContentView.removeOnLayoutChangeListener(this);
    }
  }
}
