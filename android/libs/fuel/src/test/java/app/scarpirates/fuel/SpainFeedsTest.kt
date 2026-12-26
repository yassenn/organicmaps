package app.scarpirates.fuel

import com.google.gson.JsonParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.InputStreamReader
import java.io.StringReader
import java.util.Calendar
import java.util.TimeZone

/** Both parsers on the real feed samples kept beside the tests, plus the rejection rules. */
class SpainFeedsTest {
  private fun resource(name: String) =
    InputStreamReader(javaClass.getResourceAsStream("/fuel/$name")!!, Charsets.UTF_8)

  private fun geoportalRows(): List<List<String?>> =
    JsonParser.parseReader(resource("geoportal_rows_sample.json")).asJsonArray.map { row ->
      row.asJsonArray.map { if (it.isJsonNull) null else it.asString }
    }

  private fun madrid(year: Int, month: Int, day: Int, hour: Int, minute: Int, second: Int = 0): Long {
    val c = Calendar.getInstance(TimeZone.getTimeZone("Europe/Madrid"))
    c.clear()
    c.set(year, month - 1, day, hour, minute, second)
    return c.timeInMillis
  }

  @Test
  fun ministrySampleIsRead() {
    val feed = SpainFeeds.parseMinistry(resource("ministry_sample.json"), "49")
    // 14 real rows, two of them with real bad positions: 0,0 (Barcelona) and swapped (Tui).
    assertEquals(12, feed.stations.size)
    assertEquals(2, feed.rejected)
    assertTrue(feed.stations.none { it.id == "es:11988" || it.id == "es:16268" })
    assertEquals(madrid(2026, 11, 7, 15, 27, 21), feed.feedTimeMs)

    val first = feed.stations.first { it.id == "es:6389" }
    assertEquals("REPSOL", first.name)
    assertEquals("ALCAÑICES", first.town)
    assertEquals("49", first.province)
    assertEquals(41.697389, first.lat, 1e-9)
    assertEquals(-6.342250, first.lon, 1e-9)
    assertEquals(1.945, first.priceFor(FuelGrade.DIESEL)!!, 1e-9)
    assertEquals(1.995, first.priceFor(FuelGrade.DIESEL_PREMIUM)!!, 1e-9)
    assertEquals(1.729, first.priceFor(FuelGrade.PETROL_95)!!, 1e-9)
    assertEquals(1.839, first.priceFor(FuelGrade.PETROL_98)!!, 1e-9)
    // An empty price column means "not sold here", not zero.
    assertNull(first.priceFor(FuelGrade.LPG))
    assertEquals("L-D: 07:00-22:59", first.hours)
    assertEquals(StationSource.MINISTRY_REST, first.source)
    assertEquals("EUR", first.currency)
    // The REST feed has no per-station report time: the feed time stands in.
    assertEquals(feed.feedTimeMs, first.priceTimeMs)
    // Each row's own province wins over the one that was asked for.
    assertEquals(setOf("49", "51", "02", "03"), feed.stations.map { it.province }.toSet())
  }

  @Test
  fun geoportalSampleIsRead() {
    val feed = SpainFeeds.parseGeoportalRows(geoportalRows())
    assertEquals(6, feed.stations.size)
    assertEquals(0, feed.rejected)
    assertEquals(madrid(2026, 12, 25, 17, 0), feed.feedTimeMs)

    val first = feed.stations[0]
    assertEquals("02", first.province)
    assertEquals("ABENGIBRE", first.town)
    assertEquals(39.211417, first.lat, 1e-9)
    assertEquals(-1.539167, first.lon, 1e-9)
    assertEquals(1.539, first.priceFor(FuelGrade.DIESEL)!!, 1e-9)
    assertEquals(1.299, first.priceFor(FuelGrade.PETROL_95)!!, 1e-9)
    assertNull(first.priceFor(FuelGrade.PETROL_98))
    // "Toma de datos": the station's own report time.
    assertEquals(madrid(2026, 12, 25, 11, 50), first.priceTimeMs)
    assertEquals(StationSource.GEOPORTAL_FILE, first.source)
    // No station id in the file: ids are still unique and stable.
    assertEquals(6, feed.stations.map { it.id }.toSet().size)
    assertEquals(feed.stations.map { it.id }, SpainFeeds.parseGeoportalRows(geoportalRows()).stations.map { it.id })
  }

