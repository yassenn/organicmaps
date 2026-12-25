package app.scarpirates.fuel

import com.google.gson.stream.JsonReader
import com.google.gson.stream.JsonToken
import java.io.Reader
import java.text.Normalizer
import java.text.ParsePosition
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone

/** What a feed gave: its own time stamp, the usable stations and how many rows were thrown away. */
class FeedResult(
  /** `Fecha` of the feed (Madrid time) as epoch millis, or null when it could not be read. */
  val feedTimeMs: Long?,
  val stations: List<FuelStation>,
  /** Rows dropped for bad coordinates (0,0, swapped, outside Spain) or no usable position. */
  val rejected: Int,
)

/**
 * The two official Spanish price sources share their columns; only the container differs
 * (JSON objects from the Ministry REST service, spreadsheet rows from Geoportal Gasolineras).
 * Both are read into a map of normalised column name to text and built by [stationFrom].
 */
object SpainFeeds {
  const val CURRENCY = "EUR"

  private val MADRID: TimeZone = TimeZone.getTimeZone("Europe/Madrid")

  /** Normalised column name to grade. E10/E25/E85 blends and premium 95 are not offered as grades. */
  private val PRICE_COLUMNS = mapOf(
    "precio gasoleo a" to FuelGrade.DIESEL,
    "precio gasoleo premium" to FuelGrade.DIESEL_PREMIUM,
    "precio gasolina 95 e5" to FuelGrade.PETROL_95,
    "precio gasolina 98 e5" to FuelGrade.PETROL_98,
    "precio gases licuados del petroleo" to FuelGrade.LPG,
    "precio gas natural comprimido" to FuelGrade.CNG,
  )

  /** Lower case, accents removed, tabs and repeated spaces collapsed. */
  @JvmStatic
  fun normaliseKey(raw: String): String {
    val plain = Normalizer.normalize(raw, Normalizer.Form.NFD).replace(Regex("\\p{M}+"), "")
    return plain.lowercase(Locale.ROOT).replace(Regex("\\s+"), " ").trim()
  }

  /** "1,945" -> 1.945. Empty, unreadable, zero, negative or absurd values give null. */
  @JvmStatic
  fun parsePrice(raw: String?): Double? {
    val value = parseDecimal(raw) ?: return null
    return if (value > 0.0 && value < 20.0) value else null
  }

  /** Decimal comma (or point) number, or null. */
  @JvmStatic
  fun parseDecimal(raw: String?): Double? {
    val text = raw?.trim().orEmpty()
    if (text.isEmpty()) return null
    val value = text.replace(',', '.').toDoubleOrNull() ?: return null
    return if (value.isFinite()) value else null
  }

  /**
   * Feed dates are Madrid local time: `07/11/2026 15:27:21`, `25/12/2026 17:00`, and the REST
   * hour may come without a leading zero. Returns epoch millis or null.
   */
  @JvmStatic
  fun parseMadridTime(raw: String?): Long? {
    val text = raw?.trim().orEmpty()
    if (text.isEmpty()) return null
    for (pattern in arrayOf("dd/MM/yyyy H:mm:ss", "dd/MM/yyyy H:mm")) {
      val format = SimpleDateFormat(pattern, Locale.ROOT)
      format.timeZone = MADRID
      format.isLenient = false
      val position = ParsePosition(0)
      val date = format.parse(text, position)
      if (date != null && position.index == text.length) return date.time
    }
    return null
  }

  /**
   * Builds a station from one row, or null when the row has no acceptable position.
   * [provinceHint] is the province that was asked for (REST) when the row does not say.
   */
  @JvmStatic
  fun stationFrom(
    fields: Map<String, String>,
    source: StationSource,
    feedTimeMs: Long?,
    provinceHint: String?,
  ): FuelStation? {
    val lat = parseDecimal(fields["latitud"]) ?: return null
    val lon = parseDecimal(fields["longitud (wgs84)"] ?: fields["longitud"]) ?: return null
    val province = SpainProvinces.cleanCode(fields["idprovincia"])
      ?: SpainProvinces.codeForName(fields["provincia"])
      ?: SpainProvinces.cleanCode(provinceHint)
    if (SpainCoordinates.check(lat, lon, province) != SpainCoordinates.Verdict.OK) return null

    val prices = LinkedHashMap<FuelGrade, Double>()
    for ((column, grade) in PRICE_COLUMNS) parsePrice(fields[column])?.let { prices[grade] = it }

    val address = fields["direccion"].orEmpty().trim()
    val town = (fields["localidad"] ?: fields["municipio"]).orEmpty().trim()
    val brand = fields["rotulo"].orEmpty().trim()
    val officialId = fields["ideess"].orEmpty().trim()
    // The spreadsheet has no station id: position plus address is stable between downloads.
    val id = if (officialId.isNotEmpty()) "es:$officialId"
    else "es:" + String.format(Locale.ROOT, "%.5f,%.5f", lat, lon) + ":" + address.hashCode().toString(16)
    val hours = fields["horario"].orEmpty().trim()
    return FuelStation(
      id = id,
      name = brand.ifEmpty { address.ifEmpty { town } },
      address = address,
      town = town,
      province = province.orEmpty(),
      lat = lat,
      lon = lon,
      prices = prices,
      currency = CURRENCY,
      // "Toma de datos" is the station's own report time (spreadsheet only).
      priceTimeMs = parseMadridTime(fields["toma de datos"]) ?: feedTimeMs,
      hours = hours,
      hoursFormat = if (hours.isEmpty()) HoursFormat.NONE else HoursFormat.SPAIN_FEED,
      source = source,
    )
  }

