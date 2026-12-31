package app.organicmaps.routing

import android.app.Activity
import android.app.Application
import android.os.SystemClock
import android.view.ContextThemeWrapper
import android.view.MotionEvent
import android.view.accessibility.AccessibilityNodeInfo
import app.organicmaps.R
import app.organicmaps.sdk.routing.StartBlocker
import app.organicmaps.widget.RoutingProgressButton
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** A grey Start says why it is grey instead of ignoring the tap. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class GreyStartButtonTest {
    private val context =
        ContextThemeWrapper(
            Robolectric.buildActivity(Activity::class.java).setup().get(),
            R.style.MwmTheme_MainActivity,
        )
    private var explained = 0
    private var started = 0
    private val button = RoutingProgressButton(context).apply {
        layout(0, 0, 200, 80)
        setOnClickListener { started++ }
        disabledTapListener = Runnable { explained++ }
    }

    private fun tap(upX: Float = 100f) {
        val time = SystemClock.uptimeMillis()
        button.dispatchTouchEvent(MotionEvent.obtain(time, time, MotionEvent.ACTION_DOWN, 100f, 40f, 0))
        button.dispatchTouchEvent(MotionEvent.obtain(time, time + 50, MotionEvent.ACTION_UP, upX, 40f, 0))
    }

    @Test
    fun onlyTheGreyButtonExplains() {
        button.isEnabled = false
        tap()
        assertEquals(1, explained)
        assertEquals(0, started)
        button.isEnabled = true
        button.isPressed = false
        button.performClick()
        assertEquals(1, explained)
        assertEquals(1, started)
    }

    @Test
    fun screenReaderClickOnTheGreyButtonExplains() {
        button.isEnabled = false
        button.performAccessibilityAction(AccessibilityNodeInfo.ACTION_CLICK, null)
        assertEquals(1, explained)
        assertEquals(0, started)
    }

    @Test
    fun buttonDisabledWhileHeldIsNotLeftPressed() {
        button.isPressed = true
        button.isEnabled = false
        tap()
        assertFalse(button.isPressed)
    }

    @Test
    fun slidingOffTheButtonIsNoTap() {
        button.isEnabled = false
        tap(upX = 300f)
        assertEquals(0, explained)
    }

    @Test
    fun everyReasonShownAsTextHasOne() {
        val withOwnReaction = setOf(StartBlocker.BUILD_ERROR, StartBlocker.NOT_BUILT)
        for (blocker in StartBlocker.values().filterNot { it in withOwnReaction }) {
            assertTrue(context.getString(RoutingPlanFragment.getBlockerText(blocker)).isNotEmpty())
        }
    }
}