  @Test
  fun geoportalColumnsAreFoundByNameNotPosition() {
    val rows = listOf(
      listOf("Fecha:", "01/02/2026 9:05"),
      listOf("Latitud", "Precio gasóleo A", "Provincia", "Longitud", "Rótulo\t"),
      listOf("40,416800", "1,500", "MADRID", "-3,703800", "TEST"),
    )
    val feed = SpainFeeds.parseGeoportalRows(rows)
    assertEquals(1, feed.stations.size)
    assertEquals("28", feed.stations[0].province)
    assertEquals("TEST", feed.stations[0].name)
    assertEquals(1.5, feed.stations[0].priceFor(FuelGrade.DIESEL)!!, 1e-9)
    assertEquals(madrid(2026, 2, 1, 9, 5), feed.feedTimeMs)
  }

  @Test
  fun geoportalWithoutHeaderFails() {
    try {
      SpainFeeds.parseGeoportalRows(listOf(listOf("Fecha:", "x"), listOf("a", "b")))
      fail("expected FeedException")
    } catch (_: FeedException) {
    }
  }

  private fun ministryRow(lat: String, lon: String, province: String = "28") = """
    {"Fecha":"7/11/2026 5:07:01","ListaEESSPrecio":[{"Latitud":"$lat","Longitud (WGS84)":"$lon",
    "Precio Gasoleo A":"1,500","IDEESS":"1","IDProvincia":"$province","Rótulo":"X","Horario":"L-D: 24H"}],
    "ResultadoConsulta":"OK"}"""

  @Test
  fun badCoordinatesAreRejected() {
    fun parse(lat: String, lon: String) = SpainFeeds.parseMinistry(StringReader(ministryRow(lat, lon)), "28")
    assertEquals(1, parse("40,416800", "-3,703800").stations.size)
    // 0,0
    assertEquals(1, parse("0,000000", "0,000000").rejected)
    assertEquals(0, parse("0,000000", "0,000000").stations.size)
    // swapped
    assertEquals(1, parse("-3,703800", "40,416800").rejected)
    // outside Spain (Paris), and inside Spain but far from the row's own province (Barcelona for Madrid)
    assertEquals(1, parse("48,856600", "2,352200").rejected)
    assertEquals(1, parse("41,385000", "2,173000").rejected)
    // empty or unreadable
    assertEquals(1, parse("", "").rejected)
    assertEquals(1, parse("abc", "-3,7").rejected)
  }

  @Test
  fun coordinateVerdicts() {
    assertEquals(SpainCoordinates.Verdict.OK, SpainCoordinates.check(40.4168, -3.7038, "28"))
    assertEquals(SpainCoordinates.Verdict.OK, SpainCoordinates.check(40.4168, -3.7038, null))
    assertEquals(SpainCoordinates.Verdict.ZERO, SpainCoordinates.check(0.0, 0.0, "28"))
    assertEquals(SpainCoordinates.Verdict.SWAPPED, SpainCoordinates.check(-3.7038, 40.4168, "28"))
    assertEquals(SpainCoordinates.Verdict.SWAPPED, SpainCoordinates.check(-3.7038, 40.4168, null))
    assertEquals(SpainCoordinates.Verdict.OUTSIDE, SpainCoordinates.check(48.8566, 2.3522, null))
    assertEquals(SpainCoordinates.Verdict.OUTSIDE, SpainCoordinates.check(Double.NaN, 2.0, null))
    // Canaries, Ceuta and Melilla are Spain; Tangier and Casablanca are not.
    assertEquals(SpainCoordinates.Verdict.OK, SpainCoordinates.check(28.1235, -15.4363, null))
    assertEquals(SpainCoordinates.Verdict.OK, SpainCoordinates.check(35.8894, -5.3213, null))
    assertEquals(SpainCoordinates.Verdict.OK, SpainCoordinates.check(35.2923, -2.9381, null))
    assertEquals(SpainCoordinates.Verdict.OUTSIDE, SpainCoordinates.check(35.7595, -5.8340, null))
    assertEquals(SpainCoordinates.Verdict.OUTSIDE, SpainCoordinates.check(33.5731, -7.5898, null))
  }

