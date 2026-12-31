package app.organicmaps.car

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.car.app.AppManager
import androidx.car.app.CarContext
import androidx.car.app.CarToast
import androidx.car.app.ScreenManager
import androidx.car.app.model.Alert
import androidx.car.app.model.CarText
import androidx.car.app.versioning.CarAppApiLevels
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import app.organicmaps.R
import app.organicmaps.car.screens.FreeDriveScreen
import app.organicmaps.car.screens.MapScreen
import app.organicmaps.car.screens.NavigationScreen
import app.organicmaps.settings.DrivingNames
import app.scarpirates.drive.DrivingHabitsService
import app.scarpirates.drive.Nickname
import app.scarpirates.fuel.FuelCenter
import app.scarpirates.hazards.HazardAlertService
import app.scarpirates.trucks.TruckLimits

/**
 * A new driving nickname on the car's screen: once, for some seconds, never spoken and without buttons.
 * [DrivingHabitsService] says when, which is only while the car stands still. Any warning goes first.
 */
class NicknameCarAlert(private val carContext: CarContext) : DefaultLifecycleObserver {
    private val handler = Handler(Looper.getMainLooper())
    private val retry = Runnable { update() }
    private val habitsListener = DrivingHabitsService.Listener { update() }
    private val radarListener = HazardAlertService.WarningListener { update() }
    private val fuelListener = FuelCenter.WarningListener { onOtherAlert() }
    private val truckListener =
        TruckLimits.WarningListener { if (TruckLimits.currentWarning != null) onOtherAlert() }

    private var isStarted = false
    private var shown: Nickname? = null
    private var shownAtMs = 0L
    private var otherAlertAtMs: Long? = null

    override fun onCreate(owner: LifecycleOwner) {
        DrivingHabitsService.addListener(habitsListener)
        HazardAlertService.addWarningListener(radarListener)
        FuelCenter.addWarningListener(fuelListener)
        TruckLimits.addWarningListener(truckListener)
        DrivingHabitsService.onCarConnected(true)
    }

    /** While another app is on the car's screen the nickname waits. */
    override fun onStart(owner: LifecycleOwner) {
        isStarted = true
        update()
    }

    override fun onStop(owner: LifecycleOwner) {
        isStarted = false
        handler.removeCallbacks(retry)
    }

    override fun onDestroy(owner: LifecycleOwner) {
        DrivingHabitsService.removeListener(habitsListener)
        HazardAlertService.removeWarningListener(radarListener)
        FuelCenter.removeWarningListener(fuelListener)
        TruckLimits.removeWarningListener(truckListener)
        DrivingHabitsService.onCarConnected(false)
    }

    private fun onOtherAlert() {
        otherAlertAtMs = SystemClock.elapsedRealtime()
        update()
    }

    /** The one place that decides whether the car's screen is taken. */
    private fun isSomethingElseUp() = HazardAlertService.currentWarning != null ||
        otherAlertAtMs?.let { SystemClock.elapsedRealtime() - it < OTHER_ALERT_MS } == true

    private fun update() {
        shown?.let {
            if (SystemClock.elapsedRealtime() - shownAtMs >= ALERT_MS) {
                shown = null
            } else if (!DrivingHabitsService.isCarCardKept(it) || isSomethingElseUp()) {
                shown = null
                dismiss()
            }
        }
        if (!isStarted || shown != null) return
        val nickname = DrivingHabitsService.carCard ?: return
        if (isSomethingElseUp()) {
            handler.removeCallbacks(retry)
            handler.postDelayed(retry, OTHER_ALERT_MS)
            return
        }
        try {
            show(nickname)
        } catch (_: RuntimeException) {
            // A host that refuses it, or no screen yet: it waits for the next chance.
            shown = null
            return
        }
        DrivingHabitsService.onCarCardShown()
    }

    private fun show(nickname: Nickname) {
        val name = carContext.getString(DrivingNames.name(nickname))
        if (carContext.carAppApiLevel < CarAppApiLevels.LEVEL_5 || !isNavigationTemplateOnTop()) {
            val text = carContext.getString(R.string.driving_nickname_card_first) + ": " + name
            CarToast.makeText(carContext, text, CarToast.LENGTH_LONG).show()
            return
        }
        val alert = Alert.Builder(ALERT_ID, CarText.create(name), ALERT_MS)
            .setSubtitle(CarText.create(carContext.getString(DrivingNames.line(nickname))))
            .build()
        carContext.getCarService(AppManager::class.java).showAlert(alert)
        shown = nickname
        shownAtMs = SystemClock.elapsedRealtime()
    }

    /** The host shows alerts only over that template. */
    private fun isNavigationTemplateOnTop(): Boolean {
        val top = carContext.getCarService(ScreenManager::class.java).top
        return top is MapScreen || top is FreeDriveScreen || top.marker == NavigationScreen.MARKER
    }

    private fun dismiss() {
        try {
            carContext.getCarService(AppManager::class.java).dismissAlert(ALERT_ID)
        } catch (_: RuntimeException) {
            // It goes away by itself.
        }
    }

    private companion object {
        /** Taken: 7101 truck, 7201 border, 7202 parking, 0x5CA2F fuel. */
        const val ALERT_ID = 7301
        const val ALERT_MS = 12_000L

        /** How long another alert may be on the screen: the longest is that of the fuel, 12 s. */
        const val OTHER_ALERT_MS = 15_000L
    }
}
