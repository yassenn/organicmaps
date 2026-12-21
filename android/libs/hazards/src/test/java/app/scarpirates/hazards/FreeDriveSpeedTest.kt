package app.scarpirates.hazards

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** F2 — free-drive speedometer and overspeed warning. */
class FreeDriveSpeedTest {
  private fun kmh(v: Double) = v / 3.6

  @Test
  fun panelShowsOnlyWhenDrivingWithoutARoute() {
    val speed = FreeDriveSpeed()
    assertFalse(speed.update(kmh(6.0), kmh(50.0), navigating = false).showPanel)
    assertTrue(speed.update(kmh(12.0), kmh(50.0), navigating = false).showPanel)
    // Slowing down a bit (traffic light) keeps it, so it does not flicker.
    assertTrue(speed.update(kmh(7.0), kmh(50.0), navigating = false).showPanel)
    assertFalse(speed.update(kmh(3.0), kmh(50.0), navigating = false).showPanel)
    // Navigation shows its own speed and limit.
    assertFalse(speed.update(kmh(60.0), kmh(50.0), navigating = true).showPanel)
  }

  @Test
  fun limitIsShownOnlyWhenKnown() {
    val speed = FreeDriveSpeed()
    assertEquals(kmh(50.0), speed.update(kmh(30.0), kmh(50.0), navigating = false).limitMps!!, 1e-9)
    assertNull(speed.update(kmh(30.0), -1.0, navigating = false).limitMps)
    // A road without a limit (German motorway): nothing to show and nothing to exceed.
    val none = speed.update(kmh(150.0), 0.0, navigating = false)
    assertNull(none.limitMps)
    assertFalse(none.overspeed)
  }

  @Test
  fun overspeedNeedsMoreThanTheTolerance() {
    val speed = FreeDriveSpeed()
    assertFalse(speed.update(kmh(54.0), kmh(50.0), navigating = false).overspeed)
    assertTrue(speed.update(kmh(56.0), kmh(50.0), navigating = false).overspeed)
  }

  @Test
  fun warnsOncePerEpisode() {
    val speed = FreeDriveSpeed()
    assertTrue(speed.update(kmh(60.0), kmh(50.0), navigating = false).warnNow)
    assertFalse(speed.update(kmh(62.0), kmh(50.0), navigating = false).warnNow)
    // Back within the tolerance but still over the limit: the same episode.
    assertFalse(speed.update(kmh(53.0), kmh(50.0), navigating = false).warnNow)
    assertFalse(speed.update(kmh(60.0), kmh(50.0), navigating = false).warnNow)
    // Down to the limit ends it; the next exceed warns again.
    assertFalse(speed.update(kmh(48.0), kmh(50.0), navigating = false).warnNow)
    assertTrue(speed.update(kmh(60.0), kmh(50.0), navigating = false).warnNow)
  }

  @Test
  fun aLowerLimitStartsANewEpisode() {
    val speed = FreeDriveSpeed()
    assertTrue(speed.update(kmh(100.0), kmh(90.0), navigating = false).warnNow)
    // Entering a town at the same speed: warn again for the new limit.
    assertTrue(speed.update(kmh(100.0), kmh(50.0), navigating = false).warnNow)
  }

  @Test
  fun noWarningWhileNavigating() {
    val speed = FreeDriveSpeed()
    val state = speed.update(kmh(80.0), kmh(50.0), navigating = true)
    assertFalse(state.overspeed)
    assertFalse(state.warnNow)
  }
}
