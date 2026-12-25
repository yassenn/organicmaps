package app.scarpirates.fuel

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LowFuelTest {
  private val limits = LowFuelLimits() // 20 %, 80 km; critical 10 %, 40 km; clear 25 %, 100 km

  private fun percent(p: Double) = FuelReading(percent = p)

  @Test
  fun defaults() {
    assertEquals(20.0, limits.warnPercent, 0.0)
    assertEquals(80.0, limits.warnRangeKm, 0.0)
    assertEquals(10.0, limits.criticalPercent, 0.0)
    assertEquals(40.0, limits.criticalRangeKm, 0.0)
  }

  @Test
  fun oneWarningPerCrossing() {
    val monitor = LowFuelMonitor()
    assertNull(monitor.update(percent(60.0), limits))
    assertNull(monitor.update(percent(20.1), limits))
    assertEquals(FuelLevel.LOW, monitor.update(percent(20.0), limits))
    for (p in listOf(19.0, 18.5, 20.0, 21.0, 19.0, 15.0, 12.0)) assertNull("at $p", monitor.update(percent(p), limits))
    assertEquals(FuelLevel.LOW, monitor.level)
  }

  @Test
  fun hysteresisAGaugeWobblingAtTheLimitDoesNotNag() {
    val monitor = LowFuelMonitor()
    assertEquals(FuelLevel.LOW, monitor.update(percent(20.0), limits))
    // Up to 24 % and back: still the same crossing.
    for (p in listOf(22.0, 24.0, 24.9, 19.0, 23.0, 20.0)) assertNull(monitor.update(percent(p), limits))
    // Clearly above (25 %): re-armed, silently.
    assertNull(monitor.update(percent(25.0), limits))
    assertEquals(FuelLevel.OK, monitor.level)
    assertEquals(FuelLevel.LOW, monitor.update(percent(19.0), limits))
  }

  @Test
  fun againAtTheCriticalLevel() {
    val monitor = LowFuelMonitor()
    assertEquals(FuelLevel.LOW, monitor.update(percent(18.0), limits))
    assertNull(monitor.update(percent(10.5), limits))
    assertEquals(FuelLevel.CRITICAL, monitor.update(percent(10.0), limits))
    for (p in listOf(9.0, 11.0, 12.0, 8.0, 3.0, 0.0)) assertNull(monitor.update(percent(p), limits))
    // Refuelled: quiet, and ready for the next time.
    assertNull(monitor.update(percent(95.0), limits))
    assertEquals(FuelLevel.OK, monitor.level)
    assertEquals(FuelLevel.LOW, monitor.update(percent(20.0), limits))
  }

  @Test
  fun straightToCriticalSpeaksOnce() {
    val monitor = LowFuelMonitor()
    assertEquals(FuelLevel.CRITICAL, monitor.update(percent(5.0), limits))
    assertNull(monitor.update(percent(5.0), limits))
  }

  @Test
  fun rangeLimit() {
    val monitor = LowFuelMonitor()
    assertNull(monitor.update(FuelReading(rangeKm = 81.0), limits))
    assertEquals(FuelLevel.LOW, monitor.update(FuelReading(rangeKm = 80.0), limits))
    assertNull(monitor.update(FuelReading(rangeKm = 99.0), limits))
    assertEquals(FuelLevel.CRITICAL, monitor.update(FuelReading(rangeKm = 40.0), limits))
    assertNull(monitor.update(FuelReading(rangeKm = 100.0), limits))
    assertEquals(FuelLevel.OK, monitor.level)
  }

  @Test
  fun eitherValueIsEnoughAndBothMustClear() {
    val monitor = LowFuelMonitor()
    // Plenty of percent, little range (big consumption): warn.
    assertEquals(FuelLevel.LOW, monitor.update(FuelReading(percent = 30.0, rangeKm = 70.0), limits))
    // Percent is fine but range is not yet clear: stay low.
    assertNull(monitor.update(FuelReading(percent = 40.0, rangeKm = 90.0), limits))
    assertEquals(FuelLevel.LOW, monitor.level)
    assertNull(monitor.update(FuelReading(percent = 40.0, rangeKm = 150.0), limits))
    assertEquals(FuelLevel.OK, monitor.level)
  }

  @Test
  fun carLowFlag() {
    val monitor = LowFuelMonitor()
    assertNull(monitor.update(FuelReading(lowFlag = false), limits))
    assertEquals(FuelLevel.LOW, monitor.update(FuelReading(lowFlag = true), limits))
    assertNull(monitor.update(FuelReading(lowFlag = true), limits))
    // Flag still on, percent high: the car knows best, stay low.
    assertNull(monitor.update(FuelReading(percent = 50.0, lowFlag = true), limits))
    assertEquals(FuelLevel.LOW, monitor.level)
    assertNull(monitor.update(FuelReading(lowFlag = false), limits))
    assertEquals(FuelLevel.OK, monitor.level)
    // Flag on together with a critical percent.
    assertEquals(FuelLevel.CRITICAL, monitor.update(FuelReading(percent = 4.0, lowFlag = true), limits))
  }

  @Test
  fun missingAndImpossibleValuesChangeNothing() {
    val monitor = LowFuelMonitor()
    assertNull(monitor.update(FuelReading(), limits))
    assertNull(monitor.update(FuelReading(percent = Double.NaN), limits))
    assertNull(monitor.update(FuelReading(percent = -1.0), limits))
    assertNull(monitor.update(FuelReading(percent = 250.0), limits))
    assertNull(monitor.update(FuelReading(rangeKm = -5.0), limits))
    assertNull(monitor.update(FuelReading(rangeKm = Double.POSITIVE_INFINITY), limits))
    assertEquals(FuelLevel.OK, monitor.level)
    // While low, a gap in the data neither repeats the warning nor re-arms it.
    assertEquals(FuelLevel.LOW, monitor.update(percent(15.0), limits))
    assertNull(monitor.update(FuelReading(), limits))
    assertNull(monitor.update(FuelReading(percent = Double.NaN), limits))
    assertEquals(FuelLevel.LOW, monitor.level)
    assertFalse(FuelReading().hasData)
    assertTrue(FuelReading(lowFlag = false).hasData)
  }

  @Test
  fun customLimits() {
    val mine = LowFuelLimits(warnPercent = 30.0, warnRangeKm = 150.0)
    val monitor = LowFuelMonitor()
    assertEquals(FuelLevel.LOW, monitor.update(percent(30.0), mine))
    assertEquals(FuelLevel.CRITICAL, monitor.update(FuelReading(rangeKm = 75.0), mine))
  }

  @Test
  fun startsFromARememberedLevel() {
    val monitor = LowFuelMonitor(FuelLevel.LOW)
    assertNull(monitor.update(percent(15.0), limits))
    assertEquals(FuelLevel.CRITICAL, monitor.update(percent(9.0), limits))
    monitor.reset()
    assertEquals(FuelLevel.CRITICAL, monitor.update(percent(9.0), limits))
  }

  @Test
  fun manualEstimate() {
    // 50 l tank, 6 l/100 km, filled up, 250 km driven: 15 l burnt.
    val tank = ManualTank(tankLitres = 50.0, consumptionLPer100 = 6.0, levelLitres = 50.0, kmSinceSet = 250.0)
    val reading = tank.estimate()!!
    assertTrue(reading.estimated)
    assertEquals(35.0, tank.litresLeft(), 1e-9)
    assertEquals(70.0, reading.percent!!, 1e-9)
    assertEquals(35.0 / 6.0 * 100.0, reading.rangeKm!!, 1e-9)
    assertNull(reading.lowFlag)
  }

  @Test
  fun manualEstimateNeverGoesBelowEmptyOrAboveFull() {
    val empty = ManualTank(50.0, 6.0, 10.0, 5000.0).estimate()!!
    assertEquals(0.0, empty.percent!!, 0.0)
    assertEquals(0.0, empty.rangeKm!!, 0.0)
    val over = ManualTank(50.0, 6.0, 80.0, 0.0).estimate()!!
    assertEquals(100.0, over.percent!!, 0.0)
    assertEquals(50.0 / 6.0 * 100.0, over.rangeKm!!, 1e-9)
  }

  @Test
  fun manualEstimateRefusesNonsenseSettings() {
    assertNull(ManualTank(0.0, 6.0, 10.0, 0.0).estimate())
    assertNull(ManualTank(50.0, 0.0, 10.0, 0.0).estimate())
    assertNull(ManualTank(50.0, -6.0, 10.0, 0.0).estimate())
    assertNull(ManualTank(50.0, 6.0, Double.NaN, 0.0).estimate())
    assertNull(ManualTank(50.0, 6.0, 10.0, -1.0).estimate())
  }

  @Test
  fun manualEstimateDrivesTheWarning() {
    val monitor = LowFuelMonitor()
    assertNull(monitor.update(ManualTank(50.0, 6.0, 50.0, 600.0).estimate()!!, limits)) // 14 l, 28 %, 233 km
    assertEquals(FuelLevel.LOW, monitor.update(ManualTank(50.0, 6.0, 50.0, 670.0).estimate()!!, limits)) // 9.8 l
    assertEquals(FuelLevel.CRITICAL, monitor.update(ManualTank(50.0, 6.0, 50.0, 760.0).estimate()!!, limits)) // 4.4 l, 73 km -> 8.8 %
    assertNull(monitor.update(ManualTank(50.0, 6.0, 50.0, 0.0).estimate()!!, limits)) // filled up
    assertEquals(FuelLevel.OK, monitor.level)
  }

  @Test
  fun tripMeterCountsDrivingNotJitter() {
    val meter = TripMeter()
    var t = 0L
    assertEquals(0.0, meter.onFix(40.0, -3.7, t), 0.0)
    // Parked: fixes wandering a few metres.
    var total = 0.0
    for (i in 1..50) {
      t += 1000
      total += meter.onFix(40.0 + (i % 3) * 0.00003, -3.7 + (i % 2) * 0.00003, t)
    }
    assertEquals(0.0, total, 0.0)
    // 100 fixes one second apart, 30 m each (108 km/h): 3 km.
    for (i in 1..100) {
      t += 1000
      total += meter.onFix(40.0 + i * 0.0002695, -3.7, t)
    }
    assertEquals(3.0, total, 0.05)
  }

  @Test
  fun tripMeterDropsImpossibleJumpsAndBadFixes() {
    val meter = TripMeter()
    meter.onFix(40.0, -3.7, 0L)
    // 100 km in one second.
    assertEquals(0.0, meter.onFix(40.9, -3.7, 1000L), 0.0)
    // From there on, normal driving counts again.
    assertEquals(0.03, meter.onFix(40.90027, -3.7, 2000L), 0.002)
    // Poor accuracy, NaN, time going backwards.
    assertEquals(0.0, meter.onFix(40.91, -3.7, 3000L, accuracyM = 500f), 0.0)
    assertEquals(0.0, meter.onFix(Double.NaN, -3.7, 4000L), 0.0)
    assertEquals(0.0, meter.onFix(40.9010, -3.7, 1500L), 0.0)
    // After a long gap the straight line is counted.
    meter.reset()
    meter.onFix(40.0, -3.7, 0L)
    assertEquals(11.1, meter.onFix(40.1, -3.7, 3_600_000L), 0.1)
  }
}
