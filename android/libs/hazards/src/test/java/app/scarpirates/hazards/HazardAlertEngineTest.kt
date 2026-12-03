package app.scarpirates.hazards

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * Geographic scenarios on a 1-degree grid around (40.4, -3.7), Madrid:
 * 1 degree of latitude is ~111 km, so "0.001 deg = ~111 m".
 * The engine is fed a device heading, so no bearing derivation is exercised here.
 */
class HazardAlertEngineTest {
  private val engine = HazardAlertEngine(HazardAlertThresholds())

  private fun hazard(
    id: String,
    type: HazardType,
    lat: Double,
    lon: Double,
    heading: Int? = null,
    expiresAt: String? = null,
  ): Hazard = Hazard(id, type, lat, lon, heading, "2026-10-11T10:00:00Z", expiresAt)

  private fun fix(lat: Double, lon: Double, heading: Double? = 0.0, speed: Double? = null) =
    HazardFix(lat, lon, heading, speed)

  private fun feed(h: Hazard, f: HazardFix, nowMs: Long = T0) = engine.onLocation(f, nowMs, listOf(h))

  companion object {
    // 2026-10-11T12:00:00Z — after the fixture rows' 09:00Z expiry.
    const val T0 = 1_791_720_000_000L
  }

  @Test
  fun alertsWithinThresholdAhead() {
    // Police 800 m default: 0.005 deg north ≈ 555 m ahead, heading north.
    val h = hazard("p1", HazardType.POLICE, 40.405, -3.7)
    val alert = feed(h, fix(40.400, -3.7, heading = 0.0))
    assertNotNull(alert)
    assertEquals("p1", alert!!.hazard.id)
  }

  @Test
  fun noAlertBeyondThreshold() {
    // Accident 300 m default: 0.01 deg ≈ 1110 m away.
    val h = hazard("a1", HazardType.ACCIDENT, 40.410, -3.7)
    assertNull(feed(h, fix(40.400, -3.7, heading = 0.0)))
  }

  @Test
  fun noAlertBehindTheDriver() {
    val h = hazard("p2", HazardType.POLICE, 40.395, -3.7) // 550 m south
    assertNull(feed(h, fix(40.400, -3.7, heading = 0.0))) // heading north
  }

  @Test
  fun directionalHazardWrongWaySuppressed() {
    // Camera heading 180 (enforces southbound traffic); driver heading north, camera ahead.
    // Clearly the opposite direction (> 135° off) -> suppressed.
    val h = hazard("c1", HazardType.FIXED_CAMERA, 40.404, -3.7, heading = 180)
    assertNull(feed(h, fix(40.400, -3.7, heading = 0.0)))
  }

  @Test
  fun directionalHazardOnCurveStillAlerts() {
    // Camera heading 120, driver heading north: not clearly opposite -> must still warn.
    val h = hazard("c1b", HazardType.FIXED_CAMERA, 40.404, -3.7, heading = 120)
    assertNotNull(feed(h, fix(40.400, -3.7, heading = 0.0)))
  }

  @Test
  fun directionalHazardMatchingHeadingAlerts() {
    // Camera heading 0 (north-facing) and driver heading north, camera ahead
    // at ~445 m (inside the 500 m fixed-camera threshold).
    val h = hazard("c2", HazardType.FIXED_CAMERA, 40.404, -3.7, heading = 0)
    assertNotNull(feed(h, fix(40.400, -3.7, heading = 0.0)))
  }

  @Test
  fun directionlessHazardOnlyHalfPlaneCheck() {
    // Most DGT/OSM rows have no heading: only ahead/behind matters.
    val h = hazard("c3", HazardType.FIXED_CAMERA, 40.404, -3.7, heading = null)
    assertNotNull(feed(h, fix(40.400, -3.7, heading = 0.0)))
  }

