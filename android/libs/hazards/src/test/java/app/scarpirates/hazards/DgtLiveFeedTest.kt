package app.scarpirates.hazards

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Parity with hazard-service/import_dgt_live.py on the backend's sample feeds. */
class DgtLiveFeedTest {
  private val now = "2026-11-17T10:00:00Z"

  private fun sample(name: String): ByteArray =
    javaClass.classLoader!!.getResourceAsStream("dgt/$name")!!.readBytes()

  @Test
  fun parsesDgtV3SampleLikeTheBackend() {
    val rows = DgtLiveFeed.parse(sample("dgt_situation_sample.xml"), DgtLiveFeed.SOURCE_DGT, now)
    assertEquals(19, rows.size)
    assertEquals(setOf(HazardType.OBSTACLE, HazardType.ROADWORKS), rows.map { it.type }.toSet())
    assertEquals(4, rows.count { it.heading != null })
    val first = rows.first { it.id == "dgt-live-18811074" }
    assertEquals(HazardType.ROADWORKS, first.type)
    assertEquals(39.994089, first.lat, 1e-7)
    assertEquals(-3.6064922, first.lon, 1e-7)
    assertEquals("N-400", first.road)
    assertEquals("2025-12-12T07:05:19Z", first.createdAt)
    assertNull(first.expiresAt)
    assertEquals(270, rows.first { it.id == "dgt-live-21045344" }.heading)
  }

  @Test
  fun parsesSctV1SampleLikeTheBackend() {
    val rows = DgtLiveFeed.parse(sample("sct_situation_sample.xml"), DgtLiveFeed.SOURCE_SCT, now)
    assertEquals(12, rows.size)
    assertTrue(rows.all { it.type == HazardType.ROADWORKS })
    assertEquals(3, rows.count { it.heading != null })
    val first = rows.first { it.id == "sct-live-guid-1300103-1" }
    assertEquals("BV-4023", first.road)
  }

  @Test
  fun keepsLinesAndJamSeverityLikeTheBackend() {
    fun jam(id: String, kind: String?) =
      "<situationRecord id=\"$id\" xmlns:xsi=\"http://www.w3.org/2001/XMLSchema-instance\" " +
        "xsi:type=\"sit:AbnormalTraffic\"><validity><validityStatus>active</validityStatus></validity>" +
        "<cause><causeType>abnormalTraffic</causeType></cause>" +
        (if (kind != null) "<abnormalTrafficType>$kind</abnormalTrafficType>" else "") +
        "<locationReference><tpegLinearLocation>" +
        "<to><pointCoordinates><latitude>41.0</latitude><longitude>2.0</longitude></pointCoordinates></to>" +
        "<from><pointCoordinates><latitude>41.1</latitude><longitude>2.1</longitude></pointCoordinates></from>" +
        "</tpegLinearLocation></locationReference></situationRecord>"
    val xml = "<x>" + jam("a", "stationaryTraffic") + jam("b", "queuingTraffic") + jam("c", "slowTraffic") +
      jam("d", null) + "</x>"
    val rows = DgtLiveFeed.parse(xml.toByteArray(), DgtLiveFeed.SOURCE_DGT, now).associateBy { it.id }
    assertEquals(
      listOf("heavy", "heavy", "moderate", "moderate"),
      listOf("a", "b", "c", "d").map { rows["dgt-live-$it"]!!.severity },
    )
    assertEquals(listOf(listOf(41.1, 2.1), listOf(41.0, 2.0)), rows["dgt-live-a"]!!.line)
    // Non-jam rows never carry a severity; the SCT sample's linear works keep their line.
    val sct = DgtLiveFeed.parse(sample("sct_situation_sample.xml"), DgtLiveFeed.SOURCE_SCT, now)
    assertTrue(sct.all { it.severity == null })
    assertTrue(sct.any { it.line != null })
  }

  @Test(expected = IllegalArgumentException::class)
  fun rejectsNonDatex() {
    DgtLiveFeed.parse("<html><body>maintenance</body></html>".toByteArray(), "dgt-live", now)
  }

  @Test
  fun classifyMatchesBackend() {
    assertEquals("accident", DgtLiveFeed.classify(null, "accident", null))
    assertEquals("closure", DgtLiveFeed.classify(null, "roadOrCarriagewayOrLaneManagement", "roadClosed"))
    assertEquals("roadworks", DgtLiveFeed.classify(null, "roadOrCarriagewayOrLaneManagement", "laneClosures".replace("Closures", "Shift")))
    assertEquals("weather", DgtLiveFeed.classify(null, "poorEnvironment", null))
    assertEquals("closure", DgtLiveFeed.classify("NetworkManagement", null, null))
    assertEquals("obstacle", DgtLiveFeed.classify("RoadsideAssistance", null, null))
    assertEquals("hazard", DgtLiveFeed.classify("Whatever", null, null))
  }

  @Test
  fun toUtcNormalisesOffsets() {
    assertEquals("2026-11-09T15:03:21Z", DgtLiveFeed.toUtc("2026-11-09T16:03:21.351+01:00"))
    assertEquals("2024-02-01T11:21:38Z", DgtLiveFeed.toUtc("2024-02-01T12:21:38+01:00"))
    assertNull(DgtLiveFeed.toUtc("garbage"))
  }
}
