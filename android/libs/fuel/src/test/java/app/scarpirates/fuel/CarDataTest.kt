package app.scarpirates.fuel

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CarDataTest {
  private var now = 1_000_000L

  private class Memory : CarDataMemory {
    var stored: Map<CarItem, CarReading> = emptyMap()
    var saves = 0
    override fun load() = stored
    override fun save(values: Map<CarItem, CarReading>) {
      stored = values
      saves++
    }
  }

  private val memory = Memory()
  private fun hub() = CarDataHub(memory) { now }
  private fun CarDataHub.state(item: CarItem) = view(item).state
  private fun CarDataHub.grantAll() = CarPermission.entries.forEach { setPermission(it, true) }

  @Test
  fun everyItemHasOneOfTheFourAnswers() {
    val hub = hub()
    assertEquals(CarItem.entries.size, hub.snapshot().size)
    // Nothing connected, nothing remembered.
    assertTrue(hub.snapshot().all { it.state == CarItemState.NOT_CONNECTED && it.reading == null })
  }

  @Test
  fun permissionNeededUntilGranted() {
    val hub = hub()
    hub.onSessionStarted(supported = true)
    assertEquals(CarItemState.PERMISSION_NEEDED, hub.state(CarItem.FUEL_PERCENT))
    assertEquals(CarItemState.PERMISSION_NEEDED, hub.state(CarItem.RANGE))
    assertEquals(CarItemState.PERMISSION_NEEDED, hub.state(CarItem.FUEL_TYPES))
    assertEquals(CarItemState.PERMISSION_NEEDED, hub.state(CarItem.SPEED_RAW))
    assertEquals(CarItemState.PERMISSION_NEEDED, hub.state(CarItem.ODOMETER))
    assertEquals(CarItemState.PERMISSION_NEEDED, hub.state(CarItem.CAR_LOCATION))
    // Model, toll card and the motion sensors need none.
    assertEquals(CarItemState.WAITING, hub.state(CarItem.MODEL))
    assertEquals(CarItemState.WAITING, hub.state(CarItem.TOLL_CARD))
    assertEquals(CarItemState.WAITING, hub.state(CarItem.COMPASS))
    hub.setPermission(CarPermission.FUEL, true)
    assertEquals(CarItemState.WAITING, hub.state(CarItem.FUEL_PERCENT))
    assertEquals(CarItemState.PERMISSION_NEEDED, hub.state(CarItem.SPEED_RAW))
    // A refusal later is honoured even if a value was received before.
    hub.onValue(CarItem.FUEL_PERCENT, CarReading(number = 50.0, atMs = now))
    hub.setPermission(CarPermission.FUEL, false)
    assertEquals(CarItemState.PERMISSION_NEEDED, hub.state(CarItem.FUEL_PERCENT))
    assertNull(hub.view(CarItem.FUEL_PERCENT).reading)
  }

  @Test
  fun valuesNotSentAndWaiting() {
    val hub = hub()
    hub.grantAll()
    hub.onSessionStarted(supported = true)
    hub.onValue(CarItem.FUEL_PERCENT, CarReading(number = 62.0, atMs = now))
    hub.onNotSent(CarItem.BATTERY_PERCENT)
    hub.onGroupFailed(CarGroup.SPEED)
    assertEquals(CarItemState.LIVE, hub.state(CarItem.FUEL_PERCENT))
    assertEquals(62.0, hub.view(CarItem.FUEL_PERCENT).reading!!.number!!, 0.0)
    assertEquals(CarItemState.NOT_SENT, hub.state(CarItem.BATTERY_PERCENT))
    assertEquals(CarItemState.NOT_SENT, hub.state(CarItem.SPEED_RAW))
    assertEquals(CarItemState.NOT_SENT, hub.state(CarItem.SPEED_DISPLAY))
    assertEquals(CarItemState.WAITING, hub.state(CarItem.ODOMETER))
    // Asked and nothing came for a while: not sent by this car.
    now += CarDataHub.WAIT_MS + 1
    assertEquals(CarItemState.NOT_SENT, hub.state(CarItem.ODOMETER))
    // "Unavailable right now" after a real value keeps the value.
    hub.onNotSent(CarItem.FUEL_PERCENT)
    assertEquals(CarItemState.LIVE, hub.state(CarItem.FUEL_PERCENT))
    // A late value replaces "not sent".
    hub.onValue(CarItem.ODOMETER, CarReading(number = 123_456_000.0, atMs = now))
    assertEquals(CarItemState.LIVE, hub.state(CarItem.ODOMETER))
  }

  @Test
  fun oldHostWithoutCarDataSaysNotSent() {
    val hub = hub()
    hub.grantAll()
    hub.onSessionStarted(supported = false)
    assertFalse(hub.isHostSupported)
    assertTrue(hub.snapshot().all { it.state == CarItemState.NOT_SENT })
  }

  @Test
  fun lastKnownValuesShowTheirAgeAndAreNeverLive() {
    val hub = hub()
    hub.grantAll()
    hub.onSessionStarted(supported = true)
    hub.onValue(CarItem.FUEL_PERCENT, CarReading(number = 40.0, atMs = now))
    hub.onValue(CarItem.SPEED_RAW, CarReading(number = 27.0, atMs = now))
    assertEquals(0L, hub.view(CarItem.FUEL_PERCENT).ageMs)
    now += 90_000
    // Still the session's value, with its age.
    assertEquals(CarItemState.LIVE, hub.state(CarItem.FUEL_PERCENT))
    assertEquals(90_000L, hub.view(CarItem.FUEL_PERCENT).ageMs)

    hub.onSessionStopped()
    assertFalse(hub.isConnected)
    now += 600_000
    val fuel = hub.view(CarItem.FUEL_PERCENT)
    assertEquals(CarItemState.LAST_KNOWN, fuel.state)
    assertEquals(40.0, fuel.reading!!.number!!, 0.0)
    assertEquals(690_000L, fuel.ageMs)
    // Speed is not worth remembering: it is not shown as if it still held.
    assertEquals(CarItemState.NOT_CONNECTED, hub.state(CarItem.SPEED_RAW))
    assertEquals(CarItemState.NOT_CONNECTED, hub.state(CarItem.ODOMETER))

    // A new app start reads it back from memory, still as last known.
    val restarted = hub()
    assertEquals(CarItemState.LAST_KNOWN, restarted.state(CarItem.FUEL_PERCENT))
    assertFalse(memory.stored.containsKey(CarItem.SPEED_RAW))

    // Reconnected: the old value is shown as last known until the car answers again, never live.
    restarted.grantAll()
    restarted.onSessionStarted(supported = true)
    assertEquals(CarItemState.LAST_KNOWN, restarted.state(CarItem.FUEL_PERCENT))
    restarted.onValue(CarItem.FUEL_PERCENT, CarReading(number = 38.0, atMs = now))
    assertEquals(CarItemState.LIVE, restarted.state(CarItem.FUEL_PERCENT))
    assertEquals(38.0, restarted.view(CarItem.FUEL_PERCENT).reading!!.number!!, 0.0)
  }

  @Test
  fun valuesAfterTheSessionEndedAreIgnored() {
    val hub = hub()
    hub.grantAll()
    hub.onSessionStarted(supported = true)
    hub.onSessionStopped()
    hub.onValue(CarItem.FUEL_PERCENT, CarReading(number = 5.0, atMs = now))
    hub.onNotSent(CarItem.RANGE)
    assertEquals(CarItemState.NOT_CONNECTED, hub.state(CarItem.FUEL_PERCENT))
    hub.onSessionStopped() // twice is harmless
  }

  @Test
  fun fuelReadingForTheWarningIsLiveOnly() {
    val hub = hub()
    hub.grantAll()
    assertNull(hub.liveFuelReading())
    hub.onSessionStarted(supported = true)
    assertNull(hub.liveFuelReading())
    hub.onValue(CarItem.FUEL_PERCENT, CarReading(number = 18.0, atMs = now))
    hub.onValue(CarItem.RANGE, CarReading(number = 95_000.0, atMs = now))
    hub.onValue(CarItem.ENERGY_LOW, CarReading(flag = true, atMs = now))
    val reading = hub.liveFuelReading()!!
    assertEquals(18.0, reading.percent!!, 0.0)
    assertEquals(95.0, reading.rangeKm!!, 1e-9)
    assertEquals(true, reading.lowFlag)
    assertFalse(reading.estimated)
    hub.onSessionStopped()
    // Remembered values must never warn (or silence a warning) as if they were current.
    assertNull(hub.liveFuelReading())
  }

  @Test
  fun electricCarUsesItsBattery() {
    val hub = hub()
    hub.grantAll()
    hub.onSessionStarted(supported = true)
    hub.onNotSent(CarItem.FUEL_PERCENT)
    hub.onValue(CarItem.BATTERY_PERCENT, CarReading(number = 33.0, atMs = now))
    assertEquals(33.0, hub.liveFuelReading()!!.percent!!, 0.0)
  }

  @Test
  fun listenersAreToldAndBrokenMemoryIsHarmless() {
    val broken = object : CarDataMemory {
      override fun load(): Map<CarItem, CarReading> = throw IllegalStateException("corrupt")
      override fun save(values: Map<CarItem, CarReading>) = throw IllegalStateException("disk full")
    }
    val hub = CarDataHub(broken) { now }
    var calls = 0
    val listener = CarDataHub.Listener { calls++ }
    hub.addListener(listener)
    hub.grantAll()
    hub.onSessionStarted(supported = true)
    hub.onValue(CarItem.MAKE, CarReading(text = "SEAT", atMs = now))
    hub.onSessionStopped()
    assertTrue(calls >= 3)
    assertEquals(CarItemState.LAST_KNOWN, hub.state(CarItem.MAKE))
    hub.removeListener(listener)
    val before = calls
    hub.onSessionStarted(supported = true)
    assertEquals(before, calls)
    // No memory at all also works.
    CarDataHub(null) { now }.apply {
      onSessionStarted(true)
      onValue(CarItem.MAKE, CarReading(text = "X", atMs = now))
      onSessionStopped()
    }
  }

  @Test
  fun permissionNames() {
    assertEquals(
      listOf(
        "com.google.android.gms.permission.CAR_FUEL",
        "com.google.android.gms.permission.CAR_SPEED",
        "com.google.android.gms.permission.CAR_MILEAGE",
      ),
      CarPermission.CAR_DATA,
    )
  }
}
