package app.scarpirates.fuel

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar
import java.util.TimeZone

class StationRankerTest {
  // A route due north from (40.0, -3.7): 100 points, 0.01 degrees (about 1.11 km) apart.
  private val route = DoubleArray(200) { if (it % 2 == 0) 40.0 + (it / 2) * 0.01 else -3.7 }
  private val kmPerStep = 1.1132

  /** Monday 2026-12-21 12:00 Madrid. */
  private val noon: Long = Calendar.getInstance(TimeZone.getTimeZone("Europe/Madrid")).run {
    clear()
    set(2026, Calendar.DECEMBER, 21, 12, 0, 0)
    timeInMillis
  }

  /** [east] metres right of the route (negative: left), [km] ahead of the start. */
  private fun at(id: String, km: Double, east: Double, diesel: Double? = 1.5, hours: String = "L-D: 24H") =
    station(id, 40.0 + km / 111.32, -3.7 + east / (111_320.0 * Math.cos(Math.toRadians(40.0))), diesel, hours, priceTimeMs = noon)

  private fun request(
    stations: List<FuelStation>,
    range: Double? = 500.0,
    useRoute: Boolean = true,
    minAhead: Double = 0.0,
    now: Long = noon,
  ) = RankRequest(
    lat = 40.0, lon = -3.7, route = if (useRoute) route else null, stations = stations, grade = FuelGrade.DIESEL,
    nowMs = now, rangeKm = range, reserveKm = 20.0, litresToFill = 40.0, consumptionLPer100 = 6.0,
    maxAheadKm = 150.0, maxOffRouteKm = 3.0, radiusKm = 25.0, minAheadKm = minAhead,
  )

  @Test
  fun cheapestTotalCostWinsNotCheapestLitre() {
    val result = StationRanker.rank(
      request(
        listOf(
          at("roadside", 10.0, 30.0, 1.50),
          // One cent cheaper but 2.5 km off the route: the detour fuel eats the saving.
          at("far", 20.0, 2500.0, 1.49),
          at("dear", 30.0, 30.0, 1.70),
        ),
      ),
    )
    assertEquals(listOf("roadside", "far", "dear"), result.priced.map { it.station.id })
    val roadside = result.priced[0]
    assertEquals(10.0, roadside.distanceKm, 0.2)
    assertEquals(0.078, roadside.detourKm, 0.01)
    assertEquals(1.50 * 40 + roadside.detourKm * 0.06 * 1.50, roadside.cost!!, 1e-9)
    val far = result.priced[1]
    assertEquals(2 * 2.5 * StationRanker.ROAD_FACTOR, far.detourKm, 0.05)
    assertEquals(1.49 * 40 + far.detourKm * 0.06 * 1.49, far.cost!!, 1e-9)
    // Saving is against the average of the three candidates.
    val average = result.priced.sumOf { it.cost!! } / 3
    assertEquals(average - roadside.cost!!, roadside.saving!!, 1e-9)
    assertTrue(result.priced[2].saving!! < 0)
    assertTrue(result.usedRoute)
    assertFalse(result.rangeUnknown)
  }

  @Test
  fun onlyStationsAheadAndNearTheRoute() {
    val result = StationRanker.rank(
      request(
        listOf(
          at("ahead", 50.0, 50.0),
          at("tooFarOff", 50.0, 4000.0),
          at("beyondRouteEnd", 130.0, 50.0),
          station("elsewhere", 41.5, 2.1, 1.0),
        ),
      ),
    )
    assertEquals(listOf("ahead"), result.priced.map { it.station.id })
    assertTrue(result.unpriced.isEmpty() && result.excluded.isEmpty())
  }

  @Test
  fun stationsBehindTheCarAreNotOffered() {
    // The car is 40 km into the route.
    val req = RankRequest(
      lat = 40.0 + 40 / 111.32, lon = -3.7, route = route, stations = listOf(at("behind", 20.0, 30.0), at("ahead", 60.0, 30.0)),
      grade = FuelGrade.DIESEL, nowMs = noon, rangeKm = 500.0,
    )
    val result = StationRanker.rank(req)
    assertEquals(listOf("ahead"), result.priced.map { it.station.id })
    assertEquals(20.0, result.priced[0].distanceKm, 1.2)
  }

  @Test
  fun tooCloseToLeaveTheRoadSafely() {
    val stations = listOf(at("justAhead", 0.4, 30.0), at("later", 8.0, 30.0))
    assertEquals(listOf("later"), StationRanker.rank(request(stations, minAhead = 1.0)).priced.map { it.station.id })
    assertEquals(2, StationRanker.rank(request(stations, minAhead = 0.0)).priced.size)
  }

