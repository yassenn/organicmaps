package app.scarpirates.drive

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import kotlin.math.cos

/** Drives a simulated car through the rules: every fix is where the speed and the bearing took it. */
class DrivingHabitsTest {
    @get:Rule
    val folder = TemporaryFolder()

    /** Kilometres of a drive are repeated hundreds of times, so the car is moved in closed form. */
    private inner class Car(saved: DrivingHabits = DrivingHabits(), var limitKmh: Double? = 100.0) {
        var nowMs = 1_000_000L
        var lat = 40.0
        var lon = -3.0
        var kmh = 0.0
        var bearing = 0.0
        var stepMs = 1_000L
        var isByCar = true
        var isRouteActive = false
        var lookups = 0
        val saves = ArrayList<DrivingHabits>()
        val tracker = DrivingHabitsTracker({ nowMs }, { lookups++; limitKmh?.div(3.6) }, saved) { saves += it }
        val totals get() = tracker.habits.totals
        val card get() = tracker.card(isRouteActive)

        fun move(toKmh: Double = kmh, turnDeg: Double = 0.0) {
            val meters = (kmh + toKmh) / 2 / 3.6 * stepMs / 1000
            val way = Math.toRadians(bearing + turnDeg / 2)
            lat += Math.toDegrees(meters * cos(way) / EARTH_M)
            lon += Math.toDegrees(meters * kotlin.math.sin(way) / EARTH_M / cos(Math.toRadians(lat)))
            kmh = toKmh
            bearing = (bearing + turnDeg + 360) % 360
            nowMs += stepMs
        }

        fun fix(speedKmh: Double = kmh, accuracyM: Double? = 5.0, speedAccuracyMps: Double? = 0.3) =
            DrivingFix(nowMs, lat, lon, speedKmh / 3.6, bearing, accuracyM, speedAccuracyMps)

        fun send(fix: DrivingFix = fix()) = tracker.onFix(fix, isByCar)

        fun step(toKmh: Double = kmh, turnDeg: Double = 0.0) {
            move(toKmh, turnDeg)
            send()
        }

        /** Changes speed at [mps2], as gently or hard as told. */
        fun changeTo(toKmh: Double, mps2: Double) {
            val perStep = mps2 * 3.6 * stepMs / 1000
            while (kmh != toKmh) step(if (toKmh > kmh) minOf(toKmh, kmh + perStep) else maxOf(toKmh, kmh - perStep))
        }

        fun cruise(seconds: Int) = repeat((seconds * 1000 / stepMs).toInt()) { step() }

        fun drive(km: Double, atKmh: Double = 90.0) {
            changeTo(atKmh, 1.5)
            cruise((km * 3600 / atKmh).toInt())
        }

        fun park(minutes: Int = 4) {
            changeTo(0.0, 1.5)
            cruise(minutes * 60)
        }
    }

    private fun learned(nickname: Nickname? = null, seen: Nickname? = null, totals: HabitTotals = calmTotals) =
        DrivingHabits(totals, nickname, seen)

    // --- hard events -------------------------------------------------------------------------------

    @Test
    fun calmDriveIsIceVeins() {
        val car = Car()
        repeat(12) {
            car.drive(3.0)
            car.changeTo(40.0, 1.5)
            repeat(9) { car.step(turnDeg = 10.0) }
        }
        car.park()
        assertEquals(Nickname.ICE_VEINS, car.tracker.habits.nickname)
        assertEquals(0.0, car.totals.brakes + car.totals.corners + car.totals.launches + car.totals.speedingS, 0.0)
        assertEquals(41.6, car.totals.countedKm, 0.5)
    }

    @Test
    fun wildDriveIsLevelFive() {
        val car = Car(limitKmh = 80.0)
        repeat(20) {
            car.changeTo(130.0, 4.0)
            car.cruise(55)
            car.changeTo(50.0, 6.0)
            repeat(4) { car.step(turnDeg = 22.0) }
        }
        car.park()
        assertEquals(5, car.tracker.habits.nickname!!.level)
    }

