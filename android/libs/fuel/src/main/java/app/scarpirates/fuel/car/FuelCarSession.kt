package app.scarpirates.fuel.car

import androidx.car.app.AppManager
import androidx.car.app.CarContext
import androidx.car.app.CarToast
import androidx.car.app.ScreenManager
import androidx.car.app.model.Action
import androidx.car.app.model.Alert
import androidx.car.app.model.CarText
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import app.scarpirates.fuel.FuelCenter
import app.scarpirates.fuel.FuelText
import app.scarpirates.fuel.LowFuelWarning
import app.scarpirates.fuel.R

/**
 * The fuel side of one Android Auto session: reads the car while the session lives and shows
 * the low-fuel warning on the car screen. Added to the session's lifecycle with one line.
 */
class FuelCarSession(private val carContext: CarContext) : DefaultLifecycleObserver {
  // Built in onCreate: inside the session constructor the car context is not attached yet.
  private var reader: CarDataReader? = null
  private val warningListener = FuelCenter.WarningListener { warning -> show(warning) }

  override fun onCreate(owner: LifecycleOwner) {
    try {
      current = this
      reader = CarDataReader(carContext).also { it.start() }
      FuelCenter.addWarningListener(warningListener)
    } catch (_: RuntimeException) {
      // Car data is an extra: the session must start without it.
    }
  }

  override fun onDestroy(owner: LifecycleOwner) {
    try {
      FuelCenter.removeWarningListener(warningListener)
      reader?.stop()
      reader = null
    } catch (_: RuntimeException) {
    } finally {
      if (current === this) current = null
    }
  }

  fun askPermissions() {
    reader?.ask()
  }

  private fun show(warning: LowFuelWarning) {
    try {
      val title = FuelText.title(carContext, warning)
      val level = FuelText.level(carContext, warning.reading)
      val screens = carContext.getCarService(ScreenManager::class.java)
      // Alerts exist from Car API level 5 and only over the navigation template.
      if (carContext.carAppApiLevel >= 5 && screens.top.marker == NAVIGATION_MARKER) {
        val stations = Action.Builder()
          .setTitle(carContext.getString(R.string.fuel_action_stations))
          .setOnClickListener { screens.push(CarStationsScreen(carContext, null)) }
          .build()
        val alert = Alert.Builder(ALERT_ID, CarText.create(title), ALERT_MS).addAction(stations)
        if (level.isNotEmpty()) alert.setSubtitle(CarText.create(level))
        carContext.getCarService(AppManager::class.java).showAlert(alert.build())
      } else {
        CarToast.makeText(carContext, if (level.isEmpty()) title else "$title: $level", CarToast.LENGTH_LONG).show()
      }
    } catch (_: RuntimeException) {
      // The spoken warning has run; a host that refuses the alert costs only the picture.
    }
  }

  companion object {
    /** Marker of the guidance screen in the car module. */
    private const val NAVIGATION_MARKER = "NavigationScreen"
    private const val ALERT_ID = 0x5CA2F
    private const val ALERT_MS = 12_000L

    /** The running session, for screens that need to ask for permissions. Main thread. */
    @JvmStatic
    var current: FuelCarSession? = null
      private set
  }
}
