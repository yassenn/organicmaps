package app.scarpirates.trucks

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TruckProfileTest {
  /** The router's Profile::IsStoppedBy is held to the same file. */
  @Test
  fun stoppedByTheSameLimitsAsTheRouter() {
    val cases = File("../../../data/test_data/trucks/stopped_by.txt").readLines().filter { it.isNotBlank() && !it.startsWith("#") }
    assertTrue(cases.size > 20)
    for (case in cases) {
      val (truck, limit, stopped) = case.split('|').map { it.trim() }
      val (height, weight, length, width, axle) = truck.split(' ').map { it.toIntOrNull() }
      val (kind, value) = limit.split(' ')
      val profile = TruckProfile(height, weight, length, width, axle)
      assertEquals(case, stopped == "yes", profile.isStoppedBy(TruckLimit(LimitKind.valueOf(kind), value.toInt())))
    }
  }
}
