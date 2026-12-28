package app.scarpirates.trucks

import android.content.Context
import app.scarpirates.hazards.R
import kotlin.math.roundToInt

/** Every word about truck limits, for the phone and the car. Never says that a road is safe. */
object TruckText {
  /** The lines of a planned route's summary, the most important first. [report] null: still being checked. */
  @JvmStatic
  fun summary(context: Context, report: TruckReport?, truck: TruckProfile): List<String> {
    if (report == null) return listOf(context.getString(R.string.truck_summary_checking))
    val res = context.resources
    val lines = ArrayList<String>()
    if (report.limits.isNotEmpty()) {
      val names = report.limits.map { name(context, it.limit) }.distinct()
      val shown = names.take(MAX_NAMED).joinToString(", ")
      val list = if (names.size > MAX_NAMED) context.getString(R.string.truck_summary_more, shown) else shown
      lines += res.getQuantityString(R.plurals.truck_summary_limits, report.limits.size, report.limits.size, list)
    } else if (truck.isComplete && !report.isPartlyUnknown) {
      lines += context.getString(R.string.truck_summary_none)
    }
    val bridges = report.bridgesWithoutHeight.size
    if (bridges > 0) lines += res.getQuantityString(R.plurals.truck_summary_bridges, bridges, bridges)
    if (report.isPartlyUnknown) lines += context.getString(R.string.truck_summary_partly_unknown)
    if (!truck.isComplete) lines += context.getString(R.string.truck_summary_incomplete)
    return lines
  }

  /** "3.8 m height", "no trucks over 7.5 t at certain times". */
  @JvmStatic
  fun name(context: Context, limit: TruckLimit): String {
    val value = number(limit.value)
    var text = when (limit.kind) {
      LimitKind.HEIGHT -> context.getString(R.string.truck_limit_height, value)
      LimitKind.WEIGHT -> context.getString(R.string.truck_limit_weight, value)
      LimitKind.AXLE -> context.getString(R.string.truck_limit_axle, value)
      LimitKind.LENGTH -> context.getString(R.string.truck_limit_length, value)
      LimitKind.WIDTH -> context.getString(R.string.truck_limit_width, value)
      LimitKind.BAN -> if (limit.value > 0) context.getString(R.string.truck_limit_ban_over, value) else context.getString(R.string.truck_limit_ban)
      LimitKind.UNSUITABLE -> context.getString(R.string.truck_limit_unsuitable)
      LimitKind.UNKNOWN_HEIGHT, LimitKind.UNSIGNED_HEIGHT -> context.resources.getQuantityString(R.plurals.truck_summary_bridges, 1, 1)
    }
    if (limit.atCertainTimes) text = context.getString(R.string.truck_limit_at_times, text)
    if (limit.exceptDestination) text = context.getString(R.string.truck_limit_destination, text)
    return text
  }

  /** "3.8 m height, no trucks". */
  @JvmStatic
  fun title(context: Context, warning: TruckWarning): String =
    warning.spots.map { name(context, it.limit) }.distinct().joinToString(", ").replaceFirstChar { it.uppercase() }

  /** "In 800 m" or "Here". */
  @JvmStatic
  fun place(context: Context, warning: TruckWarning): String {
    val m = rounded(warning.distanceM)
    if (m == 0) return context.getString(R.string.truck_warning_here)
    return context.getString(R.string.truck_warning_ahead, if (m < 1_000) "$m m" else "${tenths(m)} km")
  }

  /** Spoken like the other warnings of [app.scarpirates.hazards.HazardAlertService], in English. */
  internal fun speech(warning: TruckWarning): String {
    val m = rounded(warning.distanceM)
    val where = when {
      m == 0 -> "here"
      m < 1_000 -> "in $m meters"
      m == 1_000 -> "in 1 kilometer"
      else -> "in ${tenths(m)} kilometers"
    }
    return "Truck warning. " + warning.spots.map { spoken(it.limit) }.distinct().joinToString(". ") + ", $where"
  }

  private fun spoken(limit: TruckLimit): String {
    val value = number(limit.value)
    val text = when (limit.kind) {
      LimitKind.HEIGHT -> "Height limit $value meters"
      LimitKind.WEIGHT -> "Weight limit $value tonnes"
      LimitKind.AXLE -> "Axle weight limit $value tonnes"
      LimitKind.LENGTH -> "Length limit $value meters"
      LimitKind.WIDTH -> "Width limit $value meters"
      LimitKind.BAN -> if (limit.value > 0) "No trucks over $value tonnes" else "No trucks"
      LimitKind.UNSUITABLE -> "Road not suitable for trucks"
      LimitKind.UNKNOWN_HEIGHT, LimitKind.UNSIGNED_HEIGHT -> "Bridge with no recorded height"
    }
    return text + (if (limit.atCertainTimes) " at certain times" else "") + if (limit.exceptDestination) ", destination only" else ""
  }

  /** Hundredths as on the sign: 380 is "3.8", 750 "7.5", 1000 "10". */
  @JvmStatic
  fun number(hundredths: Int): String {
    val rest = hundredths % 100
    val whole = hundredths / 100
    return if (rest == 0) "$whole" else if (rest % 10 == 0) "$whole.${rest / 10}" else "$whole.${rest.toString().padStart(2, '0')}"
  }

  private fun rounded(m: Int): Int = if (m >= 1_000) (m / 100.0).roundToInt() * 100 else (m / 50.0).roundToInt() * 50

  private fun tenths(m: Int): String = if (m % 1_000 == 0) "${m / 1_000}" else "${m / 1_000}.${m % 1_000 / 100}"

  private const val MAX_NAMED = 3
}