  @Test
  fun reachWithReserve() {
    val stations = listOf(at("near", 30.0, 30.0, 1.60), at("cheapButFar", 70.0, 30.0, 1.20))
    // 80 km of range, 20 km reserve: 60 km usable.
    val result = StationRanker.rank(request(stations, range = 80.0))
    assertEquals(listOf("near"), result.priced.map { it.station.id })
    assertEquals(Reach.YES, result.priced[0].reach)
    assertEquals(listOf("cheapButFar"), result.excluded.map { it.station.id })
    assertEquals(Reach.NO, result.excluded[0].reach)
    // With range to spare the cheap one wins.
    assertEquals("cheapButFar", StationRanker.rank(request(stations, range = 300.0)).priced[0].station.id)
  }

  @Test
  fun unknownRangeIsSaidNotGuessed() {
    val result = StationRanker.rank(request(listOf(at("a", 30.0, 30.0), at("b", 100.0, 30.0)), range = null))
    assertTrue(result.rangeUnknown)
    assertEquals(2, result.priced.size)
    assertTrue(result.priced.all { it.reach == Reach.UNKNOWN })
  }

  @Test
  fun nothingReachableStillShowsTheNearest() {
    val result = StationRanker.rank(request(listOf(at("a", 30.0, 30.0), at("b", 50.0, 30.0)), range = 25.0))
    assertTrue(result.priced.isEmpty())
    assertEquals(listOf("a", "b"), result.excluded.map { it.station.id })
    assertFalse(result.isEmpty)
  }

  @Test
  fun otherSideOfTheRoad() {
    val result = StationRanker.rank(
      request(listOf(at("ourSide", 10.0, 40.0, 1.50), at("otherSide", 12.0, -40.0, 1.50), at("leftButAway", 14.0, -900.0, 1.50))),
    )
    val byId = result.priced.associateBy { it.station.id }
    assertFalse(byId["ourSide"]!!.otherSide)
    assertTrue(byId["otherSide"]!!.otherSide)
    // 900 m to the left means leaving the road anyway: not "the other carriageway".
    assertFalse(byId["leftButAway"]!!.otherSide)
    assertEquals(StationRanker.OTHER_SIDE_EXTRA_KM, byId["otherSide"]!!.detourKm - byId["ourSide"]!!.detourKm, 0.01)
    // Same price: our side first.
    assertEquals("ourSide", result.priced[0].station.id)
    assertEquals("otherSide", result.priced.last().station.id)
  }

  @Test
  fun closedStationsAreLeftOutUnknownHoursAreKept() {
    val result = StationRanker.rank(
      request(
        listOf(
          at("closed", 10.0, 30.0, 1.00, hours = "L-D: 18:00-22:00"),
          at("open", 20.0, 30.0, 1.50, hours = "L-D: 08:00-22:00"),
          at("otherDaysOnly", 30.0, 30.0, 1.40, hours = "S: 08:00-14:00"),
          at("noHours", 40.0, 30.0, 1.45, hours = ""),
          at("mapSaysClosed", 50.0, 30.0, 1.10, hours = "").copy(mapOpenState = OpenState.CLOSED),
        ),
      ),
    )
    assertEquals(listOf("otherDaysOnly", "noHours", "open"), result.priced.map { it.station.id })
    assertEquals(OpenState.UNKNOWN, result.priced[0].open)
    assertEquals(OpenState.OPEN, result.priced[2].open)
    assertEquals(listOf("closed", "mapSaysClosed"), result.excluded.map { it.station.id })
  }

  @Test
  fun unpricedStationsComeAfterPricedByDistance() {
    val result = StationRanker.rank(
      request(listOf(at("noPriceNear", 5.0, 30.0, null), at("priced", 60.0, 30.0, 1.5), at("noPriceFar", 80.0, 30.0, null))),
    )
    assertEquals(listOf("priced"), result.priced.map { it.station.id })
    assertEquals(listOf("noPriceNear", "noPriceFar"), result.unpriced.map { it.station.id })
    assertNull(result.unpriced[0].price)
    assertNull(result.unpriced[0].cost)
    assertNull(result.unpriced[0].saving)
    assertEquals(listOf("priced", "noPriceNear", "noPriceFar"), result.top().map { it.station.id })
    // One priced candidate has no average to save against.
    assertNull(result.priced[0].saving)
  }

  @Test
  fun topThree() {
    val stations = (1..6).map { at("s$it", it * 10.0, 30.0, 1.40 + it * 0.01) }
    assertEquals(listOf("s1", "s2", "s3"), StationRanker.rank(request(stations)).top().map { it.station.id })
  }

  @Test
  fun noPricesAtAllListsByDistance() {
    val result = StationRanker.rank(request(listOf(at("b", 40.0, 30.0, null), at("a", 10.0, 30.0, null))))
    assertTrue(result.priced.isEmpty())
    assertEquals(listOf("a", "b"), result.unpriced.map { it.station.id })
  }

