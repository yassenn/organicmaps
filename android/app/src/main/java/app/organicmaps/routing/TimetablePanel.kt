package app.organicmaps.routing

import android.app.DatePickerDialog
import android.app.TimePickerDialog
import android.content.Context
import android.text.format.DateFormat
import android.text.method.LinkMovementMethod
import android.text.util.Linkify
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import androidx.annotation.VisibleForTesting
import androidx.core.content.ContextCompat
import androidx.core.view.isVisible
import app.organicmaps.R
import app.organicmaps.routing.R as RoutingR
import app.organicmaps.sdk.Framework
import app.organicmaps.sdk.routing.RoutingController
import app.organicmaps.sdk.routing.TransitStepType
import app.organicmaps.sdk.util.StringUtils
import app.organicmaps.sdk.util.concurrency.ThreadPool
import app.organicmaps.sdk.util.concurrency.UiThread
import app.organicmaps.util.ThemeUtils
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.SimpleTimeZone
import java.util.TimeZone
import kotlin.math.roundToInt

/** Trips by the clock in the route sheet: when to travel, the list, the steps of the chosen trip and the credits. */
class TimetablePanel @JvmOverloads constructor(
    private val panel: View,
    private val formatDistance: (Int) -> String = {
      StringUtils.nativeFormatDistance(it.toDouble()).toString(panel.context)
    },
) {
  private val context: Context = panel.context
  private val timeView: TextView = panel.findViewById(R.id.timetable_time)
  private val noticeView: TextView = panel.findViewById(R.id.timetable_notice)
  private val tripsView: ViewGroup = panel.findViewById(R.id.timetable_trips)
  private val validView: TextView = panel.findViewById(R.id.timetable_valid)
  private val sourcesView: TextView = panel.findViewById(R.id.timetable_sources)

  init {
    sourcesView.setOnClickListener { showSources() }
  }

  fun hide() {
    panel.isVisible = false
  }

  /**
   * Where the collapsed sheet ends inside the parent of the panel, null when the panel is hidden: below the times of
   * the first trip, so that a long list does not cover the map.
   */
  fun getPeekBottom(): Int? {
    if (!panel.isVisible) return null
    val first = tripsView.getChildAt(0) ?: return panel.bottom
    return panel.top + tripsView.top + first.top + first.findViewById<View>(R.id.timetable_trip_lines).bottom
  }

  fun show(info: TimetableInfo) {
    panel.isVisible = true
    // With stops on the way there is only the route of the map, for no certain time.
    timeView.isVisible = info.status != TimetableInfo.Status.STOPS_ON_THE_WAY
    timeView.text = timeText(info.time)
    timeView.setOnClickListener { askForTime(info.time) }

    val notice = noticeText(info)
    noticeView.isVisible = notice != null
    noticeView.text = notice

    tripsView.removeAllViews()
    val inflater = LayoutInflater.from(context)
    if (info.status == TimetableInfo.Status.TRIPS) {
      for (trip in info.trips) tripsView.addView(tripView(inflater, trip))
    }

    val active = info.trips.firstOrNull { it.isActive && it.isFromTimetable }
    validView.isVisible = active != null && active.validUntilDay > 0
    if (active != null && active.validUntilDay > 0) {
      val date = Date(active.validUntilDay * SECONDS_IN_DAY * 1000)
      val format = DateFormat.getLongDateFormat(context).apply { timeZone = TimeZone.getTimeZone("UTC") }
      validView.text = listOfNotNull(
          context.getString(RoutingR.string.timetable_valid_until, format.format(date)),
          if (active.isUnofficial) context.getString(RoutingR.string.timetable_unofficial) else null,
      ).joinToString(SEPARATOR)
    }
    sourcesView.isVisible =
        info.status == TimetableInfo.Status.TRIPS || info.status == TimetableInfo.Status.OUT_OF_DATE
  }

  private fun tripView(inflater: LayoutInflater, trip: TimetableInfo.Trip): View {
    val view = inflater.inflate(R.layout.timetable_trip_item, tripsView, false)
    val title: TextView = view.findViewById(R.id.timetable_trip_title)
    val lines: TextView = view.findViewById(R.id.timetable_trip_lines)
    title.text = titleText(trip)
    lines.text = linesText(trip)
    if (trip.isActive) {
      view.setBackgroundResource(R.drawable.route_alternative_chip_bg_active)
      val color = ContextCompat.getColor(context, R.color.on_accent)
      title.setTextColor(color)
      lines.setTextColor(color)
      val legs: ViewGroup = view.findViewById(R.id.timetable_trip_legs)
      legs.isVisible = trip.isFromTimetable
      trip.legs.forEachIndexed { i, leg ->
        val text = legText(trip, i)
        if (text.isNotEmpty()) legs.addView(legView(inflater, legs, leg, text, color))
      }
    } else {
      val color = ThemeUtils.getColor(context, android.R.attr.textColorPrimary)
      title.setTextColor(color)
      lines.setTextColor(color)
      view.setOnClickListener { RoutingController.get().swapActiveAlternative(trip.index) }
    }
    view.isSelected = trip.isActive
    return view
  }

  private fun legView(inflater: LayoutInflater, parent: ViewGroup, leg: TimetableInfo.Leg, text: String, color: Int) =
      inflater.inflate(R.layout.timetable_leg_item, parent, false).also {
        val icon: ImageView = it.findViewById(R.id.timetable_leg_icon)
        icon.setImageResource(TransitStepType.fromCore(leg.type).drawable)
        icon.setColorFilter(color)
        val textView: TextView = it.findViewById(R.id.timetable_leg_text)
        textView.text = text
        textView.setTextColor(color)
      }

  @VisibleForTesting
  internal fun noticeText(info: TimetableInfo): String? = when (info.status) {
    TimetableInfo.Status.NOT_USED -> null
    TimetableInfo.Status.TRIPS -> {
      val active = info.trips.firstOrNull { it.isActive }
      if (active != null && !active.isFromTimetable) context.getString(RoutingR.string.timetable_estimates) else null
    }
    TimetableInfo.Status.OUT_OF_DATE ->
        // Without any route there are no times that could be estimates.
        listOfNotNull(RoutingR.string.timetable_out_of_date,
                RoutingR.string.timetable_estimates.takeIf { info.trips.isNotEmpty() })
            .joinToString("\n") { context.getString(it) }
    TimetableInfo.Status.NO_TIMETABLE,
    TimetableInfo.Status.NO_TRIPS,
    TimetableInfo.Status.STOPS_ON_THE_WAY ->
        if (info.trips.isEmpty()) null else context.getString(RoutingR.string.timetable_estimates)
  }

  @VisibleForTesting
  internal fun titleText(trip: TimetableInfo.Trip): String {
    if (!trip.isFromTimetable) return "≈ " + duration(trip.end - trip.start)
    val first = trip.legs.first().stops.first()
    val last = trip.legs.last().stops.last()
    val about = if (trip.isAboutTimes) "≈ " else ""
    val start = clock(first, dayOf(Date(), first))
    return when {
      trip.isEndKnown ->
          "$about$start – ${clock(last, dayOf(first))}$SEPARATOR${duration(trip.end - trip.start)}"
      trip.isStartKnown -> "$about$start – ?"
      else -> context.getString(RoutingR.string.timetable_times_unknown)
    }
  }

  @VisibleForTesting
  internal fun linesText(trip: TimetableInfo.Trip): String {
    if (!trip.isFromTimetable) return context.getString(RoutingR.string.timetable_estimates)
    val lines = trip.legs.filter { !it.isWalk }.joinToString(" → ") { it.line.ifEmpty { it.operator } }
    return lines + SEPARATOR + context.getString(RoutingR.string.timetable_changes, trip.changes)
  }

  /** From the first ride without a clock on no hour is shown, the ones in the data are only for the search. */
  @VisibleForTesting
  internal fun legText(trip: TimetableInfo.Trip, index: Int): String {
    val leg = trip.legs[index]
    if (leg.isWalk) {
      if (leg.end - leg.start < 60 && leg.meters < 30) return ""
      val about = if (leg.isEstimate) "≈ " else ""
      return about + duration(leg.end - leg.start) + SEPARATOR + formatDistance(leg.meters)
    }
    val isKnown = index < trip.firstUnknown
    val about = if (leg.everyMinutes > 0) "≈ " else ""
    val startDay = dayOf(trip.legs.first().stops.first())
    fun stop(stop: TimetableInfo.Stop) =
        if (isKnown) "$about${clock(stop, startDay)} ${stop.name}" else stop.name
    val line = leg.line + if (leg.headsign.isEmpty()) "" else " → ${leg.headsign}"
    val details = listOf(
        line,
        leg.operator,
        if (leg.stops.size > 2) context.getString(RoutingR.string.timetable_stops, leg.stops.size - 1) else "",
        if (leg.everyMinutes > 0) context.getString(RoutingR.string.timetable_every, leg.everyMinutes) else "",
    ).filter { it.isNotBlank() }.joinToString(SEPARATOR)
    return listOf(
        stop(leg.stops.first()),
        details,
        if (leg.isTimeUnknown) context.getString(RoutingR.string.timetable_times_unknown) else "",
        stop(leg.stops.last()),
    ).filter { it.isNotEmpty() }.joinToString("\n")
  }

  private fun duration(seconds: Long): String {
    val minutes = (seconds / 60.0).roundToInt()
    val rest = "${minutes % 60}\u00A0${context.getString(R.string.minute)}"
    return if (minutes < 60) rest else "${minutes / 60}\u00A0${context.getString(R.string.hour)} $rest"
  }

  /** The hour on the clock at the stop, with the day when it is another one than [knownDay]. */
  private fun clock(stop: TimetableInfo.Stop, knownDay: String): String {
    val zone = zoneOf(stop)
    val date = Date(stop.utcSeconds * 1000)
    val time = DateFormat.getTimeFormat(context).apply { timeZone = zone }.format(date)
    return if (dayOf(stop) == knownDay) time else "${dayText(date, zone)}, $time"
  }

  private fun zoneOf(stop: TimetableInfo.Stop) = SimpleTimeZone(stop.clockOffset * 1000, "stop")

  private fun dayOf(stop: TimetableInfo.Stop) = dayOf(Date(stop.utcSeconds * 1000), stop)

  private fun dayOf(date: Date, stop: TimetableInfo.Stop): String =
      SimpleDateFormat("yyyyMMdd", Locale.ROOT).apply { timeZone = zoneOf(stop) }.format(date)

  private fun dayText(date: Date, zone: TimeZone): String {
    val locale = Locale.getDefault()
    return SimpleDateFormat(DateFormat.getBestDateTimePattern(locale, "EEEdMMM"), locale)
        .apply { timeZone = zone }
        .format(date)
  }

  @VisibleForTesting
  internal fun timeText(time: TimetableInfo.Time): String {
    if (time.isNow) return context.getString(RoutingR.string.timetable_leave_now)
    val date = Date(time.utcSeconds * 1000)
    val name = if (time.isArriveBy) RoutingR.string.timetable_arrival else RoutingR.string.timetable_departure
    val hour = DateFormat.getTimeFormat(context).format(date)
    return "${context.getString(name)}: ${dayText(date, TimeZone.getDefault())}, $hour"
  }

  private fun askForTime(old: TimetableInfo.Time) {
    val items = arrayOf(RoutingR.string.timetable_leave_now, RoutingR.string.timetable_departure,
        RoutingR.string.timetable_arrival)
        .map { context.getString(it) }.toTypedArray()
    MaterialAlertDialogBuilder(context)
        .setItems(items) { _, which ->
          if (which == 0) use(TimetableInfo.Time()) else pickDate(old, isArriveBy = which == 2)
        }
        .setNegativeButton(R.string.cancel, null)
        .show()
  }

  private fun pickDate(old: TimetableInfo.Time, isArriveBy: Boolean) {
    val calendar = Calendar.getInstance()
    if (!old.isNow) calendar.timeInMillis = old.utcSeconds * 1000
    DatePickerDialog(context, { _, year, month, day ->
      TimePickerDialog(context, { _, hour, minute ->
        calendar.set(year, month, day, hour, minute, 0)
        use(TimetableInfo.Time(false, isArriveBy, calendar.timeInMillis / 1000))
      }, calendar.get(Calendar.HOUR_OF_DAY), calendar.get(Calendar.MINUTE), DateFormat.is24HourFormat(context)).show()
    }, calendar.get(Calendar.YEAR), calendar.get(Calendar.MONTH), calendar.get(Calendar.DAY_OF_MONTH)).show()
  }

  private fun use(time: TimetableInfo.Time) {
    Framework.nativeSetTimetableTime(time.isNow, time.isArriveBy, time.utcSeconds)
    RoutingController.get().checkAndBuildRoute()
  }

  private fun showSources() {
    ThreadPool.getWorker().execute {
      val sources = TimetableInfo.parseSources(Framework.nativeGetTimetableSources())
      UiThread.run { if (panel.isAttachedToWindow) showSources(sources) }
    }
  }

  private fun showSources(sources: List<TimetableInfo.Source>) {
    val dialog = MaterialAlertDialogBuilder(context)
        .setTitle(RoutingR.string.timetable_sources)
        .setMessage(sourcesText(sources))
        .setPositiveButton(R.string.ok, null)
        .show()
    dialog.findViewById<TextView>(android.R.id.message)?.let {
      Linkify.addLinks(it, Linkify.WEB_URLS)
      it.movementMethod = LinkMovementMethod.getInstance()
    }
  }

  @VisibleForTesting
  internal fun validText(source: TimetableInfo.Source, format: java.text.DateFormat, today: Long): String {
    if (source.lastEndDay == 0L) return context.getString(RoutingR.string.timetable_times_unknown)
    if (source.lastEndDay < today) return context.getString(RoutingR.string.timetable_out_of_date)
    val days = listOf(source.firstEndDay, source.lastEndDay).distinct()
    return context.getString(RoutingR.string.timetable_valid_until,
        days.joinToString(" – ") { format.format(Date(it * SECONDS_IN_DAY * 1000)) })
  }

  @VisibleForTesting
  internal fun sourcesText(sources: List<TimetableInfo.Source>): String {
    val format = DateFormat.getMediumDateFormat(context).apply { timeZone = TimeZone.getTimeZone("UTC") }
    return sources.joinToString("\n\n") {
      listOf(
          it.credit.ifEmpty { it.name },
          it.creditUrl,
          it.licence,
          it.licenceUrl,
          if (it.isUnofficial) context.getString(RoutingR.string.timetable_unofficial) else "",
          format.format(Date(it.fetchedDay * SECONDS_IN_DAY * 1000)),
          validText(it, format, System.currentTimeMillis() / 1000 / SECONDS_IN_DAY),
      ).filter { line -> line.isNotEmpty() }.joinToString("\n")
    }
  }

  private companion object {
    const val SEPARATOR = " • "
    const val SECONDS_IN_DAY = 86400L
  }
}
