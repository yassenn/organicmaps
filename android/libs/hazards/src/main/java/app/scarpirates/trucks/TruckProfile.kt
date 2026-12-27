package app.scarpirates.trucks

import android.content.Context
import android.content.SharedPreferences
import kotlin.math.roundToInt

/** The driver's truck as entered; null = not entered, so limits of that kind cannot be checked. */
data class TruckProfile(
  /** Centimetres. */
  val height: Int? = null,
  /** Total weight in units of 10 kg. */
  val weight: Int? = null,
  val length: Int? = null,
  val width: Int? = null,
  /** Weight on one axle in units of 10 kg. */
  val axle: Int? = null,
) {
  /** Without these two the most important limits stay unchecked. */
  val isComplete: Boolean get() = height != null && weight != null

  /** Whether [limit] is one this truck may not pass. */
  fun isStoppedBy(limit: TruckLimit): Boolean = when (limit.kind) {
    LimitKind.HEIGHT -> exceeds(height, limit)
    LimitKind.WEIGHT -> exceeds(weight, limit)
    LimitKind.AXLE -> exceeds(axle, limit)
    LimitKind.LENGTH -> exceeds(length, limit)
    LimitKind.WIDTH -> exceeds(width, limit)
    // Some bans start above a weight: without the truck's weight it may be meant.
    LimitKind.BAN -> weight == null || limit.value == 0 || weight > limit.value
    LimitKind.UNSUITABLE -> true
    LimitKind.UNKNOWN_HEIGHT, LimitKind.UNSIGNED_HEIGHT -> false
  }

  private fun exceeds(own: Int?, limit: TruckLimit) = own != null && own > limit.value
}

const val TRUCK_ENABLED_KEY = "hazards_truck_enabled"
const val TRUCK_HEIGHT_KEY = "hazards_truck_height"
const val TRUCK_WEIGHT_KEY = "hazards_truck_weight"
const val TRUCK_LENGTH_KEY = "hazards_truck_length"
const val TRUCK_WIDTH_KEY = "hazards_truck_width"
const val TRUCK_AXLE_KEY = "hazards_truck_axle"

/** One measure of the truck: its preference and the values that can be true, in centimetres or 10 kg. */
enum class TruckMeasure(val key: String, private val range: IntRange) {
  HEIGHT(TRUCK_HEIGHT_KEY, 100..600),
  WEIGHT(TRUCK_WEIGHT_KEY, 50..20_000),
  LENGTH(TRUCK_LENGTH_KEY, 200..6_000),
  WIDTH(TRUCK_WIDTH_KEY, 100..600),
  AXLE(TRUCK_AXLE_KEY, 20..3_000);

  /** Metres or tonnes as typed ("3.8", "3,80") in hundredths; null when it is no such number or cannot be true. */
  fun parse(text: String?): Int? {
    val number = text?.trim()?.replace(',', '.')?.toDoubleOrNull() ?: return null
    if (number.isNaN() || number !in 0.0..1_000.0) return null
    return (number * 100).roundToInt().takeIf { it in range }
  }
}

/** The "Truck" section of the settings. Off by default: the app then behaves as if none of this existed. */
class TruckSettings(context: Context) {
  private val prefs: SharedPreferences = context.getSharedPreferences("hazards_settings", Context.MODE_PRIVATE)

  fun isEnabled(): Boolean = prefs.getBoolean(TRUCK_ENABLED_KEY, false)

  fun setEnabled(enabled: Boolean) {
    prefs.edit().putBoolean(TRUCK_ENABLED_KEY, enabled).apply()
  }

  /** In hundredths of a metre or tonne; null when not entered. */
  fun get(measure: TruckMeasure): Int? = prefs.getInt(measure.key, 0).takeIf { it > 0 }

  fun set(measure: TruckMeasure, hundredths: Int?) {
    prefs.edit().apply { if (hundredths == null) remove(measure.key) else putInt(measure.key, hundredths) }.apply()
  }

  /** Null while the section is off. */
  fun profile(): TruckProfile? = if (!isEnabled()) null else TruckProfile(
    height = get(TruckMeasure.HEIGHT),
    weight = get(TruckMeasure.WEIGHT),
    length = get(TruckMeasure.LENGTH),
    width = get(TruckMeasure.WIDTH),
    axle = get(TruckMeasure.AXLE),
  )
}