  @Test
  fun noRepeatForTheSameHazard() {
    val h = hazard("p3", HazardType.POLICE, 40.405, -3.7)
    val f = fix(40.400, -3.7, heading = 0.0)
    assertNotNull(feed(h, f, T0))
    // Still inside the radius, now closer: no second alert.
    assertNull(feed(h, fix(40.401, -3.7, heading = 0.0), T0 + 5_000))
  }

  @Test
  fun rearmAfterLeavingTheRadius() {
    val h = hazard("p4", HazardType.POLICE, 40.405, -3.7)
    assertNotNull(feed(h, fix(40.400, -3.7, heading = 0.0), T0))
    // Still inside the radius: suppressed.
    assertNull(feed(h, fix(40.401, -3.7, heading = 0.0), T0 + 1_000))
    // Leave by > 200 m slack beyond the 800 m threshold (~1.1 km away,
    // re-arms, no alert outside the threshold)...
    assertNull(feed(h, fix(40.415, -3.7, heading = 0.0), T0 + 2_000))
    // ...and approaching again from outside yields a fresh alert.
    assertNotNull(feed(h, fix(40.400, -3.7, heading = 0.0), T0 + 3_000))
  }

  @Test
  fun rearmAfterTimeout() {
    val h = hazard("p5", HazardType.POLICE, 40.405, -3.7)
    assertNotNull(feed(h, fix(40.400, -3.7, heading = 0.0), T0))
    assertNull(feed(h, fix(40.401, -3.7, heading = 0.0), T0 + 10_000))
    // 11 minutes later, still inside the radius: re-armed by time.
    assertNotNull(feed(h, fix(40.402, -3.7, heading = 0.0), T0 + 660_000))
  }

  @Test
  fun nearestHazardWins() {
    val near = hazard("p6", HazardType.POLICE, 40.404, -3.7)   // ~440 m
    val far = hazard("p7", HazardType.POLICE, 40.409, -3.7)    // ~990 m
    val alert = engine.onLocation(fix(40.400, -3.7, heading = 0.0), T0, listOf(near, far))
    assertEquals("p6", alert!!.hazard.id)
  }

  @Test
  fun expiredUserReportNeverAlerts() {
    val h = hazard("r1", HazardType.POLICE, 40.405, -3.7, expiresAt = "2026-10-11T09:00:00Z")
    assertNull(feed(h, fix(40.400, -3.7, heading = 0.0)))
  }

  @Test
  fun speedBasedThresholdUsesTimeToHazard() {
    // Mobile camera: 800 m or 20 s at speed, whichever is closer.
    // At 30 m/s -> 600 m < 800 m: 700 m away is inside time-based but outside
    // would-be distance... 700 < 800, inside both; use 750 m with speed 30: 600 m
    // threshold -> outside. Without speed: inside (750 < 800).
    val h = hazard("m1", HazardType.MOBILE_CAMERA, 40.4067, -3.7) // ~745 m
    assertNull(feed(h, fix(40.400, -3.7, heading = 0.0, speed = 30.0)))
    val h2 = hazard("m2", HazardType.MOBILE_CAMERA, 40.4067, -3.7)
    assertNotNull(feed(h2, fix(40.400, -3.7, heading = 0.0, speed = null)))
  }

  @Test
  fun distanceFactorScalesThreshold() {
    val engine = HazardAlertEngine(HazardAlertThresholds(distanceFactor = 0.6))
    // Accident 300 m * 0.6 = 180 m: 0.002 deg ≈ 222 m is outside.
    val h = hazard("a2", HazardType.ACCIDENT, 40.402, -3.7)
    assertNull(engine.onLocation(fix(40.400, -3.7, heading = 0.0), T0, listOf(h)))
  }

  @Test
  fun noBearingNeverSuppresses() {
    // No heading and no previous fix: cannot tell ahead/behind, must warn.
    engine.reset()
    val h = hazard("p8", HazardType.POLICE, 40.395, -3.7) // technically behind
    assertNotNull(engine.onLocation(fix(40.400, -3.7, heading = null, speed = null), T0, listOf(h)))
  }
}
