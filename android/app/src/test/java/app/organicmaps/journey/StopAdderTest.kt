package app.organicmaps.journey

import android.app.Application
import app.organicmaps.sdk.Framework
import app.organicmaps.sdk.routing.RouteMarkData
import app.organicmaps.sdk.routing.RouteMarkType
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadows.ShadowSystemClock
import java.time.Duration

/** Only the route with the new stop starts by itself. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, shadows = [StopAdderTest.Points::class])
class StopAdderTest {
    @Implements(Framework::class)
    object Points {
        var points = emptyArray<RouteMarkData>()

        @JvmStatic
        @Implementation
        fun nativeGetRoutePoints() = points
    }

    private fun point(type: RouteMarkType, lat: Double) = RouteMarkData("", "", type, 0, true, false, false, lat, 2.0)

    private fun plan(startLat: Double, vararg lats: Double) {
        Points.points = arrayOf(point(RouteMarkType.Start, startLat)) +
            lats.mapIndexed { i, lat -> point(if (i == lats.lastIndex) RouteMarkType.Finish else RouteMarkType.Intermediate, lat) }
    }

    @Test
    fun onlyThePlanWithTheStopGoesOn() {
        plan(1.0, 5.0, 9.0)
        StopAdder.expect()
        // The car has moved on meanwhile.
        plan(1.1, 5.0, 9.0)
        assertTrue(StopAdder.takeResume())
        assertFalse("once", StopAdder.takeResume())

        StopAdder.expect()
        plan(1.1, 5.0, 8.0)
        assertFalse("another destination", StopAdder.takeResume())

        StopAdder.expect()
        StopAdder.forget()
        assertFalse("cancelled", StopAdder.takeResume())

        StopAdder.expect()
        ShadowSystemClock.advanceBy(Duration.ofSeconds(61))
        assertFalse("too late", StopAdder.takeResume())
    }
}
