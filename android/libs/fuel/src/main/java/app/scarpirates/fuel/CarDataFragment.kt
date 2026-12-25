package app.scarpirates.fuel

import android.content.pm.PackageManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.view.View
import android.widget.EditText
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.core.content.ContextCompat

/**
 * Everything the car sends through Android Auto, one row per value. A row says the value, or
 * why there is none. Values from an earlier drive carry their age and are never shown as live.
 */
class CarDataFragment : FuelPage() {
  private val handler = Handler(Looper.getMainLooper())
  private var renderQueued = false
  private val hubListener = CarDataHub.Listener { handler.post { queueRender() } }
  private val tick = object : Runnable {
    override fun run() {
      render()
      handler.postDelayed(this, TICK_MS)
    }
  }
  private val askPermissions = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
    context?.let { CarPermissions.sync(it) }
    render()
  }

  override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
    super.onViewCreated(view, savedInstanceState)
    toolbarAction(R.string.fuel_action_settings) { FuelActivity.open(requireContext(), FuelActivity.PAGE_SETTINGS) }
  }

  override fun onStart() {
    super.onStart()
    CarPermissions.sync(requireContext())
    FuelCenter.hub.addListener(hubListener)
    handler.post(tick)
  }

  override fun onStop() {
    FuelCenter.hub.removeListener(hubListener)
    handler.removeCallbacksAndMessages(null)
    renderQueued = false
    super.onStop()
  }

  /** Sensors arrive every second or faster; redraw at most twice a second. */
  private fun queueRender() {
    if (renderQueued) return
    renderQueued = true
    handler.postDelayed({
      renderQueued = false
      render()
    }, 500)
  }

  private fun render() {
    val context = context ?: return
    if (!hasView) return
    val hub = FuelCenter.hub
    val views = hub.snapshot().associateBy { it.item }
    clear()

    if (!hub.isConnected) note(getString(R.string.fuel_car_connect_note))
    else if (!hub.isHostSupported) note(getString(R.string.fuel_car_old_host))

    val missing = CarPermission.CAR_DATA.filter { ContextCompat.checkSelfPermission(context, it) != PackageManager.PERMISSION_GRANTED }
    if (missing.isNotEmpty()) {
      note(getString(R.string.fuel_car_allow_note))
      button(getString(R.string.fuel_car_allow)) {
        try {
          askPermissions.launch(missing.toTypedArray())
        } catch (_: RuntimeException) {
        }
      }
    }

    section(R.string.fuel_car_section_energy, views, CarItem.FUEL_PERCENT, CarItem.BATTERY_PERCENT, CarItem.ENERGY_LOW, CarItem.RANGE)
    manualSection()
    section(R.string.fuel_car_section_car, views, CarItem.MAKE, CarItem.MODEL, CarItem.YEAR, CarItem.FUEL_TYPES, CarItem.EV_CONNECTORS)
    section(
      R.string.fuel_car_section_driving, views,
      CarItem.SPEED_RAW, CarItem.SPEED_DISPLAY, CarItem.ODOMETER, CarItem.TOLL_CARD, CarItem.EV_PORT_OPEN, CarItem.EV_PORT_CONNECTED,
    )
    section(R.string.fuel_car_section_sensors, views, CarItem.COMPASS, CarItem.ACCELEROMETER, CarItem.GYROSCOPE, CarItem.CAR_LOCATION)

    header(getString(R.string.fuel_car_section_missing))
    note(getString(R.string.fuel_car_missing_note))
    note(getString(R.string.fuel_car_private_note))
  }

  private fun section(title: Int, views: Map<CarItem, CarItemView>, vararg items: CarItem) {
    val context = context ?: return
    header(getString(title))
    for (item in items) {
      val view = views[item] ?: continue
      row(FuelText.carLabel(context, item), FuelText.carValue(context, view), null, null, null)
    }
  }

  private fun manualSection() {
    val context = context ?: return
    val settings = FuelSettings(context)
    header(getString(R.string.fuel_car_section_manual))
    if (!settings.isManualEnabled) {
      note(getString(R.string.fuel_manual_off_note))
      button(getString(R.string.fuel_title_settings)) { FuelActivity.open(context, FuelActivity.PAGE_SETTINGS) }
      return
    }
    if (settings.tankLitres == null || settings.consumption == null) {
      note(getString(R.string.fuel_manual_needs_setup))
      button(getString(R.string.fuel_title_settings)) { FuelActivity.open(context, FuelActivity.PAGE_SETTINGS) }
      return
    }
    if (FuelCenter.hub.liveFuelReading() != null) note(getString(R.string.fuel_manual_car_wins))
    val estimate = FuelCenter.manualEstimate()
    row(
      getString(R.string.fuel_estimated),
      if (estimate == null) getString(R.string.fuel_manual_level_none) else FuelText.level(context, estimate.copy(estimated = false)),
      null, null, null,
    )
    button(getString(R.string.fuel_manual_filled)) {
      FuelCenter.setManualLevel(100.0)
      render()
    }
    button(getString(R.string.fuel_manual_set_level)) { askLevel() }
  }

  private fun askLevel() {
    val context = context ?: return
    val input = EditText(context)
    input.inputType = InputType.TYPE_CLASS_NUMBER
    input.hint = "0–100"
    AlertDialog.Builder(context)
      .setTitle(R.string.fuel_manual_level_title)
      .setView(input)
      .setNegativeButton(R.string.fuel_cancel, null)
      .setPositiveButton(R.string.fuel_save) { _, _ ->
        val percent = input.text.toString().trim().toDoubleOrNull()
        if (percent != null && percent in 0.0..100.0) {
          FuelCenter.setManualLevel(percent)
          render()
        }
      }
      .show()
  }

  private companion object {
    const val TICK_MS = 5_000L
  }
}

/** Tells the car data hub which car permissions the driver has granted. */
object CarPermissions {
  @JvmStatic
  fun sync(context: android.content.Context) {
    for (permission in CarPermission.entries) {
      val granted = try {
        ContextCompat.checkSelfPermission(context, permission.id) == PackageManager.PERMISSION_GRANTED
      } catch (_: RuntimeException) {
        false
      }
      FuelCenter.hub.setPermission(permission, granted)
    }
  }

  @JvmStatic
  fun missing(context: android.content.Context): List<String> =
    CarPermission.CAR_DATA.filter { ContextCompat.checkSelfPermission(context, it) != PackageManager.PERMISSION_GRANTED }
}