    @Test
    fun eachHabitCanGiveTheName() {
        val drives = mapOf<Habit, Car.() -> Unit>(
            Habit.SPEED to { changeTo(130.0, 1.5); cruise(60) },
            Habit.BRAKING to { drive(2.0); changeTo(40.0, 5.0) },
            Habit.CORNERING to { drive(2.0); changeTo(60.0, 1.5); repeat(4) { step(turnDeg = 18.0) } },
            Habit.ACCELERATION to { changeTo(20.0, 1.5); changeTo(90.0, 4.0); drive(2.0) },
        )
        for ((habit, drive) in drives) {
            val car = Car(limitKmh = 100.0)
            while (car.totals.countedKm < 40) car.drive()
            car.park()
            assertEquals("$habit", habit, car.tracker.habits.nickname!!.habit)
        }
    }

    @Test
    fun oneManoeuvreCountsOnce() {
        val car = Car()
        car.drive(1.0, 120.0)
        car.changeTo(0.0, 5.0) // nearly 7 seconds of hard braking
        car.cruise(10)
        assertEquals(1.0, car.totals.brakes, 0.01)
        car.changeTo(50.0, 4.0)
        car.cruise(5)
        assertEquals(1.0, car.totals.launches, 0.01)
        repeat(5) { car.step(turnDeg = 20.0) }
        car.cruise(5)
        assertEquals(1.0, car.totals.corners, 0.01)
        repeat(5) { car.step(turnDeg = -20.0) }
        car.cruise(5)
        assertEquals(2.0, car.totals.corners, 0.01)
    }

    @Test
    fun jitterInSpeedAndBearingIsNotAnEvent() {
        val car = Car()
        car.drive(1.0)
        repeat(60) {
            car.move()
            // One bad value, right again a second later: 5 m/s2 down and up, and 12 degrees there and back.
            val good = car.fix()
            car.send(if (it % 10 == 5) good.copy(speedMps = good.speedMps!! - 5, bearingDeg = 12.0) else good)
        }
        assertEquals(0.0, car.totals.brakes + car.totals.launches + car.totals.corners, 0.0)
    }

    @Test
    fun fixesEveryTenthOfASecondGiveTheSame() {
        val results = listOf(1_000L, 100L).map { stepMs ->
            val car = Car(limitKmh = 80.0)
            car.stepMs = stepMs
            car.drive(1.0, 100.0)
            car.changeTo(30.0, 5.0)
            car.cruise(10)
            car.totals
        }
        assertEquals(1.0, results[1].brakes, 0.01)
        assertEquals(results[0].brakes, results[1].brakes, 0.01)
        assertEquals(results[0].km, results[1].km, 0.03)
        assertEquals(results[0].speedingS, results[1].speedingS, 4.0)
    }

    @Test
    fun shortStabAtTheBrakesIsNotAnEvent() {
        val car = Car()
        car.stepMs = 100
        car.drive(1.0)
        repeat(3) { car.step(car.kmh - 1.8) } // 5 m/s2, for 0.3 s
        car.cruise(5)
        assertEquals(0.0, car.totals.brakes, 0.0)
    }

    // --- bad data ----------------------------------------------------------------------------------

    @Test
    fun repeatedAndOldFixesAddNothing() {
        val car = Car()
        car.drive(1.0)
        val before = car.tracker.habits
        val last = car.fix()
        repeat(5) { car.send(last) }
        car.send(last.copy(atMs = last.atMs - 1_000, speedMps = 0.0))
        car.nowMs += 60_000
        car.send(last.copy(atMs = car.nowMs - 11_000))
        assertEquals(before, car.tracker.habits)
    }

    @Test
    fun jumpInPositionAddsNothing() {
        val car = Car()
        car.drive(1.0)
        val before = car.totals
        car.move()
        car.send(car.fix().copy(lat = car.lat + 0.01, speedMps = 5.0))
        car.step()
        assertEquals(before, car.totals)
        car.step()
        assertEquals(before.countedKm + 0.025, car.totals.countedKm, 0.001)
        assertEquals(0.0, car.totals.brakes + car.totals.launches, 0.0)
    }

