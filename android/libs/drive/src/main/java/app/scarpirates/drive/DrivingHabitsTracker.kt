package app.scarpirates.drive

/**
 * Learns from the drive and knows when it is over. The nickname is worked out only after a trip, and its card
 * is for a parked car only: standing has to be seen for [PARKED_MS], so no traffic light brings it up.
 *
 * Not thread-safe. [clock] is the one of [DrivingFix.atMs]; [save] is told what to keep, about once a minute.
 */
class DrivingHabitsTracker(
    private val clock: () -> Long,
    limitAt: (DrivingFix) -> Double?,
    saved: DrivingHabits,
    isOn: Boolean = true,
    private val save: (DrivingHabits) -> Unit,
) {
    private val meter = HabitMeter(limitAt)

    /** Named at once: the app may have been closed before the last trip was over. */
    var habits: DrivingHabits = saved.named()
        private set

    /** Off: nothing is recorded and no card is shown; what was learned stays until it is erased. */
    var isOn = isOn
        set(value) {
            field = value
            dropTrip()
        }

    /** Driving was counted and he has not parked since. */
    var isOnTrip = false
        private set

    private var lastFixMs: Long? = null

    /** The last sign of movement, or when watching began. */
    private var movedAtMs = 0L

    /** Where the car last moved: standing somewhere else means that it drove meanwhile. */
    private var movedTo: DrivingFix? = null
    private var savedAtMs = clock()

    /** [isByCar] is false while he follows a route on foot, by bicycle or by public transport. */
    fun onFix(fix: DrivingFix, isByCar: Boolean = true) {
        if (!isOn) return
        val now = clock()
        if (now - fix.atMs > MAX_FIX_AGE_MS) return
        tick()
        if (lastFixMs?.let { fix.atMs <= it } == true) return
        lastFixMs = fix.atMs
        val movedFrom = movedTo
        if (movedFrom == null || (fix.speedMps ?: 0.0) >= MOVING_MPS ||
            movedFrom.metersTo(fix) > AWAY_M + (fix.accuracyM ?: 0.0)
        ) {
            movedTo = fix
            movedAtMs = fix.atMs
        }

        if (isByCar) {
            meter.onFix(fix, habits.totals)?.let { totals ->
                // Changing totals mean driving, except for an event confirmed after the car has stopped.
                if (totals.countedKm > habits.totals.countedKm) isOnTrip = true
                habits = habits.copy(totals = totals)
                if (now - savedAtMs >= SAVE_MS) save()
            }
        } else {
            meter.breakOff()
        }
        tick()
    }

    /** A position that was not measured (a tunnel, a simulated route): a break in the drive, but not parking. */
    fun onEstimatedFix() {
        if (!isOn) return
        meter.breakOff()
        lastFixMs = clock()
        movedAtMs = clock()
        movedTo = null
    }

    /** Call it now and then, too: the fixes may just stop. */
    fun tick() {
        val last = lastFixMs ?: return
        if (isOnTrip && (isParked() || clock() - last >= LOST_MS)) {
            isOnTrip = false
            habits = habits.named()
            save()
        }
    }

    private fun isParked() = lastFixMs?.let { it - movedAtMs >= PARKED_MS } == true

    /** The nickname to show on the map now: a new one, for a car that is seen to be parked. */
    fun card(isRouteActive: Boolean): Nickname? = habits.nickname?.takeIf {
        isOn && it != habits.seen && !isRouteActive && !isOnTrip && isParked() && clock() - lastFixMs!! <= FRESH_MS
    }

    fun dismissCard() {
        habits = habits.copy(seen = habits.nickname)
        save()
    }

    /** Forgets everything, the trip in progress and a waiting card too. Deleting the file is up to the caller. */
    fun erase() {
        habits = DrivingHabits()
        dropTrip()
    }

    private fun dropTrip() {
        isOnTrip = false
        lastFixMs = null
        movedTo = null
        meter.reset()
    }

    private fun save() {
        savedAtMs = clock()
        save(habits)
    }

    internal companion object {
        const val PARKED_MS = 3 * 60_000L

        /** Longer than the drive through a long tunnel. */
        const val LOST_MS = 15 * 60_000L
        const val SAVE_MS = 60_000L
        const val MAX_FIX_AGE_MS = 10_000L

        /** Without fixes the car may be moving again. */
        const val FRESH_MS = 60_000L

        /** Creeping in a jam is moving. */
        const val MOVING_MPS = 1.0
        const val AWAY_M = 50.0
    }
}
