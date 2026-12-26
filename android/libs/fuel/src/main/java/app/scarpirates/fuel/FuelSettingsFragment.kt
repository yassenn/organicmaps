package app.scarpirates.fuel

import android.content.SharedPreferences
import android.os.Bundle
import android.text.InputType
import androidx.preference.EditTextPreference
import androidx.preference.Preference
import androidx.preference.PreferenceFragmentCompat

/** Fuel settings: own preference file, own screen. */
class FuelSettingsFragment : PreferenceFragmentCompat(), SharedPreferences.OnSharedPreferenceChangeListener {
  override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
    preferenceManager.sharedPreferencesName = FuelSettings.FILE
    setPreferencesFromResource(R.xml.prefs_fuel, rootKey)
    decimal(FuelSettings.KEY_TANK)
    decimal(FuelSettings.KEY_CONSUMPTION)
    findPreference<Preference>("fuel_open_car_data")?.setOnPreferenceClickListener {
      FuelActivity.open(requireContext(), FuelActivity.PAGE_CAR)
      true
    }
  }

  override fun onStart() {
    super.onStart()
    preferenceManager.sharedPreferences?.registerOnSharedPreferenceChangeListener(this)
  }

  override fun onStop() {
    preferenceManager.sharedPreferences?.unregisterOnSharedPreferenceChangeListener(this)
    super.onStop()
  }

  override fun onSharedPreferenceChanged(prefs: SharedPreferences?, key: String?) {
    // State keys written by the fuel service itself must not loop back into it.
    if (key != null && key.startsWith("fuel_")) FuelCenter.onSettingsChanged()
  }

  private fun decimal(key: String) {
    val preference = findPreference<EditTextPreference>(key) ?: return
    preference.setOnBindEditTextListener { it.inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL }
    preference.summaryProvider = Preference.SummaryProvider<EditTextPreference> { pref ->
      pref.text?.takeIf { it.isNotBlank() } ?: getString(R.string.fuel_pref_not_set)
    }
  }
}