    @Test
    fun poorAndImpossibleFixesAddNothing() {
        val car = Car()
        car.drive(1.0)
        val before = car.totals
        val bad = listOf<(DrivingFix) -> DrivingFix>(
            { it.copy(accuracyM = 60.0) },
            { it.copy(accuracyM = null) },
            { it.copy(speedAccuracyMps = 4.0) },
            { it.copy(speedMps = null) },
            { it.copy(speedMps = Double.NaN) },
            { it.copy(speedMps = 120.0) },
            { it.copy(bearingDeg = Double.NaN) },
            { it.copy(lat = Double.NaN) },
        )
        for (spoil in bad) {
            car.move()
            car.send(spoil(car.fix()))
        }
        assertEquals(before, car.totals)
        // 90 to 30 km/h in a second is a crash or a mistake.
        car.cruise(3)
        val events = car.totals.brakes
        car.step(30.0)
        car.cruise(5)
        assertEquals(events, car.totals.brakes, 0.0)
    }

    @Test
    fun phoneWithoutSpeedAccuracyWorks() {
        val car = Car()
        repeat(60) {
            car.move(50.0)
            car.send(car.fix(speedAccuracyMps = null))
        }
        assertTrue(car.totals.km > 0.7)
    }

    @Test
    fun nothingIsJoinedAcrossAGap() {
        val car = Car()
        car.drive(1.0, 100.0)
        val before = car.totals
        car.stepMs = 5_000
        car.step(30.0)
        assertEquals(before, car.totals)
        car.stepMs = 1_000
        car.cruise(5)
        assertEquals(0.0, car.totals.brakes, 0.0)
    }

    @Test
    fun tunnelWithAJumpAtItsExit() {
        val car = Car()
        car.drive(1.0, 100.0)
        val before = car.totals
        repeat(400) { // nearly seven minutes of estimated positions, most of them in a jam
            car.move(if (it < 60) 100.0 else 0.0)
            car.tracker.onEstimatedFix()
        }
        assertTrue(car.tracker.isOnTrip)
        assertEquals(before, car.totals)
        // Out again: another place and another speed than estimated, one second later.
        car.lat += 0.004
        car.kmh = 40.0
        car.step()
        assertEquals(before, car.totals)
        car.cruise(10)
        assertEquals(0.0, car.totals.brakes + car.totals.launches + car.totals.corners, 0.0)
        assertEquals(before.countedKm + 0.111, car.totals.countedKm, 0.002)
        assertTrue(car.tracker.isOnTrip)
    }

    @Test
    fun estimatedFixesAloneTeachNothing() {
        val car = Car()
        repeat(2_000) {
            car.move(120.0)
            car.tracker.onEstimatedFix()
        }
        assertEquals(HabitTotals(), car.totals)
        assertFalse(car.tracker.isOnTrip)
    }

    // --- speeding ----------------------------------------------------------------------------------

    @Test
    fun unknownLimitCountsNeitherWay() {
        for (limit in listOf(null, 0.0, -1.0, Double.NaN)) {
            val car = Car(limitKmh = limit)
            car.drive(5.0, 180.0)
            assertEquals(0.0, car.totals.limitS + car.totals.speedingS, 0.0)
            assertTrue(car.totals.km > 4)
        }
    }

    @Test
    fun speedometerToleranceAndShortMomentsAreAllowed() {
        val car = Car(limitKmh = 100.0)
        car.drive(5.0, 104.0)
        car.changeTo(110.0, 2.0)
        car.changeTo(100.0, 2.0)
        car.cruise(10)
        assertEquals(0.0, car.totals.speedingS, 0.0)
        assertTrue(car.totals.limitS > 100)
    }

    @Test
    fun farOverTheLimitWeighsMore() {
        val shares = listOf(110.0, 130.0, 150.0).map { kmh ->
            val car = Car(limitKmh = 100.0)
            car.drive(5.0, kmh)
            car.totals.speedingS / car.totals.limitS
        }
        assertTrue("$shares", shares[0] in 0.8..1.0 && shares[1] > 3 * shares[0] && shares[2] > 1.7 * shares[1])
    }

