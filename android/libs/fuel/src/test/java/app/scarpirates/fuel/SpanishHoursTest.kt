package app.scarpirates.fuel

import org.junit.Assert.assertEquals
import org.junit.Test
import java.util.Calendar
import java.util.TimeZone

class SpanishHoursTest {
  private val mon = 0
  private val tue = 1
  private val fri = 4
  private val sat = 5
  private val sun = 6

  private fun at(h: Int, m: Int = 0) = h * 60 + m

  @Test
  fun allDayEveryDay() {
    for (day in 0..6) assertEquals(OpenState.OPEN, SpanishHours.stateAt("L-D: 24H", day, at(3)))
  }

  @Test
  fun plainRange() {
    val hours = "L-D: 07:00-22:59"
    assertEquals(OpenState.OPEN, SpanishHours.stateAt(hours, mon, at(7)))
    assertEquals(OpenState.OPEN, SpanishHours.stateAt(hours, sun, at(22, 59)))
    assertEquals(OpenState.CLOSED, SpanishHours.stateAt(hours, mon, at(6, 59)))
    assertEquals(OpenState.CLOSED, SpanishHours.stateAt(hours, mon, at(23)))
  }

  @Test
  fun splitDayAndSecondRule() {
    val hours = "L-V: 09:00-14:00 y 16:00-19:00; S: 9:00-13:30"
    assertEquals(OpenState.OPEN, SpanishHours.stateAt(hours, fri, at(10)))
    assertEquals(OpenState.CLOSED, SpanishHours.stateAt(hours, fri, at(15)))
    assertEquals(OpenState.OPEN, SpanishHours.stateAt(hours, fri, at(18)))
    assertEquals(OpenState.OPEN, SpanishHours.stateAt(hours, sat, at(9)))
    assertEquals(OpenState.CLOSED, SpanishHours.stateAt(hours, sat, at(14)))
    // Sunday is not mentioned at all: unknown, not closed.
    assertEquals(OpenState.UNKNOWN, SpanishHours.stateAt(hours, sun, at(10)))
  }

  @Test
  fun aLoneDaySaysNothingAboutTheOthers() {
    assertEquals(OpenState.OPEN, SpanishHours.stateAt("L: 06:00-22:00", mon, at(12)))
    assertEquals(OpenState.CLOSED, SpanishHours.stateAt("L: 06:00-22:00", mon, at(23)))
    assertEquals(OpenState.UNKNOWN, SpanishHours.stateAt("L: 06:00-22:00", tue, at(12)))
  }

  @Test
  fun pastMidnight() {
    val hours = "L: 06:00-01:00"
    assertEquals(OpenState.OPEN, SpanishHours.stateAt(hours, mon, at(23, 30)))
    // Tuesday 00:30 still belongs to Monday's opening.
    assertEquals(OpenState.OPEN, SpanishHours.stateAt(hours, tue, at(0, 30)))
    assertEquals(OpenState.UNKNOWN, SpanishHours.stateAt(hours, tue, at(2)))
    assertEquals(OpenState.CLOSED, SpanishHours.stateAt(hours, mon, at(5)))
    // A 24H day does not leak into the next, unmentioned day.
    assertEquals(OpenState.UNKNOWN, SpanishHours.stateAt("L: 24H", tue, 0))
  }

  @Test
  fun unreadableTextIsUnknownNeverClosed() {
    for (text in listOf(null, "", "   ", "abierto", "L-D 24H", "L-D: mañana", "Q-Z: 08:00-10:00", "L-D: 25:00-26:00"))
      assertEquals(text, OpenState.UNKNOWN, SpanishHours.stateAt(text, mon, at(12)))
  }

  @Test
  fun stationClockIsLocalIncludingTheCanaries() {
    // 2026-12-25 is a Friday. 06:30 UTC = 07:30 Madrid = 06:30 Canaries.
    val utc = Calendar.getInstance(TimeZone.getTimeZone("UTC"))
    utc.clear()
    utc.set(2026, Calendar.DECEMBER, 25, 6, 30, 0)
    val hours = "L-V: 07:00-20:00"
    assertEquals(OpenState.OPEN, SpanishHours.stateAt(hours, utc.timeInMillis, "28"))
    assertEquals(OpenState.CLOSED, SpanishHours.stateAt(hours, utc.timeInMillis, "35"))
    // Sunday 27th: not covered.
    utc.set(2026, Calendar.DECEMBER, 27, 12, 0, 0)
    assertEquals(OpenState.UNKNOWN, SpanishHours.stateAt(hours, utc.timeInMillis, "28"))
  }
}
