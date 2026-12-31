package app.scarpirates.hazards

import java.io.File
import java.util.zip.GZIPInputStream
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** The radar set of -PradarSet=sellable: only sources that may be sold, and town streets that keep quiet off the street. */
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [34])
class SellablePackTest {
  private val context get() = RuntimeEnvironment.getApplication()
  private var clock = 1_798_300_000_000L
  private val folder = File("../../app/src/radarsSellable/assets/hazards")
  private val rows by lazy { File(folder, "trip-es-ma.hazards").inputStream().use { TripPack.read(it) }!!.rows }
  private val streets by lazy { rows.filter { WatchedZone.isTownStreet(it) } }

  @Before
  fun load() {
    HazardAlertService.applyDistanceFactor(1f)
    val store = HazardStore(context)
    try {
      TripPack.apply(store, rows)
    } finally {
      store.close()
    }
  }

  @Test
  fun holdsOnlySourcesThatMayBeSold() {
    val lines = GZIPInputStream(File(folder, "trip-es-ma.hazards").inputStream()).bufferedReader().readLines()
    val json = lines.drop(1).map(::JSONObject)
    val sources = json.flatMap { listOf(it.getString("source"), it.optString("source2", "osm")) }.toSortedSet()
    assertEquals(sortedSetOf("dgt", "dgt-invive", "ma-bo", "ma-bo-road", "ma-bo-street", "madrid", "madrid-redlight", "osm"), sources)
    val licences = json.flatMap { listOf(it.getString("license"), it.optString("license2", "ODbL-1.0")) }.toSortedSet()
    val terms = File(folder, "LICENCE.txt").readText()
    for (l in licences) assertTrue(l, l in terms)
    val directions = File(folder, "camera-directions.txt").readText()
    val motorways = File(folder, "motorway-cameras.txt").readText()
    for (word in listOf("sct-", "lufop", "mapillary", "LOUI")) for (text in listOf(terms, directions, motorways, lines.joinToString("\n"))) {
      assertFalse(word, text.contains(word, ignoreCase = true))
    }
    assertEquals(33, streets.size)
    assertTrue(directions.lines().count { it.isNotBlank() && !it.startsWith("#") } > 1_300)
  }

  private fun metres(a: List<Double>, b: List<Double>) =
    Math.hypot((a[0] - b[0]) * 111_132.0, (a[1] - b[1]) * 111_320.0 * Math.cos(Math.toRadians(a[0])))

  private fun heading(p: List<Double>, q: List<Double>) =
    (Math.toDegrees(Math.atan2((q[1] - p[1]) * Math.cos(Math.toRadians(p[0])), q[0] - p[0])) + 360) % 360

  /** The point [m] metres from [p] towards [deg]. */
  private fun off(p: List<Double>, deg: Double, m: Double) = listOf(
    p[0] + m * Math.cos(Math.toRadians(deg)) / 111_132.0,
    p[1] + m * Math.sin(Math.toRadians(deg)) / (111_320.0 * Math.cos(Math.toRadians(p[0]))),
  )

  /** The town streets that speak along [path] at 50 km/h, a fix every 2 s. */
  private fun drive(path: List<List<Double>>, route: Boolean = false): List<String> {
    HazardAlertService.reset()
    clock += 6 * 3_600_000L
    val along = if (route) path.flatten().toDoubleArray() else null
    val warned = ArrayList<String>()
    for ((p, q) in path.zipWithNext()) {
      val n = Math.max(1, Math.ceil(metres(p, q) / 28).toInt())
      for (i in 0 until n) {
        clock += 2_000
        val fix = HazardFix(p[0] + (q[0] - p[0]) * i / n, p[1] + (q[1] - p[1]) * i / n, heading(p, q), 14.0, null)
        HazardAlertService.nextAlert(context, fix, along, clock)?.let { if (WatchedZone.isTownStreet(it.hazard)) warned.add(it.hazard.id) }
      }
    }
    return warned
  }

  @Test
  fun aStreetWarnsOnceEachWayOnIt() {
    val wrong = ArrayList<String>()
    for (z in streets) for (line in listOf(z.line!!, z.line!!.reversed())) for (route in listOf(false, true)) {
      val got = drive(line, route)
      if (got.count { it == z.id } != 1 || got.size != got.toSet().size) wrong.add("${z.id} route=$route: $got")
    }
    assertTrue(wrong.joinToString("\n"), wrong.isEmpty())
  }

  @Test
  fun crossingAStreetOrDrivingBesideItIsQuiet() {
    val wrong = ArrayList<String>()
    for (z in streets) {
      val (p, q) = z.line!!.zipWithNext().maxBy { (a, b) -> metres(a, b) }
      val mid = listOf((p[0] + q[0]) / 2, (p[1] + q[1]) / 2)
      val way = heading(p, q)
      for (route in listOf(false, true)) {
        if (z.id in drive(listOf(off(mid, way + 90, 400.0), off(mid, way + 90, -400.0)), route)) wrong.add("${z.id} crossed, route=$route")
      }
      // The next street, on the side away from any bend of this one.
      val half = Math.min(metres(p, q) / 2, 300.0)
      for (side in listOf(90.0, -90.0)) {
        // The other carriageway of a wide avenue is the same street.
        if (half >= 100) {
          val (c, d) = listOf(-half, half).map { off(off(mid, way, it), way + side, 40.0) }
          if (z.id !in drive(listOf(c, d))) wrong.add("${z.id} other carriageway, $side: silent")
        }
        val (a, b) = listOf(-half, half).map { off(off(mid, way, it), way + side, 80.0) }
        if (listOf(a, b).any { WatchedZone.project(z.line!!, it[0], it[1]).distanceM < 60 }) continue
        if (z.id in drive(listOf(a, b))) wrong.add("${z.id} beside, $side")
      }
    }
    assertTrue(wrong.joinToString("\n"), wrong.isEmpty())
  }
}