    @Test
    fun limitIsAskedForRarely() {
        val car = Car()
        car.stepMs = 100
        car.changeTo(50.0, 1.5)
        val before = car.lookups
        car.cruise(60)
        assertTrue("${car.lookups - before}", car.lookups - before in 18..25)
    }

    // --- what counts as driving --------------------------------------------------------------------

    @Test
    fun walkingAndCyclingAreIgnored() {
        val walker = Car()
        walker.changeTo(5.0, 1.0)
        walker.cruise(3_600)
        assertEquals(HabitTotals(), walker.totals)

        val cyclist = Car()
        cyclist.isByCar = false
        cyclist.drive(20.0, 28.0)
        assertEquals(HabitTotals(), cyclist.totals)
        assertFalse(cyclist.tracker.isOnTrip)
        // Back in the car nothing is compared with the bicycle.
        cyclist.isByCar = true
        cyclist.step()
        assertEquals(HabitTotals(), cyclist.totals)
    }

    // --- score and names ---------------------------------------------------------------------------

    @Test
    fun everyLevelAndHabitHasAName() {
        for (level in 1..5) for (habit in Habit.entries) {
            val name = Nickname.of(level, habit)
            assertEquals(level, name.level)
            assertEquals(if (level >= 4) habit else null, name.habit)
        }
    }

    @Test
    fun levelsFollowTheScore() {
        val levels = listOf(0.0, 3.0, 7.0, 10.0, 15.0).map { brakes ->
            learned(totals = calmTotals.copy(brakes = brakes)).named().nickname!!.level
        }
        assertEquals(listOf(1, 2, 3, 4, 5), levels)
    }

    @Test
    fun levelDoesNotFlipAtABorder() {
        fun scoring(score: Double) = calmTotals.copy(brakes = score / 0.775 * 0.15)
        assertEquals(50.0, scoring(50.0).score(), 0.001)
        var habits = learned(totals = scoring(49.0)).named()
        assertEquals(3, habits.nickname!!.level)
        for (score in listOf(51.0, 48.0, 53.0, 47.0)) {
            habits = habits.copy(totals = scoring(score)).named()
            assertEquals("$score", 3, habits.nickname!!.level)
        }
        habits = habits.copy(totals = scoring(54.5)).named()
        assertEquals(4, habits.nickname!!.level)
        habits = habits.copy(totals = scoring(47.0)).named()
        assertEquals(4, habits.nickname!!.level)
        habits = habits.copy(totals = scoring(45.0)).named()
        assertEquals(3, habits.nickname!!.level)
        // The top can be reached from below and the bottom from above.
        assertEquals(5, habits.copy(totals = scoring(77.5)).named().nickname!!.level)
        assertEquals(1, habits.copy(totals = scoring(0.0)).named().nickname!!.level)
    }

    @Test
    fun habitInTheNameDoesNotFlipEither() {
        val totals = calmTotals.copy(brakes = 11.0, corners = 14.0)
        val burner = learned(totals = totals).named()
        assertEquals(Habit.BRAKING, burner.nickname!!.habit)
        assertEquals(Habit.BRAKING, burner.copy(totals = totals.copy(corners = 16.0)).named().nickname!!.habit)
        assertEquals(Habit.CORNERING, burner.copy(totals = totals.copy(corners = 17.5)).named().nickname!!.habit)
    }

    @Test
    fun oldDrivingFades() {
        val wild = HabitTotals(1_000.0, 100.0, 20.0, 20.0, 20.0, 1_000.0, 500.0)
        val half = wild.driven(500_000.0)
        assertEquals(10.0, half.brakes, 0.001)
        assertEquals(250.0, half.speedingS, 0.001)
        assertEquals(1_500.0, half.countedKm, 0.001)
        // The same in one piece or metre by metre.
        var steps = wild
        repeat(5_000) { steps = steps.driven(100.0) }
        assertEquals(half.brakes, steps.brakes, 0.001)

        val car = Car(learned(Nickname.TYRE_SLAYER, totals = wild), limitKmh = 130.0)
        car.drive(1_000.0, 120.0)
        car.park()
        assertTrue(car.tracker.habits.nickname!!.level <= 2)
    }

