package app.scarpirates.hazards

import org.junit.Assert.assertEquals
import org.junit.Test

/** Zone faults in the alert engine found by the first review, each with the drive that showed it. */
class ZoneReviewFixesTest {
  private val t0 = 1_798_200_000_000L

  /** Km north of the zone's south end, on its road. */
  private fun at(km: Double) = 34.0 + km / 111.195

  private fun zone(type: HazardType) = Hazard(
    id = "zone-1", type = type, lat = at(2.5), lon = -6.0, createdAt = "2026-12-25T00:00:00Z", road = "N8",
    line = (0..10).map { listOf(at(it * 0.5), -6.0) },
  )

  private class Car(private val zone: Hazard, private var t: Long) {
    val engine = HazardAlertEngine(HazardAlertThresholds())
    val alerts = ArrayList<Pair<Double, HazardAlert>>()

    /** Drives from [fromKm] to [toKm] at [speed] m/s, one fix a second. */
    fun drive(fromKm: Double, toKm: Double, speed: Double) {
      val north = toKm > fromKm
      var km = fromKm
      while (if (north) km <= toKm else km >= toKm) {
        engine.onLocation(HazardFix(34.0 + km / 111.195, -6.0, if (north) 0.0 else 180.0, speed), t, listOf(zone))?.let { alerts.add(km to it) }
        km += (if (north) 1 else -1) * speed / 1000.0
        t += 1000L
      }
    }
  }

  @Test
  fun aQueueBeforeTheEntryDoesNotBringASecondWarning() {
    for (type in listOf(HazardType.POSSIBLE_RADAR, HazardType.MOBILE_CAMERA)) {
      // Warned at speed about 500 m out, then the traffic crawls to the entry and on into the zone.
      val car = Car(zone(type), t0)
      car.drive(-1.5, -0.45, 25.0)
      assertEquals("$type: warned on approach", 1, car.alerts.size)
      car.drive(-0.45, 0.4, 2.0)
      car.drive(0.4, 6.5, 25.0)
      assertEquals("$type: ${car.alerts.map { it.first }}", 1, car.alerts.size)
      // Well clear of the zone it is armed again: the way back warns once.
      car.drive(6.5, 8.0, 25.0)
      car.drive(8.0, -1.5, 25.0)
      assertEquals("$type: ${car.alerts.map { it.first }}", 2, car.alerts.size)
    }
  }

  @Test
  fun stoppingJustBeforeTheEntryAndStartingAgainIsStillOneWarning() {
    val car = Car(zone(HazardType.POSSIBLE_RADAR), t0)
    car.drive(-1.5, -0.3, 25.0)
    car.drive(-0.3, -0.29, 0.5) // nearly at a stand for 20 s
    car.drive(-0.29, 3.0, 20.0)
    assertEquals(car.alerts.map { it.first }.toString(), 1, car.alerts.size)
  }

  @Test
  fun joiningWithUnder300MetresLeftSaysNothingNotEvenAtTheWayOut() {
    for (type in listOf(HazardType.POSSIBLE_RADAR, HazardType.MOBILE_CAMERA)) {
      // From a side road onto the zone 200 m before its north end, northbound, and out.
      val north = Car(zone(type), t0)
      north.drive(4.8, 6.5, 14.0)
      assertEquals("$type northbound: ${north.alerts.map { it.first }}", 0, north.alerts.size)
      // The same at the south end, southbound.
      val south = Car(zone(type), t0)
      south.drive(0.2, -1.5, 14.0)
      assertEquals("$type southbound: ${south.alerts.map { it.first }}", 0, south.alerts.size)
    }
  }

  @Test
  fun joiningWithMoreLeftStillWarnsWithWhatIsLeft() {
    val car = Car(zone(HazardType.POSSIBLE_RADAR), t0)
    car.drive(3.0, 6.5, 14.0)
    assertEquals(1, car.alerts.size)
    assertEquals(2_000.0, car.alerts[0].second.zoneLengthM!!, 60.0)
    assertEquals(0.0, car.alerts[0].second.distanceM, 0.0)
  }

  // ---- A two-point zone with one end on the route (RoutePath) ----

