package app.scarpirates.hazards

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * Spain's watched stretches (DGT "tramos INVIVE") that begin at one spot of one road. The DGT lists some
 * twice, one inside another, or a few metres of one just before the next. On a drive with the road's number
 * known, both speak, usually a second apart, and the second cuts the first one off. The places, by the DGT's kilometres:
 *
 * LR-131 2.51-3.82 twice; N-521 31.0-41.7, 41.59-41.61, 41.69-42.51 and 41.70-42.51;
 * CM-211 33.8-38.78 and 38.78-38.9; N-211 91.47-108.39 and 108.36-108.45.
 */
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [34])
class SpanishDoubleWarningsTest {
  private val context get() = RuntimeEnvironment.getApplication()
  private var clock = 1_798_300_000_000L
  private val rows by lazy { File("../../app/src/main/assets/hazards/trip-es-ma.hazards").inputStream().use { TripPack.read(it) }!!.rows }

  /** A drive along [road] through the ends of its stretches: (stretch, 0 = first end of its line, 1 = last). */
  private class Place(val road: String, val stretches: List<Int>, val way: List<Pair<Int, Int>>)

  private val doubles = listOf(
    Place("LR-131", listOf(654, 663), listOf(654 to 0, 654 to 1)),
    Place("N-521", listOf(246, 253, 254, 263), listOf(246 to 0, 246 to 1, 263 to 1)),
    Place("CM-211", listOf(430, 453), listOf(430 to 0, 430 to 1, 453 to 1)),
    Place("N-211", listOf(1155, 1172), listOf(1172 to 0, 1172 to 1, 1155 to 1, 1155 to 0)),
  )

  /** A short stretch and 29 km that follow it: the second begins 590 m after the first, and must be told. */
  private val goesOn = Place("A-230", listOf(1302, 1305), listOf(1302 to 0, 1302 to 1, 1305 to 1))

  private class Said(val atM: Double, val alert: HazardAlert)

  private class Drive(val said: List<Said>, val fixes: List<Pair<Double, List<Double>>>)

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

  private fun id(n: Int) = "dgt-invive-guid_tramo_invive_$n-mid"

  private fun stretch(n: Int) = rows.single { it.id == id(n) }

  /** One position a second at 90 km/h, from 1.5 km before the first point; what the stretches of [place] say. */
  private fun drive(place: Place, back: Boolean, withRoute: Boolean): Drive {
    HazardAlertService.reset()
    clock += 6 * 3_600_000L
    val way = place.way.map { (n, end) -> stretch(n).line!![end] }.let { if (back) it.reversed() else it }
    val first = WatchedZone.meters(way[0][0], way[0][1], way[1][0], way[1][1])
    // The first leg can be a few metres long: run up along the line to the last point instead.
    val aim = if (first < 100) way.last() else way[1]
    val leg = WatchedZone.meters(way[0][0], way[0][1], aim[0], aim[1])
    val path = listOf(List(2) { way[0][it] + (way[0][it] - aim[it]) * 1_500 / leg }) + way
    val route = if (withRoute) path.flatten().toDoubleArray() else null
    val roads = if (withRoute) RouteRoads.parse("${path.size - 1}\t${place.road}\n", path.size - 1) else null
    val ids = place.stretches.map(::id).toSet()
    val said = ArrayList<Said>()
    val fixes = ArrayList<Pair<Double, List<Double>>>()
    var driven = 0.0
    for ((p, q) in path.zipWithNext()) {
      val m = WatchedZone.meters(p[0], p[1], q[0], q[1])
      val steps = Math.max(1, Math.ceil(m / 25).toInt())
      val heading = (Math.toDegrees(Math.atan2((q[1] - p[1]) * Math.cos(Math.toRadians(p[0])), q[0] - p[0])) + 360) % 360
      for (i in 0 until steps) {
        clock += 1_000
        val at = List(2) { p[it] + (q[it] - p[it]) * i / steps }
        val alert = HazardAlertService.nextAlert(context, HazardFix(at[0], at[1], heading, 25.0, place.road), route, clock, roads = roads)
        if (alert != null && alert.hazard.id in ids) said.add(Said(driven, alert))
        fixes.add(driven to at)
        driven += m / steps
      }
    }
    return Drive(said, fixes)
  }

  private fun everyDrive(places: List<Place>, check: (Place, String, Drive) -> Unit) {
    for (place in places) for (back in listOf(false, true)) for (withRoute in listOf(false, true)) {
      check(place, "${place.road}${if (back) " back" else ""}${if (withRoute) " on a route" else ""}", drive(place, back, withRoute))
    }
  }

  @Test
  fun stretchesThatBeginAtOneSpotAreOneWarning() {
    val twice = ArrayList<String>()
    everyDrive(doubles) { _, name, d ->
      for ((a, b) in d.said.zipWithNext()) if (b.atM - a.atM < 300) {
        twice.add("$name: \"${HazardAlertService.speech(a.alert)}\", ${Math.round(b.atM - a.atM)} m later \"${HazardAlertService.speech(b.alert)}\"")
      }
    }
    assertEquals("", twice.joinToString("\n"))
  }

  /** Whatever becomes one warning, the driver is on no stretch that a warning before did not reach. */
  @Test
  fun everyMetreOfEveryStretchIsAnnounced() {
    val untold = ArrayList<String>()
    everyDrive(doubles + goesOn) { place, name, d ->
      val lines = place.stretches.map { stretch(it).line!! }
      val missed = d.fixes.filter { (m, at) ->
        val isOn = lines.any { line ->
          val here = WatchedZone.project(line, at[0], at[1])
          val length = WatchedZone.meters(line[0][0], line[0][1], line[1][0], line[1][1])
          here.distanceM < 30 && here.alongM > 1 && here.alongM < length - 1
        }
        // 150 m: these lengths are straight lines, the drive has corners.
        isOn && d.said.none { it.atM <= m && it.atM + it.alert.distanceM + it.alert.zoneLengthM!! + 150 >= m }
      }
      if (missed.isNotEmpty()) untold.add("$name: ${missed.size} positions, from ${Math.round(missed[0].first)} m")
    }
    assertEquals("", untold.joinToString("\n"))
  }
}
