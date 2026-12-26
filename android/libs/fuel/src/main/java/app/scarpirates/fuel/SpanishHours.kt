package app.scarpirates.fuel

import java.util.Calendar
import java.util.TimeZone

/**
 * Opening hours as the Spanish feeds write them: `L-D: 24H`,
 * `L-V: 09:00-14:00 y 16:00-19:00; S: 9:00-13:30`, `L: 06:00-01:00` (past midnight).
 * Days are L M X J V S D.
 *
 * A day no rule mentions is UNKNOWN, not closed: a lone `L: ...` says nothing about Tuesday.
 * Text that cannot be read is UNKNOWN as a whole, so a parsing gap never hides a station.
 */
object SpanishHours {
  private const val DAYS = "LMXJVSD"
  private const val DAY_MINUTES = 24 * 60

  private class Rule(val days: BooleanArray, val ranges: List<IntArray>)

  /** [day] 0 = Monday .. 6 = Sunday, [minute] of that day in the station's local time. */
  @JvmStatic
  fun stateAt(horario: String?, day: Int, minute: Int): OpenState {
    val rules = parse(horario) ?: return OpenState.UNKNOWN
    val yesterday = (day + 6) % 7
    var covered = false
    for (rule in rules) {
      if (rule.days[day]) {
        covered = true
        if (rule.ranges.any { minute >= it[0] && minute <= it[1] }) return OpenState.OPEN
      }
      // A range that started yesterday and runs past midnight.
      if (rule.days[yesterday] && rule.ranges.any { it[1] > DAY_MINUTES && minute + DAY_MINUTES <= it[1] })
        return OpenState.OPEN
    }
    return if (covered) OpenState.CLOSED else OpenState.UNKNOWN
  }

  /** State at [nowMs] in the station's own time zone (the Canaries are an hour behind Madrid). */
  @JvmStatic
  fun stateAt(horario: String?, nowMs: Long, province: String?): OpenState {
    val zone = TimeZone.getTimeZone(if (SpainProvinces.isCanary(province)) "Atlantic/Canary" else "Europe/Madrid")
    val calendar = Calendar.getInstance(zone)
    calendar.timeInMillis = nowMs
    val day = (calendar.get(Calendar.DAY_OF_WEEK) + 5) % 7 // Calendar.MONDAY (2) -> 0
    val minute = calendar.get(Calendar.HOUR_OF_DAY) * 60 + calendar.get(Calendar.MINUTE)
    return stateAt(horario, day, minute)
  }

  private fun parse(horario: String?): List<Rule>? {
    val text = horario?.trim().orEmpty()
    if (text.isEmpty()) return null
    val rules = ArrayList<Rule>()
    for (part in text.split(';')) {
      val piece = part.trim()
      if (piece.isEmpty()) continue
      val colon = piece.indexOf(':')
      if (colon <= 0) return null
      val days = parseDays(piece.substring(0, colon).trim()) ?: return null
      val ranges = parseRanges(piece.substring(colon + 1).trim()) ?: return null
      rules.add(Rule(days, ranges))
    }
    return rules.ifEmpty { null }
  }

  private fun parseDays(spec: String): BooleanArray? {
    val days = BooleanArray(7)
    for (item in spec.split(',')) {
      val ends = item.trim().split('-').map { it.trim() }
      if (ends.isEmpty() || ends.size > 2 || ends.any { it.length != 1 }) return null
      val from = DAYS.indexOf(ends[0][0].uppercaseChar())
      val to = DAYS.indexOf(ends.last()[0].uppercaseChar())
      if (from < 0 || to < 0) return null
      var day = from
      while (true) {
        days[day] = true
        if (day == to) break
        day = (day + 1) % 7
      }
    }
    return days
  }

  /** Ranges as [start, end] minutes; an end at or before the start means past midnight. */
  private fun parseRanges(spec: String): List<IntArray>? {
    if (spec.replace(" ", "").equals("24H", ignoreCase = true)) return listOf(intArrayOf(0, DAY_MINUTES))
    val ranges = ArrayList<IntArray>()
    for (item in spec.split(Regex("\\s+y\\s+|,"))) {
      val ends = item.trim().split('-')
      if (ends.size != 2) return null
      val start = parseClock(ends[0]) ?: return null
      var end = parseClock(ends[1]) ?: return null
      if (end == start) return listOf(intArrayOf(0, DAY_MINUTES))
      if (end < start) end += DAY_MINUTES
      ranges.add(intArrayOf(start, end))
    }
    return ranges.ifEmpty { null }
  }

  private fun parseClock(text: String): Int? {
    val parts = text.trim().split(':')
    if (parts.size != 2) return null
    val hour = parts[0].toIntOrNull() ?: return null
    val minute = parts[1].toIntOrNull() ?: return null
    if (hour !in 0..24 || minute !in 0..59 || (hour == 24 && minute != 0)) return null
    return hour * 60 + minute
  }
}