  /** A DGT-style zone that only knows its two ends: 5 km due north from (40.0, -3.0). */
  private val chord = Hazard(
    id = "dgt-invive-1-mid", type = HazardType.MOBILE_CAMERA, lat = 40.0225, lon = -3.0, createdAt = "2026-12-25T00:00:00Z",
    line = listOf(listOf(40.0, -3.0), listOf(40.045, -3.0)),
  )

  /** [km] from the zone's south end on a bearing of [deg]. */
  private fun from(km: Double, deg: Double): List<Double> {
    val r = Math.toRadians(deg)
    return listOf(40.0 + km * Math.cos(r) / 111.195, -3.0 + km * Math.sin(r) / (111.195 * Math.cos(Math.toRadians(40.0))))
  }

  /** A route of points 100 m apart through the given corners. */
  private fun routeThrough(vararg corners: List<Double>): DoubleArray {
    val out = ArrayList<Double>()
    for (k in 0 until corners.size - 1) {
      val a = corners[k]
      val b = corners[k + 1]
      val steps = maxOf(1, Math.round(WatchedZone.meters(a[0], a[1], b[0], b[1]) / 100.0).toInt())
      for (i in 0 until steps) {
        out.add(a[0] + (b[0] - a[0]) * i / steps)
        out.add(a[1] + (b[1] - a[1]) * i / steps)
      }
    }
    out.add(corners.last()[0])
    out.add(corners.last()[1])
    return out.toDoubleArray()
  }

  /** The zone's number up to its end, [after] on the road that forks away there. */
  private fun forkRoads(route: DoubleArray, approach: Int, after: String, back: Boolean = false): RouteRoads {
    val n = route.size / 2 - 1
    return RouteRoads.parse(if (back) "${n - approach}\t$after\n$approach\tN-340\n" else "$approach\tN-340\n${n - approach}\t$after\n", n)!!
  }

  /** Two ends cannot tell a fork from a bend that is left early. Its number can: another road is not the zone. */
  private fun assertForkIsNotTheZone(label: String, zone: Hazard, fork: DoubleArray, back: Boolean = false) {
    val z = zone.copy(road = "N-340")
    val other = forkRoads(fork, 20, "CV-50", back)
    assertEquals(label, null, RoutePath(fork, other).stretchOn(z)?.lengthM)
    assertEquals(label, emptyList<Hazard>(), HazardRouteFilter.filter(listOf(z), fork, roads = other))
    // Nothing to read: spoken to be safe, never painted.
    val shown = HazardRouteFilter.filter(listOf(z), fork)
    assertEquals(label, listOf(z), shown)
    assertEquals(label, 0, HazardRouteHighlights.forRoute(listOf(z), shown, fork).kinds.size)
  }

  @Test
  fun aRoadThatForksAwayAtTheZonesEndIsNotTheZone() {
    for (deg in listOf(20.0, 30.0, 40.0, -20.0, -30.0, -40.0)) {
      // Up to the zone's south end from 2 km south of it, then away on another road.
      val fork = routeThrough(from(2.0, 180.0), from(0.0, 0.0), from(3.0, deg))
      assertForkIsNotTheZone("fork at $deg degrees", chord, fork)
      // The same road driven the other way, ending at the zone's end.
      val back = routeThrough(from(3.0, deg), from(0.0, 0.0), from(2.0, 180.0))
      assertForkIsNotTheZone("fork at $deg degrees, back", chord, back, back = true)
    }
  }

  @Test
  fun aRouteThatTakesTheZoneFromItsEndAndLeavesItMidwayIsStillOnIt() {
    // In at the south end, 3.5 km along the zone, then off to the east.
    val leaves = routeThrough(from(2.0, 180.0), from(0.0, 0.0), from(3.5, 0.0), listOf(from(3.5, 0.0)[0], -2.9))
    val s = RoutePath(leaves).stretchOn(chord)!!
    assertEquals(2_000.0, s.startM, 60.0)
    assertEquals(true, s.endM - s.startM >= 3_500.0)
    assertEquals(listOf(chord), HazardRouteFilter.filter(listOf(chord), leaves))
    // A road that bends a little on its way (8 degrees off at the end it starts from) is the zone's road.
    val bends = routeThrough(from(2.0, 180.0), from(0.0, 0.0), from(3.0, 8.0), listOf(from(3.0, 8.0)[0], -2.9))
    assertEquals(listOf(chord), HazardRouteFilter.filter(listOf(chord), bends))
  }

