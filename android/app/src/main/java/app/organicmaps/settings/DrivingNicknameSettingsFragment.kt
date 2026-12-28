package app.organicmaps.settings

import androidx.preference.Preference
import androidx.preference.PreferenceCategory
import androidx.preference.TwoStatePreference
import app.organicmaps.R
import app.scarpirates.drive.DrivingHabitsService
import app.scarpirates.drive.Habit
import com.google.android.material.dialog.MaterialAlertDialogBuilder

/** What the app has learned about the driver, the switch for it and the way to erase it. */
class DrivingNicknameSettingsFragment : BaseXmlSettingsFragment() {
    private val listener = DrivingHabitsService.Listener { update() }

    override fun getXmlResources() = R.xml.prefs_driving_nickname

    override fun onStart() {
        super.onStart()
        requireActivity().setTitle(R.string.driving_nickname)
        getPreference<Preference>("driving_nickname_on").setOnPreferenceChangeListener { _, isOn ->
            DrivingHabitsService.isOn = isOn as Boolean
            true
        }
        getPreference<Preference>("driving_nickname_erase").setOnPreferenceClickListener {
            askToErase()
            true
        }
        DrivingHabitsService.addListener(listener)
        update()
    }

    override fun onStop() {
        super.onStop()
        DrivingHabitsService.removeListener(listener)
    }

    private fun update() {
        getPreference<TwoStatePreference>("driving_nickname_on").isChecked = DrivingHabitsService.isOn
        val habits = DrivingHabitsService.habits
        val nickname = habits?.nickname
        getPreference<Preference>("driving_nickname_name").apply {
            title = getString(nickname?.let(DrivingNames::name) ?: R.string.driving_nickname_learning)
            summary = when {
                nickname != null -> getString(DrivingNames.line(nickname))
                habits != null -> DrivingNames.missing(requireContext(), habits)
                else -> null
            }
        }
        // Never a live score: during a trip there is nothing to watch.
        val isOnTrip = DrivingHabitsService.isOnTrip
        getPreference<PreferenceCategory>("driving_nickname_habits").apply {
            isVisible = nickname != null
            summary = if (isOnTrip) getString(R.string.driving_nickname_habits_after_trip) else null
        }
        for (habit in Habit.entries) {
            getPreference<HabitPreference>("driving_nickname_${habit.name.lowercase()}").apply {
                isVisible = !isOnTrip
                setTitle(DrivingNames.habit(habit))
                if (habits != null) show(habits.totals.wildness(habit))
            }
        }
        getPreference<Preference>("driving_nickname_counted").summary =
            getString(R.string.driving_nickname_km, habits?.totals?.countedKm?.toInt() ?: 0)
        // Nothing can be erased before the file has been read.
        getPreference<Preference>("driving_nickname_erase").isEnabled = habits != null
    }

    private fun askToErase() {
        MaterialAlertDialogBuilder(requireContext(), R.style.MwmTheme_AlertDialog)
            .setMessage(R.string.driving_nickname_erase_question)
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton(R.string.driving_nickname_erase_yes) { _, _ -> DrivingHabitsService.erase() }
            .show()
    }
}
