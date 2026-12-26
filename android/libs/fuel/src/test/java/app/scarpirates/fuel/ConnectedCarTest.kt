package app.scarpirates.fuel

import app.organicmaps.sdk.PositionMarker
import app.scarpirates.fuel.ConnectedCar.Told
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class ConnectedCarTest {
  private fun marker(make: String?, model: String) = ConnectedCar.markerFor(Told(make, model))

  @Test
  fun findsOurCars() {
    for ((make, model) in listOf("Peugeot" to "208", "PEUGEOT" to "New 208 GT", "peugeot" to "e-208", null to "Peugeot 208")) {
      assertEquals("$make $model", PositionMarker.CAR_PEUGEOT_208, marker(make, model))
    }
    for ((make, model) in listOf("Renault" to "Megane", "RENAULT" to "M\u00c9GANE IV", "Renault" to "Me\u0301gane", null to "Megane")) {
      assertEquals("$make $model", PositionMarker.CAR_RENAULT_MEGANE, marker(make, model))
    }
    for ((make, model) in listOf("Ford" to "Kuga", "Ford Motor Company" to "KUGA ST-Line", null to "Kuga")) {
      assertEquals("$make $model", PositionMarker.CAR_FORD_KUGA, marker(make, model))
    }
  }

  @Test
  fun leavesOtherCarsAlone() {
    for ((make, model) in listOf(
      "Peugeot" to "2008", "Peugeot" to "308", "Peugeot" to "Peugeot", null to "208", "Other" to "208",
      "Renault" to "Clio", "Ford" to "Focus", "Dacia" to "Megane", "" to "", "Google" to "Desktop Head Unit",
    )) {
      assertNull("$make $model", marker(make, model))
    }
  }

  @Test
  fun onlyTheCarOfTheRunningSessionCounts() {
    var now = 1_000_000L
    val hub = CarDataHub(null) { now }
    assertNull(ConnectedCar.told(hub))
    hub.onSessionStarted(supported = true)
    assertNull(ConnectedCar.told(hub))
    hub.onValue(CarItem.MAKE, CarReading(text = "Ford", atMs = now))
    assertNull("No model yet", ConnectedCar.told(hub))
    hub.onValue(CarItem.MODEL, CarReading(text = "Kuga", atMs = now))
    assertEquals(Told("Ford", "Kuga"), ConnectedCar.told(hub))
    hub.onSessionStopped()
    assertNull("Remembered values are not a connected car", ConnectedCar.told(hub))

    // A car that sends no model: nothing is told, so the marker keeps the last one.
    now += 1000
    hub.onSessionStarted(supported = true)
    hub.onValue(CarItem.MAKE, CarReading(text = "Ford", atMs = now))
    hub.onNotSent(CarItem.MODEL)
    assertNull(ConnectedCar.told(hub))
  }

  @Test
  fun everyCarHasItsFiles() {
    val dir = File("../../../data/symbols/default")
    val values = File("../../app/src/main/res/values/position_marker.xml").readText()
    for (id in listOf(PositionMarker.CAR_PEUGEOT_208, PositionMarker.CAR_RENAULT_MEGANE, PositionMarker.CAR_FORD_KUGA)) {
      for (file in listOf("$id.obj", "$id-shadow.obj", "$id.png")) assertTrue(file, File(dir, file).isFile)
      assertTrue("$id is not in the picker", "<item>$id</item>" in values)
    }
  }
}