  @Test
  fun decimalCommasAndPrices() {
    assertEquals(1.945, SpainFeeds.parsePrice("1,945")!!, 1e-9)
    assertEquals(1.945, SpainFeeds.parsePrice(" 1.945 ")!!, 1e-9)
    assertNull(SpainFeeds.parsePrice(""))
    assertNull(SpainFeeds.parsePrice(null))
    assertNull(SpainFeeds.parsePrice("0,000"))
    assertNull(SpainFeeds.parsePrice("-1,2"))
    assertNull(SpainFeeds.parsePrice("abc"))
    assertNull(SpainFeeds.parsePrice("NaN"))
    assertNull(SpainFeeds.parsePrice("1999"))
    assertEquals(-6.34225, SpainFeeds.parseDecimal("-6,342250")!!, 1e-9)
  }

  @Test
  fun feedTimesAreMadridLocal() {
    // Winter: UTC+1. Summer: UTC+2. The REST hour may have no leading zero.
    assertEquals(madrid(2026, 11, 7, 5, 7, 1), SpainFeeds.parseMadridTime("07/11/2026 5:07:01"))
    val utc = Calendar.getInstance(TimeZone.getTimeZone("UTC"))
    utc.clear()
    utc.set(2026, Calendar.JULY, 1, 10, 0, 0)
    assertEquals(utc.timeInMillis, SpainFeeds.parseMadridTime("01/07/2026 12:00"))
    utc.set(2026, Calendar.DECEMBER, 25, 16, 0, 0)
    assertEquals(utc.timeInMillis, SpainFeeds.parseMadridTime("25/12/2026 17:00"))
    assertNull(SpainFeeds.parseMadridTime(""))
    assertNull(SpainFeeds.parseMadridTime("2026-12-25"))
    assertNull(SpainFeeds.parseMadridTime("32/13/2026 10:00"))
  }

  @Test
  fun serviceErrorIsNotAnEmptyProvince() {
    try {
      SpainFeeds.parseMinistry(StringReader("""{"Fecha":"x","ListaEESSPrecio":[],"ResultadoConsulta":"ERROR"}"""), "28")
      fail("expected FeedException")
    } catch (_: FeedException) {
    }
    val empty = SpainFeeds.parseMinistry(StringReader("""{"ListaEESSPrecio":null,"ResultadoConsulta":"OK"}"""), "28")
    assertTrue(empty.stations.isEmpty())
    assertNull(empty.feedTimeMs)
  }

  @Test
  fun provinceNamesAndCodes() {
    assertEquals(52, SpainProvinces.ALL.size)
    assertEquals("01", SpainProvinces.codeForName("ARABA/ÁLAVA"))
    assertEquals("01", SpainProvinces.codeForName("Álava"))
    assertEquals("46", SpainProvinces.codeForName("VALENCIA / VALÈNCIA"))
    assertEquals("46", SpainProvinces.codeForName("Valencia"))
    assertEquals("15", SpainProvinces.codeForName("CORUÑA (A)"))
    assertEquals("35", SpainProvinces.codeForName("PALMAS (LAS)"))
    assertEquals("26", SpainProvinces.codeForName("RIOJA (LA)"))
    assertEquals("07", SpainProvinces.codeForName("BALEARS (ILLES)"))
    assertNull(SpainProvinces.codeForName("LISBOA"))
    assertNull(SpainProvinces.codeForName(""))
    assertEquals("07", SpainProvinces.cleanCode("7"))
    assertNull(SpainProvinces.cleanCode("99"))
    assertNull(SpainProvinces.cleanCode("ab"))
    for (p in SpainProvinces.ALL) assertEquals(p.code, SpainProvinces.codeForName(p.name))
  }

  @Test
  fun provincesTouchedByARoute() {
    // Madrid to Algeciras, a few points: only codes leave the device, and only touched ones.
    val route = doubleArrayOf(40.4168, -3.7038, 38.99, -3.92, 37.88, -4.78, 36.72, -4.42, 36.13, -5.45)
    val codes = SpainProvinces.codesAlong(route)
    assertEquals("28", codes.first())
    assertTrue(codes.containsAll(listOf("28", "13", "14", "29", "11")))
    assertFalse(codes.contains("08"))
    assertTrue(SpainProvinces.codesAt(33.5731, -7.5898).isEmpty())
    assertNotNull(SpainProvinces.byCode("51"))
    assertTrue(SpainProvinces.isCanary("35"))
    assertFalse(SpainProvinces.isCanary("28"))
  }
}
