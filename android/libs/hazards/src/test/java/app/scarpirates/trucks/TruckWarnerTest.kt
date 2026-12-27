package app.scarpirates.trucks

import android.content.Context
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class TruckWarnerTest {
  private val context: Context get() = RuntimeEnvironment.getApplication()
  private val low = TruckLimit(LimitKind.HEIGHT, 380)
  private val light = TruckLimit(LimitKind.WEIGHT, 750)

  private fun spot(limit: TruckLimit, startM: Double, endM: Double = startM) = TruckSpot(limit, startM, endM, 40.0 + startM / 111_320, -3.0)
  private fun report(vararg spots: TruckSpot) = TruckReport(spots.toList(), emptyList(), false)

  /** Every word said on a drive at [speed], with the place it was said at. */
  private fun drive(warner: TruckWarner, report: TruckReport, from: Int, to: Int, speed: Double = 20.0): List<Pair<Int, String>> {
    val said = ArrayList<Pair<Int, String>>()
    for (m in from..to step 20) {
      val say = warner.onProgress(report, m.toDouble(), speed) ?: continue
      warner.markSaid(say, speed)
      said.add(m to TruckText.speech(say))
    }
    return said
  }

  @Test
  fun saidEarlyAndOnceMoreShortlyBefore() {
    val said = drive(TruckWarner(), report(spot(low, 3_000.0)), 0, 3_400)
    assertEquals(listOf(2_100, 2_760), said.map { it.first })
    assertEquals("Truck warning. Height limit 3.8 meters, in 900 meters", said[0].second)
    assertEquals("Truck warning. Height limit 3.8 meters, in 250 meters", said[1].second)
  }

  @Test
  fun shownUntilPassed() {
    val warner = TruckWarner()
    val report = report(spot(low, 3_000.0))
    warner.onProgress(report, 1_000.0, 20.0)
    assertNull(warner.current)
    warner.onProgress(report, 2_500.0, 20.0)
    assertEquals(TruckWarning(report.limits, 500), warner.current)
    warner.onProgress(report, 3_020.0, 20.0)
    assertEquals(0, warner.current!!.distanceM)
    warner.onProgress(report, 3_100.0, 20.0)
    assertNull(warner.current)
  }

  @Test
  fun limitsAtOnePlaceAreOneMessage() {
    val said = drive(TruckWarner(), report(spot(low, 3_000.0), spot(light, 3_050.0, 9_000.0)), 0, 9_000)
    assertEquals("Truck warning. Height limit 3.8 meters. Weight limit 7.5 tonnes, in 250 meters", said.last().second)
    assertEquals(2, said.size)
  }

  @Test
  fun aTripThatStartsOnARestrictedRoadHearsItOnce() {
    val said = drive(TruckWarner(), report(spot(light, 0.0, 5_000.0)), 400, 4_800)
    assertEquals(listOf(400 to "Truck warning. Weight limit 7.5 tonnes, here"), said)
  }

  @Test
  fun aNewRouteOverTheSameRoadDoesNotRepeat() {
    val warner = TruckWarner()
    assertEquals(2, drive(warner, report(spot(low, 3_000.0)), 0, 2_900).size)
    assertEquals(0, drive(warner, report(spot(low, 3_000.0).copy(startM = 500.0, endM = 500.0)), 0, 700).size)
    warner.reset()
    assertEquals(1, drive(warner, report(spot(low, 3_000.0)), 2_900, 3_000).size)
  }

  @Test
  fun aNewRouteFromTheMiddleOfARestrictedRoadDoesNotRepeat() {
    val warner = TruckWarner()
    assertEquals(1, drive(warner, report(spot(light, 0.0, 5_000.0)), 0, 2_000).size)
    val rest = TruckSpot(light, 0.0, 3_000.0, 40.0 + 2_000 / 111_320.0, -3.0)
    assertEquals(0, drive(warner, report(rest), 0, 1_000).size)
    assertNull(warner.current)
    // Another limit that begins there is news.
    assertEquals(1, drive(warner, report(rest, rest.copy(limit = low)), 0, 500).size)
  }

  @Test
  fun anotherRoadWithTheSameLimitIsNews() {
    fun saidOnTheNewRoute(metresAway: Double): Boolean {
      val warner = TruckWarner()
      val old = report(spot(light, 0.0, 5_000.0))
      warner.markSaid(warner.onProgress(old, 10.0, 20.0, at = 40.0 to -3.0)!!, 20.0)
      warner.onProgress(old, 1_000.0, 20.0, at = 40.01 to -3.0)
      warner.hide()
      val lat = 40.01 + metresAway / 111_320
      return warner.onProgress(report(TruckSpot(light, 0.0, 2_000.0, lat, -3.0)), 0.0, 20.0, at = lat to -3.0) != null
    }
    assertTrue(saidOnTheNewRoute(1_500.0))
    assertFalse(saidOnTheNewRoute(150.0))
  }

  @Test
  fun theWayBackIsNewsAgain() {
    val there = spot(low, 3_000.0)
    val said = drive(TruckWarner(), report(there, there.copy(startM = 9_000.0, endM = 9_000.0)), 0, 9_100)
    assertEquals(listOf(2_100, 2_760, 8_100, 8_760), said.map { it.first })
  }

  @Test
  fun aWarningThatWasCutOffIsSaidAgain() {
    val warner = TruckWarner()
    val report = report(spot(low, 3_000.0))
    val say = warner.onProgress(report, 2_800.0, 20.0)!!
    warner.markSaid(say, 20.0)
    assertNull(warner.onProgress(report, 2_820.0, 20.0))
    warner.markUnsaid(say)
    assertEquals(180, warner.onProgress(report, 2_820.0, 20.0)!!.distanceM)
  }

  @Test
  fun theSameWarningOnAnotherRouteIsTheSameOneToTheDriver() {
    val old = TruckWarning(listOf(spot(low, 3_000.0)), 900)
    assertTrue(TruckWarning(listOf(spot(low, 3_000.0).copy(startM = 100.0, endM = 100.0)), 100).isAbout(old.places))
    assertFalse(TruckWarning(listOf(spot(light, 3_000.0)), 900).isAbout(old.places))
    assertFalse(old.isAbout(null))
  }

  @Test
  fun bridgesWithoutHeightAreNeverSaid() {
    val quiet = TruckReport(emptyList(), listOf(spot(TruckLimit(LimitKind.UNKNOWN_HEIGHT, 0), 1_000.0)), false)
    val warner = TruckWarner()
    assertEquals(0, drive(warner, quiet, 0, 2_000).size)
    assertNull(warner.current)
  }

  @Test
  fun summaries() {
    val truck = TruckProfile(height = 400, weight = 4_000)
    val bridges = List(5) { spot(TruckLimit(LimitKind.UNKNOWN_HEIGHT, 0), it * 500.0) }
    assertEquals(listOf("2 limits on this route: 3.8 m height, 7.5 t weight", "5 bridges with no recorded height"),
      TruckText.summary(context, TruckReport(listOf(spot(low, 1.0), spot(light, 2.0)), bridges, false), truck))
    assertEquals(listOf("1 limit on this route: no trucks over 12 t, destination only", "1 bridge with no recorded height"),
      TruckText.summary(context, TruckReport(listOf(spot(TruckLimit(LimitKind.BAN, 1_200, exceptDestination = true), 1.0)), bridges.take(1), false), truck))
    assertEquals(listOf("No known limits for your truck on this route"), TruckText.summary(context, report(), truck))
    assertEquals(listOf("No truck data for part of this route"), TruckText.summary(context, TruckReport(emptyList(), emptyList(), true), truck))
    assertEquals(listOf("Enter your truck's height and weight to check every limit"), TruckText.summary(context, report(), TruckProfile(height = 400)))
    assertEquals(listOf("Checking truck limits…"), TruckText.summary(context, null, truck))
  }

  @Test
  fun noTextCallsARouteSafe() {
    val texts = File("src/main/res/values/strings.xml").readText() + File("src/main/java/app/scarpirates/trucks/TruckText.kt").readText().substringAfter("object TruckText")
    for (word in listOf("safe", "all clear", "allowed", "fine")) assertFalse(word, Regex("\\b$word\\b", RegexOption.IGNORE_CASE) in texts)
  }

  @Test
  fun limitsAtCertainTimesSaySo() {
    assertEquals("Truck warning. No trucks at certain times, here", TruckText.speech(TruckWarning(listOf(spot(TruckLimit(LimitKind.BAN, 0, atCertainTimes = true), 0.0)), 0)))
    assertEquals("No trucks, destination only", TruckText.title(context, TruckWarning(listOf(spot(TruckLimit(LimitKind.BAN, 0, exceptDestination = true), 0.0)), 0)))
  }

  @Test
  fun numbersAsOnTheSign() {
    assertEquals(listOf("3.8", "3.85", "10", "0.05"), listOf(380, 385, 1_000, 5).map(TruckText::number))
    val warning = TruckWarning(listOf(spot(low, 0.0)), 0)
    assertEquals(listOf("Here", "In 250 m", "In 1 km", "In 1.3 km"), listOf(20, 260, 980, 1_260).map { TruckText.place(context, warning.copy(distanceM = it)) })
  }

  @Test
  fun settingsAreOffUntilSwitchedOnAndTakeACommaToo() {
    val settings = TruckSettings(context)
    assertNull(settings.profile())
    settings.set(TruckMeasure.HEIGHT, TruckMeasure.HEIGHT.parse("3,8"))
    settings.set(TruckMeasure.WEIGHT, TruckMeasure.WEIGHT.parse(" 40 "))
    assertNull(settings.profile())
    settings.setEnabled(true)
    assertEquals(TruckProfile(height = 380, weight = 4_000), settings.profile())
    settings.set(TruckMeasure.WEIGHT, null)
    assertFalse(settings.profile()!!.isComplete)
    for (wrong in listOf("", "abc", "0", "-3", "38", "1e9", "NaN")) assertNull(wrong, TruckMeasure.HEIGHT.parse(wrong))
  }

  @Test
  fun settingKeysMatchTheSettingsScreen() {
    val xml = File("../../app/src/main/res/xml/prefs_hazards.xml").readText()
    for (key in TruckMeasure.entries.map { it.key }) assertTrue(key, Regex("""<EditTextPreference\s+android:key="$key"""") in xml)
    val switch = Regex("""<SwitchPreferenceCompat\s+android:key="$TRUCK_ENABLED_KEY"[^>]*>""").find(xml)!!.value
    assertTrue(switch, "android:defaultValue=\"false\"" in switch)
  }
}
