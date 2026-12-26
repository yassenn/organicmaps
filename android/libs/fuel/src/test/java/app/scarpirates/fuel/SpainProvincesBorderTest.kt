package app.scarpirates.fuel

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SpainProvincesBorderTest {
  // Fnideq, Morocco, 3 km from the Ceuta border.
  private val fnideqLat = 35.849
  private val fnideqLon = -5.357

  @Test
  fun moroccanTownBesideCeutaAsksForNoSpanishPrices() {
    assertTrue(SpainProvinces.codesFor(fnideqLat, fnideqLon, "Morocco_Northern", null).isEmpty())
  }

  @Test
  fun samePlaceWithoutAMapRegionStillAsks() {
    // Without the offline map's answer the padded box is all there is to go by.
    assertEquals(SpainProvinces.codesAt(fnideqLat, fnideqLon).toSet(), SpainProvinces.codesFor(fnideqLat, fnideqLon, null, null))
  }

  @Test
  fun madridAsksForMadrid() {
    assertTrue(SpainProvinces.codesFor(40.4168, -3.7038, "Spain_Community of Madrid", null).contains("28"))
  }

  @Test
  fun routeFromMoroccoIntoSpainAsksForTheProvinceItEnters() {
    val route = doubleArrayOf(fnideqLat, fnideqLon, 40.4168, -3.7038)
    assertTrue(SpainProvinces.codesFor(fnideqLat, fnideqLon, "Morocco_Northern", route).contains("28"))
  }
}
