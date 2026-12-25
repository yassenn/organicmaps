package app.scarpirates.fuel

import android.content.Context
import java.text.DateFormat
import java.util.Date
import java.util.Locale

/** Every sentence and number the fuel screens show or speak, so phone and car say the same. */
object FuelText {
  @JvmStatic
  fun spoken(context: Context, warning: LowFuelWarning): String {
    val reading = warning.reading
    val head = context.getString(
      when {
        warning.level == FuelLevel.CRITICAL && reading.estimated -> R.string.fuel_say_critical_estimated
        warning.level == FuelLevel.CRITICAL -> R.string.fuel_say_critical
        reading.estimated -> R.string.fuel_say_low_estimated
        else -> R.string.fuel_say_low
      },
    )
    val parts = ArrayList<String>()
    parts.add(head)
    reading.percent?.let { parts.add(context.getString(R.string.fuel_say_percent, Math.round(it).toInt())) }
    reading.rangeKm?.let { parts.add(context.getString(R.string.fuel_say_range, Math.round(it).toInt())) }
    return parts.joinToString(" ")
  }

  @JvmStatic
  fun banner(context: Context, warning: LowFuelWarning): String {
    val title = title(context, warning)
    val level = level(context, warning.reading)
    return if (level.isEmpty()) title else "$title: $level"
  }

  @JvmStatic
  fun title(context: Context, warning: LowFuelWarning): String = context.getString(
    if (warning.level == FuelLevel.CRITICAL) R.string.fuel_warn_critical else R.string.fuel_warn_low,
  )

  /** "18 % · 70 km", with "Estimated" in front when it is not from the car. Empty with no numbers. */
  @JvmStatic
  fun level(context: Context, reading: FuelReading?): String {
    if (reading == null) return ""
    val parts = ArrayList<String>()
    reading.percent?.let { parts.add(percent(it)) }
    reading.rangeKm?.let { parts.add(km(context, it)) }
    if (parts.isEmpty()) return ""
    val text = parts.joinToString(" · ")
    return if (reading.estimated) context.getString(R.string.fuel_estimated_value, text) else text
  }

  @JvmStatic
  fun percent(value: Double): String = String.format(Locale.getDefault(), "%.0f %%", value)

  @JvmStatic
  fun km(context: Context, km: Double): String = context.getString(
    R.string.fuel_km,
    if (km < 10) String.format(Locale.getDefault(), "%.1f", km) else String.format(Locale.getDefault(), "%.0f", km),
  )

  @JvmStatic
  fun price(context: Context, price: Double, currency: String): String {
    val decimals = if (currency == "EUR") 3 else 2
    val number = String.format(Locale.getDefault(), "%.${decimals}f", price)
    return when (currency) {
      "EUR" -> context.getString(R.string.fuel_price_eur, number)
      "" -> context.getString(R.string.fuel_price_plain, number)
      else -> context.getString(R.string.fuel_price_other, number, currency)
    }
  }

  @JvmStatic
  fun money(amount: Double, currency: String): String {
    val number = String.format(Locale.getDefault(), "%.2f", Math.abs(amount))
    return when (currency) {
      "EUR" -> "$number €"
      "" -> number
      else -> "$number $currency"
    }
  }

  /** "just now", "5 min ago", "3 h ago", "2 days ago". */
  @JvmStatic
  fun age(context: Context, ageMs: Long): String {
    val minutes = ageMs / 60_000L
    return when {
      minutes < 1 -> context.getString(R.string.fuel_age_now)
      minutes < 60 -> context.getString(R.string.fuel_age_minutes, minutes.toInt())
      minutes < 48 * 60 -> context.getString(R.string.fuel_age_hours, (minutes / 60).toInt())
      else -> context.getString(R.string.fuel_age_days, (minutes / (60 * 24)).toInt())
    }
  }

