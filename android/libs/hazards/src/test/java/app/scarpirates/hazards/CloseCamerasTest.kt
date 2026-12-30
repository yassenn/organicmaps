package app.scarpirates.hazards

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * One camera that the data holds twice is one warning. The engine knows hazards by id, so before this
 * rule two rows were two warnings one or two seconds apart, however close they stood: 19 pairs of DGT
 * cabins at one and the same point, junctions mapped twice in OpenStreetMap, the two seed rows
 * osm-n14130760510 and osm-n14130760511 in Málaga.
 *
 * The rule ([HazardAlertEngine]): after a camera warned, any other published camera row of the same
 * type within 50 m whose heading does not tell it apart counts as warned too. Never across types,
 * never for zones or sections, never for a user's report.
 */
class CloseCamerasTest {
  private val t0 = 1_798_200_000_000L

  private fun cam(id: String, type: HazardType, lat: Double, lon: Double, heading: Int? = null, line: List<List<Double>>? = null) =
    Hazard(id = id, type = type, lat = lat, lon = lon, heading = heading, createdAt = "2026-12-25T00:00:00Z", line = line)

  /**
   * Drives along lon at 14 m/s, one fix a second, from 700 m before [lat] to 300 m past it, northbound
   * or southbound; the ids warned about, in order.
   */
  private fun drive(rows: List<Hazard>, lat: Double, lon: Double, north: Boolean = true): List<String> {
    val engine = HazardAlertEngine(HazardAlertThresholds())
    val out = ArrayList<String>()
    var second = 0
    var m = -700.0
    while (m <= 300.0) {
      val at = lat + (if (north) m else -m) / 111_195.0
      engine.onLocation(HazardFix(at, lon, if (north) 0.0 else 180.0, 14.0), t0 + second * 1000L, rows)?.let { out.add(it.hazard.id) }
      m += 14.0
      second++
    }
    return out
  }

  private fun north(m: Double) = 40.0 + m / 111_195.0

  @Test
  fun twoCabinsAtOnePointWithOneHeadingMissingWarnOnce() {
    val a = cam("dgt-guid_cabinacinemometro_120059", HazardType.FIXED_CAMERA, 40.0, -3.7, heading = 0)
    val b = cam("dgt-guid_cabinacinemometro_120193", HazardType.FIXED_CAMERA, 40.0, -3.7)
    assertEquals(1, drive(listOf(a, b), 40.0, -3.7).size)
    assertEquals(1, drive(listOf(b, a), 40.0, -3.7).size)
    // Neither has a heading: still one.
    assertEquals(1, drive(listOf(a.copy(heading = null), b), 40.0, -3.7).size)
    // Headings 20 degrees apart: the same direction, one.
    assertEquals(1, drive(listOf(a, b.copy(heading = 20)), 40.0, -3.7).size)
  }

  @Test
  fun twoCabinsOfOppositeDirectionsStayTwoCamerasOneForEachDirection() {
    val a = cam("dgt-a", HazardType.FIXED_CAMERA, 40.0, -3.7, heading = 0)
    val b = cam("dgt-b", HazardType.FIXED_CAMERA, 40.0, -3.7, heading = 180)
    assertEquals(listOf("dgt-a"), drive(listOf(a, b), 40.0, -3.7))
    assertEquals(listOf("dgt-b"), drive(listOf(a, b), 40.0, -3.7, north = false))
  }

  /** In a bend OpenStreetMap and the DGT give one camera other directions, as on the M-404 and the M-305 near Madrid. */
  @Test
  fun aCameraWhoseSourcesDisagreeByAnAngleWarnsOnce() {
    for ((osm, dgt) in listOf(45 to 83, 50 to 100)) {
      val a = cam("osm-n1", HazardType.FIXED_CAMERA, 40.0, -3.7, heading = osm)
      val b = cam("dgt-a", HazardType.FIXED_CAMERA, north(40.0), -3.7, heading = dgt)
      assertEquals("$osm and $dgt", 1, drive(listOf(a, b), 40.0, -3.7).size)
      assertEquals("$osm and $dgt stay two rows", false, CameraTwins.areTwins(a, b))
    }
    // The camera of a crossing road is another one.
    val a = cam("osm-n1", HazardType.FIXED_CAMERA, 40.0, -3.7, heading = 0)
    assertEquals(2, drive(listOf(a, a.copy(id = "dgt-a", heading = 90)), 40.0, -3.7).size)
  }

  @Test
  fun camerasWhoseDirectionsDifferButBothFaceTheDriverStayTwoWarnings() {
    // 100 degrees between them: not the same camera. Both within what counts as the driver's way.
    val a = cam("osm-n1", HazardType.FIXED_CAMERA, 40.0, -3.7, heading = 310)
    val b = cam("osm-n2", HazardType.FIXED_CAMERA, north(30.0), -3.7, heading = 50)
    assertEquals(listOf("osm-n1", "osm-n2"), drive(listOf(a, b), 40.0, -3.7))
  }

  @Test
  fun aSpeedCameraBesideARedLightCameraBothWarn() {
    val speed = cam("osm-n1", HazardType.FIXED_CAMERA, 40.0, -3.7)
    val red = cam("osm-n2", HazardType.RED_LIGHT_CAMERA, north(40.0), -3.7)
    assertEquals(listOf("osm-n1", "osm-n2"), drive(listOf(speed, red), 40.0, -3.7))
  }

