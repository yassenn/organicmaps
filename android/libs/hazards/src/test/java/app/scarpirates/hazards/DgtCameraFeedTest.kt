package app.scarpirates.hazards

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Parity with hazard-service/import_dgt.py (same synthetic DATEX2 document as its test). */
class DgtCameraFeedTest {
  private val now = "2026-11-19T10:00:00Z"

  private val xml = """<?xml version="1.0" encoding="UTF-8"?>
<d2LogicalModel xmlns="http://datex2.eu/schema/1_0/1_0" xmlns:_0="http://datex2.eu/schema/1_0/1_0" xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance">
 <payloadPublication xsi:type="_0:PredefinedLocationsPublication">
  <_0:predefinedLocationSet id="S1">
   <_0:predefinedLocation id="GUID_CABINACINEMOMETRO_1">
    <_0:predefinedLocationName><_0:value lang="es">CABINACINEMOMETRO_1</_0:value></_0:predefinedLocationName>
    <_0:predefinedLocation xsi:type="_0:Point">
     <_0:tpegpointLocation xsi:type="_0:TPEGSimplePoint">
      <_0:point xsi:type="_0:TPEGNonJunctionPoint">
       <_0:pointCoordinates><_0:latitude>40.4168</_0:latitude><_0:longitude>-3.7038</_0:longitude></_0:pointCoordinates>
      </_0:point>
     </_0:tpegpointLocation>
     <_0:referencePoint>
      <_0:roadName><_0:value lang="es">A-2</_0:value></_0:roadName>
      <_0:directionRelative>positive</_0:directionRelative>
     </_0:referencePoint>
    </_0:predefinedLocation>
   </_0:predefinedLocation>
   <_0:predefinedLocation id="GUID_CVM_2">
    <_0:predefinedLocation xsi:type="_0:Linear">
     <_0:tpeglinearLocation>
      <_0:to><_0:pointCoordinates><_0:latitude>41.6192</_0:latitude><_0:longitude>-0.9496</_0:longitude></_0:pointCoordinates></_0:to>
      <_0:from><_0:pointCoordinates><_0:latitude>41.6088</_0:latitude><_0:longitude>-0.915697</_0:longitude></_0:pointCoordinates></_0:from>
     </_0:tpeglinearLocation>
     <_0:referencePoint>
      <_0:roadName><_0:value lang="es">Z-40</_0:value></_0:roadName>
     </_0:referencePoint>
    </_0:predefinedLocation>
   </_0:predefinedLocation>
  </_0:predefinedLocationSet>
 </payloadPublication>
</d2LogicalModel>"""

  @Test
  fun parsesCabinsAndSectionsLikeTheBackend() {
    val rows = DgtCameraFeed.parse(xml.toByteArray(), now)
    assertEquals(2, rows.size)
    val (pt, sec) = rows
    assertEquals("dgt-guid_cabinacinemometro_1", pt.id)
    assertEquals(HazardType.FIXED_CAMERA, pt.type)
    assertEquals(40.4168, pt.lat, 0.0)
    assertEquals(-3.7038, pt.lon, 0.0)
    assertEquals("A-2", pt.road)
    assertNull(pt.line)
    assertEquals("dgt-guid_cvm_2-mid", sec.id)
    assertEquals((41.6192 + 41.6088) / 2, sec.lat, 1e-6)
    assertEquals("Z-40", sec.road)
    // Tramo entry -> exit, painted red on the route.
    assertEquals(listOf(listOf(41.6088, -0.915697), listOf(41.6192, -0.9496)), sec.line)
  }

  @Test(expected = IllegalArgumentException::class)
  fun rejectsWrongFormat() {
    DgtCameraFeed.parse("<html>not datex</html>".toByteArray(), now)
  }

  @Test
  fun mergeKeepsLocalStateAndAddsLine() {
    val sec = DgtCameraFeed.parse(xml.toByteArray(), now)[1]
    val old = sec.copy(createdAt = "2026-10-11T16:51:50Z", confirms = 3, line = null, road = null)
    val merged = DgtCameraFeed.merge(listOf(sec)) { if (it == sec.id) old else null }.single()
    assertEquals("2026-10-11T16:51:50Z", merged.createdAt)
    assertEquals(3, merged.confirms)
    assertEquals(sec.line, merged.line)
    assertEquals("Z-40", merged.road)
  }
}
