package app.organicmaps.journey

import android.app.Application
import app.organicmaps.sdk.Framework
import app.organicmaps.sdk.Router
import app.organicmaps.sdk.routing.RoutingController
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.mock
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements

/** The plan comes back after its preview, and only when there is a screen to build its route. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, shadows = [PreviewedPlanTest.Engine::class])
class PreviewedPlanTest {
    @Implements(Framework::class)
    object Engine {
        val calls = ArrayList<String>()

        @JvmStatic
        @Implementation
        fun nativeLoadRoutePoints() {
            calls += "load"
        }

        @JvmStatic
        @Implementation
        fun nativeSaveRoutePoints() {
            calls += "save"
        }

        @JvmStatic
        @Implementation
        fun nativeDeleteSavedRoutePoints() {
            calls += "delete"
        }
    }

    private val controller = RoutingController::class.java.getDeclaredConstructor().run {
        isAccessible = true
        newInstance()
    }

    @Before
    fun setUp() {
        Engine.calls.clear()
        RoutingController::class.java.getDeclaredField("mLastRouterType").run {
            isAccessible = true
            set(controller, Router.Vehicle)
        }
    }

    @Test
    fun planComesBackAndWaitsForTheScreen() {
        controller.startPreview()
        assertTrue(controller.isPreview)
        assertTrue("turning the phone keeps it", controller.isPreviewedPlanSaved)
        Engine.calls.clear()
        controller.saveRoute()
        controller.endPreview()
        assertFalse(controller.isPreview)
        assertFalse(controller.isNavigating)
        assertTrue("also until it is back", controller.isPreviewedPlanSaved)
        controller.restorePreviewed()
        assertEquals("the saved plan stays, and nothing builds it unseen", emptyList<String>(), Engine.calls)

        controller.attach(mock(RoutingController.Container::class.java))
        controller.restorePreviewed()
        assertEquals(listOf("load"), Engine.calls)
    }

    @Test
    fun nothingComesBackAfterARealDrive() {
        controller.attach(mock(RoutingController.Container::class.java))
        controller.start()
        assertFalse(controller.isPreviewedPlanSaved)
        controller.endPreview()
        assertTrue(controller.isNavigating)
        controller.cancel()
        controller.restorePreviewed()
        assertFalse("load" in Engine.calls)
    }
}
