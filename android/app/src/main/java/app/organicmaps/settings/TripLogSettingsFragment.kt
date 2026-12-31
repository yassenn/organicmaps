package app.organicmaps.settings

import android.text.format.DateUtils
import androidx.preference.Preference
import androidx.preference.PreferenceCategory
import androidx.preference.TwoStatePreference
import app.organicmaps.R
import app.organicmaps.sdk.util.StringUtils
import app.scarpirates.journey.Trip
import app.scarpirates.journey.TripLogService
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlin.math.roundToInt

/** The drives written down, the switch for it and the way to erase them. */
class TripLogSettingsFragment : BaseXmlSettingsFragment() {
    private val listener = TripLogService.Listener { update() }

    override fun getXmlResources() = R.xml.prefs_trip_log

    override fun onStart() {
        super.onStart()
        requireActivity().setTitle(R.string.scar_trips)
        getPreference<TwoStatePreference>("trip_log_on").apply {
            isChecked = TripLogService.isOn
            setOnPreferenceChangeListener { _, isOn ->
                TripLogService.isOn = isOn as Boolean
                true
            }
        }
        getPreference<Preference>("trip_log_erase").setOnPreferenceClickListener {
            askToErase()
            true
        }
        TripLogService.addListener(listener)
        update()
    }

    override fun onStop() {
        super.onStop()
        TripLogService.removeListener(listener)
    }

    private fun update() {
        // Not read yet: the listener tells.
        val trips = TripLogService.trips ?: return
        getPreference<Preference>("trip_log_erase").isEnabled = trips.isNotEmpty()
        getPreference<PreferenceCategory>("trip_log_trips").apply {
            title = if (trips.isEmpty()) {
                getString(R.string.scar_trips_none)
            } else {
                resources.getQuantityString(
                    R.plurals.scar_trips_count, trips.size, trips.size, distance(trips.sumOf { it.distanceM }),
                )
            }
            removeAll()
            for (trip in trips) addPreference(row(trip))
        }
    }

    private fun row(trip: Trip) = Preference(requireContext()).apply {
        isPersistent = false
        isSelectable = false
        isSingleLineTitle = false
        title = getString(R.string.scar_trip_title, distance(trip.distanceM), time(trip.movingS + trip.stoppedS))
        val date = DateUtils.formatDateTime(
            context, trip.startUtcMs,
            DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_TIME or DateUtils.FORMAT_SHOW_WEEKDAY or
                DateUtils.FORMAT_ABBREV_ALL,
        )
        val details = getString(R.string.scar_trip_details, date, speed(trip.averageMps), speed(trip.maxMps))
        summary = if (trip.stoppedS < 60) details
        else "$details, ${getString(R.string.scar_trip_stopped, time(trip.stoppedS))}"
    }

    private fun distance(meters: Double) = StringUtils.nativeFormatDistance(meters).toString(requireContext())

    private fun speed(mps: Double) = StringUtils.nativeFormatSpeedAndUnits(mps).let { "${it.first} ${it.second}" }

    private fun time(seconds: Double): String {
        val minutes = (seconds / 60).roundToInt()
        return if (minutes < 60) getString(R.string.scar_trip_minutes, minutes)
        else getString(R.string.scar_trip_hours, minutes / 60, minutes % 60)
    }

    private fun askToErase() {
        MaterialAlertDialogBuilder(requireContext(), R.style.MwmTheme_AlertDialog)
            .setMessage(R.string.scar_trips_erase_question)
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton(R.string.scar_trips_erase_yes) { _, _ -> TripLogService.erase() }
            .show()
    }
}
