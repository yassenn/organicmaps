package app.scarpirates.hazards

import java.text.ParseException
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone

/**
 * UTC timestamp helpers for the hazard API time format `YYYY-MM-DDTHH:MM:SSZ`
 * (no fractional seconds, no offsets — hazard-service/API.md).
 *
 * Lexicographic comparison is used for expiry: the format is zero-padded and
 * fixed-width, so string order equals time order and no Date parsing is needed
 * on the hot path. Parsing is only used when a real epoch value is required.
 */
object HazardTimes {
  private const val FORMAT = "yyyy-MM-dd'T'HH:mm:ss'Z'"

  /** True when `expiresAt <= nowUtc` in the API format. */
  @JvmStatic
  fun isExpired(expiresAt: String, nowUtc: String): Boolean = expiresAt <= nowUtc

  /** Current device time in the API format. */
  @JvmStatic
  fun nowUtc(millis: Long = System.currentTimeMillis()): String = format(millis)

  private fun format(millis: Long): String =
    SimpleDateFormat(FORMAT, Locale.US).apply {
      timeZone = TimeZone.getTimeZone("UTC")
    }.format(millis)

  /** Epoch millis, or null when the string does not match the API format. */
  @JvmStatic
  fun parseOrNull(utc: String): Long? = try {
    SimpleDateFormat(FORMAT, Locale.US).apply {
      timeZone = TimeZone.getTimeZone("UTC")
      isLenient = false
    }.parse(utc)?.time
  } catch (_: ParseException) {
    null
  }
}
