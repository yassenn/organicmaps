package app.scarpirates.drive

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.asin
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/** One measured position. [atMs] is when it was measured, on a clock that only goes forward. */
data class DrivingFix(
    val atMs: Long,
    val lat: Double,
    val lon: Double,
    val speedMps: Double?,
    val bearingDeg: Double?,
    val accuracyM: Double?,
    /** Null when the phone does not tell. */
    val speedAccuracyMps: Double? = null,
) {
    fun metersTo(other: DrivingFix): Double {
        val a = Math.toRadians(lat)
        val b = Math.toRadians(other.lat)
        val h = sin((b - a) / 2).let { it * it } +
            cos(a) * cos(b) * sin(Math.toRadians(other.lon - lon) / 2).let { it * it }
        return 2 * EARTH_M * asin(min(1.0, sqrt(h)))
    }

    private companion object {
        const val EARTH_M = 6_371_000.0
    }
}

/**
 * Turns fixes into [HabitTotals]. Only GPS speed and bearing are used, over steps of about a second, so
 * potholes and a phone in the hand do not count. Fixes that cannot be trusted are left out, and nothing is
 * compared across a [breakOff].
 *
 * [limitAt] reads the road's limit in m/s; null, zero or less when there is none or it is not known.
 */
internal class HabitMeter(private val limitAt: (DrivingFix) -> Double?) {
    private class Step(val seconds: Double, val speedMps: Double, val speedChange: Double, val turnRad: Double?) {
        fun changeOf(habit: Habit) = if (habit == Habit.CORNERING) turnRad ?: 0.0 else speedChange
    }

    /** Where the next step begins. */
    private var from: DrivingFix? = null

    /** A hard event of the last step, as its change of speed or direction: noise is gone again a second later. */
    private val unconfirmed = HashMap<Habit, Double>()

    /** When each manoeuvre was last felt: it counts once. */
    private val feltAtMs = HashMap<Habit, Long>()

    private var limitMps: Double? = null
    private var limitAtMs: Long? = null
    private var overS = 0.0
    private var overWeighedS = 0.0

    /** Something is missing between the last fix and the next one. */
    fun breakOff() {
        from = null
        unconfirmed.clear()
        limitMps = null
        limitAtMs = null
        endSpeeding()
    }

    fun reset() {
        breakOff()
        feltAtMs.clear()
    }

    /** The totals after [fix], or null when it added no driving. */
    fun onFix(fix: DrivingFix, totals: HabitTotals): HabitTotals? {
        if (!isGood(fix)) return null
        val start = from
        val ms = if (start == null) 0 else fix.atMs - start.atMs
        if (start != null && ms < MIN_STEP_MS) return null // also a repeated or an older one
        if (start == null || ms > MAX_STEP_MS) {
            breakOff()
            from = fix
            return null
        }
        val step = stepBetween(start, fix)
        if (step == null) {
            breakOff()
            from = fix
            return null
        }
        from = fix
        val isDriving = max(start.speedMps!!, fix.speedMps!!) >= MIN_DRIVING_MPS
        var now = if (isDriving) totals.driven(step.speedMps * step.seconds, step.seconds) else totals
        // Back to where it was: neither the way there nor the way back was real.
        val isSpeedNoise = isUndone(Habit.BRAKING, step) || isUndone(Habit.ACCELERATION, step)
        for (habit in EVENT_HABITS) {
            val isNoise = if (habit == Habit.CORNERING) isUndone(habit, step) else isSpeedNoise
            if (isEvent(habit, step, start.atMs, fix.atMs, isDriving, isNoise)) now = now.plusEvent(habit)
        }
        if (isDriving) now = addSpeeding(step, fix, now) else endSpeeding()
        return now.takeIf { it != totals }
    }

    private fun isGood(fix: DrivingFix): Boolean {
        val speed = fix.speedMps ?: return false
        val accuracy = fix.accuracyM ?: return false
        val speedAccuracy = fix.speedAccuracyMps ?: 0.0
        return fix.lat.isFinite() && fix.lon.isFinite() && fix.bearingDeg?.isFinite() != false &&
            speed in 0.0..MAX_SPEED_MPS && accuracy in 0.0..MAX_ACCURACY_M &&
            speedAccuracy in 0.0..MAX_SPEED_ACCURACY_MPS
    }

    /** Null when the two fixes contradict each other or no car could do it. */
    private fun stepBetween(a: DrivingFix, b: DrivingFix): Step? {
        val seconds = (b.atMs - a.atMs) / 1000.0
        val mean = (a.speedMps!! + b.speedMps!!) / 2
        val expectedM = mean * seconds
        val allowedM = 5 + max(a.accuracyM!!, b.accuracyM!!) + 0.3 * expectedM
        if (abs(a.metersTo(b) - expectedM) > allowedM) return null
        val change = b.speedMps - a.speedMps
        if (abs(change) / seconds > MAX_ACCELERATION) return null
        val turn = if (a.bearingDeg == null || b.bearingDeg == null ||
            min(a.speedMps, b.speedMps) < MIN_CORNERING_MPS
        ) {
            null
        } else {
            Math.toRadians(((b.bearingDeg - a.bearingDeg) % 360 + 540) % 360 - 180)
        }
        if (turn != null && abs(turn) / seconds * mean > MAX_ACCELERATION) return null
        return Step(seconds, mean, change, turn)
    }