    @Test
    fun noNicknameWhileLearning() {
        val car = Car()
        car.drive(20.0)
        car.park()
        assertNull(car.tracker.habits.nickname)
        assertNull(car.card)
        assertEquals(10.0, car.tracker.habits.kmLeft, 0.5)
        car.drive(11.0)
        assertNull(car.tracker.habits.nickname) // not in the middle of a drive
        car.park()
        assertEquals(0.0, car.tracker.habits.kmLeft, 0.0)
        assertEquals(Nickname.ICE_VEINS, car.card)
    }

    // --- the card ----------------------------------------------------------------------------------

    @Test
    fun trafficLightIsNotParking() {
        val car = Car(learned())
        car.drive(1.0)
        car.changeTo(0.0, 1.5)
        repeat(170) {
            car.step()
            assertNull(car.card)
        }
        assertTrue(car.tracker.isOnTrip)
        car.cruise(15)
        assertFalse(car.tracker.isOnTrip)
        assertEquals(Nickname.ICE_VEINS, car.card)
    }

    @Test
    fun jamIsNotParking() {
        val car = Car(learned())
        car.drive(1.0)
        repeat(20) {
            car.changeTo(0.0, 1.5)
            car.cruise(100)
            car.changeTo(6.0, 1.0)
            assertNull(car.card)
        }
        // Creeping so slowly that it looks like standing.
        car.changeTo(2.0, 1.0)
        repeat(600) {
            car.step()
            assertNull(car.card)
        }
        assertTrue(car.tracker.isOnTrip)
    }

    @Test
    fun cardGoesAwayWhenDrivingAndComesBackAtTheNextStop() {
        val car = Car(learned())
        car.drive(1.0)
        car.park()
        assertEquals(Nickname.ICE_VEINS, car.card)
        car.step(8.0)
        assertNull(car.card)
        car.drive(1.0)
        assertNull(car.card)
        car.park()
        assertEquals(Nickname.ICE_VEINS, car.card)
        car.isRouteActive = true
        assertNull(car.card)
        car.isRouteActive = false
        car.tracker.dismissCard()
        assertNull(car.card)
        car.drive(1.0)
        car.park()
        assertNull(car.card)
    }

    @Test
    fun changedNicknameShowsTheCardAgain() {
        val car = Car(learned(Nickname.ICE_VEINS, Nickname.ICE_VEINS))
        repeat(15) {
            car.drive(0.5)
            car.changeTo(20.0, 5.0)
        }
        assertNull(car.card)
        car.park()
        assertNotEquals(Nickname.ICE_VEINS, car.card)
        assertTrue(car.card!!.level > 1)
    }

    @Test
    fun cardNeedsFreshFixes() {
        val car = Car(learned())
        car.drive(1.0)
        car.park()
        car.nowMs += 61_000
        assertNull(car.card)
    }

    @Test
    fun fixesThatStopEndTheTripWithoutACard() {
        val car = Car(learned())
        car.drive(1.0)
        car.nowMs += 14 * 60_000L
        car.tracker.tick()
        assertTrue(car.tracker.isOnTrip)
        car.nowMs += 2 * 60_000L
        car.tracker.tick()
        assertFalse(car.tracker.isOnTrip)
        assertEquals(Nickname.ICE_VEINS, car.tracker.habits.nickname)
        assertNull(car.card)
        // The map is opened again at a traffic light far away.
        car.lat += 0.1
        car.kmh = 0.0
        repeat(170) {
            car.step()
            assertNull(car.card)
        }
    }

    @Test
    fun cardShowsAtOnceWhereTheCarWasLeft() {
        val car = Car(learned())
        car.drive(1.0)
        car.changeTo(0.0, 1.5)
        car.cruise(5) // the screen goes off
        car.nowMs += 8 * 3_600_000L
        car.step()
        assertEquals(Nickname.ICE_VEINS, car.card)
    }

    // --- off, erase, file --------------------------------------------------------------------------

