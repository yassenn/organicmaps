package app.scarpirates.fuel

import java.util.concurrent.CopyOnWriteArraySet

/** Car data requests that are answered (and permitted) together. */
enum class CarGroup(val permission: CarPermission?) {
  MODEL(null),
  ENERGY_PROFILE(CarPermission.FUEL),
  ENERGY_LEVEL(CarPermission.FUEL),
  SPEED(CarPermission.SPEED),
  MILEAGE(CarPermission.MILEAGE),
  TOLL(null),
  EV_STATUS(null),
  COMPASS(null),
  ACCELEROMETER(null),
  GYROSCOPE(null),
  CAR_LOCATION(CarPermission.LOCATION),
}

/** Android permissions guarding car data. [id] is the manifest name. */
enum class CarPermission(val id: String) {
  FUEL("com.google.android.gms.permission.CAR_FUEL"),
  SPEED("com.google.android.gms.permission.CAR_SPEED"),
  MILEAGE("com.google.android.gms.permission.CAR_MILEAGE"),
  LOCATION("android.permission.ACCESS_FINE_LOCATION");

  companion object {
    /** The three asked for car data; location is the app's own and asked elsewhere. */
    @JvmField
    val CAR_DATA: List<String> = listOf(FUEL.id, SPEED.id, MILEAGE.id)
  }
}

/** Every value Android Auto can hand to an app (androidx.car.app hardware API). */
enum class CarItem(val group: CarGroup, /** Kept after the session so it can be shown as last known. */ val remembered: Boolean) {
  MAKE(CarGroup.MODEL, true),
  MODEL(CarGroup.MODEL, true),
  YEAR(CarGroup.MODEL, true),
  FUEL_TYPES(CarGroup.ENERGY_PROFILE, true),
  EV_CONNECTORS(CarGroup.ENERGY_PROFILE, true),
  FUEL_PERCENT(CarGroup.ENERGY_LEVEL, true),
  BATTERY_PERCENT(CarGroup.ENERGY_LEVEL, true),
  ENERGY_LOW(CarGroup.ENERGY_LEVEL, true),
  RANGE(CarGroup.ENERGY_LEVEL, true),
  SPEED_RAW(CarGroup.SPEED, false),
  SPEED_DISPLAY(CarGroup.SPEED, false),
  ODOMETER(CarGroup.MILEAGE, true),
  TOLL_CARD(CarGroup.TOLL, true),
  EV_PORT_OPEN(CarGroup.EV_STATUS, false),
  EV_PORT_CONNECTED(CarGroup.EV_STATUS, false),
  COMPASS(CarGroup.COMPASS, false),
  ACCELEROMETER(CarGroup.ACCELEROMETER, false),
  GYROSCOPE(CarGroup.GYROSCOPE, false),
  CAR_LOCATION(CarGroup.CAR_LOCATION, false),
}

/** A value as the car sent it, in SI units: metres, metres per second, percent, degrees. */
data class CarReading(
  val number: Double? = null,
  val text: String? = null,
  val flag: Boolean? = null,
  val list: List<Double>? = null,
  /** Wall-clock time this app received it. */
  val atMs: Long,
)

enum class CarItemState {
  /** Sent by the car in the running Android Auto session. */
  LIVE,

  /** From an earlier session (or before the car went quiet): shown with its age, never as live. */
  LAST_KNOWN,

  /** Connected, asked, no answer yet. */
  WAITING,
  NOT_SENT,
  PERMISSION_NEEDED,
  NOT_CONNECTED,
}

class CarItemView(val item: CarItem, val state: CarItemState, val reading: CarReading?, val ageMs: Long?)

/** Keeps remembered values between app starts. Values never leave the device. */
interface CarDataMemory {
  fun load(): Map<CarItem, CarReading>
  fun save(values: Map<CarItem, CarReading>)
}

/**
 * The one place car data lives. The Android Auto session writes into it; the phone screen, the
 * car screen and the low-fuel check read from it. Thread-safe; listeners are called on the
 * thread that delivered the change.
 *
 * What a screen shows for each item is decided by [snapshot]:
 * the value, "Not sent by this car", "Permission needed" or "Connect to Android Auto".
 */
class CarDataHub(private val memory: CarDataMemory?, private val clock: () -> Long) {
  fun interface Listener {
    fun onCarDataChanged()
  }

  private val lock = Any()
  private val listeners = CopyOnWriteArraySet<Listener>()
  private val session = HashMap<CarItem, CarReading>()
  private val notSent = HashSet<CarItem>()
  private val granted = HashSet<CarPermission>()
  private var lastKnown: MutableMap<CarItem, CarReading>? = null
  private var connected = false
  private var hostSupported = true
  private var sessionStartMs = 0L
  private var lastSaveMs = 0L

  fun addListener(listener: Listener) {
    listeners.add(listener)
  }

  fun removeListener(listener: Listener) {
    listeners.remove(listener)
  }

  val isConnected: Boolean get() = synchronized(lock) { connected }

