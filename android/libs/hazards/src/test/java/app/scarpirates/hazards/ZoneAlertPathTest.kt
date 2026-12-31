package app.scarpirates.hazards

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import kotlin.math.abs
import kotlin.math.hypot

/**
 * Watched zones through the real path: the on-device database, its search around the fix, the route
 * filter and the alert engine ([HazardAlertService.nextAlert]), for zones much longer than the
 * search box (their stored point is the midpoint, out of reach from either end).
 */
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [34])
class ZoneAlertPathTest {
  private val context get() = RuntimeEnvironment.getApplication()
  private var clock = 1_766_400_000_000L

  // Zones running north from 40.0 along lon -3.0: the row as import_dgt.py writes it.
  private val zone20 = zone("dgt-invive-20-mid", 20.0)
  private val zone5 = zone("dgt-invive-5-mid", 5.0)

  private fun zone(id: String, km: Double) = Hazard(
    id = id, type = HazardType.MOBILE_CAMERA, lat = 40.0 + km / 2 / KM_PER_DEG, lon = -3.0,
    createdAt = "2026-12-22T00:00:00Z", road = "N-340",
    line = listOf(listOf(40.0, -3.0), listOf(40.0 + km / KM_PER_DEG, -3.0)),
  )

  @Before
  fun freshEngine() {
    HazardAlertService.applyDistanceFactor(1f)
  }

  private fun store(vararg rows: Hazard) {
    val store = HazardStore(context)
    try {
      store.upsert(rows.toList())
    } finally {
      store.close()
    }
  }

  /** Km north / east of the zone's south end. */
  private fun at(northKm: Double, eastKm: Double = 0.0) = doubleArrayOf(40.0 + northKm / KM_PER_DEG, -3.0 + eastKm / KM_PER_DEG_LON)

  /** Drives the points (km north, km east) in 100 m steps at 25 m/s; every warning with its place. */
  private fun drive(vararg points: Pair<Double, Double>, route: DoubleArray? = null, road: String? = null): List<Pair<Double, HazardAlert>> {
    val out = ArrayList<Pair<Double, HazardAlert>>()
    for (k in 1 until points.size) {
      val (n0, e0) = points[k - 1]
      val (n1, e1) = points[k]
      val len = hypot(n1 - n0, e1 - e0)
      val heading = (Math.toDegrees(Math.atan2(e1 - e0, n1 - n0)) + 360) % 360
      val steps = (len / 0.1).toInt()
      for (i in 0 until steps) {
        val n = n0 + (n1 - n0) * i / steps
        val p = at(n, e0 + (e1 - e0) * i / steps)
        clock += 4_000
        HazardAlertService.nextAlert(context, HazardFix(p[0], p[1], heading, 25.0, road), route, clock)?.let { out.add(n to it) }
      }
    }
    return out
  }

  @Test
  fun longZonesWarnOnceAtTheEntryBothWays() {
    for ((zone, km) in listOf(zone5 to 5.0, zone20 to 20.0)) {
      freshEngine()
      store(zone)
      val north = drive(-3.0 to 0.0, km + 3 to 0.0)
      assertEquals("$km km northbound", 1, north.size)
      assertTrue("before the entry: ${north[0].first}", north[0].first in -0.8..0.0)
      assertEquals(km * 1000, north[0].second.zoneLengthM!!, 60.0)
      val south = drive(km + 3 to 0.0, -3.0 to 0.0)
      assertEquals("$km km southbound, the next trip", 1, south.size)
      assertTrue("before the entry: ${south[0].first}", south[0].first in km..km + 0.8)
      HazardStore(context).apply { replaceLiveSource("dgt-invive-", emptyList()) }.close()
    }
  }

  @Test
  fun joinedMidwayWarnsOnceWithWhatIsLeft() {
    store(zone20)
    // Joins from a side road at km 10, then drives north out of the zone.
    val alerts = drive(10.0 to 3.0, 10.0 to 0.0, 23.0 to 0.0)
    assertEquals(1, alerts.size)
    assertEquals(10.0, alerts[0].first, 0.5)
    assertEquals(10_000.0, alerts[0].second.zoneLengthM!!, 600.0)
  }

  @Test
  fun leavingSidewaysStillRearmsForTheNextTrip() {
    store(zone20)
    assertEquals(1, drive(-3.0 to 0.0, 10.0 to 0.0).size)
    // Off at km 10, 15 km east, back round to the start.
    assertEquals(0, drive(10.0 to 0.0, 10.0 to 15.0, -5.0 to 15.0, -5.0 to 0.0).size)
    assertEquals(1, drive(-5.0 to 0.0, 23.0 to 0.0).size)
  }

