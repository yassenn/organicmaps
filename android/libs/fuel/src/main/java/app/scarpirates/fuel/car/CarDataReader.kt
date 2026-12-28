package app.scarpirates.fuel.car

import android.annotation.SuppressLint
import android.os.Handler
import android.os.Looper
import androidx.car.app.CarContext
import androidx.car.app.hardware.CarHardwareManager
import androidx.car.app.hardware.common.CarValue
import androidx.car.app.hardware.common.OnCarDataAvailableListener
import androidx.car.app.hardware.info.Accelerometer
import androidx.car.app.hardware.info.CarHardwareLocation
import androidx.car.app.hardware.info.CarInfo
import androidx.car.app.hardware.info.CarSensors
import androidx.car.app.hardware.info.Compass
import androidx.car.app.hardware.info.EnergyLevel
import androidx.car.app.hardware.info.EnergyProfile
import androidx.car.app.hardware.info.EvStatus
import androidx.car.app.hardware.info.Gyroscope
import androidx.car.app.hardware.info.Mileage
import androidx.car.app.hardware.info.Model
import androidx.car.app.hardware.info.Speed
import androidx.car.app.hardware.info.TollCard
import androidx.core.content.ContextCompat
import app.organicmaps.sdk.location.CarSpeed
import app.scarpirates.fuel.CarGroup
import app.scarpirates.fuel.CarItem
import app.scarpirates.fuel.CarPermission
import app.scarpirates.fuel.CarPermissions
import app.scarpirates.fuel.CarReading
import app.scarpirates.fuel.FuelCenter
import app.scarpirates.fuel.FuelSettings

/**
 * Reads everything Android Auto hands to an app and writes it into the car data hub. Every
 * request is optional: an old host, a refused permission or a car that sends nothing leaves the
 * matching rows saying so, and never reaches navigation.
 *
 * Main thread only; the car's answers are delivered on the main executor.
 */
class CarDataReader(private val carContext: CarContext) {
  private val hub = FuelCenter.hub
  private val handler = Handler(Looper.getMainLooper())
  private val executor = ContextCompat.getMainExecutor(carContext)
  private var info: CarInfo? = null
  private var sensors: CarSensors? = null
  private val subscribed = HashSet<CarGroup>()
  private var started = false

  private val energyLevel = OnCarDataAvailableListener<EnergyLevel> { level ->
    number(CarItem.FUEL_PERCENT, level.fuelPercent)
    number(CarItem.BATTERY_PERCENT, level.batteryPercent)
    flag(CarItem.ENERGY_LOW, level.energyIsLow)
    number(CarItem.RANGE, level.rangeRemainingMeters)
  }
  private val speed = OnCarDataAvailableListener<Speed> { value ->
    number(CarItem.SPEED_RAW, value.rawSpeedMetersPerSecond)
    number(CarItem.SPEED_DISPLAY, value.displaySpeedMetersPerSecond)
    CarSpeed.set(speedOf(value.rawSpeedMetersPerSecond) ?: speedOf(value.displaySpeedMetersPerSecond))
  }
  private val mileage = OnCarDataAvailableListener<Mileage> { value -> number(CarItem.ODOMETER, value.odometerMeters) }
  private val toll = OnCarDataAvailableListener<TollCard> { value -> number(CarItem.TOLL_CARD, value.cardState) }

  @SuppressLint("UnsafeOptInUsageError")
  private val evStatus = OnCarDataAvailableListener<EvStatus> { value ->
    flag(CarItem.EV_PORT_OPEN, value.evChargePortOpen)
    flag(CarItem.EV_PORT_CONNECTED, value.evChargePortConnected)
  }
  private val compass = OnCarDataAvailableListener<Compass> { value -> list(CarItem.COMPASS, value.orientations) }
  private val accelerometer = OnCarDataAvailableListener<Accelerometer> { value -> list(CarItem.ACCELEROMETER, value.forces) }
  private val gyroscope = OnCarDataAvailableListener<Gyroscope> { value -> list(CarItem.GYROSCOPE, value.rotations) }
  private val carLocation = OnCarDataAvailableListener<CarHardwareLocation> { value ->
    val location = value.location
    val fix = location.value
    if (location.status == CarValue.STATUS_SUCCESS && fix != null) {
      hub.onValue(CarItem.CAR_LOCATION, CarReading(list = listOf(fix.latitude, fix.longitude), atMs = now()))
    } else {
      hub.onNotSent(CarItem.CAR_LOCATION)
    }
  }

