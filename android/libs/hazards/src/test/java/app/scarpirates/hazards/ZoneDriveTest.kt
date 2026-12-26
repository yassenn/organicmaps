package app.scarpirates.hazards

import java.util.Random
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Zones driven like a car drives them: a fix every second with GPS noise, the heading of the car
 * while it moves and none while it stands, and a minute's stop where it turns.
 */
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [34])
class ZoneDriveTest {
  private fun at(northKm: Double, eastKm: Double = 0.0) =
    listOf(40.0 + northKm / 111.132, -3.0 + eastKm / (111.32 * Math.cos(Math.toRadians(40.0))))

  /** 12 km due north from (40.0, -3.0), known by its two ends only. */
  private val zone = Hazard(
    id = "dgt-invive-2-mid", type = HazardType.MOBILE_CAMERA, lat = 40.054, lon = -3.0, createdAt = "2026-12-25T00:00:00Z",
    road = "N-340", line = listOf(at(0.0), at(12.0)),
  )

  @Before
  fun freshEngine() = HazardAlertService.applyDistanceFactor(1f)

  private fun route(corners: List<List<Double>>): DoubleArray {
    val out = ArrayList<Double>()
    for ((a, b) in corners.zipWithNext()) {
      val steps = maxOf(1, Math.round(WatchedZone.meters(a[0], a[1], b[0], b[1]) / 100.0).toInt())
      for (i in 0 until steps) for (c in 0..1) out.add(a[c] + (b[c] - a[c]) * i / steps)
    }
    out.addAll(corners.last())
    return out.toDoubleArray()
  }

  private fun numbered(route: DoubleArray) = RouteRoads.parse("${route.size / 2 - 1}\tN-340\n", route.size / 2 - 1)!!

  /** The warnings of a drive along [route], as metres along it, with a minute's stop at [stopM] and [turnSpeed] around it. */
  private fun drive(route: DoubleArray, roads: RouteRoads?, z: Hazard, stopM: Double, turnSpeed: Double, seed: Long): List<Double> {
    HazardAlertService.reset()
    val random = Random(seed)
    val sigma = 5.0 + random.nextDouble()
    val segments = route.size / 2 - 1
    var i = 0
    var before = 0.0
    var m = 0.0
    var standing = 0
    var t = 1_798_200_000_000L
    val said = ArrayList<Double>()
    while (true) {
      var length = WatchedZone.meters(route[2 * i], route[2 * i + 1], route[2 * i + 2], route[2 * i + 3])
      while (m > before + length && i < segments - 1) {
        before += length
        i++
        length = WatchedZone.meters(route[2 * i], route[2 * i + 1], route[2 * i + 2], route[2 * i + 3])
      }
      if (m > before + length) return said
      val on = if (length <= 0) 0.0 else (m - before) / length
      val lat = route[2 * i] + on * (route[2 * i + 2] - route[2 * i])
      val lon = route[2 * i + 1] + on * (route[2 * i + 3] - route[2 * i + 1])
      val heading = WatchedZone.project(route[2 * i], route[2 * i + 1], route[2 * i + 2], route[2 * i + 3], lat, lon).bearingDeg
      val stands = m >= stopM && standing < 60
      val fix = HazardFix(
        lat + sigma * random.nextGaussian() / 111_132.0, lon + sigma * random.nextGaussian() / (111_320.0 * Math.cos(Math.toRadians(lat))),
        if (stands) null else (heading + 5 * random.nextGaussian() + 360.0) % 360.0, if (stands) 0.0 else if (Math.abs(m - stopM) < 1_500) turnSpeed else 25.0,
      )
      if (HazardAlertService.warningFor(listOf(z), fix, route, t, roads = roads) != null) said.add(m)
      t += 1_000L
      if (stands) standing++ else m += if (Math.abs(m - stopM) < 1_500) turnSpeed else 25.0
    }
  }

  /** 100 by hand: SCAR_DRIVE_SEEDS=100. */
  private val seeds = 0L until (System.getenv("SCAR_DRIVE_SEEDS")?.toLong() ?: 30L)

  @Test
  fun aZoneDrivenOutAndBackIsWarnedExactlyOnceEachWay() {
    val wrong = ArrayList<String>()
    var trips = 0
    for (turn in listOf(0.5, 1.0, 6.0, 11.0, 12.1)) for (apart in listOf(0.0, 0.01, 0.02, 0.03)) for (hasNumbers in listOf(true, false)) {
      val trip = route(listOf(at(-1.5), at(turn), at(turn, apart), at(-1.0, apart)))
      val roads = if (hasNumbers) numbered(trip) else null
      val turnM = (turn + 1.5) * 1000
      val rates = ArrayList<String>()
      for (seed in seeds) {
        val speed = if (seed % 2 == 0L) 30 / 3.6 else 90 / 3.6
        val said = drive(trip, roads, zone, turnM, speed, seed)
        trips++
        // The way back may be announced while the car still stands at the turn, or from the zone's end
        // on when it turns just beyond it (100 m, and the GPS error), not before.
        if (said.count { it < turnM - 120 } != 1 || said.size != 2) rates.add("$seed: ${said.map { Math.round(it) }}")
      }
      if (rates.isNotEmpty()) wrong.add("turn $turn km, $apart km apart, numbers $hasNumbers: ${rates.size} of ${seeds.count()}, ${rates.take(3)}")
    }
    println("DRIVES $trips, wrong: ${wrong.joinToString("\n")}")
    assertEquals(wrong.joinToString("\n"), 0, wrong.size)
  }

  @Test
  fun aWindingZoneDrivenOnceIsOnePassAndOneWarning() {
    // Swings of 1 and 2 km to each side of the straight line, on past both ends inside the zone's wide shape.
    val wrong = ArrayList<String>()
    for (swing in listOf(0.5, 1.0, 2.0)) for (waveKm in listOf(3.0, 4.0, 6.0)) for (phase in listOf(0.0, 0.25, 0.5)) {
      val road = (-20..140).map { k -> at(k / 10.0, swing * (Math.sin(2 * Math.PI * (k / 10.0 / waveKm + phase)) - Math.sin(2 * Math.PI * phase))) }
      val trip = route(road)
      val z = zone.copy(line = listOf(road[20], road[140]))
      val curl = route(road + listOf(at(14.6, road.last().let { 1.0 }), at(13.0, 1.6), at(12.6, 2.4)))
      for ((name, r) in listOf("on" to trip, "curls back" to curl)) for (hasNumbers in listOf(true, false)) {
        val roads = if (hasNumbers) numbered(r) else null
        val label = "$name, swing $swing, wave $waveKm, phase $phase, numbers $hasNumbers"
        val passes = RoutePath(r, roads).passesOver(z).size
        if (passes != 1) wrong.add("$label: $passes passes")
        for (seed in 0L until 2L) {
          val said = drive(r, roads, z, 1e9, 25.0, seed)
          if (said.size != 1) wrong.add("$label, seed $seed: ${said.map { Math.round(it) }}")
        }
      }
    }
    assertEquals(wrong.take(12).joinToString("\n") + "\n${wrong.size} in all", 0, wrong.size)
  }
}
