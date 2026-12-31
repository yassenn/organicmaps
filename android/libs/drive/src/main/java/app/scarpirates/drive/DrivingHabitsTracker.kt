package app.scarpirates.drive

import kotlin.math.max

/**
 * Learns from the drive and knows when it is over. The nickname is worked out only after a trip. The phone's [card]
 * is for a parked car only: standing has to be seen for [PARKED_MS], so no traffic light brings it up. The car's
 * screen is dark by then, so [carCard] also comes at the destination of a route and before the next drive.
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
            // One that waits for the car is dropped, and does not come up when it is switched on again.
            if (!value && habits.seenInCar != habits.nickname) onCarCardShown()
            dropTrip()
        }

    /** Driving was counted and he has not parked since. */
    var isOnTrip = false
        private set

    private var lastFixMs: Long? = null

    /** The last sign of movement, or when watching began. */
    private var movedAtMs = 0L

    /** The last fix that does not show the car standing: it moves, or its speed is missing. For the car's screen. */
    private var notStillAtMs = 0L

    /** Where the car last moved: standing somewhere else means that it drove meanwhile. */
    private var movedTo: DrivingFix? = null
    private var savedAtMs = clock()

    /** When a route ended by arriving, until he drives on from [arrivedAt]. */
    private var arrivedAtMs: Long? = null
    private var arrivedAt: DrivingFix? = null

    /** The last fix at driving speed, also one too poor to be counted. */
    private var droveAtMs: Long? = null

    private var isCarConnected = false

    /** The first fix since the car was connected. */
    private var carFrom: DrivingFix? = null

    /** The car was connected while parked and has not left that place. */
    private var isBeforeDrive = false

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
        if (movedAtMs == fix.atMs || fix.speedMps == null) notStillAtMs = fix.atMs
        followArrival(fix)
        followCar(fix)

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
        notStillAtMs = clock()
        movedTo = null
    }

    private fun followArrival(fix: DrivingFix) {
        if (arrivedAtMs == null) return
        val place = arrivedAt
        when {
            place == null -> arrivedAt = fix
            place.metersTo(fix) > DESTINATION_M + (fix.accuracyM ?: 0.0) -> forgetArrival()
        }
    }

    private fun followCar(fix: DrivingFix) {
        val isDriving = (fix.speedMps ?: 0.0) >= HabitMeter.MIN_DRIVING_MPS
        if (isDriving) droveAtMs = fix.atMs
        if (!isCarConnected) return
        val from = carFrom
        if (from == null) {
            carFrom = fix
            // Otherwise the phone was plugged in during a drive, perhaps one whose fixes were too poor for a trip.
            isBeforeDrive = droveAtMs?.let { fix.atMs - it < PARKED_MS } != true
        } else if (isDriving || from.metersTo(fix) > AWAY_M + (fix.accuracyM ?: 0.0)) {
            isBeforeDrive = false
        }
    }

    /** The route is over because he is there. Not for a cancelled or a simulated one. */
    fun onArrival() {
        if (!isOn) return
        arrivedAtMs = clock()
        arrivedAt = movedTo
    }

    /** Also when another route begins. */
    fun forgetArrival() {
        arrivedAtMs = null
        arrivedAt = null
    }

    /** A car session begins or ends. */
    fun onCarConnected(isConnected: Boolean) {
        isCarConnected = isConnected
        carFrom = null
        isBeforeDrive = false
    }

    /** Call it now and then, too: the fixes may just stop. */
    fun tick() {
        val last = lastFixMs ?: return
        if (isOnTrip && (isParked() || isAtDestination() || clock() - last >= LOST_MS)) {
            isOnTrip = false
            habits = habits.named()
            save()
        }
    }

    private fun isParked() = lastFixMs?.let { it - movedAtMs >= PARKED_MS } == true

    /** Standing where the route ended for a while: a traffic light just before it, or the last metres, do not count. */
    private fun isAtDestination() =
        arrivedAtMs?.let { lastFixMs!! - max(it, notStillAtMs) >= AT_DESTINATION_MS } == true

    /**
     * The nickname to show on the car's screen now: a new one, and only while the car is seen to stand still, at the
     * end of a drive or before the next one. A route holds nothing back: he often parks a little before its end, and
     * the app then keeps it.
     *
     * A drive the app saw nothing of looks like none: connected at a red light in the middle of it, this may come up
     * there, on a standing car.
     */
    fun carCard(): Nickname? = habits.nickname?.takeIf {
        isOn && it != habits.seenInCar && !isOnTrip && isStillInCar() &&
            (isAtDestination() || isParked() || isBeforeDrive)
    }

    private fun isStillInCar(): Boolean {
        val from = carFrom ?: return false
        val last = lastFixMs ?: return false
        return clock() - last <= CAR_FRESH_MS && last - max(notStillAtMs, from.atMs) >= STILL_MS
    }

    /** Whether [nickname], on the car's screen now, may stay there. */
    fun isCarCardKept(nickname: Nickname) = isOn && habits.nickname == nickname && !isMoving

    /** What the last fix says; one without a speed cannot rule it out. */
    val isMoving: Boolean get() = lastFixMs == notStillAtMs

    fun onCarCardShown() {
        habits = habits.copy(seenInCar = habits.nickname)
        save()
    }

    /** The nickname to show on the phone's map now: a new one, for a car that is seen to be parked. */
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
        forgetArrival()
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

        /** How long the car stands at the destination before the car's screen shows the nickname. */
        const val AT_DESTINATION_MS = 15_000L

        /** He may still look for a place to park; farther away he has driven on. */
        const val DESTINATION_M = 200.0

        /** Always seen by this car session itself, also when he has been parked for long. */
        const val STILL_MS = 5_000L
        const val CAR_FRESH_MS = 10_000L
    }
}
