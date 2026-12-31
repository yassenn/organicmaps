package app.organicmaps.settings;

import android.annotation.SuppressLint;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.format.Formatter;
import android.view.View;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AlertDialog;
import androidx.preference.ListPreference;
import androidx.preference.Preference;
import androidx.preference.PreferenceCategory;
import androidx.preference.SeekBarPreference;
import androidx.preference.TwoStatePreference;
import app.organicmaps.MwmApplication;
import app.organicmaps.R;
import app.organicmaps.datamove.DataMove;
import app.organicmaps.downloader.OnmapDownloader;
import app.organicmaps.editor.LanguagesFragment;
import app.organicmaps.editor.ProfileActivity;
import app.organicmaps.help.HelpActivity;
import app.organicmaps.sdk.Detail3d;
import app.organicmaps.sdk.Framework;
import app.organicmaps.sdk.Night3dLook;
import app.organicmaps.sdk.PositionMarker;
import app.organicmaps.sdk.Terrain3d;
import app.organicmaps.sdk.downloader.MapManager;
import app.organicmaps.sdk.editor.OsmOAuth;
import app.organicmaps.sdk.editor.data.Language;
import app.organicmaps.sdk.location.LocationHelper;
import app.organicmaps.sdk.routing.RoutingOptions;
import app.organicmaps.sdk.search.SearchRecents;
import app.organicmaps.sdk.settings.MapLanguageCode;
import app.organicmaps.sdk.settings.UnitLocale;
import app.organicmaps.sdk.util.Config;
import app.organicmaps.sdk.util.NetworkPolicy;
import app.organicmaps.sdk.util.PowerManagment;
import app.organicmaps.sdk.util.SharedPropertiesUtils;
import app.organicmaps.sdk.util.log.LogsManager;
import app.organicmaps.selfinstall.AutoSelfInstaller;
import app.organicmaps.selfinstall.AutoState;
import app.organicmaps.timetables.TimetableUpdates;
import app.organicmaps.util.ThemeSwitcher;
import app.organicmaps.util.Utils;
import app.organicmaps.widget.colorpicker.ColorPickerFragment;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