  @Test
  fun theTwoSeedRowsInMalagaWarnOnce() {
    // As in assets/hazards/spain.hazards.
    val a = cam("osm-n14130760510", HazardType.FIXED_CAMERA, 36.737461, -4.4269776)
    val b = cam("osm-n14130760511", HazardType.FIXED_CAMERA, 36.7376178, -4.427218)
    assertEquals(1, drive(listOf(a, b), 36.737461, -4.4269776).size)
    assertEquals(1, drive(listOf(a, b), 36.737461, -4.4269776, north = false).size)
  }

  @Test
  fun aRedLightJunctionMappedTwiceWarnsOnce() {
    // osm-n14130760510 (the camera) and osm-r19670352 (the traffic light 30 m on), as the pack of
    // 2026-12-25 first had them.
    val node = cam("osm-n14130760510", HazardType.RED_LIGHT_CAMERA, 36.737461, -4.4271987, heading = 0)
    val relation = cam("osm-r19670352", HazardType.RED_LIGHT_CAMERA, 36.737461 + 30.0 / 111_195.0, -4.4271987)
    assertEquals(listOf("osm-n14130760510"), drive(listOf(node, relation), 36.737461, -4.4271987))
  }

  @Test
  fun camerasMoreThan50MetresApartBothWarn() {
    val a = cam("dgt-a", HazardType.FIXED_CAMERA, 40.0, -3.7)
    val b = cam("dgt-b", HazardType.FIXED_CAMERA, north(70.0), -3.7)
    assertEquals(listOf("dgt-a", "dgt-b"), drive(listOf(a, b), 40.0, -3.7))
  }

  @Test
  fun aUsersReportOrASectionIsNeverTakenForTheSameCamera() {
    val official = cam("dgt-a", HazardType.FIXED_CAMERA, 40.0, -3.7)
    // A camera the driver reported at the same place (kept on the phone, or back from the server).
    assertEquals(2, drive(listOf(official, cam("local-abc", HazardType.FIXED_CAMERA, 40.0, -3.7)), 40.0, -3.7).size)
    assertEquals(2, drive(listOf(official, cam("r-7", HazardType.FIXED_CAMERA, 40.0, -3.7)), 40.0, -3.7).size)
    // An average-speed section that starts at the camera is its own warning.
    val section = cam("dgt-tramo-mid", HazardType.FIXED_CAMERA, 40.0, -3.7, line = listOf(listOf(40.0, -3.7), listOf(40.05, -3.7)))
    assertEquals(2, drive(listOf(official, section), 40.0, -3.7).size)
    // Other kinds of hazard at one place keep their own warning.
    val police = listOf(cam("dgt-p1", HazardType.POLICE, 40.0, -3.7), cam("dgt-p2", HazardType.POLICE, 40.0, -3.7))
    assertEquals(2, drive(police, 40.0, -3.7).size)
  }

  @Test
  fun theSecondRowWarnsAgainOnTheNextPassLikeTheFirst() {
    // Both rows come free together once the driver is far away. The next pass is offered the second
    // row only: had it stayed marked as warned, that pass would be silent.
    val a = cam("dgt-a", HazardType.FIXED_CAMERA, 40.0, -3.7)
    val b = cam("dgt-b", HazardType.FIXED_CAMERA, 40.0, -3.7)
    val engine = HazardAlertEngine(HazardAlertThresholds())
    var t = t0
    fun pass(rows: List<Hazard>): List<String> {
      val out = ArrayList<String>()
      var m = -1500.0
      while (m <= 1500.0) {
        engine.onLocation(HazardFix(north(m), -3.7, 0.0, 14.0), t, rows)?.let { out.add(it.hazard.id) }
        m += 14.0
        t += 1000L
      }
      // Back to the start by another road, out of range; well within the timed re-arm.
      engine.onLocation(HazardFix(north(-1500.0), -3.8, 0.0, 14.0), t, rows)
      t += 60_000L
      return out
    }
    assertEquals(listOf("dgt-a"), pass(listOf(a, b)))
    assertEquals(listOf("dgt-b"), pass(listOf(b)))
    assertEquals(1, pass(listOf(a, b)).size)
  }

  @Test
  fun aCameraTheDriverSaidWatchesTheOtherSideDoesNotSilenceItsNeighbour() {
    // Two rows 10 m apart, no headings. The driver answered "other side" for one of them: they are
    // two cameras then, and the one for this side still warns, whichever comes first.
    val a = cam("dgt-a", HazardType.FIXED_CAMERA, 40.0, -3.7)
    val b = cam("dgt-b", HazardType.FIXED_CAMERA, north(10.0), -3.7)
    for (rows in listOf(listOf(a, b), listOf(b, a))) {
      for (opposite in listOf("dgt-a", "dgt-b")) {
        val engine = HazardAlertEngine(HazardAlertThresholds())
        val warned = ArrayList<String>()
        var m = -700.0
        var t = t0
        while (m <= 300.0) {
          engine.onLocation(HazardFix(north(m), -3.7, 0.0, 14.0), t, rows, mapOf(opposite to UserDirection.OPPOSITE))?.let { warned.add(it.hazard.id) }
          m += 14.0
          t += 1000L
        }
        assertEquals("$opposite other side", setOf("dgt-a", "dgt-b"), warned.toSet())
      }
    }
    // The same answer for both, or "this side" for one: one camera, one warning.
    val engine = HazardAlertEngine(HazardAlertThresholds())
    var count = 0
    var m = -700.0
    var t = t0
    while (m <= 300.0) {
      engine.onLocation(HazardFix(north(m), -3.7, 0.0, 14.0), t, listOf(a, b), mapOf("dgt-a" to UserDirection.OURS))?.let { count++ }
      m += 14.0
      t += 1000L
    }
    assertEquals(1, count)
  }
}
