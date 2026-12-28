package app.organicmaps.settings;

import android.text.InputType;
import android.widget.Toast;
import androidx.preference.EditTextPreference;
import androidx.preference.ListPreference;
import androidx.preference.Preference;
import androidx.preference.SwitchPreferenceCompat;
import androidx.preference.TwoStatePreference;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import app.organicmaps.R;
import app.organicmaps.hazards.HazardLegendBottomSheetFragment;
import app.scarpirates.hazards.HazardMapLayer;
import app.scarpirates.hazards.HazardSettings;
import app.scarpirates.hazards.HazardSettingsKt;
import app.scarpirates.hazards.HazardSyncWorker;
import app.scarpirates.hazards.HazardType;
import app.scarpirates.hazards.RegionBundleWatcher;
import app.scarpirates.trucks.TruckLimits;
import app.scarpirates.trucks.TruckMeasure;
import app.scarpirates.trucks.TruckProfileKt;
import app.scarpirates.trucks.TruckSettings;
import app.scarpirates.trucks.TruckText;

/**
 * Hazards settings screen (SCA-2 §6): per-type toggles (filter icons and alerts
 * together), master voice switch, alert distance, and the opt-in LAN sync
 * section. Lives in the app module (needs the settings base classes) but only
 * touches app.scarpirates.hazards types.
 */
public class HazardSettingsFragment extends BaseXmlSettingsFragment
{
  @Override
  protected int getXmlResources()
  {
    return R.xml.prefs_hazards;
  }

  @Override
  public void onStart()
  {
    super.onStart();
    requireActivity().setTitle(R.string.pref_hazards_screen_title);
  }

  private void setUpTruck()
  {
    final TruckSettings truck = new TruckSettings(requireContext());
    final TwoStatePreference enabledPref = getPreference(TruckProfileKt.TRUCK_ENABLED_KEY);
    enabledPref.setChecked(truck.isEnabled());
    enabledPref.setOnPreferenceChangeListener((p, newValue) -> {
      truck.setEnabled((Boolean) newValue);
      TruckLimits.onSettingsChanged(requireContext());
      return true;
    });

    for (TruckMeasure measure : TruckMeasure.getEntries())
    {
      final EditTextPreference pref = getPreference(measure.getKey());
      showTruckMeasure(pref, truck.get(measure));
      pref.setOnBindEditTextListener(
          edit -> edit.setInputType(InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_DECIMAL));
      pref.setOnPreferenceChangeListener((p, newValue) -> {
        final String text = newValue == null ? "" : ((String) newValue).trim();
        final Integer value = measure.parse(text);
        if (value == null && !text.isEmpty())
        {
          Toast.makeText(requireContext(), R.string.pref_truck_check_value, Toast.LENGTH_LONG).show();
          return false;
        }
        truck.set(measure, value);
        TruckLimits.onSettingsChanged(requireContext());
        showTruckMeasure(pref, value);
        // Already shown as it was understood.
        return false;
      });
    }
  }

  private void showTruckMeasure(@NonNull EditTextPreference pref, @Nullable Integer value)
  {
    pref.setText(value == null ? "" : TruckText.number(value));
    pref.setSummary(value == null ? getString(R.string.pref_truck_not_set) : TruckText.number(value));
  }

  @Override
  public void onResume()
  {
    super.onResume();
    final HazardSettings settings = new HazardSettings(requireContext());

    final TwoStatePreference voicePref = getPreference("hazards_voice");
    voicePref.setChecked(settings.isVoiceEnabled());
    voicePref.setOnPreferenceChangeListener((p, newValue) ->
    {
      settings.setVoiceEnabled((Boolean) newValue);
      return true;
    });

    // Icon display mode (minimized route-only <-> always show). Repaints the map marks
    // at once so the carpet disappears/appears without panning.
    final TwoStatePreference routeOnlyPref = getPreference("hazards_route_only_display");
    routeOnlyPref.setChecked(settings.isRouteOnlyDisplay());
    routeOnlyPref.setOnPreferenceChangeListener((p, newValue) ->
    {
      settings.setRouteOnlyDisplay((Boolean) newValue);
      HazardMapLayer.requestRefresh();
      return true;
    });

    setUpTruck();

    for (HazardType type : HazardType.values())
    {
      final HazardType t = type;
      // XML keys are "hazards_<wire name>"; the bare wire name would collide
      // with upstream Organic Maps camera settings keys.
      final TwoStatePreference typePref = getPreference(HazardSettingsKt.prefKey(type));
      typePref.setChecked(settings.isTypeEnabled(type));
      typePref.setOnPreferenceChangeListener((p, newValue) ->
      {
        settings.setTypeEnabled(t, (Boolean) newValue);
        // Repaint the map marks so the toggled type appears/disappears at once.
        HazardMapLayer.requestRefresh();
        return true;
      });
    }

    final Preference legendPref = getPreference("hazards_legend");
    legendPref.setOnPreferenceClickListener((p) ->
    {
      HazardLegendBottomSheetFragment.show(getParentFragmentManager());
      return true;
    });

    final ListPreference distancePref = getPreference("hazards_distance");
    distancePref.setValue(Float.toString(settings.distanceFactor()));
    distancePref.setOnPreferenceChangeListener((p, newValue) ->
    {
      settings.setDistanceFactor(Float.parseFloat((String) newValue));
      return true;
    });

    final SwitchPreferenceCompat lanEnabledPref = getPreference("hazards_lan_enabled");
    lanEnabledPref.setChecked(settings.isLanSyncEnabled());
    lanEnabledPref.setOnPreferenceChangeListener((p, newValue) ->
    {
      final boolean enabled = (Boolean) newValue;
      settings.setLanSyncEnabled(enabled);
      if (enabled)
        HazardSyncWorker.schedule(requireContext());
      else
        HazardSyncWorker.cancel(requireContext());
      return true;
    });

    final EditTextPreference lanUrlPref = getPreference("hazards_lan_url");
    lanUrlPref.setText(settings.lanBaseUrl());
    lanUrlPref.setOnPreferenceChangeListener((p, newValue) ->
    {
      settings.setLanBaseUrl(newValue != null ? (String) newValue : "");
      RegionBundleWatcher.refetchAll(requireContext());
      return true;
    });

    final EditTextPreference publicUrlPref = getPreference("hazards_public_url");
    publicUrlPref.setText(settings.publicBaseUrl());
    publicUrlPref.setOnPreferenceChangeListener((p, newValue) ->
    {
      settings.setPublicBaseUrl(newValue != null ? (String) newValue : "");
      RegionBundleWatcher.refetchAll(requireContext());
      return true;
    });

    // Read before every download from the open sources, so a change needs nothing more.
    final TwoStatePreference openSourcesPref = getPreference("hazards_open_sources");
    openSourcesPref.setChecked(settings.isOpenSourcesEnabled());
    openSourcesPref.setOnPreferenceChangeListener((p, newValue) ->
    {
      settings.setOpenSourcesEnabled((Boolean) newValue);
      return true;
    });

    // CCTV / ALPR alerts are opt-in; the map icons follow the type switch above.
    final TwoStatePreference surveillanceAlertsPref = getPreference("hazards_surveillance_alerts");
    surveillanceAlertsPref.setChecked(settings.isSurveillanceAlertEnabled());
    surveillanceAlertsPref.setOnPreferenceChangeListener((p, newValue) ->
    {
      settings.setSurveillanceAlertEnabled((Boolean) newValue);
      return true;
    });
  }
}
