package app.scarpirates.hazards

import com.google.gson.JsonParser

/** Store migration v3 helper (see HazardStore.DbHelper.clearOsmLines). */
object StaleLines {
  /** The stored payload without its `line`, or null when it has none or cannot be read. */
  @JvmStatic
  fun withoutLine(payload: String): String? = try {
    val o = JsonParser.parseString(payload).asJsonObject
    if (o.remove("line") == null) null else o.toString()
  } catch (_: RuntimeException) {
    null
  }
}