    /** Whether [step] takes back at least half of the hard event before it. */
    private fun isUndone(habit: Habit, step: Step): Boolean {
        val before = unconfirmed[habit] ?: return false
        val change = step.changeOf(habit)
        return before * change < 0 && abs(change) >= abs(before) / 2
    }

    /** Whether the hard event of the step before is now certain. Notes the one of this [step]. */
    private fun isEvent(
        habit: Habit,
        step: Step,
        startMs: Long,
        endMs: Long,
        isDriving: Boolean,
        isNoise: Boolean,
    ): Boolean {
        val change = step.changeOf(habit)
        val strength = when (habit) {
            Habit.BRAKING -> -change / step.seconds
            Habit.ACCELERATION -> change / step.seconds
            else -> abs(change) / step.seconds * step.speedMps
        }
        val hard = when (habit) {
            Habit.BRAKING -> HARD_BRAKING
            Habit.ACCELERATION -> HARD_ACCELERATION
            else -> HARD_CORNERING
        }
        val isConfirmed = unconfirmed.remove(habit) != null && !isNoise
        if (isConfirmed) feltAtMs[habit] = startMs
        val isSame = feltAtMs[habit]?.let { startMs - it <= SAME_MANOEUVRE_MS } == true
        if (isSame && strength >= hard / 2) feltAtMs[habit] = endMs
        if (!isSame && !isNoise && isDriving && strength >= hard) unconfirmed[habit] = change
        return isConfirmed
    }

    private fun addSpeeding(step: Step, fix: DrivingFix, totals: HabitTotals): HabitTotals {
        val askedAtMs = limitAtMs
        if (askedAtMs == null || fix.atMs - askedAtMs >= LIMIT_LOOKUP_MS) {
            limitAtMs = fix.atMs
            val limit = limitAt(fix)?.takeIf { it.isFinite() && it > 0 }
            if (limit != limitMps) endSpeeding() // he needs a moment to follow a new limit
            limitMps = limit
        }
        val limit = limitMps ?: return totals
        val known = totals.copy(limitS = totals.limitS + step.seconds)
        val over = step.speedMps - limit
        if (over <= max(TOLERANCE_MPS, limit * TOLERANCE_SHARE)) {
            endSpeeding()
            return known
        }
        overS += step.seconds
        overWeighedS += step.seconds * (OVER_WEIGHTS.firstOrNull { over < it.first }?.second ?: FAR_OVER_WEIGHT)
        if (overS < MIN_OVER_S) return known
        return known.copy(speedingS = known.speedingS + overWeighedS).also { overWeighedS = 0.0 }
    }

    private fun endSpeeding() {
        overS = 0.0
        overWeighedS = 0.0
    }

    internal companion object {
        /** About a third of an emergency stop: loose things slide off the seat. */
        const val HARD_BRAKING = 3.5

        /** 0 to 100 km/h in 9 s, held: few cars do it unless asked to. */
        const val HARD_ACCELERATION = 3.0

        /** Passengers hold on; ordinary bends stay under 3. */
        const val HARD_CORNERING = 4.0

        /** More than road tyres can give: a wrong measurement. */
        const val MAX_ACCELERATION = 12.0
        const val MAX_SPEED_MPS = 70.0
        const val MAX_ACCURACY_M = 25.0
        const val MAX_SPEED_ACCURACY_MPS = 1.5

        /** Fixes may come every 100 ms or, when the map does not follow, every 3 s. */
        const val MIN_STEP_MS = 900L
        const val MAX_STEP_MS = 3_500L

        /** 15 km/h: faster than walking and running. */
        const val MIN_DRIVING_MPS = 15 / 3.6

        /** Slower than this the GPS bearing is too rough. */
        const val MIN_CORNERING_MPS = 6.0
        const val SAME_MANOEUVRE_MS = 3_000L

        const val LIMIT_LOOKUP_MS = 2_500L

        /** As the free-drive speedometer allows, and more where a speedometer shows more. */
        const val TOLERANCE_MPS = 5 / 3.6
        const val TOLERANCE_SHARE = 0.05
        const val MIN_OVER_S = 4.0

        /** Up to this much over the limit, a second counts this often. */
        private val OVER_WEIGHTS = listOf(20 / 3.6 to 1.0, 40 / 3.6 to 4.0)
        private const val FAR_OVER_WEIGHT = 8.0
        private val EVENT_HABITS = listOf(Habit.BRAKING, Habit.CORNERING, Habit.ACCELERATION)
    }
}