    @Test
    fun eraseInMidTripForgetsEverything() {
        val car = Car(learned(Nickname.WARP_MENACE))
        car.drive(5.0)
        car.tracker.erase()
        assertEquals(DrivingHabits(), car.tracker.habits)
        assertFalse(car.tracker.isOnTrip)
        car.cruise(10)
        assertEquals(0.225, car.totals.countedKm, 0.03)
        car.park()
        assertNull(car.card)
        assertNull(car.tracker.habits.nickname)
    }

    @Test
    fun nothingIsRecordedWhileOff() {
        val car = Car(learned())
        car.drive(1.0)
        car.tracker.isOn = false
        val before = car.tracker.habits
        val saves = car.saves.size
        assertFalse(car.tracker.isOnTrip)
        car.drive(5.0)
        car.changeTo(0.0, 6.0)
        car.park()
        assertEquals(before, car.tracker.habits)
        assertEquals(saves, car.saves.size)
        assertNull(car.card)
        // On again: it goes on from the next fixes, and an old trip does not bring up a card.
        car.tracker.isOn = true
        car.step()
        assertNull(car.card)
        assertEquals(before, car.tracker.habits)
        car.drive(1.0)
        assertEquals(before.totals.countedKm + 1, car.totals.countedKm, 0.3)
    }

    @Test
    fun savesOnceAMinuteAndAtTheEndOfATrip() {
        val car = Car()
        car.stepMs = 100
        car.drive(15.0) // ten minutes
        assertTrue("${car.saves.size}", car.saves.size in 9..11)
        val before = car.saves.size
        car.stepMs = 1_000
        car.park()
        assertTrue(car.saves.size - before in 1..2)
        assertEquals(car.tracker.habits, car.saves.last())
    }

    @Test
    fun restartInMidTripGoesOnFromTheFile() {
        val file = DrivingHabitsFile(folder.root.resolve("habits"))
        val car = Car()
        car.drive(29.0)
        file.write(car.saves.last())
        val again = Car(file.read())
        assertEquals(car.totals.countedKm, again.totals.countedKm, 1.6)
        assertFalse(again.tracker.isOnTrip)
        again.kmh = 90.0
        again.drive(4.0)
        assertTrue(again.tracker.isOnTrip)
        again.park()
        assertEquals(Nickname.ICE_VEINS, again.card)
    }

    @Test
    fun fileKeepsEverything() {
        val file = DrivingHabitsFile(folder.root.resolve("habits"))
        assertEquals(DrivingHabits(), file.read())
        val habits = DrivingHabits(HabitTotals(31.5, 30.25, 1.0, 2.0, 3.0, 400.0, 1e-9), Nickname.LEAD_FOOT, null)
        file.write(habits)
        assertEquals(habits, file.read())
        val seen = habits.copy(seen = Nickname.LEAD_FOOT)
        file.write(seen)
        assertEquals(seen, file.read())
        assertEquals(listOf("habits"), folder.root.list()!!.toList())
        file.delete()
        assertEquals(DrivingHabits(), file.read())
        assertEquals(0, folder.root.list()!!.size)
    }

    @Test
    fun damagedFileIsAFreshStart() {
        val path = folder.root.resolve("habits")
        val file = DrivingHabitsFile(path)
        file.write(learned(Nickname.ICE_VEINS))
        val good = path.readText()
        val damaged = listOf(
            "",
            good.dropLast(4),
            good.replace("driving-habits 1", "driving-habits 2"),
            good.replace("ICE_VEINS", "NOBODY"),
            good.replaceFirst("100.0", "NaN"),
            good.replaceFirst("100.0", "-1"),
            good.replaceFirst("100.0", "x"),
            "\u0000".repeat(200),
        )
        for (text in damaged) {
            path.writeText(text)
            assertEquals(text, DrivingHabits(), file.read())
        }
        path.delete()
        path.mkdir() // cannot be read or written
        assertEquals(DrivingHabits(), file.read())
        file.write(learned())
    }

    private companion object {
        const val EARTH_M = 6_371_000.0
        val calmTotals = HabitTotals(countedKm = 100.0, km = 100.0, limitS = 4_000.0)
    }
}
