package app.scarpirates.drive

import kotlin.math.cos
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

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
        val tracker = DrivingHabitsTracker({ nowMs }, {
            lookups++
            limitKmh?.div(3.6)
        }, saved) { saves += it }
        val totals get() = tracker.habits.totals
        val card get() = tracker.card(isRouteActive)
        val carCard get() = tracker.carCard()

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
            Habit.SPEED to {
                changeTo(130.0, 1.5)
                cruise(60)
            },
            Habit.BRAKING to {
                drive(2.0)
                changeTo(40.0, 5.0)
            },
            Habit.CORNERING to {
                drive(2.0)
                changeTo(60.0, 1.5)
                repeat(4) { step(turnDeg = 18.0) }
            },
            Habit.ACCELERATION to {
                changeTo(20.0, 1.5)
                changeTo(90.0, 4.0)
                drive(2.0)
            },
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
    fun eachPoorOrImpossibleFixIsLeftOut() {
        val bad = mapOf<String, (DrivingFix) -> DrivingFix>(
            "poor accuracy" to { it.copy(accuracyM = 60.0) },
            "no accuracy" to { it.copy(accuracyM = null) },
            "poor speed accuracy" to { it.copy(speedAccuracyMps = 4.0) },
            "no speed" to { it.copy(speedMps = null) },
            "speed is no number" to { it.copy(speedMps = Double.NaN) },
            "speed of a plane" to { it.copy(speedMps = 120.0) },
            "bearing is no number" to { it.copy(bearingDeg = Double.NaN) },
            "place is no number" to { it.copy(lat = Double.NaN) },
        )
        for ((name, spoil) in bad) {
            val car = Car()
            car.drive(1.0)
            repeat(3) {
                val before = car.totals
                car.move()
                car.send(spoil(car.fix()))
                assertEquals(name, before, car.totals)
                // The good fixes around it are two seconds apart and still belong together.
                car.step()
                assertEquals(name, before.countedKm + 0.05, car.totals.countedKm, 0.001)
                car.step()
                assertEquals(name, before.countedKm + 0.075, car.totals.countedKm, 0.001)
            }
        }
    }

    @Test
    fun impossibleBrakingIsAMistake() {
        val car = Car()
        car.drive(1.0)
        car.step(30.0) // from 90 km/h, in one second
        car.cruise(5)
        assertEquals(0.0, car.totals.brakes, 0.0)
    }

    @Test
    fun jumpAtTheSameSpeedIsAMistake() {
        val car = Car()
        car.drive(1.0)
        val before = car.totals
        car.move()
        car.lat += 0.001 // 111 m further than 90 km/h can take it
        car.send()
        assertEquals(before, car.totals)
        car.step()
        assertEquals(before.countedKm + 0.025, car.totals.countedKm, 0.001)
    }

    @Test
    fun impossibleTurnIsAMistake() {
        val car = Car()
        car.drive(1.0)
        val before = car.totals
        car.step(turnDeg = 35.0) // 15 m/s2 sideways at 90 km/h
        assertEquals(before, car.totals)
        car.cruise(5)
        assertEquals(0.0, car.totals.corners, 0.0)
        assertEquals(before.countedKm + 0.125, car.totals.countedKm, 0.001)
    }

    @Test
    fun fixThatArrivesTooLateIsLeftOut() {
        for ((lateMs, km) in mapOf(5_000L to 0.025, 12_000L to 0.0)) {
            val car = Car()
            car.drive(1.0)
            val before = car.totals.countedKm
            car.move()
            val fix = car.fix() // one second after the last one, but handed over later
            car.nowMs += lateMs
            car.send(fix)
            assertEquals("$lateMs", before + km, car.totals.countedKm, 0.001)
        }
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
        repeat(400) {
            // nearly seven minutes of estimated positions, most of them in a jam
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
        for (level in 1..5) {
            for (habit in Habit.entries) {
                val name = Nickname.of(level, habit)
                assertEquals(level, name.level)
                assertEquals(if (level >= 4) habit else null, name.habit)
            }
        }
    }

    @Test
    fun levelsFollowTheScore() {
        val levels = listOf(0.0, 5.0, 9.0, 13.0, 17.0).map { brakes ->
            learned(totals = calmTotals.copy(brakes = brakes)).named().nickname!!.level
        }
        assertEquals(listOf(1, 2, 3, 4, 5), levels)
    }

    @Test
    fun levelDoesNotFlipAtABorder() {
        fun scoring(score: Double) = calmTotals.copy(brakes = score / 0.775 * 0.15 * 1.2)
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
        val half = wild.driven(500_000.0, 18_000.0)
        assertEquals(10.0, half.brakes, 0.001)
        assertEquals(250.0, half.speedingS, 0.001)
        assertEquals(1_500.0, half.countedKm, 0.001)
        // The same in one piece or metre by metre.
        var steps = wild
        repeat(5_000) { steps = steps.driven(100.0, 3.6) }
        // Time fades like the km: what was driven here is 100 km/h all the way.
        assertEquals((steps.km - 50) * 36, steps.drivingS, 0.001)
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

    // --- realistic drivers -------------------------------------------------------------------------

    private fun Car.finish(name: String): Int {
        park()
        val level = tracker.habits.nickname!!.level
        println("SCORE $name: ${"%.0f".format(totals.score())} level $level ${tracker.habits.nickname} $totals")
        return level
    }

    /** One stretch between two traffic lights, with a bend, and half a minute at the red light. */
    private fun Car.block(meters: Double, topKmh: Double, brake: Double, launch: Double, turnDeg: Double) {
        changeTo(topKmh, launch)
        cruise((meters / 2 / (topKmh / 3.6)).toInt())
        changeTo(30.0, minOf(brake, 2.0))
        repeat(4) { step(turnDeg = turnDeg) }
        changeTo(topKmh, minOf(launch, 2.0))
        cruise((meters / 2 / (topKmh / 3.6)).toInt())
        changeTo(0.0, brake)
        cruise(30)
    }

    @Test
    fun normalCityDriverIsNotReckless() {
        val car = Car(limitKmh = 50.0)
        var block = 0
        while (car.totals.countedKm < 31) {
            block++
            // Four hard stops, two sharp corners and one quick start; a third of the blocks slightly over 50.
            car.block(
                meters = 400.0,
                topKmh = if (block % 3 == 0) 58.0 else 48.0,
                brake = if (block % 13 == 5) 4.5 else 2.0,
                launch = if (block == 20) 3.8 else 1.8,
                turnDeg = if (block % 25 == 7) 35.0 else 15.0,
            )
        }
        assertTrue("${car.totals}", car.totals.brakes > 2.5 && car.totals.corners > 1 && car.totals.launches > 0.5)
        assertTrue("${car.totals}", car.totals.speedingS > 100)
        assertTrue(car.finish("city") <= 3)
    }

    @Test
    fun alwaysSevenOverOnTheMotorwayIsNotReckless() {
        val car = Car(limitKmh = 120.0)
        car.drive(60.0, 127.0)
        assertTrue(car.totals.speedingS > 0.9 * car.totals.limitS)
        assertTrue(car.finish("motorway at 127") <= 3)
    }

    @Test
    fun calmMotorwayDriverIsLevelOne() {
        val car = Car(limitKmh = 120.0)
        repeat(8) {
            car.drive(5.0, 115.0)
            car.changeTo(95.0, 1.0)
            repeat(20) { car.step(turnDeg = 1.5) }
        }
        assertEquals(1, car.finish("calm motorway"))
    }

    @Test
    fun wildCityDriverIsLevelFive() {
        val car = Car(limitKmh = 50.0)
        var block = 0
        while (car.totals.countedKm < 31) {
            block++
            // A hard stop every 2 km, a sharp corner every 2 km and 75 in the city every other block.
            car.block(
                meters = 400.0,
                topKmh = if (block % 2 == 0) 75.0 else 50.0,
                brake = if (block % 4 == 0) 5.5 else 2.5,
                launch = if (block % 6 == 0) 4.0 else 2.0,
                turnDeg = if (block % 4 == 1) 35.0 else 15.0,
            )
        }
        assertEquals(5, car.finish("wild city"))
    }

    @Test
    fun wildMotorwayDriverIsReckless() {
        val car = Car(limitKmh = 120.0)
        repeat(12) {
            car.drive(4.0, if (it % 3 == 0) 160.0 else 145.0)
            car.changeTo(100.0, 4.5)
            car.cruise(20)
        }
        assertTrue(car.finish("wild motorway") >= 4)
    }

    @Test
    fun speedingAloneGivesTheRightLevel() {
        fun level(over: Double, weighed: Double) =
            learned(totals = calmTotals.copy(speedingS = calmTotals.limitS * weighed)).named().nickname!!.level.also {
                println("SCORE speeding $over weighed $weighed: level $it")
            }
        assertEquals(3, level(7.0, 1.0))
        assertEquals(4, level(25.0, 4.0 / 6 + 5.0 / 6))
        assertEquals(5, level(25.0, 4.0))
    }

    @Test
    fun sameEventsInMoreDrivingTimeScoreLower() {
        // The same km and events, in half an hour or in an hour and a half.
        val fast = HabitTotals(30.0, 30.0, 6.0, 3.0, 2.0, 0.0, 0.0, 1_800.0)
        assertTrue(fast.copy(drivingS = 5_400.0).score() < 0.6 * fast.score())

        // And driven: a hard stop every 10 km for 30 km, at 90 or at 25 km/h.
        fun driven(kmh: Double) = Car(limitKmh = null).run {
            repeat(3) {
                drive(10.0, kmh)
                changeTo(kmh - 15, 4.5)
            }
            cruise(1)
            totals
        }
        val road = driven(90.0)
        val town = driven(25.0)
        assertEquals(road.km, town.km, 1.5) // more road to get to 90
        assertEquals(road.brakes, town.brakes, 0.1)
        assertTrue("$road $town", road.brakes > 2.8 && town.score() < 0.7 * road.score())
    }

    @Test
    fun fewEventsInAShortTimeDoNotSwingIt() {
        // 30 km in town in an hour of driving, as the review of the first version had it.
        val city = HabitTotals(30.0, 30.0, 3.0, 0.0, 0.0, 3_000.0, 0.0, 3_600.0)
        assertTrue(learned(totals = city).named().nickname!!.level <= 3)
        val livelier = city.copy(brakes = 4.0, corners = 2.0, launches = 1.0, speedingS = 900.0)
        assertTrue(learned(totals = livelier).named().nickname!!.level <= 3)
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

    // --- the car's screen --------------------------------------------------------------------------

    /** Stands for [seconds], and the nickname must not come up. */
    private fun Car.standWithoutCarCard(seconds: Int) = repeat(seconds) {
        step()
        assertNull("after $it s", carCard)
    }

    private fun Car.connect() = tracker.onCarConnected(true)

    /** To the destination of a route, with the car connected. */
    private fun arrived(saved: DrivingHabits = learned()) = Car(saved).apply {
        connect()
        drive(2.0)
        changeTo(0.0, 1.5)
        tracker.onArrival()
    }

    @Test
    fun atTheDestinationTheNicknameComesAfterAFewSeconds() {
        val car = arrived(learned(totals = HabitTotals(countedKm = 29.0, km = 29.0)))
        car.standWithoutCarCard(14)
        assertNull(car.tracker.habits.nickname)
        car.step()
        assertEquals(Nickname.ICE_VEINS, car.carCard)
        assertFalse(car.tracker.isOnTrip)
        assertEquals(car.tracker.habits, car.saves.last())
        // The phone goes on waiting until he is parked.
        assertNull(car.card)
        car.cruise(170)
        assertEquals(Nickname.ICE_VEINS, car.card)
    }

    @Test
    fun lookingForAPlaceToParkIsStillTheDestination() {
        val car = arrived()
        car.cruise(10)
        car.changeTo(20.0, 1.5)
        car.cruise(15)
        car.changeTo(0.0, 1.5)
        car.standWithoutCarCard(12)
        car.cruise(3)
        assertEquals(Nickname.ICE_VEINS, car.carCard)
    }

    @Test
    fun drivingOnPastTheDestinationForgetsTheArrival() {
        val car = arrived()
        car.cruise(5)
        car.drive(0.4, 50.0)
        car.changeTo(0.0, 1.5)
        car.standWithoutCarCard(60) // a traffic light
        // Nor when he comes by there again.
        car.tracker.onArrival()
        car.tracker.forgetArrival() // another route has begun
        car.standWithoutCarCard(60)
    }

    @Test
    fun arrivalInATunnelCountsFromTheFirstFix() {
        val car = Car(learned())
        car.connect()
        car.drive(2.0)
        car.tracker.onEstimatedFix()
        car.tracker.onArrival()
        car.step()
        car.drive(0.4, 50.0)
        car.changeTo(0.0, 1.5)
        car.standWithoutCarCard(60)
    }

    @Test
    fun trafficLightInMidDriveShowsNothingInTheCar() {
        val car = Car(learned())
        car.connect()
        car.drive(1.0)
        car.changeTo(0.0, 1.5)
        car.standWithoutCarCard(170)
        // Longer than any light: he is parked, and still connected.
        car.cruise(15)
        assertEquals(Nickname.ICE_VEINS, car.carCard)
    }

    @Test
    fun phonePluggedInAtATrafficLightOfAFollowedDriveShowsNothing() {
        val car = Car(learned())
        car.drive(1.0)
        car.changeTo(0.0, 1.5)
        car.cruise(3)
        car.connect()
        car.standWithoutCarCard(60)

        // In a jam that has been too slow for driving.
        val jam = Car(learned())
        jam.drive(1.0)
        jam.changeTo(5.0, 1.5)
        jam.cruise(240)
        jam.changeTo(0.0, 1.5)
        jam.connect()
        jam.standWithoutCarCard(60)

        // Fixes too poor to count, so that there is no trip.
        val poor = Car(learned())
        poor.kmh = 50.0
        repeat(20) {
            poor.move()
            poor.send(poor.fix(accuracyM = 60.0))
        }
        poor.kmh = 0.0
        poor.connect()
        poor.standWithoutCarCard(60)
        assertFalse(poor.tracker.isOnTrip)
    }

    @Test
    fun carSwitchedOffTooEarlyShowsItAtTheNextStart() {
        val car = arrived()
        car.standWithoutCarCard(5)
        car.tracker.onCarConnected(false)
        car.standWithoutCarCard(60)
        car.nowMs += 8 * 3_600_000L
        car.connect()
        car.standWithoutCarCard(5) // fresh fixes have to confirm it
        car.step()
        assertEquals(Nickname.ICE_VEINS, car.carCard)

        // The same when the app was closed meanwhile.
        val restarted = Car(car.saves.last())
        restarted.connect()
        restarted.standWithoutCarCard(5)
        restarted.step()
        assertEquals(Nickname.ICE_VEINS, restarted.carCard)
        restarted.nowMs += 11_000 // no fixes
        assertNull(restarted.carCard)
    }

    @Test
    fun drivingOffFirstWaitsForTheNextChance() {
        val slow = Car(learned())
        slow.connect()
        slow.standWithoutCarCard(3)
        slow.changeTo(10.0, 1.5)
        slow.cruise(40)
        slow.changeTo(0.0, 1.5)
        slow.standWithoutCarCard(60)

        // At once at a light, with fixes too poor for a trip.
        val short = Car(learned())
        short.connect()
        short.step()
        short.kmh = 20.0
        repeat(3) {
            short.move()
            short.send(short.fix(accuracyM = 60.0))
        }
        short.kmh = 0.0
        short.standWithoutCarCard(60)

        // The next chance.
        slow.drive(1.0)
        slow.changeTo(0.0, 1.5)
        slow.tracker.onArrival()
        slow.cruise(16)
        assertEquals(Nickname.ICE_VEINS, slow.carCard)
    }

    /** He parks a little before the destination, and the app keeps the route. */
    @Test
    fun unfinishedRouteDoesNotHoldItBackInTheCar() {
        val car = Car(learned())
        car.connect()
        car.isRouteActive = true
        car.drive(1.0)
        car.park()
        assertEquals(Nickname.ICE_VEINS, car.carCard)
        assertNull(car.card) // the phone's own rule
        val next = Car(learned())
        next.isRouteActive = true
        next.connect()
        next.cruise(6)
        assertEquals(Nickname.ICE_VEINS, next.carCard)
    }

    @Test
    fun fixesWithoutASpeedDoNotShowTheCarStanding() {
        fun Car.moveBlindly(kmh: Double, seconds: Int) {
            this.kmh = kmh
            repeat(seconds) {
                move()
                send(fix().copy(speedMps = null))
                assertNull("$kmh after $it s", carCard)
            }
        }
        val start = Car(learned())
        start.connect()
        start.moveBlindly(29.0, 60)
        start.kmh = 0.0
        start.standWithoutCarCard(60)

        val creeping = Car(learned())
        creeping.connect()
        creeping.moveBlindly(5.0, 30)

        val destination = arrived()
        destination.moveBlindly(5.0, 30)
        assertTrue(destination.tracker.isOnTrip)

        // One of them in between: only what follows counts.
        val parked = Car(learned())
        parked.connect()
        parked.cruise(6)
        assertEquals(Nickname.ICE_VEINS, parked.carCard)
        parked.moveBlindly(0.0, 1)
        assertFalse(parked.tracker.isCarCardKept(Nickname.ICE_VEINS))
        parked.standWithoutCarCard(4)
        parked.step()
        assertEquals(Nickname.ICE_VEINS, parked.carCard)
    }

    @Test
    fun movingTakesItOffTheCarsScreen() {
        val car = arrived()
        car.cruise(16)
        assertTrue(car.tracker.isCarCardKept(Nickname.ICE_VEINS))
        car.step(5.0)
        assertFalse(car.tracker.isCarCardKept(Nickname.ICE_VEINS))
        assertNull(car.carCard)
    }

    @Test
    fun carAndPhoneShowItOnceEach() {
        val car = arrived()
        car.cruise(200)
        assertEquals(Nickname.ICE_VEINS, car.card)
        car.tracker.dismissCard()
        assertNull(car.card)
        assertEquals(Nickname.ICE_VEINS, car.carCard)
        car.tracker.onCarCardShown()
        assertNull(car.carCard)
        assertEquals(Nickname.ICE_VEINS, car.saves.last().seenInCar)
        car.drive(1.0)
        car.park()
        assertNull(car.carCard)

        val other = arrived()
        other.cruise(200)
        other.tracker.onCarCardShown()
        assertNull(other.carCard)
        assertEquals(Nickname.ICE_VEINS, other.card)
    }

    @Test
    fun switchedOffOrErasedNothingWaitsForTheCar() {
        val off = arrived()
        off.cruise(16)
        off.tracker.isOn = false
        assertNull(off.carCard)
        assertFalse(off.tracker.isCarCardKept(Nickname.ICE_VEINS))
        assertEquals(Nickname.ICE_VEINS, off.saves.last().seenInCar)
        off.tracker.isOn = true
        off.park()
        assertNull(off.carCard)

        val erased = arrived()
        erased.cruise(16)
        erased.tracker.erase()
        assertNull(erased.carCard)
        assertFalse(erased.tracker.isCarCardKept(Nickname.ICE_VEINS))
        erased.park()
        assertNull(erased.carCard)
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
        val habits =
            DrivingHabits(HabitTotals(31.5, 30.25, 1.0, 2.0, 3.0, 400.0, 1e-9, 2_000.0), Nickname.LEAD_FOOT, null)
        file.write(habits)
        assertEquals(habits, file.read())
        val seen = habits.copy(seen = Nickname.LEAD_FOOT)
        file.write(seen)
        assertEquals(seen, file.read())
        val seenInCar = habits.copy(seenInCar = Nickname.LEAD_FOOT)
        file.write(seenInCar)
        assertEquals(seenInCar, file.read())
        assertEquals(listOf("habits"), folder.root.list()!!.toList())
        file.delete()
        assertEquals(DrivingHabits(), file.read())
        assertEquals(0, folder.root.list()!!.size)
    }

    /** Written by the version before the car's screen: everything he has driven for has to stay. */
    @Test
    fun olderFileKeepsAllThatWasLearned() {
        val path = folder.root.resolve("habits")
        val old = "driving-habits 2\n131.5\n120.25\n3.5\n2.25\n1.0\n4000.0\n812.5\n7200.75\n" +
            "ROAD_CAPTAIN\nROAD_CAPTAIN\nend"
        path.writeText(old)
        val totals = HabitTotals(131.5, 120.25, 3.5, 2.25, 1.0, 4_000.0, 812.5, 7_200.75)
        val habits = DrivingHabits(totals, Nickname.ROAD_CAPTAIN, Nickname.ROAD_CAPTAIN, null)
        assertEquals(habits, DrivingHabitsFile(path).read())
        path.writeText(old.replace("ROAD_CAPTAIN\nend", "-\nend"))
        assertEquals(habits.copy(seen = null), DrivingHabitsFile(path).read())
        // Dismissed on the phone long ago, and new to the car.
        val car = Car(habits)
        car.connect()
        car.cruise(6)
        assertEquals(car.tracker.habits.nickname, car.carCard)
        car.tracker.onCarCardShown()
        DrivingHabitsFile(path).write(car.saves.last())
        assertEquals(car.tracker.habits, DrivingHabitsFile(path).read())
        assertEquals(totals, DrivingHabitsFile(path).read().totals)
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
            good.replace("driving-habits 3", "driving-habits 1"),
            good.replace("driving-habits 3", "driving-habits 2"),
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
