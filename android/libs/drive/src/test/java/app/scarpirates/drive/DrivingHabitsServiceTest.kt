package app.scarpirates.drive

import android.content.Context
import android.location.Location
import android.os.Looper
import android.os.SystemClock
import androidx.core.location.LocationCompat
import app.organicmaps.sdk.Framework
import app.organicmaps.sdk.location.LocationHelper
import app.organicmaps.sdk.location.LocationListener
import app.organicmaps.sdk.routing.RoutingController
import app.organicmaps.sdk.routing.RoutingInfo
import java.io.File
import java.time.Duration
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutorService
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.ArgumentCaptor
import org.mockito.Mockito.mock
import org.mockito.Mockito.times
import org.mockito.Mockito.verify
import org.mockito.Mockito.verifyNoInteractions
import org.mockito.Mockito.`when`
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadows.ShadowSystemClock

/** What the service adds to the rules: which fixes it lets through, whose limit it uses, the switch and the file. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class DrivingHabitsServiceTest {
    private val context: Context = RuntimeEnvironment.getApplication()
    private val helper = mock(LocationHelper::class.java)
    private val file = File(context.noBackupFilesDir, "driving_habits.txt")
    private val realLookup = DrivingHabitsService.limitLookup
    private var lookups = 0
    private var meters = 0.0

    private fun field(name: String) =
        DrivingHabitsService::class.java.getDeclaredField(name).apply { isAccessible = true }

    private val disk get() = field("disk").get(DrivingHabitsService) as ExecutorService

    private fun settle() {
        disk.submit {}.get()
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun start() {
        DrivingHabitsService.start(context, helper)
        settle()
    }

    /** The service is one per process. */
    @Before
    fun clean() {
        field("tracker").set(DrivingHabitsService, null)
        field("sharedLimitAtMs").set(DrivingHabitsService, null)
        context.getSharedPreferences("scar_driving_nickname", Context.MODE_PRIVATE).edit().clear().commit()
        file.delete()
        DrivingHabitsService.limitLookup = { _, _, _ ->
            lookups++
            25.0
        }
    }

    @After
    fun restore() {
        field("tracker").set(DrivingHabitsService, null)
        DrivingHabitsService.limitLookup = realLookup
        settle()
    }

    private fun listener(): LocationListener = ArgumentCaptor.forClass(LocationListener::class.java).run {
        verify(helper).addListener(
            capture() ?: object : LocationListener {
                override fun onLocationUpdated(location: Location) = Unit
            },
        )
        value
    }

    private fun location(provider: String = "gps", hasBearing: Boolean = true) = Location(provider).apply {
        latitude = 40.0 + Math.toDegrees(meters / 6_371_000.0)
        longitude = -3.0
        speed = 20f
        accuracy = 5f
        if (hasBearing) bearing = 0f
        elapsedRealtimeNanos = SystemClock.elapsedRealtimeNanos()
    }

    /** 20 m/s to the north. */
    private fun LocationListener.drive(seconds: Int, spoil: (Location) -> Location = { it }) = repeat(seconds) {
        ShadowSystemClock.advanceBy(Duration.ofSeconds(1))
        meters += 20
        onLocationUpdated(spoil(location()))
    }

    private val km get() = DrivingHabitsService.habits!!.totals.countedKm

    @Test
    fun measuredFixesCount() {
        start()
        listener().drive(11)
        assertEquals(0.2, km, 0.001)
        assertTrue(DrivingHabitsService.isOnTrip)
    }

    @Test
    fun estimatedFixesAreABreak() {
        start()
        val listener = listener()
        listener.drive(11)
        listener.drive(2) { Location(it).apply { provider = "estimated" } }
        assertEquals(0.2, km, 0.001)
        assertTrue(DrivingHabitsService.isOnTrip)
        listener.drive(1) // compared with nothing
        assertEquals(0.2, km, 0.001)
        listener.drive(1)
        assertEquals(0.22, km, 0.001)
    }

    @Test
    fun fakeFixesAreRefused() {
        start()
        listener().drive(11) { it.apply { LocationCompat.setMock(this, true) } }
        assertEquals(DrivingHabits(), DrivingHabitsService.habits)
    }

    @Test
    fun simulatedRouteIsRefused() {
        start()
        `when`(helper.isRouteSimulated).thenReturn(true)
        listener().drive(11)
        assertEquals(DrivingHabits(), DrivingHabitsService.habits)
        `when`(helper.isRouteSimulated).thenReturn(false)
        listener().drive(11)
        assertEquals(0.2, km, 0.001)
    }

    private fun fix(atMs: Long, bearing: Double? = 0.0) = DrivingFix(atMs, 40.0, -3.0, 20.0, bearing, 5.0)

    @Test
    fun sharedLimitSavesALookupWhileItIsFresh() {
        ShadowSystemClock.advanceBy(Duration.ofMinutes(1))
        DrivingHabitsService.shareRoadLimit(location(), 13.0)
        val now = SystemClock.elapsedRealtime()
        assertEquals(13.0, DrivingHabitsService.roadLimit(fix(now + 1_000))!!, 0.0)
        assertEquals(0, lookups)
        assertEquals(25.0, DrivingHabitsService.roadLimit(fix(now + 2_500))!!, 0.0)
        assertEquals(1, lookups)
        // One from later than the fix is another road's.
        assertEquals(25.0, DrivingHabitsService.roadLimit(fix(now - 1_000))!!, 0.0)
    }

    @Test
    @Config(shadows = [RouteLimit::class])
    fun whileNavigatingTheRoutesLimitCounts() {
        val state = RoutingController::class.java.getDeclaredField("mState").apply { isAccessible = true }
        val routing = RoutingController.get()
        val before = state.get(routing)
        val info = mock(RoutingInfo::class.java)
        RoutingInfo::class.java.getField("speedLimitMps").apply { isAccessible = true }.setDouble(info, 33.0)
        DrivingHabitsService.shareRoadLimit(location(), 13.0)
        val now = fix(SystemClock.elapsedRealtime())
        assertEquals(13.0, DrivingHabitsService.roadLimit(now)!!, 0.0)
        try {
            state.set(routing, state.type.enumConstants!!.first { it.toString() == "NAVIGATION" })
            RouteLimit.info = info
            assertEquals(33.0, DrivingHabitsService.roadLimit(now)!!, 0.0)
            RouteLimit.info = null // not following yet
            assertNull(DrivingHabitsService.roadLimit(now))
        } finally {
            state.set(routing, before)
            RouteLimit.info = null
        }
        assertEquals(0, lookups)
    }

    /** What the native library says of the route. */
    @Implements(value = Framework::class, isInAndroidSdk = false)
    class RouteLimit {
        companion object {
            var info: RoutingInfo? = null

            @JvmStatic
            @Implementation
            fun nativeGetRouteFollowingInfo(): RoutingInfo? = info
        }
    }

    @Test
    fun limitIsUnknownWithoutADirectionOrAMap() {
        assertNull(DrivingHabitsService.roadLimit(fix(1_000, bearing = null)))
        assertEquals(0, lookups)
        DrivingHabitsService.limitLookup = { _, _, _ -> throw UnsatisfiedLinkError() }
        assertNull(DrivingHabitsService.roadLimit(fix(1_000)))
    }

    @Test
    fun eraseWinsOverAWriteThatIsStillWaiting() {
        start()
        val listener = listener()
        listener.drive(30)
        val gate = CountDownLatch(1)
        disk.execute { gate.await() }
        DrivingHabitsService.dismissCard() // saves
        assertTrue(km > 0.5)
        DrivingHabitsService.erase()
        gate.countDown()
        settle()
        assertFalse(file.exists())
        assertEquals(DrivingHabits(), DrivingHabitsService.habits)
        assertFalse(DrivingHabitsService.isOnTrip)
        // Learning goes on, from nothing.
        listener.drive(70)
        settle()
        assertTrue(DrivingHabitsFile(file).read().totals.countedKm in 0.5..1.4)
    }

    @Test
    fun switchAddsAndRemovesTheListener() {
        start()
        val listener = listener()
        listener.drive(11)
        DrivingHabitsService.isOn = false
        verify(helper).removeListener(listener)
        assertFalse(DrivingHabitsService.isOnTrip)
        listener.drive(11) // one that was already on its way
        assertEquals(0.2, km, 0.001)
        DrivingHabitsService.isOn = true
        verify(helper, times(2)).addListener(listener)
        listener.drive(11)
        assertEquals(0.4, km, 0.001)
    }

    @Test
    fun startedWhileOffItDoesNotListen() {
        start()
        DrivingHabitsService.isOn = false
        val other = mock(LocationHelper::class.java)
        DrivingHabitsService.start(context, other)
        settle()
        assertFalse(DrivingHabitsService.isOn)
        verifyNoInteractions(other)
    }
}
