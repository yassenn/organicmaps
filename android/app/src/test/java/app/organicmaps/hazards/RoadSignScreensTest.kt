package app.organicmaps.hazards

import android.app.Activity
import android.app.Application
import android.view.ContextThemeWrapper
import android.view.LayoutInflater
import android.view.View
import android.view.View.MeasureSpec
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import app.organicmaps.R
import app.organicmaps.util.bottomsheet.MenuAdapter
import app.organicmaps.util.bottomsheet.MenuBottomSheetItem
import app.scarpirates.hazards.HazardSigns
import app.scarpirates.hazards.HazardType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** The road signs on the real layouts: large enough to read at the wheel, and in their own colours. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class RoadSignScreensTest {
  private lateinit var root: FrameLayout

  @Before
  fun setUp() {
    RuntimeEnvironment.setQualifiers("w360dp-h780dp-port-xhdpi")
    root = FrameLayout(ContextThemeWrapper(Robolectric.buildActivity(Activity::class.java).get(), R.style.MwmTheme_MainActivity))
  }

  private fun dp(v: Int) = (v * root.resources.displayMetrics.density).toInt()

  private fun measured(view: View): View = view.apply {
    visibility = View.VISIBLE
    val wide = MeasureSpec.makeMeasureSpec(dp(360), MeasureSpec.AT_MOST)
    measure(wide, MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
    layout(0, 0, measuredWidth, measuredHeight)
  }

  @Test
  fun theSignOnEveryWarningCardIsReadable() {
    val cards = listOf(
      R.layout.scar_hazard_alerter_card to R.id.scar_alerter_sign,
      R.layout.scar_hazard_direction_card to R.id.scar_direction_sign,
      R.layout.truck_warning_card to R.id.truck_warning_sign,
    )
    for ((layout, id) in cards) {
      val name = root.resources.getResourceEntryName(layout)
      val sign = measured(LayoutInflater.from(root.context).inflate(layout, root, false)).findViewById<ImageView>(id)
      assertTrue("$name: ${sign.width}x${sign.height}", sign.width >= dp(48) && sign.height >= dp(48))
      assertNull(name, sign.imageTintList)
    }
  }

  @Test
  fun reportRowsShowTheSignUntintedAndLargerThanAGlyph() {
    val sign = HazardSigns.of(HazardType.POLICE, false)
    val adapter = MenuAdapter(
      arrayListOf(
        MenuBottomSheetItem.withPicture(R.string.scar_report_closure, sign) {},
        MenuBottomSheetItem(R.string.cancel, R.drawable.ic_scar_type_fixed_camera) {},
      ),
    ) {}
    val parent = LinearLayout(root.context)
    val holder = adapter.onCreateViewHolder(parent, 0)

    adapter.onBindViewHolder(holder, 0)
    assertNull(holder.iconImageView.imageTintList)
    assertEquals(dp(40), holder.iconImageView.layoutParams.width)

    // The same row again with a plain glyph.
    adapter.onBindViewHolder(holder, 1)
    assertNotNull(holder.iconImageView.imageTintList)
    assertEquals(dp(24), holder.iconImageView.layoutParams.width)
  }

  @Test
  fun theCapsuleStartsWithItsDotAndNoSign() {
    val capsule = LayoutInflater.from(root.context).inflate(R.layout.map_buttons_hazard_capsule, root, false) as ViewGroup
    assertEquals(View.GONE, capsule.findViewById<View>(R.id.scar_capsule_sign).visibility)
    assertEquals(View.VISIBLE, capsule.findViewById<View>(R.id.scar_capsule_dot).visibility)
  }
}
