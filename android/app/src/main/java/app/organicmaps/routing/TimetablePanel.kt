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

  fun show(info: TimetableInfo) {
    panel.isVisible = true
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
    validView.isVisible = active != null
    if (active != null) {
      val date = Date(active.validUntilDay * SECONDS_IN_DAY * 1000)
      val format = DateFormat.getLongDateFormat(context).apply { timeZone = TimeZone.getTimeZone("UTC") }
      validView.text = listOfNotNull(
          context.getString(RoutingR.string.timetable_valid_until, format.format(date)),
          if (active.isUnofficial) context.getString(RoutingR.string.timetable_unofficial) else null,
      ).joinToString(SEPARATOR)
    }
    sourcesView.isVisible = info.status != TimetableInfo.Status.NO_TIMETABLE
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
        listOf(RoutingR.string.timetable_out_of_date, RoutingR.string.timetable_estimates).joinToString("\n") { context.getString(it) }
    TimetableInfo.Status.NO_TIMETABLE,
    TimetableInfo.Status.NO_TRIPS -> context.getString(RoutingR.string.timetable_estimates)
  }

  @VisibleForTesting
  internal fun titleText(trip: TimetableInfo.Trip): String {
    if (!trip.isFromTimetable) return "≈ " + duration(trip.end - trip.start)
    val first = trip.legs.first().stops.first()
    val last = trip.legs.last().stops.last()
    return when {
      trip.isEndKnown -> "${clock(first, true)} – ${clock(last)}$SEPARATOR${duration(trip.end - trip.start)}"
      trip.isStartKnown -> "${clock(first, true)} – ?"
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
    fun stop(stop: TimetableInfo.Stop) = if (isKnown) "$about${clock(stop)} ${stop.name}" else stop.name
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

  /** The hour on the clock at the stop, with the day when that is not today. */
  private fun clock(stop: TimetableInfo.Stop, withDay: Boolean = false): String {
    val zone = SimpleTimeZone(stop.clockOffset * 1000, "stop")
    val date = Date(stop.utcSeconds * 1000)
    val time = DateFormat.getTimeFormat(context).apply { timeZone = zone }.format(date)
    val day = SimpleDateFormat("yyyyMMdd", Locale.ROOT).apply { timeZone = zone }
    if (!withDay || day.format(date) == day.format(Date())) return time
    return "${dayText(date, zone)}, $time"
  }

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
    val label =
        context.getString(if (time.isArriveBy) RoutingR.string.timetable_arrival else RoutingR.string.timetable_departure)
    return "$label: ${dayText(date, TimeZone.getDefault())}, ${DateFormat.getTimeFormat(context).format(date)}"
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
      ).filter { line -> line.isNotEmpty() }.joinToString("\n")
    }
  }

  private companion object {
    const val SEPARATOR = " • "
    const val SECONDS_IN_DAY = 86400L
  }
}
