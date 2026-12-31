package app.organicmaps.journey

import android.content.Context
import android.graphics.Canvas
import android.util.AttributeSet
import android.view.View
import app.organicmaps.MwmApplication
import app.organicmaps.sdk.downloader.MapManager
import app.organicmaps.sdk.routing.RoutingInfo
import app.organicmaps.util.ThemeUtils
import app.scarpirates.journey.Junction
import app.scarpirates.journey.JunctionPicture
import app.scarpirates.journey.JunctionSign

/** The [JunctionPicture] on the phone. */
class JunctionView @JvmOverloads constructor(context: Context, attrs: AttributeSet? = null) : View(context, attrs) {
    internal val picture = JunctionPicture(context, resources.displayMetrics.density, ThemeUtils.isDarkTheme(context))

    fun show(junction: Junction, info: RoutingInfo) = show(junction, JunctionSign.of(info))

    internal fun show(junction: Junction, sign: JunctionSign?) {
        if (picture.show(junction, sign, ::region)) invalidate()
    }

    private fun region(): String {
        val location = (context.applicationContext as? MwmApplication)?.locationHelper?.savedLocation ?: return ""
        return MapManager.nativeFindCountry(location.latitude, location.longitude).orEmpty()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) = picture.setSize(w, h)

    override fun onDraw(canvas: Canvas) = picture.draw(canvas)
}