  @Test
  fun aRouteThatStartsOrEndsInsideKeepsTheZone() {
    store(zone20)
    fun route(from: Double, to: Double): DoubleArray {
      val n = 200
      return DoubleArray(2 * (n + 1)) { i -> at(from + (to - from) * (i / 2) / n)[i % 2] }
    }
    val out = drive(8.0 to 0.0, 25.0 to 0.0, route = route(8.0, 25.0))
    assertEquals(1, out.size)
    assertTrue(abs(out[0].first - 8.0) < 0.3)
    assertEquals(12_000.0, out[0].second.zoneLengthM!!, 300.0)
    freshEngine()
    val into = drive(-4.0 to 0.0, 9.0 to 0.0, route = route(-4.0, 9.0))
    assertEquals(1, into.size)
    assertTrue(into[0].first in -0.8..0.0)
    freshEngine()
    val within = drive(5.0 to 0.0, 9.0 to 0.0, route = route(5.0, 9.0))
    assertEquals(1, within.size)
  }

  @Test
  fun aSideRoadThatTouchesOneEndIsNotOnTheZone() {
    store(zone20)
    val across = DoubleArray(2 * 101) { i -> at(20.0, -5.0 + 10.0 * (i / 2) / 100)[i % 2] }
    assertEquals(0, drive(20.0 to -5.0, 20.0 to 5.0, route = across).size)
  }

  @Test
  fun aBendyRoadWarnsAtTheEntryWithItsRealLengthAndNotAtTheExit() {
    store(zone5)
    // The road bows 2 km east between the ends: 6.4 km of road for a 5 km chord.
    val pts = arrayOf(-3.0 to 0.0, 0.0 to 0.0, 2.5 to 2.0, 5.0 to 0.0, 8.0 to 0.0)
    val route = pts.flatMap { at(it.first, it.second).toList() }.toDoubleArray()
    val routed = drive(*pts, route = route)
    assertEquals(1, routed.size)
    assertTrue(routed[0].first in -0.8..0.0)
    assertEquals(6_400.0, routed[0].second.zoneLengthM!!, 100.0)
    freshEngine()
    assertEquals(1, drive(*pts).size)
  }

  @Test
  fun everySpanishZoneOfThePackIsFoundFromBothEnds() {
    val pack = java.io.File("../../app/src/radarsOwn/assets/hazards/trip-es-ma.hazards").inputStream().use { TripPack.read(it) }!!
    val store = HazardStore(context)
    try {
      TripPack.apply(store, pack.rows)
      val zones = pack.rows.filter(WatchedZone::isZone)
      assertTrue(zones.size >= 1200)
      val missed = zones.filter { z ->
        val (a, b) = WatchedZone.ends(z)!!
        listOf(a, b).any { e ->
          store.activeHazardsInBox("2026-12-25T00:00:00Z", e[0] - 0.02, e[1] - 0.02, e[0] + 0.02, e[1] + 0.02).none { it.id == z.id }
        }
      }
      assertEquals(emptyList<String>(), missed.map { it.id })
      val t = System.nanoTime()
      for (z in zones) store.activeHazardsInBox("2026-12-25T00:00:00Z", z.lat - 0.02, z.lon - 0.02, z.lat + 0.02, z.lon + 0.02)
      println("per-fix search over ${pack.rows.size} rows: ${(System.nanoTime() - t) / 1000 / zones.size} us")
    } finally {
      store.close()
    }
    val db = android.database.sqlite.SQLiteDatabase.openDatabase(context.getDatabasePath("hazards.db").path, null, 0)
    val plan = db.rawQuery("EXPLAIN QUERY PLAN SELECT id FROM hazards WHERE (expires_at IS NULL OR expires_at > '2026') AND (" +
      "(lat BETWEEN 40 AND 41 AND lon BETWEEN 1 AND 2) OR (min_lat <= 41 AND max_lat >= 40 AND min_lon <= 2 AND max_lon >= 1))", null)
      .use { c -> buildString { while (c.moveToNext()) append(c.getString(3)).append('\n') } }
    db.close()
    assertTrue(plan, "idx_hazards_geo" in plan && "idx_hazards_line" in plan && "SCAN hazards" !in plan)
  }

  private companion object {
    const val KM_PER_DEG = 111.195 // the engine's haversine metre
    const val KM_PER_DEG_LON = 111.195 * 0.766
  }
}
