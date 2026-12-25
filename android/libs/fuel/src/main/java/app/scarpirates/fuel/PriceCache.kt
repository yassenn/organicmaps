package app.scarpirates.fuel

import com.google.gson.stream.JsonReader
import com.google.gson.stream.JsonToken
import com.google.gson.stream.JsonWriter
import java.io.File
import java.io.IOException

/** The stations of one province as last downloaded. */
class ProvincePrices(
  val province: String,
  val source: StationSource,
  /** When this device downloaded it. */
  val fetchedAtMs: Long,
  /** The feed's own time stamp, null when the feed did not say. */
  val feedTimeMs: Long?,
  val stations: List<FuelStation>,
) {
  /** The moment these prices describe: the feed's time when known, else the download time. */
  val pricesAsOfMs: Long get() = feedTimeMs ?: fetchedAtMs
}

/**
 * Offline price cache: one small JSON file per province in the app's private files, so prices
 * downloaded at home are still there with no signal on the road. Nothing here is shared with
 * the hazards database.
 *
 * Reads never throw: a missing or damaged file is the same as no cache.
 */
class PriceCache(private val dir: File) {
  private val lock = Any()

  fun write(prices: ProvincePrices): Boolean = synchronized(lock) {
    try {
      if (!dir.isDirectory && !dir.mkdirs()) return false
      val target = file(prices.province)
      val temp = File(dir, target.name + ".tmp")
      JsonWriter(temp.bufferedWriter(Charsets.UTF_8)).use { out ->
        out.beginObject()
        out.name("v").value(FORMAT)
        out.name("province").value(prices.province)
        out.name("source").value(prices.source.key)
        out.name("fetched").value(prices.fetchedAtMs)
        if (prices.feedTimeMs != null) out.name("feed").value(prices.feedTimeMs)
        out.name("stations").beginArray()
        for (station in prices.stations) writeStation(out, station)
        out.endArray()
        out.endObject()
      }
      // Replace in one step: a crash mid-write must not leave half a file as the cache.
      if (!temp.renameTo(target)) {
        target.delete()
        if (!temp.renameTo(target)) return false
      }
      true
    } catch (_: IOException) {
      false
    } catch (_: RuntimeException) {
      false
    }
  }

  fun read(province: String): ProvincePrices? = synchronized(lock) { readFile(province, headerOnly = false) }

  /** Download time of the province's cache, or null when there is none. Does not load stations. */
  fun fetchedAtMs(province: String): Long? = synchronized(lock) { readFile(province, headerOnly = true)?.fetchedAtMs }

  fun clear() = synchronized(lock) {
    dir.listFiles()?.forEach { if (it.name.startsWith(PREFIX)) it.delete() }
  }

  private fun file(province: String) = File(dir, "$PREFIX${province.filter { it.isLetterOrDigit() }}.json")

  private fun readFile(province: String, headerOnly: Boolean): ProvincePrices? {
    val file = file(province)
    if (!file.isFile) return null
    try {
      JsonReader(file.bufferedReader(Charsets.UTF_8)).use { reader ->
        var version = 0
        var source = StationSource.MINISTRY_REST
        var fetched: Long? = null
        var feed: Long? = null
        var stations: List<FuelStation> = emptyList()
        reader.beginObject()
        while (reader.hasNext()) {
          when (reader.nextName()) {
            "v" -> version = reader.nextInt()
            "source" -> source = StationSource.fromKey(reader.nextString())
            "fetched" -> fetched = reader.nextLong()
            "feed" -> feed = reader.nextLong()
            "stations" -> {
              // The header fields are written first, so the header is complete here.
              if (headerOnly) return if (version == FORMAT && fetched != null)
                ProvincePrices(province, source, fetched!!, feed, emptyList()) else null
              stations = readStations(reader, province, source)
            }
            else -> reader.skipValue()
          }
        }
        reader.endObject()
        val fetchedAt = fetched ?: return null
        if (version != FORMAT) return null
        return ProvincePrices(province, source, fetchedAt, feed, stations)
      }
    } catch (_: IOException) {
      return null
    } catch (_: RuntimeException) {
      // Damaged JSON (IllegalStateException, NumberFormatException): treat as no cache.
      return null
    }
  }

  private fun writeStation(out: JsonWriter, s: FuelStation) {
    out.beginObject()
    out.name("id").value(s.id)
    out.name("n").value(s.name)
    out.name("a").value(s.address)
    out.name("t").value(s.town)
    out.name("la").value(s.lat)
    out.name("lo").value(s.lon)
    out.name("h").value(s.hours)
    if (s.priceTimeMs != null) out.name("pt").value(s.priceTimeMs)
    out.name("p").beginObject()
    for ((grade, price) in s.prices) out.name(grade.key).value(price)
    out.endObject()
    out.endObject()
  }

  private fun readStations(reader: JsonReader, province: String, source: StationSource): List<FuelStation> {
    val stations = ArrayList<FuelStation>()
    reader.beginArray()
    while (reader.hasNext()) {
      var id = ""
      var name = ""
      var address = ""
      var town = ""
      var lat = Double.NaN
      var lon = Double.NaN
      var hours = ""
      var priceTime: Long? = null
      val prices = LinkedHashMap<FuelGrade, Double>()
      reader.beginObject()
      while (reader.hasNext()) {
        val key = reader.nextName()
        if (reader.peek() == JsonToken.NULL) {
          reader.nextNull()
          continue
        }
        when (key) {
          "id" -> id = reader.nextString()
          "n" -> name = reader.nextString()
          "a" -> address = reader.nextString()
          "t" -> town = reader.nextString()
          "la" -> lat = reader.nextDouble()
          "lo" -> lon = reader.nextDouble()
          "h" -> hours = reader.nextString()
          "pt" -> priceTime = reader.nextLong()
          "p" -> {
            reader.beginObject()
            while (reader.hasNext()) {
              val gradeKey = reader.nextName()
              val price = reader.nextDouble()
              // A grade this version does not know is skipped, not mapped to diesel.
              FuelGrade.entries.firstOrNull { it.key == gradeKey }?.let { prices[it] = price }
            }
            reader.endObject()
          }
          else -> reader.skipValue()
        }
      }
      reader.endObject()
      if (id.isEmpty() || !lat.isFinite() || !lon.isFinite()) continue
      stations.add(
        FuelStation(
          id = id, name = name, address = address, town = town, province = province, lat = lat, lon = lon,
          prices = prices, currency = SpainFeeds.CURRENCY, priceTimeMs = priceTime, hours = hours,
          hoursFormat = if (hours.isEmpty()) HoursFormat.NONE else HoursFormat.SPAIN_FEED, source = source,
        ),
      )
    }
    reader.endArray()
    return stations
  }

  companion object {
    private const val FORMAT = 1
    private const val PREFIX = "province_"
  }
}
