package app.organicmaps.journey

import android.graphics.Canvas
import app.organicmaps.sdk.routing.RoutingInfo

/** What the sign over the junction says. Its picture comes from the shared set of road signs. */
internal data class JunctionSign(val text: String) {
    @Suppress("UNUSED_PARAMETER")
    fun draw(canvas: Canvas, view: JunctionView, junction: Junction, density: Float) = Unit

    companion object {
        fun of(info: RoutingInfo): JunctionSign? = info.nextStreet?.takeIf { it.isNotEmpty() }?.let(::JunctionSign)
    }
}
