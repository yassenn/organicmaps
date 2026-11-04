package app.scarpirates.drive

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Pure-logic tests for the Random Drive planner glue (no native code involved). */
class RandomDriveTest {
  @Test
  fun targetDistanceUsesNominalSpeed() {
    // 60 km/h => 1 km per minute.
    assertEquals(15_000.0, RandomDrive.targetDistanceM(15), 0.001)
    assertEquals(30_000.0, RandomDrive.targetDistanceM(30), 0.001)
  }

  @Test
  fun targetDistanceClampsNegativeDuration() {
    assertEquals(0.0, RandomDrive.targetDistanceM(-5), 0.0)
  }

  @Test
  fun fromNativeParsesLengthThenLatLonPairs() {
    val plan = RoundTripPlan.fromNative(doubleArrayOf(12345.0, 51.5, -0.1, 51.6, -0.2, 51.4, -0.3))
    assertTrue(plan != null)
    assertEquals(12345.0, plan!!.approxLoopLengthM, 0.0)
    assertEquals(3, plan.waypoints.size)
    assertEquals(LatLon(51.5, -0.1), plan.waypoints[0])
    assertEquals(LatLon(51.4, -0.3), plan.waypoints[2])
    assertTrue(plan.isUsable)
  }

  @Test
  fun fromNativeRejectsShortOrRaggedArrays() {
    assertNull(RoundTripPlan.fromNative(null))
    assertNull(RoundTripPlan.fromNative(doubleArrayOf(0.0)))
    assertNull(RoundTripPlan.fromNative(doubleArrayOf(100.0, 51.5)))
    // A length plus one lat but a dangling lon is ragged and must be rejected.
    assertNull(RoundTripPlan.fromNative(doubleArrayOf(100.0, 51.5, -0.1, 51.6)))
  }

  @Test
  fun emptyWaypointsAreNotUsable() {
    // Native returns [0.0] for an invalid request; the shorter-than-3 guard turns it into null.
    val plan = RoundTripPlan.fromNative(doubleArrayOf(0.0))
    assertNull(plan)
    assertFalse(RoundTripPlan(emptyList(), 0.0).isUsable)
  }

  @Test
  fun styleOrdinalsMirrorNativeEnum() {
    assertEquals(1, DriveStyle.FUN.nativeValue)
    assertEquals(2, DriveStyle.RELAXING.nativeValue)
  }
}
