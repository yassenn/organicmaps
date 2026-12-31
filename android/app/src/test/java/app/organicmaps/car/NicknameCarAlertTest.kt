package app.organicmaps.car

import android.app.Application
import android.content.Context
import android.content.res.Configuration
import android.os.Looper
import android.os.SystemClock
import androidx.car.app.AppManager
import androidx.car.app.CarContext
import androidx.car.app.HandshakeInfo
import androidx.car.app.OnDoneCallback
import androidx.car.app.Screen
import androidx.car.app.ScreenManager
import androidx.car.app.model.Alert
import androidx.car.app.model.AlertCallback
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import app.organicmaps.R
import app.organicmaps.car.screens.FreeDriveScreen
import app.organicmaps.car.screens.MapScreen
import app.organicmaps.car.screens.MenuScreen
import app.organicmaps.car.screens.NavigationScreen
import app.organicmaps.settings.DrivingNames
import app.scarpirates.drive.DrivingFix
import app.scarpirates.drive.DrivingHabits
import app.scarpirates.drive.DrivingHabitsService
import app.scarpirates.drive.DrivingHabitsTracker
import app.scarpirates.drive.HabitTotals
import app.scarpirates.drive.Nickname
import app.scarpirates.fuel.FuelCenter
import app.scarpirates.hazards.HazardAlertService
import app.scarpirates.hazards.HazardWarning
import app.scarpirates.trucks.TruckLimits
import app.scarpirates.trucks.TruckWarning
import java.time.Duration
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements

/** What the car's screen gets when a new nickname is due, with the car's host only noting it down. */
@RunWith(RobolectricTestRunner::class)
@Config(
    sdk = [34],
    application = Application::class,
    shadows = [NicknameCarAlertTest.Host::class, NicknameCarAlertTest.Screens::class],
)
class NicknameCarAlertTest {
    private val app = RuntimeEnvironment.getApplication()
    private val owner = object : LifecycleOwner {
        override val lifecycle = LifecycleRegistry(this)
    }
    private val tracker = DrivingHabitsTracker(
        SystemClock::elapsedRealtime,
        { null },
        DrivingHabits(HabitTotals(countedKm = 10.0), Nickname.LEAD_FOOT, Nickname.LEAD_FOOT),
    ) {}
    private val name = app.getString(DrivingNames.name(Nickname.LEAD_FOOT))
    private val line = app.getString(DrivingNames.line(Nickname.LEAD_FOOT))

    /** The fields of the services that only their own code sets. */
    private fun set(service: Any, field: String, value: Any?) =
        service.javaClass.getDeclaredField(field).apply { isAccessible = true }.set(service, value)

    @Before
    fun clean() {
        shown.clear()
        isRefusing = false
        top = mock(MapScreen::class.java)
        set(DrivingHabitsService, "tracker", tracker)
    }

    @After
    fun leave() {
        if (owner.lifecycle.currentState != Lifecycle.State.INITIALIZED) {
            owner.lifecycle.currentState = Lifecycle.State.DESTROYED
        }
        set(HazardAlertService, "currentWarning", null)
        set(TruckLimits, "currentWarning", null)
        set(DrivingHabitsService, "tracker", null)
    }

    /** The car session begins: with it the car is connected. */
    private fun connect(api: Int = 7, state: Lifecycle.State = Lifecycle.State.STARTED) {
        val carContext = CarContext.create(owner.lifecycle)
        CarContext::class.java.getDeclaredMethod("attachBaseContext", Context::class.java, Configuration::class.java)
            .apply { isAccessible = true }
            .invoke(carContext, app, app.resources.configuration)
        carContext.updateHandshakeInfo(HandshakeInfo("test", api))
        owner.lifecycle.addObserver(NicknameCarAlert(carContext))
        owner.lifecycle.currentState = state
    }

