package app.scarpirates.drive

import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

/** What is learned about the driver. */
enum class Habit { SPEED, BRAKING, CORNERING, ACCELERATION }

/** From calm (level 1) to reckless (level 5); the two wildest levels are named after the strongest [habit]. */
enum class Nickname(val level: Int, val habit: Habit? = null) {
    ICE_VEINS(1),
    SMOOTH_OPERATOR(2),
    ROAD_CAPTAIN(3),
    LEAD_FOOT(4, Habit.SPEED),
    BRAKE_BURNER(4, Habit.BRAKING),
    CORNER_HUNTER(4, Habit.CORNERING),
    LAUNCH_CONTROL(4, Habit.ACCELERATION),
    WARP_MENACE(5, Habit.SPEED),
    TYRE_SLAYER(5, Habit.BRAKING),
    DRIFT_DEMON(5, Habit.CORNERING),
    REDLINE_MANIAC(5, Habit.ACCELERATION),
    ;

    companion object {
        fun of(level: Int, habit: Habit): Nickname = entries.first { it.level == level && (it.habit ?: habit) == habit }
    }
}

/**
 * Running totals, and nothing that tells where or when he drove. All but [countedKm] fade with the distance
 * driven, so the nickname follows recent habits.
 */
data class HabitTotals(
    /** Never fades: for the learning phase and the settings page. */
    val countedKm: Double = 0.0,
    val km: Double = 0.0,
    val brakes: Double = 0.0,
    val corners: Double = 0.0,
    val launches: Double = 0.0,
    /** Driving time on roads with a known limit. */
    val limitS: Double = 0.0,
    /** The part of it over the limit, weighed by how far over. */
    val speedingS: Double = 0.0,
    /** Time in motion. */
    val drivingS: Double = 0.0,
) {
    fun driven(meters: Double, seconds: Double): HabitTotals {
        val left = 0.5.pow(meters / 1000 / HALF_LIFE_KM)
        return HabitTotals(
            countedKm + meters / 1000,
            km * left + meters / 1000,
            brakes * left,
            corners * left,
            launches * left,
            limitS * left,
            speedingS * left,
            drivingS * left + seconds,
        )
    }

    fun plusEvent(habit: Habit): HabitTotals = when (habit) {
        Habit.BRAKING -> copy(brakes = brakes + 1)
        Habit.CORNERING -> copy(corners = corners + 1)
        Habit.ACCELERATION -> copy(launches = launches + 1)
        Habit.SPEED -> this // measured in time
    }

    /** 0 is calm and 100 fully wild; more than 100 is possible. */
    fun wildness(habit: Habit): Double = when (habit) {
        Habit.SPEED -> 100 * speedingS / max(limitS, MIN_LIMIT_S) / WILD_SPEEDING
        Habit.BRAKING -> perExposure(brakes, WILD_BRAKES)
        Habit.CORNERING -> perExposure(corners, WILD_CORNERS)
        Habit.ACCELERATION -> perExposure(launches, WILD_LAUNCHES)
    }

    private fun perExposure(events: Double, wild: Double) = 100 * (events / exposureKm * 100) / wild

    /** How much driving the events are held against. An hour in town has far more reasons to brake than its few km say. */
    private val exposureKm get() = max(km, drivingS / 3600 * EXPOSURE_KMH) + EXTRA_KM

    /** Mostly the wildest habit, so that one bad habit is enough for a wild nickname. */
    fun score(): Double {
        val all = Habit.entries.map { min(wildness(it), 100.0) }
        return STRONGEST_SHARE * all.max() + (1 - STRONGEST_SHARE) * all.average()
    }

    companion object {
        const val HALF_LIFE_KM = 500.0

        /** Time in motion counts as this many km per hour, unless he drove faster. */
        const val EXPOSURE_KMH = 60.0

        /** Always added, so that one or two events in a short time do not make a reckless driver. */
        const val EXTRA_KM = 20.0

        // Hard events per 100 km of exposure that count as fully wild: a calm driver has one or two.
        const val WILD_BRAKES = 15.0
        const val WILD_CORNERS = 20.0
        const val WILD_LAUNCHES = 12.0

        /**
         * Weighed speeding time per time with a known limit. Always slightly over is 1.0 and stays at level 3;
         * always 25 km/h over is 4.0 and fully wild.
         */
        const val WILD_SPEEDING = 2.2

        /** A few seconds on the only road with a known limit say little. */
        const val MIN_LIMIT_S = 300.0
        private const val STRONGEST_SHARE = 0.7
    }
}

/**
 * All that is kept: the totals, the nickname now, the last one whose card he dismissed on the phone and the last one
 * the car's screen has shown. Phone and car show a new nickname once each, whatever the other did.
 */
data class DrivingHabits(
    val totals: HabitTotals = HabitTotals(),
    val nickname: Nickname? = null,
    val seen: Nickname? = null,
    val seenInCar: Nickname? = null,
) {
    /** 0 once there is enough for a nickname. */
    val kmLeft: Double get() = max(0.0, LEARNING_KM - totals.countedKm)

    /** With the nickname the totals give now. It stays where it is until the score is clearly past a border. */
    fun named(): DrivingHabits {
        if (kmLeft > 0) return this
        val score = totals.score()
        var level = nickname?.level ?: (1 + BORDERS.count { score >= it })
        if (nickname != null) {
            while (level < 5 && score >= BORDERS[level - 1] + MARGIN) level++
            while (level > 1 && score < BORDERS[level - 2] - MARGIN) level--
        }
        val strongest = Habit.entries.maxBy(totals::wildness)
        val habit =
            nickname?.habit?.takeIf { totals.wildness(strongest) < totals.wildness(it) + HABIT_MARGIN } ?: strongest
        return copy(nickname = Nickname.of(level, habit))
    }

    companion object {
        const val LEARNING_KM = 30.0

        /** Scores where levels 2, 3, 4 and 5 begin. */
        val BORDERS = listOf(12.0, 32.0, 50.0, 70.0)
        const val MARGIN = 4.0

        /** Another habit has to be this much wilder to take over the name. */
        const val HABIT_MARGIN = 10.0
    }
}
