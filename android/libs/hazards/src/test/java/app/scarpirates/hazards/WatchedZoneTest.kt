package app.scarpirates.hazards

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** DGT INVIVE watched zones behave as zones: entry alerts, route filter on both ends, road gate. */
class WatchedZoneTest {
  // ~11.1 km zone running north along lon 0.0.
  private val zone = Hazard(
    id = "dgt-invive-test-mid", type = HazardType.MOBILE_CAMERA, lat = 40.05, lon = 0.0,
    createdAt = "2026-12-22T00:00:00Z", road = "N-340",
    line = listOf(listOf(40.0, 0.0), listOf(40.1, 0.0)),
  )
  private val t0 = 1_766_400_000_000L

  private fun fix(lat: Double, heading: Double, road: String? = null) =
    HazardFix(lat, 0.0, heading, 25.0, road)

  /** Drive [from] -> [to] along lon 0 in 100 m steps; returns every alert raised. */
  private fun drive(engine: HazardAlertEngine, from: Double, to: Double, road: String? = null, startMs: Long = t0): List<HazardAlert> {
    val heading = if (to > from) 0.0 else 180.0
    val step = if (to > from) 0.0009 else -0.0009
    val alerts = ArrayList<HazardAlert>()
    var lat = from
    var t = startMs
    while (if (step > 0) lat <= to else lat >= to) {
      engine.onLocation(fix(lat, heading, road), t, listOf(zone))?.let { alerts.add(it) }
      lat += step
      t += 4_000
    }
    return alerts
  }

  @Test
  fun warnsOnceAtTheEntryFromTheSouthNotAtTheMidpointOrExit() {
    val alerts = drive(HazardAlertEngine(), 39.97, 40.13)
    assertEquals(1, alerts.size)
    val a = alerts.single()
    assertTrue(a.distanceM <= 500.0 + 1) // 20 s at 25 m/s before the entry (40.0)
    assertEquals(11_100.0, a.zoneLengthM!!, 100.0)
  }

  @Test
  fun warnsOnceAtTheEntryFromTheNorth() {
    val alerts = drive(HazardAlertEngine(), 40.13, 39.97)
    assertEquals(1, alerts.size)
    // The entry is the north end, 40.1: the alert fired before reaching it.
    assertTrue(alerts.single().distanceM <= 501)
  }

  @Test
  fun warnsAgainOnTheNextPassOnly() {
    val engine = HazardAlertEngine()
    assertEquals(1, drive(engine, 39.97, 40.13).size)
    // Still beside the exit: no second warning even after more than rearmS.
    assertNull(engine.onLocation(fix(40.105, 180.0), t0 + 3_600_000, listOf(zone)))
    // Far away, then back: a new pass warns again.
    assertNull(engine.onLocation(fix(40.3, 180.0), t0 + 3_700_000, listOf(zone)))
    assertEquals(1, drive(engine, 40.13, 39.97, startMs = t0 + 3_800_000).size)
  }

  @Test
  fun parallelRoadDoesNotFire() {
    assertTrue(drive(HazardAlertEngine(), 39.97, 40.13, road = "AP-7").isEmpty())
    assertEquals(1, drive(HazardAlertEngine(), 39.97, 40.13, road = "Carretera N-340").size)
    assertEquals(1, drive(HazardAlertEngine(), 39.97, 40.13, road = null).size) // unknown -> warn
    assertEquals(1, drive(HazardAlertEngine(), 39.97, 40.13, road = "Avinguda del Mar").size)
  }

  @Test
  fun roadReferences() {
    assertEquals(setOf("AP-7"), WatchedZone.refsIn("Autopista AP7"))
    assertEquals(setOf("N-340a"), WatchedZone.refsIn("N-340a"))
    assertTrue(WatchedZone.onOtherRoad(zone, "AP-7"))
    assertFalse(WatchedZone.onOtherRoad(zone, "N-340"))
    assertFalse(WatchedZone.onOtherRoad(zone.copy(road = null), "AP-7"))
  }

  @Test
  fun bendyRoadZoneStaysOnTheRoute() {
    // The road bows 4 km east between the zone's ends; its midpoint (the row's lat/lon) is far off.
    val route = doubleArrayOf(39.95, 0.0, 40.0, 0.0, 40.05, 0.05, 40.1, 0.0, 40.15, 0.0)
    val midpointCamera = zone.copy(id = "point", line = null)
    assertEquals(listOf(zone), HazardRouteFilter.filter(listOf(zone, midpointCamera), route))
  }

  @Test
  fun zoneTouchingTheRouteAtOneEndIsASideRoad() {
    val route = doubleArrayOf(40.1, -0.1, 40.1, 0.1) // crosses the north end only
    assertTrue(HazardRouteFilter.filter(listOf(zone), route).isEmpty())
  }

  @Test
  fun indexedAndPlainScansAgree() {
    // A long wiggly route and many zones/points: enough work for the segment index; each hazard on
    // its own takes the plain scan. Both must keep the same rows.
    val route = DoubleArray(2 * 600)
    for (i in 0 until 600) {
      route[2 * i] = 39.0 + i * 0.003
      route[2 * i + 1] = if (i % 2 == 0) 0.0 else 0.0004
    }
    val hazards = ArrayList<Hazard>()
    for (k in 0 until 80) {
      val lat = 39.0 + k * 0.02
      val off = (k % 4) * 0.001
      hazards.add(zone.copy(id = "z$k", lat = lat + 0.01, lon = off, line = listOf(listOf(lat, off), listOf(lat + 0.02, if (k % 3 == 0) 0.01 else off))))
      hazards.add(Hazard(id = "p$k", type = HazardType.FIXED_CAMERA, lat = lat, lon = off, createdAt = "2026-12-22T00:00:00Z"))
    }
    val together = HazardRouteFilter.filter(hazards, route).map { it.id }.toSet()
    val alone = hazards.filter { HazardRouteFilter.filter(listOf(it), route).isNotEmpty() }.map { it.id }.toSet()
    assertEquals(alone, together)
    assertTrue(together.any { it.startsWith("z") } && together.any { it.startsWith("p") })
  }

  @Test
  fun realN340ZoneBesideTheAp7() {
    // INVIVE zone 355 (N-340, Castellón), from the shipped trip pack; its ends lie within 20 m
    // of the AP-7 route on the Barcelona -> Rabat trip.
    val pack = File("../../app/src/main/assets/hazards/trip-es-ma.hazards").inputStream().use { TripPack.read(it) }!!
    val real = pack.rows.single { it.id == "dgt-invive-guid_tramo_invive_355-mid" }
    assertTrue(WatchedZone.isZone(real))
    val (a, _) = WatchedZone.ends(real)!!
    val approach = HazardFix(a[0] - 0.003, a[1], null, 30.0, "AP-7")
    val engine = HazardAlertEngine()
    assertNull(engine.onLocation(approach, t0, listOf(real)))
    assertNull(engine.onLocation(approach.copy(lat = a[0] - 0.002), t0 + 4000, listOf(real)))
    // Beside the zone's line the direction decides what is left of it, so this one has a heading.
    assertNotNull(HazardAlertEngine().onLocation(approach.copy(road = "N-340", headingDeg = 0.0), t0, listOf(real)))
  }
}
