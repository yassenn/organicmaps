package app.organicmaps.routing

import android.app.Application
import android.view.ContextThemeWrapper
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import app.organicmaps.R
import app.organicmaps.routing.R as RoutingR
import java.util.TimeZone
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, qualifiers = "en")
class TimetablePanelTest {
  private lateinit var root: View
  private lateinit var panel: TimetablePanel

  @Before
  fun setUp() {
    TimeZone.setDefault(TimeZone.getTimeZone("UTC"))
    val context = ContextThemeWrapper(RuntimeEnvironment.getApplication(), R.style.MwmTheme)
    root = LayoutInflater.from(context).inflate(R.layout.altitude_chart_panel, null).findViewById(R.id.timetable_panel)
    panel = TimetablePanel(root) { "$it m" }
  }

  // Monday 11 January 2027, 10:00 UTC. The clocks in Spain show 11:00, those in Morocco 10:00.
  private val ten = 1799661600L

  private fun stop(name: String, minute: Int, offset: Int) =
      """{"name":"$name","time":${ten + minute * 60},"offset":$offset}"""

  private fun leg(type: Int, start: Int, end: Int, stops: String, line: String = "", unknown: Boolean = false,
                  estimate: Boolean = false, every: Int = 0) =
      """{"walk":${type == 1},"estimate":$estimate,"unknown":$unknown,"start":${ten + start * 60},
         "end":${ten + end * 60},"meters":${if (type == 1) 700 else 90000},"type":$type,"line":"$line",
         "headsign":"","agency":"Operator","color":"","every":$every,"stops":[$stops]}"""

  private fun trip(index: Int, active: Boolean, end: Int, rides: Int, firstUnknown: Int, vararg legs: String) =
      """{"index":$index,"active":$active,"start":$ten,"end":${ten + end * 60},"walk":600,"rides":$rides,
         "firstUnknown":$firstUnknown,"validUntil":20842,"unofficial":false,"legs":[${legs.joinToString(",")}]}"""

  private fun info(status: Int, vararg trips: String) = TimetableInfo.parse(
      """{"status":$status,"isNow":true,"isArriveBy":false,"time":0,"trips":[${trips.joinToString(",")}]}""")!!

  private val walk = leg(1, 0, 10, stop("", 0, 3600) + "," + stop("Port", 10, 3600))
  private val train = leg(3, 10, 70, stop("Port", 10, 3600) + "," + stop("Mid", 40, 3600) + "," + stop("Ceuta", 70, 0),
      line = "R1")
  private val ferry = leg(8, 100, 160, stop("Ceuta", 100, 3600) + "," + stop("Tanger", 160, 0), unknown = true)

  private fun text(id: Int) = root.findViewById<TextView>(id).text.toString()

  private fun allTexts(view: View = root): String = when (view) {
    is TextView -> if (view.visibility == View.VISIBLE) view.text.toString() + "\n" else ""
    is ViewGroup -> if (view.visibility == View.VISIBLE)
        (0 until view.childCount).joinToString("") { allTexts(view.getChildAt(it)) } else ""
    else -> ""
  }

  @Test
  fun `trips with times on the clock of each stop`() {
    panel.show(info(1, trip(0, true, 70, 1, 2, walk, train), trip(1, false, 70, 1, 2, walk, train)))
    assertEquals(View.VISIBLE, root.visibility)
    val trips = root.findViewById<ViewGroup>(R.id.timetable_trips)
    assertEquals(2, trips.childCount)
    val shown = allTexts(trips.getChildAt(0))
    assertTrue(shown, shown.contains("11:00"))
    assertTrue(shown, shown.contains("11:10") && shown.contains("Port"))
    assertTrue(shown, shown.contains("11:10") && shown.contains("Ceuta"))
    assertTrue(shown, shown.contains("1\u00A0h 10\u00A0min"))
    assertTrue(shown, shown.contains("Changes: 0") && shown.contains("Stops: 2"))
    assertTrue(shown, shown.contains("10\u00A0min • 700 m"))
    assertFalse(allTexts(trips.getChildAt(1)).contains("700 m"))  // Only the chosen trip is open.
    assertTrue(text(R.id.timetable_valid), text(R.id.timetable_valid).contains("January 24, 2027"))
    assertEquals(View.GONE, root.findViewById<View>(R.id.timetable_notice).visibility)
  }

  @Test
  fun `the collapsed sheet ends below the first trip`() {
    assertNull(panel.getPeekBottom())
    panel.show(info(1, trip(0, true, 70, 1, 2, walk, train), trip(1, false, 70, 1, 2, walk, train)))
    root.measure(View.MeasureSpec.makeMeasureSpec(800, View.MeasureSpec.EXACTLY), View.MeasureSpec.UNSPECIFIED)
    root.layout(0, 0, 800, root.measuredHeight)
    val trips = root.findViewById<ViewGroup>(R.id.timetable_trips)
    val peek = panel.getPeekBottom()!!
    assertTrue("$peek", peek > trips.top && peek < trips.top + trips.getChildAt(0).bottom)
    panel.hide()
    assertNull(panel.getPeekBottom())
  }

