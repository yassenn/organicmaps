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
}
