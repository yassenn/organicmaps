package app.organicmaps.routing

import android.app.Activity
import android.app.Application
import android.os.SystemClock
import android.view.ContextThemeWrapper
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.View.MeasureSpec
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import app.organicmaps.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The suggested routes on the plan screen: all of them can be reached by swiping the row sideways. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class RouteAlternativesRowTest {
  private lateinit var root: FrameLayout
  private lateinit var scroll: HorizontalScrollView
  private lateinit var row: LinearLayout
  private var tapped: Int? = null

  /** The plan panel inside the vertical list that hosts it in the app. */
  private fun show(vararg labels: String, qualifiers: String = "w384dp-h832dp-xhdpi") {
    RuntimeEnvironment.setQualifiers(qualifiers)
    val activity = Robolectric.buildActivity(Activity::class.java).get()
    val context = ContextThemeWrapper(activity, R.style.MwmTheme_MainActivity)
    val inflater = LayoutInflater.from(context)
    root = FrameLayout(context)
    val panel = inflater.inflate(R.layout.altitude_chart_panel, root, false)
    scroll = panel.findViewById(R.id.route_alternatives_scroll)
    row = panel.findViewById(R.id.route_alternatives)
    labels.forEachIndexed { i, label ->
      val chip = inflater.inflate(R.layout.route_alternative_item, row, false) as TextView
      chip.text = label
      chip.setOnClickListener { tapped = i }
      row.addView(chip)
    }
    scroll.visibility = View.VISIBLE
    val list = RecyclerView(context)
    list.layoutManager = LinearLayoutManager(context)
    list.adapter = ChartHeaderAdapter(panel)
    root.addView(list, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
    layout()
  }

  private fun layout() {
    val screen = root.resources.displayMetrics
    root.measure(
      MeasureSpec.makeMeasureSpec(screen.widthPixels, MeasureSpec.EXACTLY),
      MeasureSpec.makeMeasureSpec(screen.heightPixels, MeasureSpec.EXACTLY),
    )
    root.layout(0, 0, screen.widthPixels, screen.heightPixels)
  }

  /** A finger on the row, moved sideways by [dx] pixels through the whole view tree. */
  private fun swipe(dx: Float) {
    val at = IntArray(2)
    var view: View = scroll
    while (view !== root) {
      at[0] += view.left
      at[1] += view.top
      view = view.parent as View
    }
    val x = at[0] + scroll.width / 2f
    val y = at[1] + scroll.height / 2f
    val start = SystemClock.uptimeMillis()
    fun send(action: Int, x: Float, time: Long) {
      val event = MotionEvent.obtain(start, start + time, action, x, y, 0)
      root.dispatchTouchEvent(event)
      event.recycle()
    }
    send(MotionEvent.ACTION_DOWN, x, 0)
    for (step in 1..10) send(MotionEvent.ACTION_MOVE, x + dx * step / 10, step * 50L)
    // Held still before lifting: no fling.
    send(MotionEvent.ACTION_MOVE, x + dx, 1500)
    send(MotionEvent.ACTION_UP, x + dx, 1510)
  }

  private fun assertWhollyVisible(position: Int) {
    val chip = row.getChildAt(position)
    val left = chip.left - scroll.scrollX
    val right = chip.right - scroll.scrollX
    assertTrue("variant $position is at $left..$right of ${scroll.width}", left >= 0 && right <= scroll.width)
  }

  @Test
  fun `the third long route is reached by swiping`() {
    show(*LONG)
    val last = row.getChildAt(2)
    assertTrue("the case is wider than the screen", last.right > scroll.width)

    repeat(3) { swipe(-scroll.width * 0.4f) }

    assertWhollyVisible(2)
    assertNull("a swipe must not choose a route", tapped)
    repeat(3) { swipe(scroll.width * 0.4f) }
    assertEquals(0, scroll.scrollX)
  }

  @Test
  fun `each route stays on one line at its full width`() {
    show(*LONG)
    for (i in LONG.indices) {
      val chip = row.getChildAt(i) as TextView
      assertEquals(1, chip.lineCount)
      assertEquals(LONG[i], chip.text.toString())
      assertTrue(chip.width >= chip.paint.measureText(LONG[i]))
    }
  }

  @Test
  fun `a chosen route off the screen is brought into view`() {
    show(*LONG)
    for (position in listOf(2, 0)) {
      RoutingBottomMenuController.revealAlternative(scroll, row, position)
      layout()
      scroll.viewTreeObserver.dispatchOnPreDraw()
      assertWhollyVisible(position)
    }
  }

  @Test
  fun `short routes that fit do not move`() {
    show("9 min • 4 km", "11 min • 5 km")
    swipe(-scroll.width * 0.4f)
    assertEquals(0, scroll.scrollX)
  }

  @Test
  fun `right to left starts at the first route and reaches the last`() {
    show(*LONG, qualifiers = "ar-ldrtl-w384dp-h832dp-xhdpi")
    RoutingBottomMenuController.revealAlternative(scroll, row, 0)
    layout()
    scroll.viewTreeObserver.dispatchOnPreDraw()
    assertWhollyVisible(0)
    repeat(3) { swipe(scroll.width * 0.4f) }
    assertWhollyVisible(2)
  }

  private companion object {
    val LONG = arrayOf("10 h 21 min • 1088 km", "10 h 48 min • 1102 km", "19 h 5 min • 1043 km")
  }
}
