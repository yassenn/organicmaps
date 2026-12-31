package app.organicmaps.journey

import android.content.Context
import android.content.res.Configuration
import android.view.View
import android.widget.ImageView
import app.organicmaps.sdk.widgets.roadsigns.RoadSignDrawable

/** The speed limit of a kind of road, as its sign. */
internal object LimitSign {
    private const val SIZE_DP = 44
    private const val LOW_SIZE_DP = 36

    fun create(context: Context, limit: Int): View = ImageView(context).apply {
        val isLow = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        val size = ((if (isLow) LOW_SIZE_DP else SIZE_DP) * resources.displayMetrics.density).toInt()
        setImageDrawable(RoadSignDrawable(context, RoadSignDrawable.Kind.SPEED_LIMIT, limit.toString(), size))
        contentDescription = limit.toString()
    }
}
