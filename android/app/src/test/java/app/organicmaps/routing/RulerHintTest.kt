package app.organicmaps.routing

import android.app.Application
import android.view.ContextThemeWrapper
import android.view.LayoutInflater
import android.view.View
import android.widget.TextView
import app.organicmaps.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The hint of the ruler is long, so it has to wrap next to the buttons of the plan instead of being cut off. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class)
class RulerHintTest {
    private fun checkHint(fontScale: Float) {
        RuntimeEnvironment.setFontScale(fontScale)
        val context = ContextThemeWrapper(RuntimeEnvironment.getApplication(), R.style.MwmTheme_MainActivity)
        val panel = LayoutInflater.from(context).inflate(R.layout.altitude_chart_panel, null)
        val hint = panel.findViewById<TextView>(R.id.ruler_hint)
        assertEquals(View.GONE, hint.visibility)
        hint.visibility = View.VISIBLE

        val width = context.resources.displayMetrics.widthPixels
        panel.measure(
            View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
        )
        panel.layout(0, 0, width, panel.measuredHeight)

        val text = hint.layout
        val shown = "width $width, hint ${hint.width}x${hint.height}, ${text.lineCount} lines of ${text.height}"
        assertTrue(shown, text.lineCount > 1)
        assertEquals(shown, hint.text.length, text.getLineEnd(text.lineCount - 1))
        assertTrue(shown, (0 until text.lineCount).all { text.getEllipsisCount(it) == 0 })
        assertTrue(shown, (0 until text.lineCount).all { text.getLineMax(it) <= hint.width })
        assertTrue(shown, text.height <= hint.height)
        assertTrue(shown, hint.bottom <= (hint.parent as View).height)
    }

    @Test
    @Config(qualifiers = "w360dp-h780dp-xxhdpi")
    fun wrapsOnPhone() = checkHint(1f)

    @Test
    @Config(qualifiers = "w320dp-h570dp-xhdpi")
    fun wrapsOnSmallScreenWithLargeText() = checkHint(2f)
}
