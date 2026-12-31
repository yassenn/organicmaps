package app.organicmaps.journey

import android.content.Context
import android.view.View
import android.widget.TextView
import androidx.core.content.ContextCompat
import app.organicmaps.R

/** The speed limit of a kind of road. A plain number until the shared set of road signs is there. */
internal object LimitSign {
    fun create(context: Context, limit: Int, @Suppress("UNUSED_PARAMETER") region: String): View = TextView(context).apply {
        text = limit.toString()
        textSize = 24f
        setTextColor(ContextCompat.getColor(context, R.color.white_primary))
    }
}
