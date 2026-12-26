package app.scarpirates.hazards

import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * What the map layer does when a route appears (HazardLayerController.renderBoxes), run over a real phone
 * database with many routes laid along its own rows. Runs only when SCAR_REAL_HAZARDS_DB names such a file
 * (never part of the repository; a copy is opened).
 */
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [34])
class RouteRepaintRealDataTest {
  private val context get() = RuntimeEnvironment.getApplication()

  private fun densify(points: List<List<Double>>, stepDeg: Double, repeatJoints: Boolean): DoubleArray {
    val out = ArrayList<Double>()
    for (i in 0 until points.size - 1) {
      val (a, b) = points[i] to points[i + 1]
      val n = maxOf(1, (maxOf(Math.abs(b[0] - a[0]), Math.abs(b[1] - a[1])) / stepDeg).toInt())
      for (k in 0 until n) { out.add(a[0] + (b[0] - a[0]) * k / n); out.add(a[1] + (b[1] - a[1]) * k / n) }
      if (repeatJoints) { out.add(b[0]); out.add(b[1]) } // The engine's polyline repeats points at joints.
    }
    out.add(points.last()[0]); out.add(points.last()[1])
    return out.toDoubleArray()
  }

  @Test
  fun noRouteOverTheRealRowsThrows() {
    val source = System.getenv("SCAR_REAL_HAZARDS_DB")?.let { java.io.File(it) }
    org.junit.Assume.assumeTrue("no real database given (SCAR_REAL_HAZARDS_DB)", source != null && source.isFile)
    context.deleteDatabase("hazards.db")
    val target = context.getDatabasePath("hazards.db")
    target.parentFile!!.mkdirs()
    source!!.copyTo(target, overwrite = true)
    val store = HazardStore(context)
    val all = store.activeHazardsInBox(HazardTimes.nowUtc(System.currentTimeMillis()), -90.0, -180.0, 90.0, 180.0)
    store.close()
    println("rows ${all.size}, with a line ${all.count { it.line != null }}, zones ${all.count { WatchedZone.isZone(it) }}")
    val routes = ArrayList<Pair<String, DoubleArray>>()
    val cities = listOf(listOf(36.7213, -4.4214), listOf(36.1408, -5.4562), listOf(35.7595, -5.8340), listOf(34.0209, -6.8416),
      listOf(33.5731, -7.5898), listOf(31.6295, -7.9811), listOf(37.3891, -5.9845), listOf(40.4168, -3.7038), listOf(41.3874, 2.1686))
    for (i in cities.indices) for (j in cities.indices) if (i != j) {
      routes.add("city $i-$j" to densify(listOf(cities[i], cities[j]), 0.0005, true))
    }
    routes.add("tour" to densify(cities, 0.0003, true))
    for (h in all) {
      val line = h.line?.takeIf { l -> l.size >= 2 && l.all { it.size >= 2 } } ?: continue
      routes.add("along ${h.id}" to densify(line, 0.0004, true))
      routes.add("back ${h.id}" to densify(line.reversed(), 0.0004, false))
      val mid = listOf((line.first()[0] + line.last()[0]) / 2, (line.first()[1] + line.last()[1]) / 2)
      routes.add("inside ${h.id}" to densify(listOf(mid, line.last(), listOf(line.last()[0] + 0.02, line.last()[1] + 0.03)), 0.0004, true))
      routes.add("two points ${h.id}" to doubleArrayOf(line.first()[0], line.first()[1], line.last()[0], line.last()[1]))
    }
    println("routes ${routes.size}")
    val failures = LinkedHashMap<String, String>()
    for ((name, route) in routes) {
      // The layer asks the store for the route's surroundings; the whole set is the hardest case for the cities.
      var minLat = 90.0; var maxLat = -90.0; var minLon = 180.0; var maxLon = -180.0
      for (k in route.indices step 2) { minLat = minOf(minLat, route[k]); maxLat = maxOf(maxLat, route[k]); minLon = minOf(minLon, route[k + 1]); maxLon = maxOf(maxLon, route[k + 1]) }
      val near = all.filter { it.lat >= minLat - 0.3 && it.lat <= maxLat + 0.3 && it.lon >= minLon - 0.3 && it.lon <= maxLon + 0.3 }
      try {
        val shown = HazardRouteFilter.filter(near, route)
        HazardRouteHighlights.forRoute(near, shown, route)
      } catch (t: Throwable) {
        val at = t.stackTrace.take(4).joinToString(" < ") { "${it.fileName}:${it.lineNumber}" }
        failures.putIfAbsent("$t at $at", name)
      }
    }
    failures.forEach { (what, where) -> println("FAILS on route '$where': $what") }
    assertEquals(emptyMap<String, String>(), failures)
  }
}
