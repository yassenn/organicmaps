package app.organicmaps.routing

import android.app.Activity
import android.app.Application
import android.content.res.ColorStateList
import android.view.ContextThemeWrapper
import android.view.LayoutInflater
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.core.graphics.ColorUtils
import app.organicmaps.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** The next turn can be read on the navy panel of the 3D driving look, and gets its own colours back after it. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class Night3dPanelsTest {
  @Test
  fun theNextTurnIsReadableOnNavy() {
    for (size in listOf("w360dp-h780dp-port", "w780dp-h360dp-land")) {
      RuntimeEnvironment.setQualifiers("$size-night-xhdpi")
      val activity = Robolectric.buildActivity(Activity::class.java).get()
      val context = ContextThemeWrapper(activity, R.style.MwmTheme_MainActivity)
      val root = FrameLayout(context)
      LayoutInflater.from(context).inflate(R.layout.layout_nav, root, true)
      val frame = root.findViewById<View>(R.id.nav_next_turn_frame)
      val turn = frame.findViewById<ImageView>(R.id.turn)
      val distance = frame.findViewById<TextView>(R.id.distance)
      // The tint of the layout needs an AppCompat activity.
      turn.imageTintList = ColorStateList.valueOf(android.graphics.Color.BLACK)
      val turnBefore = turn.imageTintList
      val distanceBefore = distance.textColors

      val panels = Night3dPanels(root)
      panels.paint(true)
      // Another sign, as at every turn.
      turn.setImageResource(app.organicmaps.sdk.R.drawable.ic_turn_left_sharp)
      val navy = frame.backgroundTintList!!.defaultColor
      assertEquals(ContextCompat.getColor(context, R.color.night3d_panel), navy)
      for ((name, colors) in listOf<Pair<String, ColorStateList?>>("sign" to turn.imageTintList, "distance" to distance.textColors))
        assertTrue("$size: $name", ColorUtils.calculateContrast(colors!!.defaultColor, navy) >= 4.5)

      panels.paint(false)
      assertEquals(size, null, frame.backgroundTintList)
      assertEquals(size, turnBefore?.defaultColor, turn.imageTintList?.defaultColor)
      assertEquals(size, distanceBefore.defaultColor, distance.currentTextColor)
    }
  }
}
