package app.organicmaps.settings

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.util.TypedValue
import android.view.ContextThemeWrapper
import android.view.View
import android.view.View.MeasureSpec
import android.view.ViewGroup
import android.widget.TextView
import androidx.core.graphics.ColorUtils
import androidx.preference.ListPreference
import androidx.preference.Preference
import androidx.preference.PreferenceGroupAdapter
import androidx.preference.PreferenceManager
import androidx.preference.PreferenceViewHolder
import androidx.preference.SeekBarPreference
import androidx.preference.TwoStatePreference
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import app.organicmaps.R
import app.organicmaps.sdk.PositionMarker
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, qualifiers = "en-w411dp-h891dp-xxhdpi")
class CarPreviewTest {
    private val context = ContextThemeWrapper(RuntimeEnvironment.getApplication(), R.style.MwmTheme)
    private val cars =
        listOf(PositionMarker.CAR_PEUGEOT_208, PositionMarker.CAR_RENAULT_MEGANE, PositionMarker.CAR_FORD_KUGA)

    private fun bind(preference: Preference): View {
        val row = View.inflate(context, preference.layoutResource, null)
        preference.onBindViewHolder(PreferenceViewHolder.createInstanceForTests(row))
        return row
    }

    private fun draw(row: View, name: String? = null): Bitmap {
        val width = 1100
        row.measure(
            MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY),
            MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED),
        )
        row.layout(0, 0, width, row.measuredHeight)
        val bitmap = Bitmap.createBitmap(width, row.measuredHeight, Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(Color.WHITE)
        row.draw(Canvas(bitmap))
        val dir = System.getenv("CAR_PREVIEW_IMAGES")
        if (dir != null && name != null) {
            File(dir, "$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
        return bitmap
    }

    @Test
    fun `the preview shows the car, its size and its halo`() {
        val preference = CarPreviewPreference(context, null)
        val row = bind(preference)
        val pictures = mutableListOf<Bitmap>()
        for (car in cars) {
            for (size in listOf(50, 100, 250)) {
                for (halo in listOf(null, Color.BLUE, Color.RED)) {
                    preference.show(CarLook(car, size, halo))
                    pictures += draw(row, "preview-$car-$size-${halo?.let(Integer::toHexString)}")
                }
            }
        }
        for ((i, one) in pictures.withIndex()) {
            for (other in pictures.drop(i + 1)) assertFalse(one.sameAs(other))
        }
    }

    @Test
    fun `the reset is for another size only`() {
        val preference = CarPreviewPreference(context, null)
        var resets = 0
        preference.setOnResetListener { ++resets }
        val button = bind(preference).findViewById<View>(R.id.car_size_reset)
        preference.show(CarLook(cars[0], 100, null))
        assertFalse(button.isEnabled)
        preference.show(CarLook(cars[0], 105, null))
        assertTrue(button.isEnabled)
        button.performClick()
        assertEquals(1, resets)
    }

    @Test
    fun `the reset is readable by day and at night`() {
        for ((mode, background) in listOf("notnight" to Color.WHITE, "night" to Color.rgb(48, 48, 48))) {
            RuntimeEnvironment.setQualifiers("+$mode")
            val themed = ContextThemeWrapper(RuntimeEnvironment.getApplication(), R.style.MwmTheme)
            val row = View.inflate(themed, CarPreviewPreference(themed, null).layoutResource, null)
            val button = row.findViewById<TextView>(R.id.car_size_reset)
            button.isEnabled = true
            val text = ColorUtils.compositeColors(button.currentTextColor, background)
            assertTrue(mode, ColorUtils.calculateContrast(text, background) >= 4.5)
        }
    }

    @Test
    fun `every color can be picked and the picked one is marked`() {
        val presets = context.resources.getIntArray(R.array.marker_halo_colors)
        val names = context.resources.getStringArray(R.array.marker_halo_color_names)
        assertEquals(presets.size, names.size)
        for (preset in presets) assertEquals(255, Color.alpha(preset))

        val picked = mutableListOf<Int>()
        var custom = 0
        val preference = HaloColorPreference(context, null)
        preference.listener = object : HaloColorPreference.Listener {
            override fun onHaloColorPicked(color: Int) {
                picked += color
            }

            override fun onCustomHaloColor() {
                ++custom
            }
        }
        for (color in presets.toList() + 0xFF123456.toInt()) {
            preference.setColor(color)
            val row = bind(preference)
            draw(row, "colors-${Integer.toHexString(color)}")
            val circles = row.findViewById<ViewGroup>(R.id.halo_colors)
            assertEquals(presets.size + 1, circles.childCount)
            val selected = (0 until circles.childCount).filter { circles.getChildAt(it).isSelected }
            val index = presets.indexOf(color)
            assertEquals(listOf(if (index >= 0) index else presets.size), selected)
            assertTrue((0 until circles.childCount).all { circles.getChildAt(it).contentDescription.isNotEmpty() })
        }
        val circles = bind(preference).findViewById<ViewGroup>(R.id.halo_colors)
        for (i in 0 until circles.childCount) circles.getChildAt(i).performClick()
        assertEquals(presets.toList(), picked)
        assertEquals(1, custom)

        // The same views after a pick, for the focus of a screen reader.
        val first = circles.getChildAt(0)
        preference.setColor(presets[0])
        assertTrue(first === circles.getChildAt(0) && first.isSelected)
        assertEquals(1, (0 until circles.childCount).count { circles.getChildAt(it).isSelected })
    }

    @Test
    fun `the settings screen has the rows`() {
        val screen = PreferenceManager(context).let { it.inflateFromResource(context, R.xml.prefs_main, null) }
        fun <T : Preference> row(key: Int): T = screen.findPreference<T>(context.getString(key))!!
        val size = row<SeekBarPreference>(R.string.pref_marker_car_size)
        assertEquals(50, size.min)
        assertEquals(250, size.max)
        assertFalse(row<TwoStatePreference>(R.string.pref_marker_halo).isPersistent)
        assertNotNull(row<HaloColorPreference>(R.string.pref_marker_halo_color))
        assertNotNull(row<CarPreviewPreference>(R.string.pref_marker_car_preview))
    }

    @Test
    fun `the lower view needs the tilt to be followed and keeps its value`() {
        // As PreferenceFragmentCompat does.
        val theme = TypedValue()
        context.theme.resolveAttribute(androidx.preference.R.attr.preferenceTheme, theme, true)
        val overlay = theme.resourceId.takeIf { it != 0 } ?: androidx.preference.R.style.PreferenceThemeOverlay
        context.theme.applyStyle(overlay, false)
        val manager = PreferenceManager(context)
        val screen = manager.inflateFromResource(context, R.xml.prefs_main, null)
        manager.setPreferences(screen)
        fun <T : Preference> row(key: Int): T = screen.findPreference<T>(context.getString(key))!!
        val follow = row<TwoStatePreference>(R.string.pref_marker_follow_tilt)
        val low = row<TwoStatePreference>(R.string.pref_marker_low_view)
        val order = listOf(row<SeekBarPreference>(R.string.pref_marker_car_size), follow, low)
        assertEquals(order.map { it.order }.sorted().distinct(), order.map { it.order })
        assertFalse(follow.isPersistent || low.isPersistent)
        screen.onAttached()

        // What the settings screen shows for every saved value, see SettingsPrefsFragment.
        for (isFollowed in listOf(true, false, true)) {
            for (isLow in listOf(false, true)) {
                follow.isChecked = isFollowed
                low.isChecked = isLow
                assertEquals(isFollowed, low.isEnabled)
                assertEquals(isLow, low.isChecked)
            }
        }

        // The rows of the car, for a look at them.
        row<ListPreference>(R.string.pref_position_marker).setValueIndex(1)
        row<ListPreference>(R.string.pref_marker_car).setValueIndex(0)
        row<TwoStatePreference>(R.string.pref_marker_car_auto).isChecked = true
        row<SeekBarPreference>(R.string.pref_marker_car_size).value = 250
        row<CarPreviewPreference>(R.string.pref_marker_car_preview).show(CarLook(cars[0], 250, null))
        val rows = row<Preference>(R.string.pref_position_marker).parent!!
        val last = row<Preference>(R.string.pref_marker_halo).order
        for (i in 0 until rows.preferenceCount) {
            rows.getPreference(i).isVisible = rows.getPreference(i).order in 5..last
        }
        for (i in 0 until screen.preferenceCount) screen.getPreference(i).isVisible = screen.getPreference(i) === rows
        val pictures = mutableListOf<Bitmap>()
        for (isFollowed in listOf(true, false)) {
            follow.isChecked = isFollowed
            low.isChecked = false
            val list = RecyclerView(context)
            list.layoutManager = LinearLayoutManager(context)
            list.adapter = PreferenceGroupAdapter(screen)
            pictures += draw(list, "settings-${if (isFollowed) "on" else "off"}")
        }
        assertFalse(pictures[0].sameAs(pictures[1]))
    }
}
