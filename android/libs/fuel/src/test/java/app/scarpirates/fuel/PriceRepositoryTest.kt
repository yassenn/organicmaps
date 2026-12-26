package app.scarpirates.fuel

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class PriceRepositoryTest {
  @get:Rule
  val folder = TemporaryFolder()

  private val hour = 60 * 60 * 1000L
  private var now = 1_800_000_000_000L

  private class FakeHttp : FuelHttp {
    val asked = ArrayList<String>()
    var rest: (String) -> ByteArray? = { null }
    var file: ByteArray? = null

    override fun get(url: String, accept: String?, maxBytes: Int): ByteArray? {
      asked.add(url)
      return if (url == PriceRepository.FILE_URL) file else rest(url.substringAfterLast('/'))
    }
  }

  private fun ministry(province: String, lat: String, lon: String, price: String = "1,500") = """
    {"Fecha":"25/12/2026 17:00:00","ListaEESSPrecio":[{"Latitud":"$lat","Longitud (WGS84)":"$lon",
    "Precio Gasoleo A":"$price","IDEESS":"$province-1","IDProvincia":"$province","Rótulo":"X","Horario":"L-D: 24H"}],
    "ResultadoConsulta":"OK"}""".toByteArray()

  private val madrid = { p: String -> if (p == "28") ministry("28", "40,416800", "-3,703800") else null }

  private fun repo(http: FuelHttp) = PriceRepository(PriceCache(folder.root), http) { now }

  @Test
  fun cacheRoundTripKeepsEverything() {
    val cache = PriceCache(File(folder.root, "sub"))
    val s = station("es:1", 40.4, -3.7, diesel = 1.459, hours = "L-V: 07:00-22:00", priceTimeMs = 123L)
      .copy(name = "REPSOL \"N-IV\"", address = "CR N-4, 12", town = "Ñu", prices = mapOf(FuelGrade.DIESEL to 1.459, FuelGrade.LPG to 0.899))
    assertTrue(cache.write(ProvincePrices("28", StationSource.GEOPORTAL_FILE, 1000L, 900L, listOf(s))))
    val back = cache.read("28")!!
    assertEquals(1000L, back.fetchedAtMs)
    assertEquals(900L, back.feedTimeMs)
    assertEquals(900L, back.pricesAsOfMs)
    assertEquals(StationSource.GEOPORTAL_FILE, back.source)
    assertEquals(s.copy(source = StationSource.GEOPORTAL_FILE), back.stations.single())
    assertEquals(1000L, cache.fetchedAtMs("28"))
    assertNull(cache.read("08"))
    assertNull(cache.fetchedAtMs("08"))
    cache.clear()
    assertNull(cache.read("28"))
  }

  @Test
  fun cacheWithoutFeedTimeUsesDownloadTime() {
    val cache = PriceCache(folder.root)
    cache.write(ProvincePrices("28", StationSource.MINISTRY_REST, 1000L, null, emptyList()))
    assertEquals(1000L, cache.read("28")!!.pricesAsOfMs)
  }

  @Test
  fun damagedCacheFileIsNoCache() {
    val cache = PriceCache(folder.root)
    cache.write(ProvincePrices("28", StationSource.MINISTRY_REST, 1000L, null, listOf(station("a", 40.0, -3.0, 1.5))))
    val file = folder.root.listFiles()!!.single()
    file.writeText(file.readText().dropLast(25))
    assertNull(cache.read("28"))
    file.writeText("not json")
    assertNull(cache.read("28"))
    assertNull(cache.fetchedAtMs("28"))
  }

  @Test
  fun onlyTheAskedProvincesAreFetched() {
    val http = FakeHttp().apply { rest = madrid }
    val report = repo(http).refresh(listOf("28"), manual = false, allowLargeFile = false)
    assertEquals(setOf("28"), report.updated)
    assertTrue(report.restAnswered)
    assertFalse(report.largeFileNeeded)
    assertEquals(listOf(PriceRepository.REST_URL + "28"), http.asked)
    val cached = repo(http).cached(listOf("28", "08"))
    assertEquals(1, cached.size)
    assertEquals(1.5, cached[0].stations.single().priceFor(FuelGrade.DIESEL)!!, 1e-9)
    assertEquals(now, cached[0].fetchedAtMs)
  }

  @Test
  fun refreshAtMostEveryFewHoursUnlessManual() {
    val http = FakeHttp().apply { rest = madrid }
    val repo = repo(http)
    repo.refresh(listOf("28"), manual = false, allowLargeFile = false)
    now += 2 * hour
    val second = repo.refresh(listOf("28"), manual = false, allowLargeFile = false)
    assertEquals(setOf("28"), second.fresh)
    assertEquals(1, http.asked.size)
    // Manual refresh goes through, but not twice within a minute.
    assertEquals(setOf("28"), repo.refresh(listOf("28"), manual = true, allowLargeFile = false).updated)
    now += 10_000
    assertEquals(setOf("28"), repo.refresh(listOf("28"), manual = true, allowLargeFile = false).fresh)
    assertEquals(2, http.asked.size)
    now += 2 * hour
    assertEquals(setOf("28"), repo.refresh(listOf("28"), manual = false, allowLargeFile = false).fresh)
    now += 2 * hour
    assertEquals(setOf("28"), repo.refresh(listOf("28"), manual = false, allowLargeFile = false).updated)
    assertEquals(3, http.asked.size)
  }

  @Test
  fun deadServiceKeepsTheOldCacheAndAsksForTheLargeFile() {
    val http = FakeHttp().apply { rest = madrid }
    val repo = repo(http)
    repo.refresh(listOf("28"), manual = false, allowLargeFile = false)
    val firstFetch = now
    now += 5 * hour
    http.rest = { null }
    val report = repo.refresh(listOf("28", "45"), manual = false, allowLargeFile = false)
    assertEquals(setOf("28", "45"), report.failed)
    assertTrue(report.largeFileNeeded)
    assertFalse(report.restAnswered)
    // One time-out, not one per province; and the large file was not touched without leave.
    assertEquals(2, http.asked.size)
    assertFalse(http.asked.contains(PriceRepository.FILE_URL))
    // Old prices survive, with their old download time, so the app can show their age.
    assertEquals(firstFetch, repo.cached(listOf("28")).single().fetchedAtMs)
    // The service rests: no new time-out for the next minutes...
    now += 60_000
    repo.refresh(listOf("28"), manual = false, allowLargeFile = false)
    assertEquals(2, http.asked.size)
    // ...unless the driver asks, or the rest is over.
    repo.refresh(listOf("28"), manual = true, allowLargeFile = false)
    assertEquals(3, http.asked.size)
    now += PriceRepository.BACKOFF_MS + 1
    repo.refresh(listOf("28"), manual = false, allowLargeFile = false)
    assertEquals(4, http.asked.size)
  }

  @Test
  fun nothingCachedAndNothingAnswers() {
    val http = FakeHttp()
    val repo = repo(http)
    val report = repo.refresh(listOf("28"), manual = false, allowLargeFile = true)
    assertEquals(setOf("28"), report.failed)
    assertTrue(report.updated.isEmpty())
    assertEquals(listOf(PriceRepository.REST_URL + "28", PriceRepository.FILE_URL), http.asked)
    // "Prices unavailable": no cache at all, the caller falls back to stations by distance.
    assertTrue(repo.cached(listOf("28")).isEmpty())
  }

  @Test
  fun emptyOrBrokenAnswersDoNotWipeTheCache() {
    val http = FakeHttp().apply { rest = madrid }
    val repo = repo(http)
    repo.refresh(listOf("28"), manual = false, allowLargeFile = false)
    now += 5 * hour
    for (bad in listOf(
      """{"Fecha":"25/12/2026 17:00:00","ListaEESSPrecio":[],"ResultadoConsulta":"OK"}""",
      """{"ResultadoConsulta":"ERROR"}""",
      "<html>503</html>",
      "",
    )) {
      http.rest = { bad.toByteArray() }
      val report = repo.refresh(listOf("28"), manual = true, allowLargeFile = false)
      assertEquals(bad, setOf("28"), report.failed)
      assertEquals(1, repo.cached(listOf("28")).single().stations.size)
      now += 2 * 60_000
    }
  }

  @Test
  fun brokenLargeFileIsAFailureNotACrash() {
    val http = FakeHttp().apply { file = "<html>error</html>".toByteArray() }
    val report = repo(http).refresh(listOf("28"), manual = false, allowLargeFile = true)
    assertEquals(setOf("28"), report.failed)
    assertNotNull(report)
  }

  @Test
  fun clockSetBackDoesNotFreezeTheCache() {
    val http = FakeHttp().apply { rest = madrid }
    val repo = repo(http)
    repo.refresh(listOf("28"), manual = false, allowLargeFile = false)
    now -= 48 * hour
    assertEquals(setOf("28"), repo.refresh(listOf("28"), manual = false, allowLargeFile = false).updated)
  }

  @Test
  fun typedInPrices() {
    val file = File(folder.root, "user/prices.json")
    val prices = UserPrices(file)
    assertTrue(prices.put(33.5731, -7.5898, FuelGrade.DIESEL, 12.45, "MAD", 5000L))
    assertFalse(prices.put(33.5731, -7.5898, FuelGrade.DIESEL, -1.0, "MAD", 5000L))
    assertFalse(prices.put(33.5731, -7.5898, FuelGrade.DIESEL, Double.NaN, "MAD", 5000L))
    // Survives a restart, keeps its date.
    val again = UserPrices(file)
    val mine = again.get(33.57311, -7.58979, FuelGrade.DIESEL)!!
    assertEquals(12.45, mine.price, 1e-9)
    assertEquals("MAD", mine.currency)
    assertEquals(5000L, mine.seenAtMs)
    assertNull(again.get(33.5731, -7.5898, FuelGrade.PETROL_95))

    val mapStation = station("osm", 33.5731, -7.5898, diesel = null, hours = "", province = "", currency = "", source = StationSource.OFFLINE_MAP)
    val feedStation = station("es:1", 33.5731, -7.5898, diesel = 1.5)
    val applied = again.applyTo(listOf(mapStation, feedStation, station("far", 34.0, -7.0)), FuelGrade.DIESEL)
    assertEquals(12.45, applied[0].priceFor(FuelGrade.DIESEL)!!, 1e-9)
    assertTrue(applied[0].userPrice)
    assertEquals(5000L, applied[0].priceTimeMs)
    assertEquals("MAD", applied[0].currency)
    // A feed price is never replaced by a typed-in one.
    assertEquals(1.5, applied[1].priceFor(FuelGrade.DIESEL)!!, 1e-9)
    assertFalse(applied[1].userPrice)
    assertNull(applied[2].priceFor(FuelGrade.DIESEL))

    again.remove(33.5731, -7.5898, FuelGrade.DIESEL)
    assertTrue(UserPrices(file).all().isEmpty())
    file.writeText("garbage")
    assertTrue(UserPrices(file).all().isEmpty())
  }
}