  @Test
  fun aRoadThatBendsOnItsWayToTheOtherEndIsStillTheZone() {
    // A 12 km stretch known by its two ends only. The road leaves the south end 20, 30 or 40 degrees
    // off the straight line and curves back to the north end (an arc of a circle).
    val long = chord.copy(id = "dgt-invive-2-mid", lat = 40.054, line = listOf(listOf(40.0, -3.0), listOf(40.0 + 12.0 / 111.195, -3.0)))
    for (deg in listOf(20.0, 30.0, 40.0, -20.0, -30.0, -40.0)) {
      val th = Math.toRadians(Math.abs(deg))
      fun arc(f: Double) = from(12.0 * Math.sin(f * th) / Math.sin(th), deg * (1 - f))
      // In at the south end and off the road three quarters of the way along; and the whole way.
      for (upTo in listOf(0.75, 1.0)) {
        val corners = ArrayList<List<Double>>()
        corners.add(from(2.0, 180.0))
        var f = 0.0
        while (f <= upTo + 1e-9) {
          corners.add(arc(f))
          f += 0.05
        }
        val bend = routeThrough(*corners.toTypedArray())
        val s = RoutePath(bend).stretchOn(long)
        assertEquals("bend of $deg degrees up to $upTo", true, s != null && s.endM - s.startM >= 8_000.0)
        assertEquals("bend of $deg degrees up to $upTo", listOf(long), HazardRouteFilter.filter(listOf(long), bend))
      }
      // A straight road that leaves the same end at that angle and never comes back is still a fork.
      val fork = routeThrough(from(2.0, 180.0), from(0.0, 0.0), from(5.0, deg))
      assertForkIsNotTheZone("fork at $deg degrees", long, fork)
    }
  }

  // ---- The route's path is built once per route, not once per fix ----

  @Test
  fun theSameRouteIsMeasuredOnce() {
    val route = routeThrough(from(2.0, 180.0), from(0.0, 0.0), from(3.0, 0.0), listOf(from(3.0, 0.0)[0], -2.9))
    val first = RoutePath.of(route)
    val before = RoutePath.builds.get()
    // The app gets a fresh copy of the route from the map engine on every fix.
    repeat(50) {
      val copy = route.copyOf()
      assertEquals(true, RoutePath.of(copy) === first)
      assertEquals(listOf(chord), HazardRouteFilter.filter(listOf(chord), copy))
      HazardRouteHighlights.forRoute(listOf(chord), listOf(chord), copy)
    }
    assertEquals(before, RoutePath.builds.get())
    // Another route is another path, and going back to the first one builds it again (one is kept).
    val other = route.copyOf().also { it[it.size - 1] += 0.01 }
    val second = RoutePath.of(other)
    assertEquals(false, second === first)
    assertEquals(before + 1, RoutePath.builds.get())
    assertEquals(first.stretchOn(chord)!!.endM, RoutePath(route).stretchOn(chord)!!.endM, 0.0)
  }

  @Test
  fun aRouteWiderThanTheIndexGridIsStillMeasuredRight() {
    // 9 degrees of longitude and 7 of latitude: beyond the grid's 5.12 degrees, the far cells are shared.
    val n = 4_000
    val route = DoubleArray(2 * (n + 1)) { i -> if (i % 2 == 0) 36.0 + 7.0 * (i / 2) / n else -8.0 + 9.0 * (i / 2) / n }
    val index = HazardRouteFilter.RouteIndex(route)
    for (k in listOf(0, 1, 500, 1999, 2000, 2300, 3000, 3999, 4000)) {
      for (off in listOf(0.0, 0.0005, 0.001)) {
        val lat = route[2 * k] + off
        val lon = route[2 * k + 1] - off
        val plain = HazardRouteFilter.nearestSegment(lat, lon, route)!!
        val indexed = index.nearestWithin(lat, lon, 300.0)
        if (plain.distanceM <= 300.0) {
          assertEquals("point $k off $off", plain.distanceM, indexed!!.distanceM, 1e-9)
          assertEquals("point $k off $off", plain.bearingDeg, indexed.bearingDeg, 1e-9)
        } else {
          assertEquals("point $k off $off", null, indexed)
        }
      }
    }
  }
}