  fun start() {
    if (started) return
    started = true
    CarPermissions.sync(carContext)
    val manager = try {
      // Car hardware needs Car API level 3; an older host throws here.
      if (carContext.carAppApiLevel >= 3) carContext.getCarService(CarHardwareManager::class.java) else null
    } catch (_: RuntimeException) {
      null
    }
    hub.onSessionStarted(manager != null)
    if (manager == null) return
    info = attempt { manager.carInfo }
    sensors = attempt { manager.carSensors }
    subscribe()
    handler.postDelayed({ askOnce() }, ASK_DELAY_MS)
  }

  fun stop() {
    if (!started) return
    started = false
    handler.removeCallbacksAndMessages(null)
    unsubscribe()
    CarSpeed.set(null)
    info = null
    sensors = null
    hub.onSessionStopped()
  }

  /** The driver granted or refused something: pick up what is now allowed. */
  fun onPermissionsChanged() {
    if (!started) return
    CarPermissions.sync(carContext)
    subscribe()
  }

  /** Puts the permission question once per install; afterwards only the "Allow" rows ask. */
  private fun askOnce() {
    if (!started) return
    val settings = FuelSettings(carContext)
    if (settings.permissionAsked) return
    val missing = CarPermissions.missing(carContext)
    if (missing.isEmpty()) return
    // The question shows on the phone: never while the car is moving. Try again when it may have stopped.
    val speed = FuelCenter.lastLocation()?.takeIf { it.hasSpeed() }?.speed
    if (speed == null || speed > STANDSTILL_MPS) {
      handler.postDelayed({ askOnce() }, ASK_RETRY_MS)
      return
    }
    settings.permissionAsked = true
    ask()
  }

  /** Shows the permission question (on the phone screen for Android Auto). */
  fun ask() {
    val missing = CarPermissions.missing(carContext)
    if (missing.isEmpty()) {
      onPermissionsChanged()
      return
    }
    try {
      carContext.requestPermissions(missing) { _, _ -> onPermissionsChanged() }
    } catch (_: RuntimeException) {
      // The host cannot show the question now; the "Allow car data" rows stay.
    }
  }

  @SuppressLint("UnsafeOptInUsageError", "MissingPermission")
  private fun subscribe() {
    val carInfo = info
    val carSensors = sensors
    for (group in CarGroup.entries) {
      if (group in subscribed) continue
      val permission = group.permission
      if (permission != null && !granted(permission)) continue
      try {
        when (group) {
          CarGroup.MODEL -> carInfo?.fetchModel(executor) { model: Model ->
            text(CarItem.MAKE, model.manufacturer)
            text(CarItem.MODEL, model.name)
            number(CarItem.YEAR, model.year)
          }
          CarGroup.ENERGY_PROFILE -> carInfo?.fetchEnergyProfile(executor) { profile: EnergyProfile ->
            codes(CarItem.FUEL_TYPES, profile.fuelTypes)
            codes(CarItem.EV_CONNECTORS, profile.evConnectorTypes)
          }
          CarGroup.ENERGY_LEVEL -> carInfo?.addEnergyLevelListener(executor, energyLevel)
          CarGroup.SPEED -> carInfo?.addSpeedListener(executor, speed)
          CarGroup.MILEAGE -> carInfo?.addMileageListener(executor, mileage)
          CarGroup.TOLL -> carInfo?.addTollListener(executor, toll)
          CarGroup.EV_STATUS -> carInfo?.addEvStatusListener(executor, evStatus)
          CarGroup.COMPASS -> carSensors?.addCompassListener(CarSensors.UPDATE_RATE_NORMAL, executor, compass)
          CarGroup.ACCELEROMETER -> carSensors?.addAccelerometerListener(CarSensors.UPDATE_RATE_NORMAL, executor, accelerometer)
          CarGroup.GYROSCOPE -> carSensors?.addGyroscopeListener(CarSensors.UPDATE_RATE_NORMAL, executor, gyroscope)
          CarGroup.CAR_LOCATION -> carSensors?.addCarHardwareLocationListener(CarSensors.UPDATE_RATE_NORMAL, executor, carLocation)
        }
        subscribed.add(group)
      } catch (_: RuntimeException) {
        hub.onGroupFailed(group)
      }
    }
  }

