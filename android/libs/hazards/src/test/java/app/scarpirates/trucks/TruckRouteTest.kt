package app.scarpirates.trucks

import app.scarpirates.hazards.RouteRoads
import app.scarpirates.trucks.TruckTestMap.file
import app.scarpirates.trucks.TruckTestMap.road
import app.scarpirates.trucks.TruckTestMap.route
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class TruckRouteTest {
  private val truck = TruckProfile(height = 400, weight = 4_000)
  private val low = TruckLimit(LimitKind.HEIGHT, 380)
  private val light = TruckLimit(LimitKind.WEIGHT, 750)
  private val ban = TruckLimit(LimitKind.BAN, 0)
  private val noHeight = TruckLimit(LimitKind.UNKNOWN_HEIGHT, 0)
  private val east = route(0 to 0, 500 to 0, 1_000 to 0, 2_000 to 0)

  private fun check(route: DoubleArray, vararg roads: TruckStretch, truck: TruckProfile = this.truck, numbers: String? = null): TruckReport =
    TruckRoute(route, RouteRoads.parse(numbers?.let { "${route.size / 2 - 1}\t$it\n" }, route.size / 2 - 1))
      .check(truck, { if (it == "N40W004") file(*roads) else null })!!

  @Test
  fun readsAFileOfTheRealPacker() {
    val stretches = TruckArea.read(javaClass.getResource("/trucks/N40W003.trk")!!.readBytes())
    val byRoad = stretches.associateBy { it.limits[0].kind }
    val both = byRoad.getValue(LimitKind.HEIGHT)
    assertEquals(listOf(TruckLimit(LimitKind.HEIGHT, 380, 1, atCertainTimes = true, exceptDestination = true), TruckLimit(LimitKind.WEIGHT, 750)), both.limits)
    assertEquals("Rúa 6", both.roadNumbers)
    assertEquals(-1, both.spot)
    assertEquals(listOf(4_000_010, -299_980, 4_000_010, -299_880, 4_000_060, -299_880), both.points.toList())
    assertEquals(127, byRoad.getValue(LimitKind.UNKNOWN_HEIGHT).spot)
    assertEquals(TruckLimit(LimitKind.BAN, 0, direction = 2), byRoad.getValue(LimitKind.BAN).limits.single())
    assertEquals(3, stretches.size)
  }

  @Test
  fun aDamagedFileIsRefusedWhereverItIsCut() {
    val whole = javaClass.getResource("/trucks/N40W003.trk")!!.readBytes()
    for (size in 0 until whole.size) {
      assertThrows(IllegalArgumentException::class.java) { TruckArea.read(whole.copyOf(size)) }
    }
  }

  @Test
  fun areaNames() {
    assertEquals("N40W004", TruckArea.name(40.2, -3.8))
    assertEquals("N40W003", TruckArea.name(40.0, -3.0))
    assertEquals("S01E000", TruckArea.name(-0.1, 0.5))
  }

  @Test
  fun aLimitOnTheRouteIsFoundWhereItBegins() {
    val spot = check(east, road(listOf(low), 600 to 0, 700 to 0)).limits.single()
    assertEquals(low, spot.limit)
    assertEquals(600.0, spot.startM, 8.0)
    assertEquals(700.0, spot.endM, 8.0)
    assertEquals(TruckTestMap.lon(600.0), spot.lon, 1e-4)
  }

  @Test
  fun aLimitTheTruckKeepsIsNone() {
    val stretch = road(listOf(low, light), 600 to 0, 700 to 0)
    assertEquals(emptyList<TruckSpot>(), check(east, stretch, truck = TruckProfile(height = 380, weight = 750)).limits)
    assertEquals(listOf(light), check(east, stretch, truck = TruckProfile(height = 350, weight = 751)).limits.map { it.limit })
    // Nothing entered, nothing to compare.
    assertEquals(emptyList<TruckSpot>(), check(east, stretch, truck = TruckProfile()).limits)
  }

  @Test
  fun aBanIsForEveryTruckAndOneFromAWeightForHeavierOnes() {
    val over = TruckLimit(LimitKind.BAN, 1_200)
    assertEquals(1, check(east, road(listOf(ban), 600 to 0, 700 to 0), truck = TruckProfile(weight = 300)).limits.size)
    assertEquals(0, check(east, road(listOf(over), 600 to 0, 700 to 0), truck = TruckProfile(weight = 1_200)).limits.size)
    assertEquals(1, check(east, road(listOf(over), 600 to 0, 700 to 0)).limits.size)
    assertEquals(1, check(east, road(listOf(over), 600 to 0, 700 to 0), truck = TruckProfile()).limits.size)
  }

  @Test
  fun theRoadUnderOrOverTheRouteIsAnother() {
    assertEquals(0, check(east, road(listOf(low), 700 to -80, 700 to 80)).limits.size)
    assertEquals(0, check(east, road(listOf(low), 640 to -60, 760 to 60)).limits.size)
    assertEquals(0, check(east, road(listOf(noHeight), 700 to -80, 700 to 80, spot = 128)).bridgesWithoutHeight.size)
  }

  @Test
  fun aRoadBesideTheRouteIsAnother() {
    assertEquals(0, check(east, road(listOf(low), 500 to 7, 900 to 7)).limits.size)
  }

  @Test
  fun aRoadThatForksOffAtASmallAngleIsAnother() {
    assertEquals(0, check(east, road(listOf(low), 500 to 0, 900 to 35)).limits.size)
    // The route itself turns off a road with a limit after 60 m of it: that part counts.
    assertEquals(1, check(route(0 to 0, 560 to 0, 600 to 300), road(listOf(low), 500 to 0, 1_500 to 0)).limits.size)
  }

  @Test
  fun aShortPieceCounts() {
    assertEquals(1, check(route(0 to 0, 600 to 0, 606 to 0, 1_000 to 0), road(listOf(low), 600 to 0, 606 to 0)).limits.size)
  }

  @Test
  fun bendsAreFollowed() {
    val bend = arrayOf<Pair<Number, Number>>(0 to 0, 100 to 0, 170 to 30, 200 to 100, 200 to 400)
    assertEquals(1, check(route(*bend), road(listOf(low), *bend)).limits.size)
  }

  @Test
  fun aLimitForOneDirectionIsForThatOneOnly() {
    val along = road(listOf(low.copy(direction = 1)), 600 to 0, 700 to 0)
    val against = road(listOf(low.copy(direction = 2)), 600 to 0, 700 to 0)
    val west = route(2_000 to 0, 1_000 to 0, 0 to 0)
    assertEquals(1, check(east, along).limits.size)
    assertEquals(0, check(east, against).limits.size)
    assertEquals(0, check(west, along).limits.size)
    assertEquals(1, check(west, against).limits.size)
  }

  @Test
  fun outAndBackMeetsItTwice() {
    val spots = check(route(0 to 0, 1_000 to 0, 1_000 to 400, 1_000 to 0, 0 to 0), road(listOf(low), 500 to 0, 600 to 0)).limits
    assertEquals(listOf(500, 2_200), spots.map { Math.round(it.startM / 10).toInt() * 10 })
  }

  @Test
  fun ofTwoRoadsOneAboveTheOtherTheNumberTells() {
    val stretch = road(listOf(low), 600 to 0, 700 to 0, number = "N-340;E 15")
    assertEquals(0, check(east, stretch, numbers = "A-7").limits.size)
    for (same in listOf("N340", "ES:N/N-340", "A-7;E-15", "")) assertEquals(same, 1, check(east, stretch, numbers = same).limits.size)
    assertEquals(1, check(east, stretch).limits.size)
  }

  @Test
  fun bridgesWithoutAHeightAreCountedOnce() {
    val twice = check(east, road(listOf(noHeight), 680 to 0, 720 to 0, spot = 128), road(listOf(noHeight), 690 to 0, 730 to 0, spot = 128))
    assertEquals(1, twice.bridgesWithoutHeight.size)
    assertEquals(700.0, twice.bridgesWithoutHeight[0].startM, 3.0)
    assertEquals(0, twice.limits.size)
    val apart = check(east, road(listOf(noHeight), 680 to 0, 720 to 0, spot = 128),
      road(listOf(TruckLimit(LimitKind.UNSIGNED_HEIGHT, 0)), 880 to 0, 920 to 0, spot = 128))
    assertEquals(2, apart.bridgesWithoutHeight.size)
  }

  @Test
  fun aHeightAnswersTheBridgeEvenWhenTheTruckFits() {
    val high = TruckLimit(LimitKind.HEIGHT, 450)
    val report = check(east, road(listOf(noHeight), 680 to 0, 720 to 0, spot = 128), road(listOf(high), 650 to 0, 750 to 0))
    assertEquals(TruckReport(emptyList(), emptyList(), false), report)
    // One that holds at certain times leaves the bridge open.
    val sometimes = check(east, road(listOf(noHeight), 680 to 0, 720 to 0, spot = 128), road(listOf(high.copy(atCertainTimes = true)), 650 to 0, 750 to 0))
    assertEquals(1, sometimes.bridgesWithoutHeight.size)
  }

  @Test
  fun theStricterOfTwoSourcesCountsOnce() {
    val lower = TruckLimit(LimitKind.HEIGHT, 360)
    assertEquals(listOf(lower), check(east, road(listOf(low), 600 to 0, 700 to 0), road(listOf(lower), 595 to 0, 705 to 0)).limits.map { it.limit })
    // A stricter one at certain times does not hide the one that always holds.
    val sometimes = lower.copy(atCertainTimes = true)
    assertEquals(setOf(low, sometimes), check(east, road(listOf(low, sometimes), 600 to 0, 700 to 0)).limits.map { it.limit }.toSet())
    // The same limit in pieces is one.
    assertEquals(1, check(east, road(listOf(light), 600 to 0, 700 to 0), road(listOf(light), 750 to 0, 900 to 0)).limits.size)
    assertEquals(2, check(east, road(listOf(light), 600 to 0, 700 to 0), road(listOf(light), 1_300 to 0, 1_500 to 0)).limits.size)
  }

  @Test
  fun missingAndDamagedFilesAreUnknownNotFree() {
    assertFalse(check(east).isPartlyUnknown)
    assertTrue(TruckRoute(east, null).check(truck, { null })!!.isPartlyUnknown)
    assertTrue(TruckRoute(east, null).check(truck, { ByteArray(20) })!!.isPartlyUnknown)
  }

  @Test
  fun aCheckNobodyWaitsForStops() {
    assertNull(TruckRoute(east, null).check(truck, { file() }) { false })
  }

  @Test
  fun aLongRouteThroughManyRoadsIsQuick() {
    // 1,000 km of route past 40,000 roads, most of them crossing it.
    val n = 20_000
    val long = DoubleArray(2 * n) { if (it % 2 == 0) 40.5 + 0.3 * Math.sin(it / 900.0) else -3.99 + 0.98 * it / (2 * n) }
    val roads = Array(40_000) { i ->
      val k = (i * 7 % n) * 2
      val lat = (long[k] * 1e5).toInt() + (i % 5 - 2) * 40
      val lon = (long[k + 1] * 1e5).toInt()
      TruckStretch(listOf(low), "", -1, intArrayOf(lat, lon, lat + 90, lon + 3, lat + 200, lon))
    }
    val data = file(*roads)
    val start = System.nanoTime()
    TruckRoute(long, null).check(truck, { data })
    val ms = (System.nanoTime() - start) / 1_000_000
    println("long route: $ms ms")
    assertTrue("$ms ms", ms < 20_000)
  }

  @Test
  fun aTimedBanDoesNotHideAPermanentWarning() {
    val unsuitable = TruckLimit(LimitKind.UNSUITABLE, 0)
    fun kinds(ban: TruckLimit) = check(east, road(listOf(ban, unsuitable), 0 to 0, 500 to 0)).limits.map { it.limit.kind }
    assertEquals(listOf(LimitKind.BAN), kinds(ban))
    assertEquals(setOf(LimitKind.BAN, LimitKind.UNSUITABLE), kinds(ban.copy(atCertainTimes = true)).toSet())
    assertEquals(setOf(LimitKind.BAN, LimitKind.UNSUITABLE), kinds(ban.copy(exceptDestination = true)).toSet())
  }

  @Test
  fun aRoadWithoutDataCountsWithItsOwnLength() {
    fun isPartlyUnknown(route: DoubleArray) = TruckRoute(route, null).check(truck, { null })!!.isPartlyUnknown
    assertFalse(isPartlyUnknown(route(0 to 0, 700 to 0)))
    assertTrue(isPartlyUnknown(route(0 to 0, 2_500 to 0)))
    assertFalse(isPartlyUnknown(route(0 to 0, 20_000 to 0)))
  }
}