  /** False when the Android Auto on this phone or car is too old to share car data at all. */
  val isHostSupported: Boolean get() = synchronized(lock) { hostSupported }

  /** Android Auto session started. [supported] is false when the host has no car hardware API. */
  fun onSessionStarted(supported: Boolean) {
    synchronized(lock) {
      connected = true
      hostSupported = supported
      sessionStartMs = clock()
      session.clear()
      notSent.clear()
    }
    notifyChanged()
  }

  fun onSessionStopped() {
    synchronized(lock) {
      if (!connected) return
      connected = false
      remember()
      persist(force = true)
      session.clear()
      notSent.clear()
    }
    notifyChanged()
  }

  fun setPermission(permission: CarPermission, isGranted: Boolean) {
    val changed = synchronized(lock) { if (isGranted) granted.add(permission) else granted.remove(permission) }
    if (changed) notifyChanged()
  }

  /** A value arrived. */
  fun onValue(item: CarItem, reading: CarReading) {
    synchronized(lock) {
      if (!connected) return
      session[item] = reading
      notSent.remove(item)
      if (item.remembered) {
        known()[item] = reading
        persist(force = false)
      }
    }
    notifyChanged()
  }

  /** The car answered that it does not have this value (unimplemented, unavailable, unknown). */
  fun onNotSent(item: CarItem) {
    val changed = synchronized(lock) {
      if (!connected) return
      // A value that did arrive earlier in this session stays: "unavailable right now" is not "never".
      if (session.containsKey(item)) false else notSent.add(item)
    }
    if (changed) notifyChanged()
  }

  /** Asking for the whole group failed (old host, refused by the car). */
  fun onGroupFailed(group: CarGroup) {
    for (item in CarItem.entries) if (item.group == group) onNotSent(item)
  }

  fun snapshot(): List<CarItemView> = synchronized(lock) {
    val now = clock()
    CarItem.entries.map { view(it, now) }
  }

  fun view(item: CarItem): CarItemView = synchronized(lock) { view(item, clock()) }

  /**
   * Fuel state from the car, only from values sent in the running session: a level remembered
   * from an earlier drive must never trigger or silence a warning. Null when the car gives none.
   */
  fun liveFuelReading(): FuelReading? = synchronized(lock) {
    if (!connected) return null
    val fuel = session[CarItem.FUEL_PERCENT]?.number
    val battery = session[CarItem.BATTERY_PERCENT]?.number
    val range = session[CarItem.RANGE]?.number
    val low = session[CarItem.ENERGY_LOW]?.flag
    // A combustion or hybrid car reports fuel; a pure electric one only its battery.
    val percent = fuel ?: battery
    if (percent == null && range == null && low == null) null
    else FuelReading(percent = percent, rangeKm = range?.let { it / 1000.0 }, lowFlag = low, estimated = false)
  }

  private fun view(item: CarItem, now: Long): CarItemView {
    val old = known()[item]
    if (!connected) {
      return if (old != null) CarItemView(item, CarItemState.LAST_KNOWN, old, age(old, now))
      else CarItemView(item, CarItemState.NOT_CONNECTED, null, null)
    }
    val permission = item.group.permission
    if (permission != null && permission !in granted) return CarItemView(item, CarItemState.PERMISSION_NEEDED, null, null)
    val live = session[item]
    if (live != null) return CarItemView(item, CarItemState.LIVE, live, age(live, now))
    if (!hostSupported || item in notSent) return CarItemView(item, CarItemState.NOT_SENT, null, null)
    if (now - sessionStartMs < WAIT_MS && now >= sessionStartMs) {
      return if (old != null) CarItemView(item, CarItemState.LAST_KNOWN, old, age(old, now))
      else CarItemView(item, CarItemState.WAITING, null, null)
    }
    // Asked, and nothing came: for the driver that is the same as "this car does not send it".
    return CarItemView(item, CarItemState.NOT_SENT, null, null)
  }

  private fun age(reading: CarReading, now: Long): Long = Math.max(0L, now - reading.atMs)

  private fun known(): MutableMap<CarItem, CarReading> {
    lastKnown?.let { return it }
    val loaded = HashMap<CarItem, CarReading>()
    try {
      memory?.load()?.let { loaded.putAll(it.filterKeys { item -> item.remembered }) }
    } catch (_: RuntimeException) {
      // Unreadable memory only loses "last known" values.
    }
    lastKnown = loaded
    return loaded
  }

  private fun remember() {
    val map = known()
    for ((item, reading) in session) if (item.remembered) map[item] = reading
  }

  private fun persist(force: Boolean) {
    val now = clock()
    if (!force && now - lastSaveMs < SAVE_EVERY_MS && now >= lastSaveMs) return
    lastSaveMs = now
    try {
      memory?.save(HashMap(known()))
    } catch (_: RuntimeException) {
    }
  }

  private fun notifyChanged() {
    for (listener in listeners) listener.onCarDataChanged()
  }

  companion object {
    /** How long after connecting a silent item still reads "waiting". */
    const val WAIT_MS = 15_000L
    private const val SAVE_EVERY_MS = 60_000L
  }
}