  /**
   * Ministry REST answer: `{"Fecha": "...", "ListaEESSPrecio": [{...}], "ResultadoConsulta": "OK"}`.
   * Streamed, so a large province never sits in memory as a tree.
   *
   * @throws java.io.IOException or [IllegalStateException] on malformed JSON
   * @throws FeedException when the service says the query failed
   */
  @JvmStatic
  fun parseMinistry(json: Reader, provinceHint: String?): FeedResult {
    var feedTime: Long? = null
    var result: String? = null
    val rows = ArrayList<Map<String, String>>()
    JsonReader(json).use { reader ->
      reader.beginObject()
      while (reader.hasNext()) {
        when (reader.nextName()) {
          "Fecha" -> feedTime = parseMadridTime(nextText(reader))
          "ResultadoConsulta" -> result = nextText(reader)
          "ListaEESSPrecio" -> {
            if (reader.peek() == JsonToken.NULL) {
              reader.nextNull()
            } else {
              reader.beginArray()
              while (reader.hasNext()) rows.add(readRow(reader))
              reader.endArray()
            }
          }
          else -> reader.skipValue()
        }
      }
      reader.endObject()
    }
    if (result != null && !result.equals("OK", ignoreCase = true))
      throw FeedException("Ministry service answered: $result")
    val stations = ArrayList<FuelStation>(rows.size)
    var rejected = 0
    for (row in rows) {
      val station = stationFrom(row, StationSource.MINISTRY_REST, feedTime, provinceHint)
      if (station == null) rejected++ else stations.add(station)
    }
    return FeedResult(feedTime, stations, rejected)
  }

  /**
   * Geoportal spreadsheet rows as read by [GeoportalWorkbook]: a `Fecha:` row, notes, a header
   * row (found by its "Provincia" and "Latitud" cells, not by position) and one row per station.
   *
   * @throws FeedException when no header row is found
   */
  @JvmStatic
  fun parseGeoportalRows(rows: List<List<String?>>): FeedResult {
    var feedTime: Long? = null
    var headerIndex = -1
    for ((index, row) in rows.withIndex()) {
      val first = row.firstOrNull()?.trim().orEmpty()
      if (feedTime == null && first.startsWith("Fecha", ignoreCase = true))
        feedTime = parseMadridTime(row.getOrNull(1))
      val names = row.map { normaliseKey(it.orEmpty()) }
      if ("provincia" in names && "latitud" in names) {
        headerIndex = index
        break
      }
      if (index > 50) break
    }
    if (headerIndex < 0) throw FeedException("No header row in the Geoportal file")
    val header = rows[headerIndex].map { normaliseKey(it.orEmpty()) }
    val stations = ArrayList<FuelStation>(rows.size)
    var rejected = 0
    for (index in headerIndex + 1 until rows.size) {
      val row = rows[index]
      val fields = HashMap<String, String>(header.size * 2)
      for (column in header.indices) {
        val value = row.getOrNull(column) ?: continue
        if (header[column].isNotEmpty()) fields[header[column]] = value
      }
      if (fields.isEmpty()) continue
      val station = stationFrom(fields, StationSource.GEOPORTAL_FILE, feedTime, null)
      if (station == null) rejected++ else stations.add(station)
    }
    return FeedResult(feedTime, stations, rejected)
  }

  private fun readRow(reader: JsonReader): Map<String, String> {
    val fields = HashMap<String, String>(64)
    reader.beginObject()
    while (reader.hasNext()) {
      val key = normaliseKey(reader.nextName())
      val value = nextText(reader)
      if (value != null) fields[key] = value
    }
    reader.endObject()
    return fields
  }

  /** A string or number as text; null for JSON null; nested values are skipped. */
  private fun nextText(reader: JsonReader): String? = when (reader.peek()) {
    JsonToken.NULL -> {
      reader.nextNull()
      null
    }
    JsonToken.STRING, JsonToken.NUMBER -> reader.nextString()
    JsonToken.BOOLEAN -> reader.nextBoolean().toString()
    else -> {
      reader.skipValue()
      null
    }
  }
}

/** A feed that answered but cannot be used. */
class FeedException(message: String) : Exception(message)

/** Rejects feed positions that cannot be a Spanish station. */
object SpainCoordinates {
  enum class Verdict { OK, ZERO, SWAPPED, OUTSIDE }

  /**
   * [province] is the row's own province when known: the position must then lie in that
   * province's (generously padded) box, which also catches a wrong position elsewhere in Spain.
   */
  @JvmStatic
  fun check(lat: Double, lon: Double, province: String?): Verdict {
    if (!lat.isFinite() || !lon.isFinite()) return Verdict.OUTSIDE
    if (Math.abs(lat) < 1e-6 && Math.abs(lon) < 1e-6) return Verdict.ZERO
    val own = SpainProvinces.byCode(province)
    val inside = own?.contains(lat, lon, SpainProvinces.OWN_PAD_DEG) ?: SpainProvinces.isInSpain(lat, lon)
    if (inside) return Verdict.OK
    val swapped = own?.contains(lon, lat, SpainProvinces.OWN_PAD_DEG) ?: SpainProvinces.isInSpain(lon, lat)
    return if (swapped) Verdict.SWAPPED else Verdict.OUTSIDE
  }
}
