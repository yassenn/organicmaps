package app.scarpirates.fuel.car

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CarDataSectionTest {
  /** Rows every car host shows in a list. */
  private val minimumListLimit = 6

  @Test
  fun groupsFitOnTheCarAndFuelScreen() {
    // Next to the groups: the stations row and, until allowed, the permission row.
    assertTrue(CarDataSection.ALL.size + 2 <= minimumListLimit)
  }

  @Test
  fun everyGroupFitsInOneList() {
    assertTrue(CarDataSection.ALL.all { it.items.size in 1..minimumListLimit })
  }

  @Test
  fun noValueIsListedTwice() {
    val items = CarDataSection.ALL.flatMap { it.items }
    assertEquals(items.size, items.toSet().size)
  }
}
