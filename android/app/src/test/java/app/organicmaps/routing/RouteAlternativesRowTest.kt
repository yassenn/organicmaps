package app.organicmaps.routing

import android.app.Activity
import android.app.Application
import android.os.Looper
import android.os.SystemClock
import android.view.ContextThemeWrapper
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import androidx.recyclerview.widget.ConcatAdapter
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import app.organicmaps.R
import app.organicmaps.sdk.routing.RouteAlt
import java.time.Duration
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The suggested routes on the plan screen: all of them can be reached by swiping the row sideways. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class RouteAlternativesRowTest {
    private lateinit var root: FrameLayout
    private lateinit var list: RecyclerView
    private lateinit var scroll: HorizontalScrollView
    private lateinit var chips: LinearLayout
    private lateinit var row: RouteAlternativesRow
    private var tapped: Int? = null
    private var detachments = 0

    /** The plan panel inside the vertical list that hosts it in the app. */
    private fun open(qualifiers: String = "w384dp-h832dp-xhdpi") {
        RuntimeEnvironment.setQualifiers(qualifiers)
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val context = ContextThemeWrapper(activity, R.style.MwmTheme_MainActivity)
        root = FrameLayout(context)
        root.layoutDirection = context.resources.configuration.layoutDirection
        val panel = LayoutInflater.from(context).inflate(R.layout.altitude_chart_panel, root, false)
        scroll = panel.findViewById(R.id.route_alternatives_scroll)
        scroll.addOnAttachStateChangeListener(
            object : View.OnAttachStateChangeListener {
                override fun onViewAttachedToWindow(v: View) = Unit

                override fun onViewDetachedFromWindow(v: View) {
                    detachments++
                }
            },
        )
        chips = panel.findViewById(R.id.route_alternatives)
        row = RouteAlternativesRow(
            panel,
            object : RouteAlternativesRow.Callback {
                override fun getEta(alternative: RouteAlt): CharSequence = ETAS[alternative.idx]

                override fun getDistance(alternative: RouteAlt): String = DISTANCES[alternative.idx]

                override fun onSelected(alternative: RouteAlt) {
                    tapped = alternative.idx
                }
            },
        )
        list = RecyclerView(context)
        list.layoutManager = LinearLayoutManager(context)
        // The rows below make the list scroll up and down, as with many stops.
        list.adapter = ConcatAdapter(ChartHeaderAdapter(panel), Fillers())
        root.addView(
            list,
            ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT),
        )
        // In a real window: the list detaches the panel only then.
        activity.setContentView(root)
        layout()
    }

    private fun build(count: Int, active: Int) = row.show(Array(count) { RouteAlt(it, 0, 0.0, it == active, 0.0, 0.0) })

    /** As the app does for a finished plan or late heights: the row is built twice, and the list detaches the panel. */
    private fun show(count: Int, active: Int = 0) {
        repeat(2) {
            build(count, active)
            list.adapter!!.notifyDataSetChanged()
        }
        val detached = detachments
        layout()
        assertTrue("the list detaches the panel", detachments > detached)
    }

    /** As the app does for a late variant: only the row changes. */
    private fun showLate(count: Int, active: Int = 0) {
        build(count, active)
        layout()
    }

    private class Fillers : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder =
            object : RecyclerView.ViewHolder(
                View(parent.context).apply {
                    layoutParams = RecyclerView.LayoutParams(100, 400)
                },
            ) {}

        override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) = Unit

        override fun getItemCount() = 20
    }

    private fun layout() {
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(100))
        assertFalse("laid out", root.isLayoutRequested)
    }

    /** A finger put down on the visible part of the row and moved by [dx], [dy] pixels, through the whole view tree. */
    private fun drag(dx: Float, dy: Float = 0f, from: Float = scroll.width / 2f) {
        var x = from
        var y = scroll.height / 2f
        var view: View = scroll
        while (view !== root) {
            x += view.left
            y += view.top
            view = view.parent as View
        }
        val start = SystemClock.uptimeMillis()
        fun send(action: Int, part: Float, time: Long) {
            val event = MotionEvent.obtain(start, start + time, action, x + dx * part, y + dy * part, 0)
            root.dispatchTouchEvent(event)
            event.recycle()
        }
        send(MotionEvent.ACTION_DOWN, 0f, 0)
        for (step in 1..10) send(MotionEvent.ACTION_MOVE, step / 10f, step * 50L)
        // Held still before lifting: no fling.
        send(MotionEvent.ACTION_MOVE, 1f, 1500)
        send(MotionEvent.ACTION_UP, 1f, 1510)
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun swipeToEnd(towards: Int) = repeat(4) { drag(towards * scroll.width * 0.4f) }

    private fun assertWhollyVisible(position: Int) {
        val chip = chips.getChildAt(position)
        val left = chip.left - scroll.scrollX
        val right = chip.right - scroll.scrollX
        assertTrue("route $position is at $left..$right of ${scroll.width}", left >= 0 && right <= scroll.width)
    }

    @Test
    fun `the third long route is reached by swiping, without choosing one`() {
        open()
        show(3)
        assertTrue("the case is wider than the screen", chips.getChildAt(2).right > scroll.width)

        swipeToEnd(LEFT)
        assertWhollyVisible(2)
        swipeToEnd(RIGHT)
        assertEquals(0, scroll.scrollX)
        assertNull(tapped)
    }

    @Test
    fun `a tap chooses the route that was swiped into view`() {
        open()
        show(3)
        swipeToEnd(LEFT)
        val last = chips.getChildAt(2)
        drag(0f, from = (last.left + last.right) / 2f - scroll.scrollX)
        assertEquals(2, tapped)
    }

    @Test
    fun `a drag up that starts on the row scrolls the list`() {
        open()
        show(3)
        drag(0f, dy = -scroll.height.toFloat() - 40f)
        assertTrue(list.computeVerticalScrollOffset() > 0)
        assertEquals(0, scroll.scrollX)
        assertNull(tapped)
    }

    @Test
    fun `late heights or a late route leave the row where it was swiped`() {
        open()
        show(3)
        swipeToEnd(LEFT)
        val swiped = scroll.scrollX
        assertTrue(swiped > 0)
        show(3)
        assertEquals(swiped, scroll.scrollX)
        showLate(3)
        assertEquals(swiped, scroll.scrollX)
    }

    @Test
    fun `the active route is brought into view when it changes and on a new plan`() {
        open()
        show(3, active = 2)
        assertWhollyVisible(2)
        show(3, active = 0)
        assertWhollyVisible(0)

        swipeToEnd(LEFT)
        build(3, 0)
        row.hide()
        assertEquals(View.GONE, scroll.visibility)
        assertEquals(0, chips.childCount)
        show(3, active = 0)
        assertWhollyVisible(0)
    }

    @Test
    fun `one short route does not move`() {
        open()
        show(1)
        swipeToEnd(LEFT)
        assertEquals(0, scroll.scrollX)
    }

    @Test
    fun `right to left keeps the first route in view when a third arrives and reaches the last`() {
        open("ar-ldrtl-w384dp-h832dp-xhdpi")
        show(2)
        assertWhollyVisible(0)
        showLate(3)
        assertWhollyVisible(0)
        show(3)
        assertWhollyVisible(0)
        show(2)
        assertWhollyVisible(0)
        show(3)
        swipeToEnd(RIGHT)
        assertWhollyVisible(2)
        val swiped = scroll.scrollX
        show(3)
        assertEquals(swiped, scroll.scrollX)
        // Choosing a route that is already in view.
        show(3, active = 2)
        assertEquals(swiped, scroll.scrollX)
    }

    @Test
    fun `right to left keeps the active route in view on a new screen and after a wider plan`() {
        open("ar-ldrtl-w384dp-h832dp-xhdpi")
        show(3, active = 2)
        assertWhollyVisible(2)
        row.hide()
        show(2)
        assertWhollyVisible(0)
    }

    private companion object {
        const val LEFT = -1
        const val RIGHT = 1
        val ETAS = arrayOf("10 h 21 min", "10 h 48 min", "19 h 5 min")
        val DISTANCES = arrayOf("1088 km", "1102 km", "1043 km")
    }
}