  @JvmStatic
  fun dateTime(timeMs: Long): String =
    DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(timeMs))

  @JvmStatic
  fun grade(context: Context, grade: FuelGrade): String {
    val keys = context.resources.getStringArray(R.array.fuel_grade_values)
    val names = context.resources.getStringArray(R.array.fuel_grade_names)
    val index = keys.indexOf(grade.key)
    return if (index in names.indices) names[index] else grade.key
  }

  // ---- Stations ----------------------------------------------------------------------------

  @JvmStatic
  fun stationName(context: Context, station: FuelStation): String =
    station.name.ifEmpty { context.getString(R.string.fuel_station_unnamed) }

  /** Right-hand text of a station row: the price per litre, or "No price data". */
  @JvmStatic
  fun stationPrice(context: Context, row: RankedStation): String =
    row.price?.let { price(context, it, row.station.currency) } ?: context.getString(R.string.fuel_no_price)

  /** "12 km ahead · detour 0.8 km · saves 2.10 €". */
  @JvmStatic
  fun stationWhere(context: Context, row: RankedStation, usedRoute: Boolean): String {
    val parts = ArrayList<String>()
    if (usedRoute) {
      parts.add(context.getString(R.string.fuel_ahead, km(context, row.distanceKm)))
      if (row.detourKm >= 0.1) parts.add(context.getString(R.string.fuel_detour, km(context, row.detourKm)))
    } else {
      parts.add(context.getString(R.string.fuel_away, km(context, row.distanceKm)))
    }
    val saving = row.saving
    if (saving != null && Math.abs(saving) >= 0.01) {
      parts.add(
        context.getString(
          if (saving > 0) R.string.fuel_saves else R.string.fuel_costs_more,
          money(saving, row.station.currency),
        ),
      )
    }
    return parts.joinToString(" · ")
  }

  /** Second line of facts: open state, side of the road, reach, price age. May be empty. */
  @JvmStatic
  fun stationNotes(context: Context, row: RankedStation, nowMs: Long): String {
    val parts = ArrayList<String>()
    when (row.open) {
      OpenState.OPEN -> parts.add(context.getString(R.string.fuel_open))
      OpenState.CLOSED -> parts.add(context.getString(R.string.fuel_closed))
      OpenState.UNKNOWN -> parts.add(context.getString(R.string.fuel_hours_unknown))
    }
    if (row.otherSide) parts.add(context.getString(R.string.fuel_other_side))
    if (row.reach == Reach.NO) parts.add(context.getString(R.string.fuel_out_of_range))
    val priceTime = row.station.priceTimeMs
    if (row.price != null) {
      if (row.station.userPrice) {
        parts.add(
          if (priceTime != null) context.getString(R.string.fuel_price_yours_age, age(context, Math.max(0L, nowMs - priceTime)))
          else context.getString(R.string.fuel_price_yours),
        )
      } else if (priceTime != null) {
        parts.add(context.getString(R.string.fuel_price_age, age(context, Math.max(0L, nowMs - priceTime))))
      }
      if (row.priceOld) parts.add(context.getString(R.string.fuel_price_old))
    }
    return parts.joinToString(" · ")
  }

  /** The notes above the list: what is missing or uncertain about it. One per line. */
  @JvmStatic
  fun listNotes(context: Context, list: StationList, nowMs: Long): List<String> {
    val notes = ArrayList<String>()
    if (list.pricesUnavailable) notes.add(context.getString(R.string.fuel_prices_unavailable))
    if (list.noPriceSource) notes.add(context.getString(R.string.fuel_no_price_source))
    if (list.refreshFailed && !list.pricesUnavailable) notes.add(context.getString(R.string.fuel_refresh_failed))
    list.pricesAsOfMs?.let { asOf ->
      val ageMs = Math.max(0L, nowMs - asOf)
      notes.add(
        context.getString(
          if (ageMs > PriceRepository.OLD_PRICE_MS) R.string.fuel_prices_as_of_old else R.string.fuel_prices_as_of,
          dateTime(asOf),
          age(context, ageMs),
        ),
      )
    }
    val range = list.rangeKm
    notes.add(
      when {
        range == null -> context.getString(R.string.fuel_range_unknown)
        list.rangeEstimated -> context.getString(R.string.fuel_range_estimated, km(context, range))
        else -> context.getString(R.string.fuel_range_known, km(context, range))
      },
    )
    if (!list.rank.usedRoute) notes.add(context.getString(R.string.fuel_no_route))
    return notes
  }

  // ---- Car data ----------------------------------------------------------------------------

  @JvmStatic
  fun carLabel(context: Context, item: CarItem): String {
    val labels = context.resources.getStringArray(R.array.fuel_car_item_labels)
    return if (item.ordinal < labels.size) labels[item.ordinal] else item.name
  }

  /** The value, or why there is none. A last-known value carries its age. */
  @JvmStatic
  fun carValue(context: Context, view: CarItemView): String = when (view.state) {
    CarItemState.NOT_CONNECTED -> context.getString(R.string.fuel_car_not_connected)
    CarItemState.PERMISSION_NEEDED -> context.getString(R.string.fuel_car_permission_needed)
    CarItemState.NOT_SENT -> context.getString(R.string.fuel_car_not_sent)
    CarItemState.WAITING -> context.getString(R.string.fuel_car_waiting)
    CarItemState.LIVE -> {
      val value = view.reading?.let { carReading(context, view.item, it) }
      val ageMs = view.ageMs ?: 0L
      when {
        value == null -> context.getString(R.string.fuel_car_not_sent)
        // The car has been quiet about this value for a while: say how old it is.
        ageMs > CAR_VALUE_FRESH_MS -> context.getString(R.string.fuel_car_value_age, value, age(context, ageMs))
        else -> value
      }
    }
    CarItemState.LAST_KNOWN -> {
      val value = view.reading?.let { carReading(context, view.item, it) }
      if (value == null) context.getString(R.string.fuel_car_not_connected)
      else context.getString(R.string.fuel_car_last_known, value, age(context, view.ageMs ?: 0L))
    }
  }

  private const val CAR_VALUE_FRESH_MS = 2 * 60 * 1000L

  private fun carReading(context: Context, item: CarItem, reading: CarReading): String? {
    val number = reading.number
    val list = reading.list
    return when (item) {
      CarItem.MAKE, CarItem.MODEL -> reading.text
      CarItem.YEAR -> number?.let { String.format(Locale.ROOT, "%.0f", it) }
      CarItem.FUEL_TYPES -> list?.let { names(context, it, R.array.fuel_car_fuel_types) }
      CarItem.EV_CONNECTORS -> list?.let { codes -> codes.joinToString(", ") { connector(context, it.toInt()) } }
      CarItem.FUEL_PERCENT, CarItem.BATTERY_PERCENT -> number?.let { percent(it) }
      CarItem.ENERGY_LOW, CarItem.EV_PORT_OPEN, CarItem.EV_PORT_CONNECTED ->
        reading.flag?.let { context.getString(if (it) R.string.fuel_yes else R.string.fuel_no) }
      CarItem.RANGE, CarItem.ODOMETER -> number?.let { km(context, it / 1000.0) }
      CarItem.SPEED_RAW, CarItem.SPEED_DISPLAY ->
        number?.let { context.getString(R.string.fuel_kmh, String.format(Locale.getDefault(), "%.0f", Math.abs(it) * 3.6)) }
      CarItem.TOLL_CARD -> number?.let {
        val states = context.resources.getStringArray(R.array.fuel_car_toll_states)
        val index = it.toInt()
        if (index in states.indices) states[index] else states[0]
      }
      CarItem.COMPASS -> list?.firstOrNull()?.let { context.getString(R.string.fuel_degrees, String.format(Locale.getDefault(), "%.0f", it)) }
      CarItem.ACCELEROMETER -> list?.let { context.getString(R.string.fuel_accel, triple(it)) }
      CarItem.GYROSCOPE -> list?.let { context.getString(R.string.fuel_gyro, triple(it)) }
      CarItem.CAR_LOCATION ->
        if (list != null && list.size >= 2) String.format(Locale.ROOT, "%.5f, %.5f", list[0], list[1]) else null
    }
  }

  private fun triple(values: List<Double>): String =
    values.take(3).joinToString("  ") { String.format(Locale.getDefault(), "%.1f", it) }

  private fun names(context: Context, codes: List<Double>, arrayId: Int): String {
    val all = context.resources.getStringArray(arrayId)
    return codes.joinToString(", ") { code ->
      val index = code.toInt()
      if (index in all.indices) all[index] else all[0]
    }
  }

  /** Plug names are the same in every language. */
  private fun connector(context: Context, code: Int): String = when (code) {
    1 -> "J1772"
    2 -> "Mennekes (Type 2)"
    3 -> "CHAdeMO"
    4 -> "CCS 1"
    5 -> "CCS 2"
    6 -> "Tesla Roadster"
    7 -> "Tesla HPWC"
    8 -> "Tesla Supercharger"
    9 -> "GB/T"
    10 -> "GB/T DC"
    11 -> "Scame"
    else -> context.getString(R.string.fuel_other)
  }

  // ---- Emergency ---------------------------------------------------------------------------

  @JvmStatic
  fun country(context: Context, country: EmergencySet.Country): String = context.getString(
    when (country) {
      EmergencySet.Country.SPAIN -> R.string.fuel_country_spain
      EmergencySet.Country.MOROCCO -> R.string.fuel_country_morocco
      EmergencySet.Country.PORTUGAL -> R.string.fuel_country_portugal
      EmergencySet.Country.FRANCE -> R.string.fuel_country_france
    },
  )

  @JvmStatic
  fun service(context: Context, number: EmergencyNumber): String {
    val service = context.getString(
      when (number.service) {
        EmergencyNumber.Service.ALL_EMERGENCIES -> R.string.fuel_sos_all
        EmergencyNumber.Service.POLICE -> R.string.fuel_sos_police
        EmergencyNumber.Service.AMBULANCE_AND_FIRE -> R.string.fuel_sos_ambulance_fire
        EmergencyNumber.Service.GENDARMERIE -> R.string.fuel_sos_gendarmerie
      },
    )
    return when (number.line) {
      EmergencyNumber.Line.ANY -> service
      EmergencyNumber.Line.MOBILE -> context.getString(R.string.fuel_sos_from_mobile, service)
      EmergencyNumber.Line.LANDLINE -> context.getString(R.string.fuel_sos_from_landline, service)
    }
  }

  @JvmStatic
  fun placeKind(context: Context, kind: MapPlace.Kind): String = context.getString(
    when (kind) {
      MapPlace.Kind.FUEL -> R.string.fuel_kind_fuel
      MapPlace.Kind.HOSPITAL -> R.string.fuel_kind_hospital
      MapPlace.Kind.CLINIC -> R.string.fuel_kind_clinic
      MapPlace.Kind.PHARMACY -> R.string.fuel_kind_pharmacy
      MapPlace.Kind.POLICE -> R.string.fuel_kind_police
    },
  )
}