  @SuppressLint("UnsafeOptInUsageError")
  private fun unsubscribe() {
    val carInfo = info
    val carSensors = sensors
    for (group in subscribed) {
      try {
        when (group) {
          CarGroup.ENERGY_LEVEL -> carInfo?.removeEnergyLevelListener(energyLevel)
          CarGroup.SPEED -> carInfo?.removeSpeedListener(speed)
          CarGroup.MILEAGE -> carInfo?.removeMileageListener(mileage)
          CarGroup.TOLL -> carInfo?.removeTollListener(toll)
          CarGroup.EV_STATUS -> carInfo?.removeEvStatusListener(evStatus)
          CarGroup.COMPASS -> carSensors?.removeCompassListener(compass)
          CarGroup.ACCELEROMETER -> carSensors?.removeAccelerometerListener(accelerometer)
          CarGroup.GYROSCOPE -> carSensors?.removeGyroscopeListener(gyroscope)
          CarGroup.CAR_LOCATION -> carSensors?.removeCarHardwareLocationListener(carLocation)
          CarGroup.MODEL, CarGroup.ENERGY_PROFILE -> Unit // one-off fetches
        }
      } catch (_: RuntimeException) {
      }
    }
    subscribed.clear()
  }

  private fun granted(permission: CarPermission): Boolean = try {
    ContextCompat.checkSelfPermission(carContext, permission.id) == android.content.pm.PackageManager.PERMISSION_GRANTED
  } catch (_: RuntimeException) {
    false
  }

  private fun now(): Long = System.currentTimeMillis()

  private fun <T> attempt(block: () -> T): T? = try {
    block()
  } catch (_: RuntimeException) {
    null
  }

  private fun number(item: CarItem, value: CarValue<out Number>) {
    val number = value.value?.toDouble()
    if (value.status == CarValue.STATUS_SUCCESS && number != null && number.isFinite()) {
      hub.onValue(item, CarReading(number = number, atMs = now()))
    } else {
      hub.onNotSent(item)
    }
  }

  private fun speedOf(value: CarValue<Float>): Float? = value.value.takeIf { value.status == CarValue.STATUS_SUCCESS }

  private fun text(item: CarItem, value: CarValue<String>) {
    val text = value.value?.trim()
    if (value.status == CarValue.STATUS_SUCCESS && !text.isNullOrEmpty()) hub.onValue(item, CarReading(text = text, atMs = now()))
    else hub.onNotSent(item)
  }

  private fun flag(item: CarItem, value: CarValue<Boolean>) {
    val flag = value.value
    if (value.status == CarValue.STATUS_SUCCESS && flag != null) hub.onValue(item, CarReading(flag = flag, atMs = now()))
    else hub.onNotSent(item)
  }

  private fun list(item: CarItem, value: CarValue<List<Float>>) {
    val values = value.value
    if (value.status == CarValue.STATUS_SUCCESS && !values.isNullOrEmpty()) {
      hub.onValue(item, CarReading(list = values.map { it.toDouble() }, atMs = now()))
    } else {
      hub.onNotSent(item)
    }
  }

  private fun codes(item: CarItem, value: CarValue<List<Int>>) {
    val values = value.value
    if (value.status == CarValue.STATUS_SUCCESS && !values.isNullOrEmpty()) {
      hub.onValue(item, CarReading(list = values.map { it.toDouble() }, atMs = now()))
    } else {
      hub.onNotSent(item)
    }
  }

  private companion object {
    const val ASK_DELAY_MS = 3_000L
    const val ASK_RETRY_MS = 30_000L
    const val STANDSTILL_MPS = 0.5f
  }
}