  @Test
  fun `no hour is shown from a ferry without a clock on`() {
    val after = leg(3, 200, 260, stop("Tanger", 200, 0) + "," + stop("Rabat", 260, 0), line = "T2")
    val unknown = root.context.getString(RoutingR.string.timetable_times_unknown)
    val trip = info(1, trip(0, true, 260, 3, 2, walk, train, ferry, after)).trips[0]
    assertTrue(panel.titleText(trip), panel.titleText(trip).endsWith("– ?"))
    assertTrue(panel.legText(trip, 1).contains(":"))
    assertEquals("Ceuta\nOperator\n$unknown\nTanger", panel.legText(trip, 2))
    assertFalse(panel.legText(trip, 3).contains(Regex("\\d:\\d\\d")))

    // With only a walk before it there is no time to leave either.
    val onlyFerry = info(1, trip(0, true, 160, 1, 1, walk, ferry)).trips[0]
    assertEquals(unknown, panel.titleText(onlyFerry))
  }

  @Test
  fun `without a timetable the times are called estimates`() {
    val estimates = root.context.getString(RoutingR.string.timetable_estimates)
    val route = trip(0, true, 60, 0, 0)
    for (status in listOf(2, 4)) assertEquals(estimates, panel.noticeText(info(status, route)))
    val outOfDate = root.context.getString(RoutingR.string.timetable_out_of_date)
    assertEquals("$outOfDate\n$estimates", panel.noticeText(info(3, route)))
    panel.show(info(2, route))
    assertEquals(0, root.findViewById<ViewGroup>(R.id.timetable_trips).childCount)
    assertEquals(View.GONE, root.findViewById<View>(R.id.timetable_valid).visibility)
    assertFalse(info(2, route).isActiveTripFromTimetable)
  }

  @Test
  fun `another day and an approximate time are shown as such`() {
    val night = leg(3, 10, 900, stop("Port", 10, 3600) + "," + stop("Far", 900, 3600), line = "N", every = 20)
    val trip = info(1, trip(0, true, 900, 1, 2, walk, night)).trips[0]
    assertTrue(panel.titleText(trip), panel.titleText(trip).startsWith("≈ "))
    assertTrue(panel.titleText(trip), panel.titleText(trip).contains("– Tue, Jan 12, "))
    assertTrue(panel.legText(trip, 1), panel.legText(trip, 1).contains("≈ Tue, Jan 12, "))
    assertFalse(panel.legText(trip, 1), panel.legText(trip, 1).contains("Jan 11"))
  }

  @Test
  fun `without a route the time can still be changed`() {
    panel.show(info(3))
    assertEquals(View.VISIBLE, root.findViewById<View>(R.id.timetable_time).visibility)
    assertEquals(root.context.getString(RoutingR.string.timetable_out_of_date), text(R.id.timetable_notice))
    assertNull(panel.noticeText(info(2)))
    // A route with stops on the way is not for a certain time.
    panel.show(info(5, trip(0, true, 60, 0, 0)))
    assertEquals(View.GONE, root.findViewById<View>(R.id.timetable_time).visibility)
    assertEquals(root.context.getString(RoutingR.string.timetable_estimates), text(R.id.timetable_notice))
  }

  @Test
  fun `unusable data is no timetable`() {
    assertNull(TimetableInfo.parse(""))
    assertNull(TimetableInfo.parse("{\"status\":1}"))
    assertNotNull(info(1))
    assertTrue(TimetableInfo.parseSources("").isEmpty())
  }

  @Test
  fun `sources name the credit and the licence`() {
    val sources = TimetableInfo.parseSources(
        """[{"name":"N","licence":"CC BY 4.0","licenceUrl":"https://l.example","credit":"Powered by X",
            "creditUrl":"https://c.example","fetched":20814,"firstEnd":20842,"lastEnd":99999,"unofficial":true}]""")
    val shown = panel.sourcesText(sources)
    val format = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.ROOT)
    assertEquals(root.context.getString(RoutingR.string.timetable_out_of_date),
        panel.validText(sources[0].copy(lastEndDay = 20842), format, 20843))
    assertEquals(root.context.getString(RoutingR.string.timetable_times_unknown),
        panel.validText(sources[0].copy(firstEndDay = 0, lastEndDay = 0), format, 20843))
    for (part in listOf("Powered by X",
        "https://c.example", "CC BY 4.0", "https://l.example", "Dec 27, 2026", "until Jan 24, 2027 – ",
        root.context.getString(RoutingR.string.timetable_unofficial))) assertTrue(shown, shown.contains(part))
  }
}
