package app.scarpirates.fuel

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class EmergencyTest {
  private fun numbers(region: String?) = EmergencyNumbers.forRegion(region).flatMap { it.numbers.map { n -> n.number } }

  @Test
  fun spain() {
    for (region in listOf("Spain_Andalusia_Cadiz", "Spain_Ceuta", "Spain_Melilla", "Spain_Canary Islands", " spain_Madrid ")) {
      val sets = EmergencyNumbers.forRegion(region)
      assertEquals(region, 1, sets.size)
      assertEquals(EmergencySet.Country.SPAIN, sets[0].country)
      assertEquals(listOf("112"), numbers(region))
    }
  }

  @Test
  fun moroccoMobileAndLandline() {
    for (region in listOf("Morocco", "Morocco_Southern", "Morocco_Western Sahara")) {
      val set = EmergencyNumbers.forRegion(region).single()
      assertEquals(EmergencySet.Country.MOROCCO, set.country)
      val mobile = set.numbers.filter { it.line == EmergencyNumber.Line.MOBILE }.associate { it.service to it.number }
      assertEquals("190", mobile[EmergencyNumber.Service.POLICE])
      assertEquals("150", mobile[EmergencyNumber.Service.AMBULANCE_AND_FIRE])
      assertEquals("177", mobile[EmergencyNumber.Service.GENDARMERIE])
      val landline = set.numbers.filter { it.line == EmergencyNumber.Line.LANDLINE }.associate { it.service to it.number }
      assertEquals("19", landline[EmergencyNumber.Service.POLICE])
      assertEquals("15", landline[EmergencyNumber.Service.AMBULANCE_AND_FIRE])
      assertEquals(5, set.numbers.size)
      // Mobile numbers first: that is what the driver is holding.
      assertEquals(EmergencyNumber.Line.MOBILE, set.numbers.first().line)
    }
  }

  @Test
  fun euNeighbours() {
    assertEquals(listOf("112"), numbers("Portugal_Islands"))
    assertEquals(listOf("112"), numbers("France_Occitanie_Aude"))
    assertTrue(EmergencyNumbers.isKnown("Portugal"))
  }

  @Test
  fun unknownCountryGetsBothSetsNamed() {
    for (region in listOf(null, "", "Algeria_Coast", "Gibraltar", "Andorra", "Mauritania", "World")) {
      val sets = EmergencyNumbers.forRegion(region)
      assertEquals(listOf(EmergencySet.Country.SPAIN, EmergencySet.Country.MOROCCO), sets.map { it.country })
      assertTrue(numbers(region).containsAll(listOf("112", "190", "150", "177", "19", "15")))
      assertFalse(EmergencyNumbers.isKnown(region))
    }
  }

  @Test
  fun numbersAreDigitsOnly() {
    for (region in listOf("Spain", "Morocco", "Portugal", "France", null))
      for (number in numbers(region)) assertTrue(number, number.matches(Regex("\\d{2,3}")))
  }

  @Test
  fun currencyOfTypedInPrices() {
    assertEquals("MAD", EmergencyNumbers.currencyFor("Morocco_Southern"))
    assertEquals("EUR", EmergencyNumbers.currencyFor("Spain_Ceuta"))
    assertEquals("", EmergencyNumbers.currencyFor("Algeria_Coast"))
    assertEquals("", EmergencyNumbers.currencyFor(null))
  }
}