public class SettingsPrefsFragment
    extends BaseXmlSettingsFragment implements LanguagesFragment.Listener, ColorPickerFragment.OnColorChangeListener
{
  private static final String STATE_MAY_ASK_FOR_TIMETABLES = "may_ask_for_timetables";
  @Nullable
  private AlertDialog mTimetableDialog;
  /// From the tap on "Update now" until the question about mobile data is answered.
  private boolean mMayAskForTimetables;
  private static final long CAR_SIZE_DELAY_MS = 200;
  private final Handler mHandler = new Handler(Looper.getMainLooper());
  /// The size under the finger on the slider, the map gets it when the finger rests. Null if the map has it.
  @Nullable
  private Integer mNewCarSize;
  private final Runnable mApplyCarSize = this::applyCarSize;

  @Override
  protected int getXmlResources()
  {
    return R.xml.prefs_main;
  }

  @Override
  public void onViewCreated(@NonNull View view, @Nullable Bundle savedInstanceState)
  {
    super.onViewCreated(view, savedInstanceState);

    initStoragePrefCallbacks();
    initMeasureUnitsPrefsCallbacks();
    initZoomPrefsCallbacks();
    initMapStylePrefsCallbacks();
    initAutoDownloadPrefsCallbacks();
    initTimetablePrefsCallbacks(savedInstanceState);
    initLargeFontSizePrefsCallbacks();
    initTransliterationPrefsCallbacks();
    init3dModePrefsCallbacks();
    initNight3dLookPrefsCallbacks();
    initTerrain3dPrefsCallbacks();
    initPositionMarkerPrefsCallbacks();
    initPerspectivePrefsCallbacks();
    initAutoZoomPrefsCallbacks();
    initLoggingEnabledPrefsCallbacks();
    initEmulationBadStorage();
    initUseMobileDataPrefsCallbacks();
    initPowerManagementPrefsCallbacks();
    initBookmarksTextPlacementPrefsCallbacks();
    initShowDownloadedRegionsPrefsCallbacks();
    initPlayServicesPrefsCallbacks();
    initSearchPrivacyPrefsCallbacks();
    initScreenSleepEnabledPrefsCallbacks();
    initShowOnLockScreenPrefsCallbacks();
    initNightNavigationPrefsCallbacks();
    initDriveLearningPrefsCallbacks();
  }

  private void updateVoiceInstructionsPrefsSummary()
  {
    final Preference pref = getPreference(getString(R.string.pref_tts_screen));
    pref.setSummary(Config.TTS.isEnabled() ? R.string.on : R.string.off);
  }

  private void updateMapLanguageCodeSummary()
  {
    final Preference pref = getPreference(getString(R.string.pref_map_locale));
    Locale locale = new Locale(MapLanguageCode.getMapLanguageCode());
    pref.setSummary(locale.getDisplayLanguage());
  }

  private void updateRoutingSettingsPrefsSummary()
  {
    final Preference pref = getPreference(getString(R.string.prefs_routing));
    pref.setSummary(RoutingOptions.hasAnyOptions() ? R.string.on : R.string.off);
  }

  private void updateProfileSettingsPrefsSummary()
  {
    final Preference pref = getPreference(getString(R.string.pref_osm_profile));
    if (OsmOAuth.isAuthorized())
    {
      final String username = OsmOAuth.getUsername();
      pref.setSummary(username);
    }
    else
      pref.setSummary(R.string.not_signed_in);
  }

  private void updateAndroidAutoPref()
  {
    if (!AutoSelfInstaller.isAvailable())
      return;
    final Preference pref = getPreference(getString(R.string.pref_android_auto_screen));
    pref.setVisible(true);
    pref.setSummary(AutoSelfInstaller.getState(requireContext()) == AutoState.READY
                        ? R.string.auto_self_install_ready
                        : R.string.auto_self_install_not_ready);
  }

  @Override
  public void onResume()
  {
    super.onResume();

    updateProfileSettingsPrefsSummary();
    // A car may have been connected in the meantime.
    updatePositionMarkerPrefs();
    updateVoiceInstructionsPrefsSummary();
    updateRoutingSettingsPrefsSummary();
    updateMapLanguageCodeSummary();
    updateAndroidAutoPref();
    getPreference(getString(R.string.pref_data_move_screen)).setVisible(DataMove.isAvailable());
    getPreference(getString(R.string.pref_driving_nickname_screen))
        .setSummary(DrivingNames.summary(requireContext()));
  }

  @Override
  public boolean onPreferenceTreeClick(Preference preference)
  {
    final String key = preference.getKey();
    if (key != null)
    {
      if (key.equals(getString(R.string.pref_osm_profile)))
      {
        startActivity(new Intent(requireActivity(), ProfileActivity.class));
      }
      else if (key.equals(getString(R.string.pref_tts_screen)))
      {
        getSettingsActivity().stackFragment(VoiceInstructionsSettingsFragment.class,
                                            getString(R.string.pref_tts_enable_title), null);
      }
      else if (key.equals(getString(R.string.pref_hazards_screen)))
      {
        getSettingsActivity().stackFragment(HazardSettingsFragment.class,
                                            getString(R.string.pref_hazards_screen_title), null);
      }
      else if (key.equals(getString(R.string.pref_driving_nickname_screen)))
      {
        getSettingsActivity().stackFragment(DrivingNicknameSettingsFragment.class,
                                            getString(R.string.driving_nickname), null);
      }
      else if (key.equals(getString(R.string.pref_trip_log_screen)))
      {
        getSettingsActivity().stackFragment(TripLogSettingsFragment.class, getString(R.string.scar_trips), null);
      }
      else if (key.equals(getString(R.string.pref_data_move_screen)))
      {
        getSettingsActivity().stackFragment(DataMoveSettingsFragment.class, getString(R.string.data_move_title), null);
      }
      else if (key.equals(getString(R.string.pref_android_auto_screen)))
      {
        getSettingsActivity().stackFragment(AndroidAutoSettingsFragment.class,
                                            getString(R.string.auto_self_install_title), null);
      }
      else if (key.equals(getString(R.string.pref_bg_tiles_screen)))
      {
        getSettingsActivity().stackFragment(BgTilesSettingsFragment.class, getString(R.string.pref_bg_tiles_title),
                                            null);
      }
      else if (key.equals(getString(R.string.pref_help)))
      {
        startActivity(new Intent(requireActivity(), HelpActivity.class));
      }
      else if (key.equals(getString(R.string.pref_map_locale)))
      {
        LanguagesFragment langFragment = (LanguagesFragment) getSettingsActivity().stackFragment(
            LanguagesFragment.class, getString(R.string.change_map_locale), null);
        langFragment.setListener(this);
      }
    }
    return super.onPreferenceTreeClick(preference);
  }

  private void initLargeFontSizePrefsCallbacks()
  {
    final Preference pref = getPreference(getString(R.string.pref_large_fonts_size));

    ((TwoStatePreference) pref).setChecked(Config.isLargeFontsSize());
    pref.setOnPreferenceChangeListener((preference, newValue) -> {
      final boolean oldVal = Config.isLargeFontsSize();
      final boolean newVal = (Boolean) newValue;
      if (oldVal != newVal)
        Config.setLargeFontsSize(newVal);

      return true;
    });
  }

  private void initTransliterationPrefsCallbacks()
  {
    final Preference pref = getPreference(getString(R.string.pref_transliteration));

    ((TwoStatePreference) pref).setChecked(Config.isTransliteration());
    pref.setOnPreferenceChangeListener((preference, newValue) -> {
      final boolean oldVal = Config.isTransliteration();
      final boolean newVal = (Boolean) newValue;
      if (oldVal != newVal)
        Config.setTransliteration(newVal);

      return true;
    });
  }

  private void initUseMobileDataPrefsCallbacks()
  {
    final ListPreference mobilePref = getPreference(getString(R.string.pref_use_mobile_data));

    NetworkPolicy.Type curValue = Config.getUseMobileDataSettings();
    if (curValue == NetworkPolicy.Type.NOT_TODAY || curValue == NetworkPolicy.Type.TODAY)
      curValue = NetworkPolicy.Type.ASK;
    mobilePref.setValue(curValue.name());
    mobilePref.setOnPreferenceChangeListener((preference, newValue) -> {
      final String valueStr = (String) newValue;
      NetworkPolicy.Type type = NetworkPolicy.Type.valueOf(valueStr);
      Config.setUseMobileDataSettings(type);
      return true;
    });
  }

  private void initPowerManagementPrefsCallbacks()
  {
    final ListPreference powerManagementPref = getPreference(getString(R.string.pref_power_management));

    @PowerManagment.SchemeType
    int curValue = PowerManagment.getScheme();
    powerManagementPref.setValue(String.valueOf(curValue));

    powerManagementPref.setOnPreferenceChangeListener((preference, newValue) -> {
      @PowerManagment.SchemeType
      int scheme = Integer.parseInt((String) newValue);

      PowerManagment.setScheme(scheme);

      disableOrEnable3DBuildingsForPowerMode(scheme);
      updatePerspectivePref();

      return true;
    });
  }

  private void initLoggingEnabledPrefsCallbacks()
  {
    final Preference pref = getPreference(getString(R.string.pref_enable_logging));

    ((TwoStatePreference) pref).setChecked(LogsManager.INSTANCE.isFileLoggingEnabled());
    pref.setOnPreferenceChangeListener((preference, newValue) -> {
      if (!LogsManager.INSTANCE.setFileLoggingEnabled((Boolean) newValue))
      {
        // It's a very rare condition when debugging, so we can do without translation.
        Utils.showSnackbar(requireView(), "ERROR: Can't create a logs folder!");
        return false;
      }
      return true;
    });
  }

  private void initEmulationBadStorage()
  {
    final Preference pref = findPreference(getString(R.string.pref_emulate_bad_external_storage));
    if (pref == null)
      return;

    if (!SharedPropertiesUtils.shouldShowEmulateBadStorageSetting())
      removePreference(getString(R.string.pref_settings_general), pref);
    else
      pref.setVisible(true);
  }

  private void initAutoZoomPrefsCallbacks()
  {
    final TwoStatePreference pref = getPreference(getString(R.string.pref_auto_zoom));

    boolean autozoomEnabled = Framework.nativeGetAutoZoomEnabled();
    pref.setChecked(autozoomEnabled);
    pref.setOnPreferenceChangeListener((preference, newValue) -> {
      Framework.nativeSetAutoZoomEnabled((boolean) newValue);
      return true;
    });
  }

  private void initPlayServicesPrefsCallbacks()
  {
    final Preference pref = findPreference(getString(R.string.pref_play_services));
    if (pref == null)
      return;

    if (!MwmApplication.from(requireContext()).getLocationHelper().isGmsLocationProviderAvailable())
      removePreference(getString(R.string.pref_privacy), pref);
    else
    {
      ((TwoStatePreference) pref).setChecked(Config.useGoogleServices());
      pref.setOnPreferenceChangeListener(new Preference.OnPreferenceChangeListener() {
        @SuppressLint("MissingPermission")
        @Override
        public boolean onPreferenceChange(@NonNull Preference preference, Object newValue)
        {
          final LocationHelper locationHelper = MwmApplication.from(requireContext()).getLocationHelper();
          boolean oldVal = Config.useGoogleServices();
          boolean newVal = (Boolean) newValue;
          if (oldVal != newVal)
          {
            Config.setUseGoogleService(newVal);
            if (locationHelper.isActive())
            {
              locationHelper.stop();
              locationHelper.start();
            }
          }
          return true;
        }
      });
    }
  }

  private void initDriveLearningPrefsCallbacks()
  {
    final TwoStatePreference learning = getPreference(getString(R.string.pref_drive_learning));
    learning.setChecked(Framework.nativeIsDriveLearningEnabled());
    learning.setOnPreferenceChangeListener((preference, newValue) -> {
      Framework.nativeSetDriveLearningEnabled((Boolean) newValue);
      return true;
    });

    final Preference erase = getPreference(getString(R.string.pref_drive_learning_erase));
    updateLearnedTripsSummary(erase);
    erase.setOnPreferenceClickListener(preference -> {
      new MaterialAlertDialogBuilder(requireActivity(), R.style.MwmTheme_AlertDialog)
          .setTitle(R.string.scar_drive_learning_erase)
          .setMessage(R.string.scar_drive_learning_erase_message)
          .setNegativeButton(R.string.cancel, null)
          .setPositiveButton(R.string.scar_drive_learning_erase_confirm,
                             (dialog, which) -> {
                               Framework.nativeEraseDriveHistory();
                               updateLearnedTripsSummary(preference);
                             })
          .show();
      return true;
    });
  }

  private void updateLearnedTripsSummary(@NonNull Preference preference)
  {
    final int[] trips = Framework.nativeGetLearnedTripsSummary();
    preference.setSummary(trips[0] == 0 ? getString(R.string.scar_drive_learning_no_trips)
                                        : getResources().getQuantityString(R.plurals.scar_drive_learning_trips,
                                                                           trips[0], trips[0], trips[1]));
  }

  private void initSearchPrivacyPrefsCallbacks()
  {
    final Preference pref = findPreference(getString(R.string.pref_search_history));
    if (pref == null)
      return;

    final boolean isHistoryEnabled = Config.isSearchHistoryEnabled();
    ((TwoStatePreference) pref).setChecked(isHistoryEnabled);
    pref.setOnPreferenceChangeListener((preference, newValue) -> {
      boolean newVal = (Boolean) newValue;
      if (newVal != Config.isSearchHistoryEnabled())
      {
        Config.setSearchHistoryEnabled(newVal);
        if (newVal)
          SearchRecents.refresh();
        else
          SearchRecents.clear();
      }
      return true;
    });
  }

  private void init3dModePrefsCallbacks()
  {
    final TwoStatePreference pref = getPreference(getString(R.string.pref_3d_buildings));

    final Framework.Params3dMode _3d = new Framework.Params3dMode();
    Framework.nativeGet3dMode(_3d);

    // Read power managements preference.
    final ListPreference powerManagementPref = getPreference(getString(R.string.pref_power_management));
    final String powerManagementValueStr = powerManagementPref.getValue();
    final Integer powerManagementValue =
        (powerManagementValueStr != null) ? Integer.parseInt(powerManagementValueStr) : null;
    disableOrEnable3DBuildingsForPowerMode(powerManagementValue);

    pref.setOnPreferenceChangeListener((preference, newValue) -> {
      Framework.Params3dMode current = new Framework.Params3dMode();
      Framework.nativeGet3dMode(current);
      Framework.nativeSet3dMode(current.enabled, (Boolean) newValue);
      return true;
    });
  }

  private void initTerrain3dPrefsCallbacks()
  {
    final TwoStatePreference terrain = getPreference(getString(R.string.pref_terrain3d));
    terrain.setChecked(Terrain3d.isEnabled());
    terrain.setOnPreferenceChangeListener((preference, newValue) -> {
      Terrain3d.setEnabled((Boolean) newValue);
      return true;
    });

    final ListPreference height = getPreference(getString(R.string.pref_terrain3d_height));
    height.setValue(String.valueOf(Terrain3d.getHeightLevel()));
    height.setOnPreferenceChangeListener((preference, newValue) -> {
      Terrain3d.setHeightLevel(Integer.parseInt((String) newValue));
      return true;
    });

    // Shown with the level of now, when it is chosen automatically.
    final ListPreference detail = getPreference(getString(R.string.pref_detail3d));
    detail.setValue(String.valueOf(Detail3d.getChoice()));
    detail.setSummaryProvider(preference -> {
      if (!String.valueOf(Detail3d.AUTOMATIC).equals(detail.getValue()))
        return detail.getEntry();
      final CharSequence level = detail.getEntries()[detail.findIndexOfValue(String.valueOf(Detail3d.getLevel()))];
      return getString(app.organicmaps.car.R.string.pref_detail3d_automatic_now, level);
    });
    detail.setOnPreferenceChangeListener((preference, newValue) -> {
      Detail3d.setChoice(Integer.parseInt((String) newValue));
      return true;
    });

    final ListPreference buildings = getPreference(getString(R.string.pref_buildings_height));
    buildings.setValue(String.valueOf(Terrain3d.getBuildingsHeightLevel()));
    buildings.setOnPreferenceChangeListener((preference, newValue) -> {
      Terrain3d.setBuildingsHeightLevel(Integer.parseInt((String) newValue));
      return true;
    });

    final TwoStatePreference thirdPerson = getPreference(getString(R.string.pref_third_person_view));
    thirdPerson.setChecked(Terrain3d.isThirdPersonView());
    thirdPerson.setOnPreferenceChangeListener((preference, newValue) -> {
      Terrain3d.setThirdPersonView((Boolean) newValue);
      return true;
    });

    final ListPreference distance = getPreference(getString(R.string.pref_third_person_distance));
    distance.setValue(String.valueOf(Terrain3d.getThirdPersonDistanceLevel()));
    distance.setOnPreferenceChangeListener((preference, newValue) -> {
      Terrain3d.setThirdPersonDistanceLevel(Integer.parseInt((String) newValue));
      return true;
    });
  }

  private void initNight3dLookPrefsCallbacks()
  {
    final TwoStatePreference pref = getPreference(getString(R.string.pref_night3d_look));
    pref.setChecked(Night3dLook.isEnabled());
    pref.setOnPreferenceChangeListener((preference, newValue) -> {
      Night3dLook.setEnabled((Boolean) newValue);
      disableOrEnable3DBuildingsForPowerMode(PowerManagment.getScheme());
      updatePerspectivePref();
      return true;
    });
  }

  private void initPositionMarkerPrefsCallbacks()
  {
    final ListPreference marker = getPreference(getString(R.string.pref_position_marker));
    marker.setOnPreferenceChangeListener((preference, newValue) -> {
      PositionMarker.setCar(getResources().getStringArray(R.array.position_marker_values)[1].equals(newValue));
      updatePositionMarkerPrefs();
      return true;
    });

    final ListPreference car = getPreference(getString(R.string.pref_marker_car));
    car.setOnPreferenceChangeListener((preference, newValue) -> {
      PositionMarker.pickCar((String) newValue);
      updatePositionMarkerPrefs();
      return true;
    });

    final TwoStatePreference auto = getPreference(getString(R.string.pref_marker_car_auto));
    auto.setOnPreferenceChangeListener((preference, newValue) -> {
      PositionMarker.useConnectedCar((Boolean) newValue);
      updatePositionMarkerPrefs();
      return true;
    });

    initCarLookPrefsCallbacks();
    updatePositionMarkerPrefs();
  }

  private void initCarLookPrefsCallbacks()
  {
    final CarPreviewPreference preview = getPreference(getString(R.string.pref_marker_car_preview));
    preview.setOnResetListener(() -> {
      mNewCarSize = PositionMarker.DEFAULT_CAR_SIZE;
      applyCarSize();
      updatePositionMarkerPrefs();
    });

    final SeekBarPreference size = getPreference(getString(R.string.pref_marker_car_size));
    size.setOnPreferenceChangeListener((preference, newValue) -> {
      mNewCarSize = (Integer) newValue;
      updateCarPreview();
      mHandler.removeCallbacks(mApplyCarSize);
      mHandler.postDelayed(mApplyCarSize, CAR_SIZE_DELAY_MS);
      return true;
    });

    // The low view is a kind of following the tilt: prefs_main.xml disables it with it.
    final TwoStatePreference followTilt = getPreference(getString(R.string.pref_marker_follow_tilt));
    followTilt.setOnPreferenceChangeListener((preference, newValue) -> {
      PositionMarker.followTilt((Boolean) newValue);
      return true;
    });

    final TwoStatePreference lowView = getPreference(getString(R.string.pref_marker_low_view));
    lowView.setOnPreferenceChangeListener((preference, newValue) -> {
      PositionMarker.enableLowView((Boolean) newValue);
      return true;
    });

    final TwoStatePreference halo = getPreference(getString(R.string.pref_marker_halo));
    halo.setOnPreferenceChangeListener((preference, newValue) -> {
      PositionMarker.enableHalo((Boolean) newValue);
      updatePositionMarkerPrefs();
      return true;
    });

    final HaloColorPreference color = getPreference(getString(R.string.pref_marker_halo_color));
    color.setListener(new HaloColorPreference.Listener() {
      @Override
      public void onHaloColorPicked(int picked)
      {
        onColorSet(picked);
      }

      @Override
      public void onCustomHaloColor()
      {
        ColorPickerFragment.show(getChildFragmentManager(), PositionMarker.getHaloColor());
      }
    });
  }

  /// The halo color, a preset or from the color picker.
  @Override
  public void onColorSet(int color)
  {
    PositionMarker.setHaloColor(color);
    updatePositionMarkerPrefs();
  }

  private void applyCarSize()
  {
    mHandler.removeCallbacks(mApplyCarSize);
    if (mNewCarSize == null)
      return;
    PositionMarker.setCarSize(mNewCarSize);
    mNewCarSize = null;
  }

  private void updateCarPreview()
  {
    final int size = mNewCarSize != null ? mNewCarSize : PositionMarker.getCarSize();
    final Integer halo = PositionMarker.isHaloEnabled() ? PositionMarker.getHaloColor() : null;
    final CarPreviewPreference preview = getPreference(getString(R.string.pref_marker_car_preview));
    preview.show(new CarLook(PositionMarker.getCarId(), size, halo));
  }

  private void updateCarLookPrefs(boolean isCar)
  {
    getPreference(getString(R.string.pref_marker_car_preview)).setVisible(isCar);
    updateCarPreview();

    final SeekBarPreference size = getPreference(getString(R.string.pref_marker_car_size));
    size.setVisible(isCar);
    if (mNewCarSize == null)
      size.setValue(PositionMarker.getCarSize());

    final TwoStatePreference followTilt = getPreference(getString(R.string.pref_marker_follow_tilt));
    followTilt.setVisible(isCar);
    followTilt.setChecked(PositionMarker.isTiltFollowed());

    final TwoStatePreference lowView = getPreference(getString(R.string.pref_marker_low_view));
    lowView.setVisible(isCar);
    lowView.setChecked(PositionMarker.isLowViewEnabled());

    final TwoStatePreference halo = getPreference(getString(R.string.pref_marker_halo));
    halo.setVisible(isCar);
    halo.setChecked(PositionMarker.isHaloEnabled());

    final HaloColorPreference color = getPreference(getString(R.string.pref_marker_halo_color));
    color.setVisible(isCar && PositionMarker.isHaloEnabled());
    color.setColor(PositionMarker.getHaloColor());
  }

  private void updatePositionMarkerPrefs()
  {
    final boolean isCar = PositionMarker.isCar();
    final ListPreference marker = getPreference(getString(R.string.pref_position_marker));
    marker.setValueIndex(isCar ? 1 : 0);

    final ListPreference car = getPreference(getString(R.string.pref_marker_car));
    car.setVisible(isCar);
    car.setValue(PositionMarker.getCarId());

    final TwoStatePreference auto = getPreference(getString(R.string.pref_marker_car_auto));
    auto.setVisible(isCar);
    auto.setChecked(PositionMarker.isConnectedCarUsed());

    updateCarLookPrefs(isCar);
  }

  // Argument `powerManagementValue` could be null on the first app run.
  private void disableOrEnable3DBuildingsForPowerMode(@Nullable Integer powerManagementValue)
  {
    final TwoStatePreference pref = getPreference(getString(R.string.pref_3d_buildings));

    if (powerManagementValue != null && powerManagementValue == PowerManagment.HIGH)
    {
      pref.setShouldDisableView(true);
      pref.setEnabled(false);
      pref.setSummary(getString(R.string.pref_map_3d_buildings_disabled_summary));
      pref.setChecked(false);
    }
    else if (Night3dLook.isEnabled())
    {
      pref.setShouldDisableView(true);
      pref.setEnabled(false);
      pref.setSummary(getString(app.organicmaps.car.R.string.pref_3d_by_look_summary));
      pref.setChecked(true);
    }
    else
    {
      final Framework.Params3dMode _3d = new Framework.Params3dMode();
      Framework.nativeGet3dMode(_3d);

      pref.setShouldDisableView(false);
      pref.setEnabled(true);
      pref.setSummary("");
      pref.setChecked(_3d.buildings);
    }
  }

  private void initPerspectivePrefsCallbacks()
  {
    updatePerspectivePref();

    final TwoStatePreference pref = getPreference(getString(R.string.pref_3d));
    pref.setOnPreferenceChangeListener((preference, newValue) -> {
      Framework.Params3dMode current = new Framework.Params3dMode();
      Framework.nativeGet3dMode(current);
      Framework.nativeSet3dMode((Boolean) newValue, current.buildings);
      return true;
    });
  }

  // The 3D driving look has the perspective always on, unless the battery is saved. The user's own choice is back when
  // the look is off.
  private void updatePerspectivePref()
  {
    final TwoStatePreference pref = getPreference(getString(R.string.pref_3d));
    final boolean isLookOn = Night3dLook.isEnabled();
    final int scheme = PowerManagment.getScheme();
    final boolean isSavingPower = scheme == PowerManagment.MEDIUM || scheme == PowerManagment.HIGH;

    final Framework.Params3dMode _3d = new Framework.Params3dMode();
    Framework.nativeGet3dMode(_3d);

    pref.setShouldDisableView(isLookOn);
    pref.setEnabled(!isLookOn);
    if (isLookOn)
      pref.setSummary(isSavingPower ? app.organicmaps.car.R.string.pref_3d_power_saving_summary
                                    : app.organicmaps.car.R.string.pref_3d_by_look_summary);
    else
      pref.setSummary("");
    pref.setChecked(isLookOn ? !isSavingPower : _3d.enabled);
  }

  private void initAutoDownloadPrefsCallbacks()
  {
    final TwoStatePreference pref = getPreference(getString(R.string.pref_autodownload));

    pref.setChecked(Config.isAutodownloadEnabled());
    pref.setOnPreferenceChangeListener((preference, newValue) -> {
      final boolean value = (boolean) newValue;
      Config.setAutodownloadEnabled(value);

      if (value)
        OnmapDownloader.setAutodownloadLocked(false);

      return true;
    });
  }

  private void initTimetablePrefsCallbacks(@Nullable Bundle savedInstanceState)
  {
    final Context context = requireContext().getApplicationContext();
    final TwoStatePreference auto = getPreference(getString(R.string.pref_timetable_auto_update));
    auto.setChecked(TimetableUpdates.isEnabled(context));
    auto.setOnPreferenceChangeListener((preference, newValue) -> {
      TimetableUpdates.setEnabled(context, (Boolean) newValue);
      return true;
    });

    final Preference now = getPreference(getString(R.string.pref_timetable_update_now));
    now.setOnPreferenceClickListener(preference -> {
      mMayAskForTimetables = true;
      TimetableUpdates.updateNow(context, false /* isMeteredAllowed */);
      return true;
    });
    if (savedInstanceState != null)
      mMayAskForTimetables = savedInstanceState.getBoolean(STATE_MAY_ASK_FOR_TIMETABLES);
    TimetableUpdates.getState().observe(getViewLifecycleOwner(), state -> {
      now.setSummary(TimetableUpdates.getText(requireContext(), state));
      if (state.getStep() == TimetableUpdates.Step.ASK && mMayAskForTimetables)
        askForTimetablesOverMobile(state.getBytes());
    });
    // A result stays when the screen is turned.
    if (savedInstanceState == null || TimetableUpdates.getState().getValue() == null)
      TimetableUpdates.refresh(context);
  }

  @Override
  public void onSaveInstanceState(@NonNull Bundle outState)
  {
    super.onSaveInstanceState(outState);
    outState.putBoolean(STATE_MAY_ASK_FOR_TIMETABLES, mMayAskForTimetables);
  }

  private void onTimetableAnswer(boolean isYes)
  {
    mMayAskForTimetables = false;
    // The answer may come when the screen is gone.
    final Context context = getContext();
    if (context == null)
      return;
    if (isYes)
      TimetableUpdates.updateNow(context, true /* isMeteredAllowed */);
    else
      TimetableUpdates.refresh(context);
  }

  private void askForTimetablesOverMobile(long bytes)
  {
    if (mTimetableDialog != null && mTimetableDialog.isShowing())
      return;
    mTimetableDialog = new MaterialAlertDialogBuilder(requireActivity(), R.style.MwmTheme_AlertDialog)
                           .setTitle(R.string.download_over_mobile_header)
                           .setMessage(Formatter.formatShortFileSize(requireContext(), bytes))
                           .setPositiveButton(R.string.download, (dialog, which) -> onTimetableAnswer(true))
                           .setNegativeButton(R.string.cancel, (dialog, which) -> onTimetableAnswer(false))
                           .setOnCancelListener(dialog -> onTimetableAnswer(false))
                           .show();
  }

  @Override
  public void onPause()
  {
    super.onPause();
    applyCarSize();
  }

  @Override
  public void onDestroyView()
  {
    if (mTimetableDialog != null)
      mTimetableDialog.dismiss();
    mTimetableDialog = null;
    super.onDestroyView();
  }

  private void initMapStylePrefsCallbacks()
  {
    final ListPreference pref = getPreference(getString(R.string.pref_map_appearance));
    final List<Config.UiTheme> availableThemes = getAvailableUiThemes();
    pref.setEntries(getThemeEntries(availableThemes));
    pref.setEntryValues(getThemeEntryValues(availableThemes));

    final Config.UiTheme currentTheme = Config.UiTheme.getUiThemePreference();
    pref.setValue(currentTheme.value);
    pref.setSummary(getString(getThemeTitle(currentTheme)));
    pref.setOnPreferenceChangeListener((preference, newValue) -> {
      final var newTheme = Config.UiTheme.ofValue((String) newValue);
      if (!Config.UiTheme.setUiThemePreference(newTheme))
        return true;

      ThemeSwitcher.INSTANCE.synchronizeApplicationTheme();
      pref.setSummary(getString(getThemeTitle(newTheme)));
      return true;
    });
  }

  @NonNull
  private List<Config.UiTheme> getAvailableUiThemes()
  {
    final List<Config.UiTheme> themes = new ArrayList<>(4);
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q)
      themes.add(Config.UiTheme.SYSTEM);
    themes.add(Config.UiTheme.LIGHT);
    themes.add(Config.UiTheme.DARK);
    themes.add(Config.UiTheme.SCHEDULED);
    return themes;
  }

  @NonNull
  private CharSequence[] getThemeEntries(@NonNull List<Config.UiTheme> themes)
  {
    final CharSequence[] entries = new CharSequence[themes.size()];
    for (int i = 0; i < themes.size(); i++)
      entries[i] = getString(getThemeTitle(themes.get(i)));
    return entries;
  }

  @NonNull
  private CharSequence[] getThemeEntryValues(@NonNull List<Config.UiTheme> themes)
  {
    final CharSequence[] entryValues = new CharSequence[themes.size()];
    for (int i = 0; i < themes.size(); i++)
      entryValues[i] = themes.get(i).value;
    return entryValues;
  }

  private int getThemeTitle(@NonNull Config.UiTheme theme)
  {
    return switch (theme)
    {
      case SYSTEM -> R.string.follow_system;
      case LIGHT -> R.string.pref_appearance_light;
      case DARK -> R.string.pref_appearance_dark;
      case SCHEDULED -> R.string.pref_appearance_scheduled;
    };
  }

  private void initZoomPrefsCallbacks()
  {
    final Preference pref = getPreference(getString(R.string.pref_show_zoom_buttons));

    ((TwoStatePreference) pref).setChecked(Config.showZoomButtons());
    pref.setOnPreferenceChangeListener((preference, newValue) -> {
      Config.setShowZoomButtons((boolean) newValue);
      return true;
    });
  }

  private void initMeasureUnitsPrefsCallbacks()
  {
    final Preference pref = getPreference(getString(R.string.pref_munits));

    ((ListPreference) pref).setValue(String.valueOf(UnitLocale.getUnits()));
    pref.setOnPreferenceChangeListener((preference, newValue) -> {
      UnitLocale.setUnits(Integer.parseInt((String) newValue));
      return true;
    });
  }

  private void initStoragePrefCallbacks()
  {
    final Preference pref = getPreference(getString(R.string.pref_storage));
    pref.setOnPreferenceClickListener(preference -> {
      if (MapManager.nativeIsDownloading())
      {
        new MaterialAlertDialogBuilder(requireActivity(), R.style.MwmTheme_AlertDialog)
            .setTitle(R.string.downloading_is_active)
            .setMessage(R.string.cant_change_this_setting)
            .setPositiveButton(R.string.ok, null)
            .show();
      }
      else
      {
        getSettingsActivity().stackFragment(StoragePathFragment.class, getString(R.string.maps_storage), null);
      }

      return true;
    });
  }

  private void initScreenSleepEnabledPrefsCallbacks()
  {
    final Preference pref = getPreference(getString(R.string.pref_keep_screen_on));

    ((TwoStatePreference) pref).setChecked(Config.isKeepScreenOnEnabled());
    pref.setOnPreferenceChangeListener((preference, newValue) -> {
      boolean newVal = (Boolean) newValue;
      if (Config.isKeepScreenOnEnabled() != newVal)
      {
        Config.setKeepScreenOnEnabled(newVal);
        // No need to call Utils.keepScreenOn() here, as relevant activities do it when starting / stopping.
      }
      return true;
    });
  }

  private void initShowOnLockScreenPrefsCallbacks()
  {
    final Preference pref = getPreference(getString(R.string.pref_show_on_lock_screen));

    ((TwoStatePreference) pref).setChecked(Config.isShowOnLockScreenEnabled());
    pref.setOnPreferenceChangeListener((preference, newValue) -> {
      boolean newVal = (Boolean) newValue;
      if (Config.isShowOnLockScreenEnabled() != newVal)
      {
        Config.setShowOnLockScreenEnabled(newVal);
        Utils.showOnLockScreen(newVal, requireActivity());
      }
      return true;
    });
  }

  private void initNightNavigationPrefsCallbacks()
  {
    final Preference pref = getPreference(getString(R.string.pref_auto_night_in_navigation));

    final var isAutoDarkNavigationEnabled = Config.UiTheme.isAutoDarkNavigationEnabled();
    ((TwoStatePreference) pref).setChecked(isAutoDarkNavigationEnabled);
    pref.setOnPreferenceChangeListener((preference, newValue) -> {
      var isChanged = Config.UiTheme.setAutoDarkNavigationEnabled((Boolean) newValue);
      if (isChanged)
      {
        ThemeSwitcher.INSTANCE.synchronizeApplicationTheme();
      }
      return isChanged;
    });
  }

  private void initBookmarksTextPlacementPrefsCallbacks()
  {
    final ListPreference bookmarksTextPlacementPref = getPreference(getString(R.string.pref_bookmarks_text_placement));

    final int currentPlacement = Framework.nativeGetBookmarksTextPlacement();
    bookmarksTextPlacementPref.setValue(String.valueOf(currentPlacement));

    bookmarksTextPlacementPref.setOnPreferenceChangeListener((preference, newValue) -> {
      final int placement = Integer.parseInt((String) newValue);
      Framework.nativeSetBookmarksTextPlacement(placement);
      return true;
    });
  }

  private void initShowDownloadedRegionsPrefsCallbacks()
  {
    final Preference pref = getPreference(getString(R.string.pref_show_downloaded_regions));

    ((TwoStatePreference) pref).setChecked(Framework.nativeIsShowDownloadedRegions());
    pref.setOnPreferenceChangeListener((preference, newValue) -> {
      Framework.nativeSetShowDownloadedRegions((boolean) newValue);
      return true;
    });
  }

  private void removePreference(@NonNull String categoryKey, @NonNull Preference preference)
  {
    final PreferenceCategory category = getPreference(categoryKey);

    category.removePreference(preference);
  }

  @Override
  public void onLanguageSelected(Language language)
  {
    MapLanguageCode.setMapLanguageCode(language.code);
    getSettingsActivity().onBackPressed();
  }
}
