package app.organicmaps.settings

import android.content.Context
import androidx.annotation.StringRes
import app.organicmaps.R
import app.scarpirates.drive.DrivingHabits
import app.scarpirates.drive.DrivingHabitsService
import app.scarpirates.drive.Habit
import app.scarpirates.drive.Nickname
import kotlin.math.ceil

/** The texts of the driving nickname. */
object DrivingNames {
    @JvmStatic
    @StringRes
    fun name(nickname: Nickname): Int = when (nickname) {
        Nickname.ICE_VEINS -> R.string.driving_name_ice_veins
        Nickname.SMOOTH_OPERATOR -> R.string.driving_name_smooth_operator
        Nickname.ROAD_CAPTAIN -> R.string.driving_name_road_captain
        Nickname.LEAD_FOOT -> R.string.driving_name_lead_foot
        Nickname.BRAKE_BURNER -> R.string.driving_name_brake_burner
        Nickname.CORNER_HUNTER -> R.string.driving_name_corner_hunter
        Nickname.LAUNCH_CONTROL -> R.string.driving_name_launch_control
        Nickname.WARP_MENACE -> R.string.driving_name_warp_menace
        Nickname.TYRE_SLAYER -> R.string.driving_name_tyre_slayer
        Nickname.DRIFT_DEMON -> R.string.driving_name_drift_demon
        Nickname.REDLINE_MANIAC -> R.string.driving_name_redline_maniac
    }

    @JvmStatic
    @StringRes
    fun line(nickname: Nickname): Int = when (nickname) {
        Nickname.ICE_VEINS -> R.string.driving_line_ice_veins
        Nickname.SMOOTH_OPERATOR -> R.string.driving_line_smooth_operator
        Nickname.ROAD_CAPTAIN -> R.string.driving_line_road_captain
        Nickname.LEAD_FOOT -> R.string.driving_line_lead_foot
        Nickname.BRAKE_BURNER -> R.string.driving_line_brake_burner
        Nickname.CORNER_HUNTER -> R.string.driving_line_corner_hunter
        Nickname.LAUNCH_CONTROL -> R.string.driving_line_launch_control
        Nickname.WARP_MENACE -> R.string.driving_line_warp_menace
        Nickname.TYRE_SLAYER -> R.string.driving_line_tyre_slayer
        Nickname.DRIFT_DEMON -> R.string.driving_line_drift_demon
        Nickname.REDLINE_MANIAC -> R.string.driving_line_redline_maniac
    }

    @StringRes
    fun habit(habit: Habit): Int = when (habit) {
        Habit.SPEED -> R.string.driving_nickname_speed
        Habit.BRAKING -> R.string.driving_nickname_braking
        Habit.CORNERING -> R.string.driving_nickname_cornering
        Habit.ACCELERATION -> R.string.driving_nickname_acceleration
    }

    /** [wildness] is 0 when calm and 100 when wild. */
    @StringRes
    fun wildness(wildness: Double): Int = when {
        wildness < 15 -> R.string.driving_nickname_calm
        wildness < 40 -> R.string.driving_nickname_relaxed
        wildness < 70 -> R.string.driving_nickname_lively
        else -> R.string.driving_nickname_wild
    }

    /** What is missing before the first nickname. */
    fun missing(context: Context, habits: DrivingHabits): String = if (habits.kmLeft > 0) {
        val km = ceil(habits.kmLeft).toInt()
        context.resources.getQuantityString(R.plurals.driving_nickname_km_left, km, km)
    } else {
        context.getString(R.string.driving_nickname_after_trip)
    }

    /** For the entry in the main settings. */
    @JvmStatic
    fun summary(context: Context): String {
        if (!DrivingHabitsService.isOn) return context.getString(R.string.off)
        val habits = DrivingHabitsService.habits ?: return ""
        return habits.nickname?.let { context.getString(name(it)) } ?: missing(context, habits)
    }
}