    /** Fixes of a car that stands, or moves without leaving its place. */
    private fun fixes(seconds: Int, speedMps: Double = 0.0) = repeat(seconds) {
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(1))
        tracker.onFix(DrivingFix(SystemClock.elapsedRealtime(), 40.0, -3.0, speedMps, null, 5.0))
        publish()
    }

    private fun publish() = DrivingHabitsService::class.java.getDeclaredMethod("publish").run {
        isAccessible = true
        invoke(DrivingHabitsService)
    }

    @Test
    fun nicknameIsATimedAlertWithoutButtons() {
        connect()
        fixes(5)
        assertEquals(emptyList<Any>(), shown)
        fixes(1)
        val alert = shown.single() as Alert
        assertEquals(7301, alert.id)
        assertEquals(12_000L, alert.durationMillis)
        assertEquals(name, alert.title.toString())
        assertEquals(line, alert.subtitle.toString())
        assertTrue(alert.actions.isEmpty())
        // Once, and it goes away by itself.
        fixes(60)
        assertEquals(1, shown.size)
        assertEquals(Nickname.LEAD_FOOT, tracker.habits.seenInCar)
    }

    @Test
    fun everyMapScreenOfTheCarGetsTheAlert() {
        val navigation = mock(NavigationScreen::class.java)
        `when`(navigation.marker).thenReturn(NavigationScreen.MARKER)
        for (screen in listOf(mock(FreeDriveScreen::class.java), navigation)) {
            shown.clear()
            top = screen
            val again = NicknameCarAlertTest()
            set(DrivingHabitsService, "tracker", again.tracker)
            again.connect()
            again.fixes(6)
            assertTrue("$screen $shown", shown.single() is Alert)
            again.owner.lifecycle.currentState = Lifecycle.State.DESTROYED
        }
    }

    @Test
    fun otherScreensGetAShortMessage() {
        top = mock(MenuScreen::class.java)
        connect()
        fixes(20)
        assertEquals(listOf(app.getString(R.string.driving_nickname_card_first) + ": " + name), shown)
        assertEquals(Nickname.LEAD_FOOT, tracker.habits.seenInCar)
    }

    @Test
    fun olderCarsGetAShortMessage() {
        connect(api = 4)
        fixes(20)
        assertEquals(listOf(app.getString(R.string.driving_nickname_card_first) + ": " + name), shown)
    }

    @Test
    fun movingTakesItAway() {
        connect()
        fixes(6)
        assertEquals(1, shown.size)
        fixes(1, speedMps = 2.0)
        assertEquals(7301, shown.last())
        fixes(60)
        assertEquals(2, shown.size)
    }

    @Test
    fun onceItIsGoneNothingIsTakenAway() {
        connect()
        fixes(6)
        fixes(12)
        fixes(1, speedMps = 2.0)
        assertEquals(1, shown.size)
    }

    @Test
    fun switchedOffItGoesAtOnce() {
        connect()
        fixes(6)
        tracker.isOn = false
        publish()
        assertEquals(7301, shown.last())
        assertEquals(2, shown.size)
    }

    @Test
    fun erasedItGoesAtOnce() {
        connect()
        fixes(6)
        tracker.erase()
        publish()
        assertEquals(7301, shown.last())
        assertEquals(2, shown.size)
    }

    @Test
    fun whileAnotherAppIsOnTheCarsScreenItWaits() {
        connect(state = Lifecycle.State.CREATED)
        fixes(20)
        assertEquals(emptyList<Any>(), shown)
        owner.lifecycle.currentState = Lifecycle.State.STARTED
        assertEquals(1, shown.size)
    }

    @Test
    fun refusedByTheCarItIsTriedAgain() {
        isRefusing = true
        connect()
        fixes(30)
        assertNull(tracker.habits.seenInCar)
        assertEquals(emptyList<Any>(), shown)
        isRefusing = false
        fixes(15)
        assertEquals(1, shown.size)
        assertEquals(Nickname.LEAD_FOOT, tracker.habits.seenInCar)
    }

    @Test
    fun waitingOutlastsAPauseOfTheFixes() {
        isRefusing = true
        connect()
        fixes(6)
        isRefusing = false
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(16))
        assertEquals(emptyList<Any>(), shown)
        fixes(15)
        assertEquals(1, shown.size)
    }

    private fun cancelled(alert: Any, reason: Int) =
        (alert as Alert).callbackDelegate!!.sendCancel(reason, mock(OnDoneCallback::class.java))

    @Test
    fun hostWithoutAlertsGetsAShortMessage() {
        connect()
        fixes(6)
        cancelled(shown.single(), AlertCallback.REASON_NOT_SUPPORTED)
        assertEquals(app.getString(R.string.driving_nickname_card_first) + ": " + name, shown.last())
        assertEquals(2, shown.size)
    }

    @Test
    fun alertThatRanOutIsNotRepeated() {
        connect()
        fixes(6)
        cancelled(shown.single(), AlertCallback.REASON_TIMEOUT)
        fixes(30)
        assertEquals(1, shown.size)
    }

    private fun radar(warning: HazardWarning?) {
        set(HazardAlertService, "currentWarning", warning)
        listeners<HazardAlertService.WarningListener>(HazardAlertService).forEach { it.onHazardWarningChanged() }
    }

    @Suppress("UNCHECKED_CAST")
    private fun <T> listeners(service: Any) =
        service.javaClass.getDeclaredField("warningListeners").apply { isAccessible = true }.get(service) as Set<T>

    private fun truck() {
        set(TruckLimits, "currentWarning", mock(TruckWarning::class.java))
        listeners<TruckLimits.WarningListener>(TruckLimits).forEach { it.onTruckWarningChanged() }
    }

    private fun fuel() = listeners<FuelCenter.WarningListener>(FuelCenter).forEach { listener ->
        // The nickname's listener does not look at the warning.
        val method = FuelCenter.WarningListener::class.java.declaredMethods.single()
        method.invoke(listener, mock(method.parameterTypes.single()))
    }

    @Test
    fun radarWarningGoesFirst() {
        connect()
        radar(mock(HazardWarning::class.java))
        fixes(40)
        assertEquals(emptyList<Any>(), shown)
        radar(null)
        assertEquals(1, shown.size)
        // And takes the place of the nickname.
        radar(mock(HazardWarning::class.java))
        assertEquals(7301, shown.last())
    }

    @Test
    fun truckAndFuelAlertsGoFirst() {
        for (alert in listOf(::truck, ::fuel)) {
            shown.clear()
            val again = NicknameCarAlertTest()
            set(DrivingHabitsService, "tracker", again.tracker)
            again.connect()
            again.fixes(4)
            alert()
            again.fixes(14)
            assertEquals(emptyList<Any>(), shown)
            again.fixes(20)
            assertEquals(1, shown.size)
            again.owner.lifecycle.currentState = Lifecycle.State.DESTROYED
        }
    }

    @Test
    fun truckAlertTakesThePlaceOfTheNickname() {
        connect()
        fixes(6)
        truck()
        assertEquals(7301, shown.last())
        assertEquals(2, shown.size)
    }

    @Test
    fun withoutTheCarNothingListens() {
        connect()
        owner.lifecycle.currentState = Lifecycle.State.DESTROYED
        fixes(60)
        assertEquals(emptyList<Any>(), shown)
        for (service in listOf(HazardAlertService, FuelCenter, TruckLimits)) {
            assertTrue(listeners<Any>(service).isEmpty())
        }
    }

    /** Notes alerts, the ids of those taken away and short messages. */
    @Implements(value = AppManager::class, isInAndroidSdk = false)
    class Host {
        @Implementation
        fun showAlert(alert: Alert) {
            check(!isRefusing)
            shown += alert
        }

        @Implementation
        fun dismissAlert(id: Int) {
            shown += id
        }

        @Implementation
        fun showToast(text: CharSequence, duration: Int) {
            shown += text.toString()
        }
    }

    @Implements(value = ScreenManager::class, isInAndroidSdk = false)
    class Screens {
        @Implementation
        fun getTop(): Screen = top
    }

    private companion object {
        val shown = ArrayList<Any>()
        var isRefusing = false
        lateinit var top: Screen
    }
}
