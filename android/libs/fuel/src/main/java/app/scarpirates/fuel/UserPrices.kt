package app.scarpirates.fuel

import com.google.gson.stream.JsonReader
import com.google.gson.stream.JsonWriter
import java.io.File
import java.util.Locale

/** A price the driver saw at a station and typed in. Stays on the device. */
data class UserPrice(
  val stationKey: String,
  val grade: FuelGrade,
  val price: Double,
  val currency: String,
  val seenAtMs: Long,
)

/**
 * Prices typed in by the driver for stations no feed covers (Morocco and everywhere outside
 * Spain). One small JSON file in the app's private files; never uploaded.
 */
class UserPrices(private val file: File) {
  private val lock = Any()
  private var loaded: MutableMap<String, UserPrice>? = null

  fun all(): List<UserPrice> = synchronized(lock) { load().values.toList() }

  fun get(lat: Double, lon: Double, grade: FuelGrade): UserPrice? =
    synchronized(lock) { load()[entryKey(keyFor(lat, lon), grade)] }

  /** Saves the price; a price that is not a sensible positive number is refused. */
  fun put(lat: Double, lon: Double, grade: FuelGrade, price: Double, currency: String, nowMs: Long): Boolean =
    synchronized(lock) {
      if (!price.isFinite() || price <= 0.0 || price >= MAX_PRICE) return false
      val key = keyFor(lat, lon)
      load()[entryKey(key, grade)] = UserPrice(key, grade, price, currency, nowMs)
      save()
    }

  fun remove(lat: Double, lon: Double, grade: FuelGrade) = synchronized(lock) {
    if (load().remove(entryKey(keyFor(lat, lon), grade)) != null) save()
  }

  /** Stations with a typed-in price for [grade] get it; feed prices are never overridden. */
  fun applyTo(stations: List<FuelStation>, grade: FuelGrade): List<FuelStation> {
    val known = synchronized(lock) { HashMap(load()) }
    if (known.isEmpty()) return stations
    return stations.map { station ->
      val mine = known[entryKey(keyFor(station.lat, station.lon), grade)]
      if (mine == null || station.prices.containsKey(grade)) station
      else station.copy(
        prices = station.prices + (grade to mine.price),
        currency = mine.currency,
        priceTimeMs = mine.seenAtMs,
        userPrice = true,
      )
    }
  }

  private fun entryKey(stationKey: String, grade: FuelGrade) = "$stationKey|${grade.key}"

  private fun load(): MutableMap<String, UserPrice> {
    loaded?.let { return it }
    val map = LinkedHashMap<String, UserPrice>()
    try {
      if (file.isFile) {
        JsonReader(file.bufferedReader(Charsets.UTF_8)).use { reader ->
          reader.beginArray()
          while (reader.hasNext()) {
            var key = ""
            var grade: FuelGrade? = null
            var price = Double.NaN
            var currency = ""
            var seen = 0L
            reader.beginObject()
            while (reader.hasNext()) {
              when (reader.nextName()) {
                "k" -> key = reader.nextString()
                "g" -> grade = reader.nextString().let { g -> FuelGrade.entries.firstOrNull { it.key == g } }
                "p" -> price = reader.nextDouble()
                "c" -> currency = reader.nextString()
                "t" -> seen = reader.nextLong()
                else -> reader.skipValue()
              }
            }
            reader.endObject()
            val g = grade
            if (key.isNotEmpty() && g != null && price.isFinite() && price > 0.0)
              map[entryKey(key, g)] = UserPrice(key, g, price, currency, seen)
          }
          reader.endArray()
        }
      }
    } catch (_: Exception) {
      // A damaged file only loses typed-in prices; it must not break the station list.
    }
    loaded = map
    return map
  }

  private fun save(): Boolean = try {
    file.parentFile?.mkdirs()
    val temp = File(file.path + ".tmp")
    JsonWriter(temp.bufferedWriter(Charsets.UTF_8)).use { out ->
      out.beginArray()
      for (entry in load().values) {
        out.beginObject()
        out.name("k").value(entry.stationKey)
        out.name("g").value(entry.grade.key)
        out.name("p").value(entry.price)
        out.name("c").value(entry.currency)
        out.name("t").value(entry.seenAtMs)
        out.endObject()
      }
      out.endArray()
    }
    if (!temp.renameTo(file)) {
      file.delete()
      temp.renameTo(file)
    } else {
      true
    }
  } catch (_: Exception) {
    false
  }

  companion object {
    /** Entered prices are marked old after a week. */
    const val OLD_MS = 7 * 24 * 60 * 60 * 1000L
    const val MAX_PRICE = 1000.0

    /** About 11 m: the same station read twice from the map gets the same key. */
    @JvmStatic
    fun keyFor(lat: Double, lon: Double): String = String.format(Locale.ROOT, "%.4f,%.4f", lat, lon)
  }
}
