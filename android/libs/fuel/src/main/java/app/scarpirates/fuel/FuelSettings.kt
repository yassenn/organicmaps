package app.scarpirates.fuel

import android.content.Context
import android.content.SharedPreferences

/**
 * Fuel settings and the small state kept with them (manual tank level, last warning level).
 * Own preference file, shared with the settings screen (prefs_fuel.xml). Stays on the device.
 */
class FuelSettings(context: Context) {
  val prefs: SharedPreferences = context.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE)

  val grade: FuelGrade get() = FuelGrade.fromKey(prefs.getString(KEY_GRADE, FuelGrade.DIESEL.key))

  val isWarnEnabled: Boolean get() = prefs.getBoolean(KEY_WARN, true)
  val isVoiceEnabled: Boolean get() = prefs.getBoolean(KEY_VOICE, true)
  val isAutoRefresh: Boolean get() = prefs.getBoolean(KEY_AUTO_REFRESH, true)

  val limits: LowFuelLimits
    get() = LowFuelLimits(
      warnPercent = prefs.getInt(KEY_WARN_PERCENT, LowFuelLimits.DEFAULT_PERCENT.toInt()).toDouble(),
      warnRangeKm = prefs.getInt(KEY_WARN_RANGE, LowFuelLimits.DEFAULT_RANGE_KM.toInt()).toDouble(),
    )

  val reserveKm: Double get() = prefs.getInt(KEY_RESERVE, DEFAULT_RESERVE_KM).toDouble()

  val isManualEnabled: Boolean get() = prefs.getBoolean(KEY_MANUAL, false)

  /** Null until the driver has typed a sensible tank size. */
  val tankLitres: Double? get() = number(KEY_TANK)?.takeIf { it in 5.0..500.0 }

  /** Litres per 100 km; null until typed in. */
  val consumption: Double? get() = number(KEY_CONSUMPTION)?.takeIf { it in 1.0..60.0 }

  fun manualTank(): ManualTank? {
    val tank = tankLitres ?: return null
    val use = consumption ?: return null
    if (!prefs.contains(KEY_LEVEL_LITRES)) return null
    return ManualTank(tank, use, prefs.getFloat(KEY_LEVEL_LITRES, 0f).toDouble(), prefs.getFloat(KEY_LEVEL_KM, 0f).toDouble())
  }

  /** The driver set the level; the distance count starts again from here. */
  fun setManualLevelLitres(litres: Double) {
    prefs.edit().putFloat(KEY_LEVEL_LITRES, litres.toFloat()).putFloat(KEY_LEVEL_KM, 0f).apply()
  }

  fun setManualKm(km: Double) {
    prefs.edit().putFloat(KEY_LEVEL_KM, km.toFloat()).apply()
  }

  var warnedLevel: FuelLevel
    get() = try {
      FuelLevel.valueOf(prefs.getString(KEY_WARNED, FuelLevel.OK.name) ?: FuelLevel.OK.name)
    } catch (_: IllegalArgumentException) {
      FuelLevel.OK
    }
    set(value) = prefs.edit().putString(KEY_WARNED, value.name).apply()

  /** The same for the manual estimate, kept apart so the two sources never re-arm each other. */
  var warnedLevelManual: FuelLevel
    get() = try {
      FuelLevel.valueOf(prefs.getString(KEY_WARNED_MANUAL, FuelLevel.OK.name) ?: FuelLevel.OK.name)
    } catch (_: IllegalArgumentException) {
      FuelLevel.OK
    }
    set(value) = prefs.edit().putString(KEY_WARNED_MANUAL, value.name).apply()

  /** The car-data permission question is put once by itself; later only from the "Allow" button. */
  var permissionAsked: Boolean
    get() = prefs.getBoolean(KEY_ASKED, false)
    set(value) = prefs.edit().putBoolean(KEY_ASKED, value).apply()

  var carMemoryJson: String?
    get() = prefs.getString(KEY_CAR_MEMORY, null)
    set(value) = prefs.edit().putString(KEY_CAR_MEMORY, value).apply()

  private fun number(key: String): Double? = try {
    prefs.getString(key, null)?.trim()?.replace(',', '.')?.toDoubleOrNull()?.takeIf { it.isFinite() }
  } catch (_: ClassCastException) {
    null
  }

  companion object {
    const val FILE = "scar_fuel"
    const val KEY_GRADE = "fuel_grade"
    const val KEY_WARN = "fuel_warn_enabled"
    const val KEY_VOICE = "fuel_warn_voice"
    const val KEY_WARN_PERCENT = "fuel_warn_percent"
    const val KEY_WARN_RANGE = "fuel_warn_range_km"
    const val KEY_RESERVE = "fuel_reserve_km"
    const val KEY_AUTO_REFRESH = "fuel_auto_refresh"
    const val KEY_MANUAL = "fuel_manual_enabled"
    const val KEY_TANK = "fuel_tank_litres"
    const val KEY_CONSUMPTION = "fuel_consumption"
    const val DEFAULT_RESERVE_KM = 20

    private const val KEY_LEVEL_LITRES = "state_level_litres"
    private const val KEY_LEVEL_KM = "state_level_km"
    private const val KEY_WARNED = "state_warned_level"
    private const val KEY_WARNED_MANUAL = "state_warned_level_manual"
    private const val KEY_ASKED = "state_permission_asked"
    private const val KEY_CAR_MEMORY = "state_car_memory"
  }
}