  @Test
  fun withoutARouteRanksWithinTheRadius() {
    val result = StationRanker.rank(
      request(
        listOf(at("near", 3.0, 0.0, 1.60), at("cheap", 15.0, 0.0, 1.40), at("outside", 40.0, 0.0, 1.00), at("west", 0.0, -5000.0, 1.60)),
        useRoute = false, range = 100.0,
      ),
    )
    assertFalse(result.usedRoute)
    assertEquals(setOf("near", "cheap", "west"), result.priced.map { it.station.id }.toSet())
    assertEquals("cheap", result.priced[0].station.id)
    val cheap = result.priced[0]
    assertEquals(15.0 * StationRanker.ROAD_FACTOR, cheap.distanceKm, 0.1)
    // The drive there is the extra trip.
    assertEquals(cheap.distanceKm, cheap.detourKm, 1e-9)
    assertFalse(cheap.otherSide)
    // Range 22 km minus 20 km reserve: nothing is reachable, the nearest are still listed.
    val low = StationRanker.rank(request(listOf(at("near", 3.0, 0.0, 1.60)), useRoute = false, range = 22.0))
    assertEquals(listOf("near"), low.excluded.map { it.station.id })
  }

  @Test
  fun oldPricesAreMarked() {
    val day = 24 * 60 * 60 * 1000L
    val fresh = at("fresh", 10.0, 30.0)
    val old = at("old", 20.0, 30.0).copy(priceTimeMs = noon - 2 * day)
    val undated = at("undated", 30.0, 30.0).copy(priceTimeMs = null)
    val typedRecent = at("typed", 40.0, 30.0).copy(priceTimeMs = noon - 2 * day, userPrice = true)
    val typedOld = at("typedOld", 50.0, 30.0).copy(priceTimeMs = noon - 8 * day, userPrice = true)
    val byId = StationRanker.rank(request(listOf(fresh, old, undated, typedRecent, typedOld))).priced.associateBy { it.station.id }
    assertFalse(byId["fresh"]!!.priceOld)
    assertTrue(byId["old"]!!.priceOld)
    assertTrue(byId["undated"]!!.priceOld)
    assertFalse(byId["typed"]!!.priceOld)
    assertTrue(byId["typedOld"]!!.priceOld)
  }

  @Test
  fun pricesInAnotherCurrencyAreNotComparedAsIfEqual() {
    val result = StationRanker.rank(
      request(
        listOf(
          at("eur1", 10.0, 30.0, 1.50), at("eur2", 20.0, 30.0, 1.60),
          at("mad", 30.0, 30.0, 12.0).copy(currency = "MAD", userPrice = true),
        ),
      ),
    )
    assertEquals(listOf("eur1", "eur2"), result.priced.map { it.station.id })
    assertEquals(listOf("mad"), result.unpriced.map { it.station.id })
    assertEquals(12.0, result.unpriced[0].price!!, 1e-9)
    assertNull(result.unpriced[0].saving)
  }

  @Test
  fun oddInputsDoNotCrash() {
    assertTrue(StationRanker.rank(request(emptyList())).isEmpty)
    val weird = listOf(station("nan", Double.NaN, Double.NaN, 1.5), at("zero", 10.0, 30.0, 0.0), at("ok", 20.0, 30.0, 1.5))
    val result = StationRanker.rank(request(weird, range = -5.0))
    assertEquals(3 - 1, result.excluded.size + result.priced.size + result.unpriced.size)
    val onePoint = RankRequest(40.0, -3.7, doubleArrayOf(40.0, -3.7), listOf(at("ok", 2.0, 30.0)), FuelGrade.DIESEL, noon, null)
    assertFalse(StationRanker.rank(onePoint).usedRoute)
    val doubled = RankRequest(40.0, -3.7, doubleArrayOf(40.0, -3.7, 40.0, -3.7), listOf(at("ok", 0.0, 30.0)), FuelGrade.DIESEL, noon, null)
    assertEquals(1, StationRanker.rank(doubled).priced.size)
  }

  @Test
  fun longRouteManyStationsIsQuick() {
    // 2000 km of 50 m steps and 12,000 stations: the size of all Spain.
    val n = 40_000
    val long = DoubleArray(2 * n) { if (it % 2 == 0) 36.0 + (it / 2) * 0.00045 else -5.0 + (it / 2) * 0.0001 }
    val stations = (0 until 12_000).map { station("s$it", 36.0 + (it % 800) * 0.01, -9.0 + (it / 800) * 0.8 + (it % 7) * 0.01, 1.3 + (it % 40) * 0.01) }
    val started = System.nanoTime()
    val result = StationRanker.rank(RankRequest(36.0, -5.0, long, stations, FuelGrade.DIESEL, noon, 600.0, maxAheadKm = 300.0))
    val ms = (System.nanoTime() - started) / 1_000_000
    assertTrue("took $ms ms", ms < 3000)
    assertTrue(result.priced.all { it.distanceKm <= 300.0 && it.detourKm <= 2 * 3.0 * StationRanker.ROAD_FACTOR + StationRanker.OTHER_SIDE_EXTRA_KM })
  }
}
