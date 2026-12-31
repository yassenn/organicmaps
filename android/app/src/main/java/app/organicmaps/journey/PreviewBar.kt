package app.organicmaps.journey

import android.content.res.Configuration
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import androidx.constraintlayout.widget.ConstraintLayout
import app.organicmaps.R
import app.organicmaps.util.UiUtils

/** Pause, speed and end of a preview drive, over the navigation menu where a real drive has "Radar here". */
class PreviewBar private constructor(private val bar: View, private val onShownChanged: Runnable) {
    private val listener = PreviewControl.Listener(::update)

    init {
        bar.findViewById<View>(R.id.scar_preview_pause).setOnClickListener { PreviewControl.drive?.togglePause() }
        bar.findViewById<View>(R.id.scar_preview_speed).setOnClickListener { PreviewControl.drive?.nextFactor() }
        bar.findViewById<View>(R.id.scar_preview_end).setOnClickListener { PreviewControl.stop() }
    }

    fun start() {
        PreviewControl.setListener(listener)
        update()
    }

    fun stop() = PreviewControl.removeListener(listener)

    private fun update() {
        val drive = PreviewControl.drive
        UiUtils.showIf(drive != null, bar)
        onShownChanged.run()
        if (drive == null) return
        val context = bar.context
        bar.findViewById<ImageView>(R.id.scar_preview_pause).apply {
            setImageResource(if (drive.isPaused) R.drawable.ic_scar_play else R.drawable.ic_scar_pause)
            contentDescription = context.getString(
                if (drive.isPaused) R.string.scar_preview_resume else R.string.scar_preview_pause,
            )
        }
        bar.findViewById<TextView>(R.id.scar_preview_speed_text).text = "\u00D7${drive.factor}"
        bar.findViewById<View>(R.id.scar_preview_speed).contentDescription =
            context.getString(R.string.scar_preview_speed, drive.factor)
    }

    companion object {
        /** Null on the screens without navigation. */
        @JvmStatic
        fun create(frame: View, onShownChanged: Runnable): PreviewBar? {
            if (frame !is ConstraintLayout) return null
            val res = frame.resources
            val bar = LayoutInflater.from(frame.context).inflate(R.layout.scar_preview_bar, frame, false)
            val wrap = ViewGroup.LayoutParams.WRAP_CONTENT
            val params = ConstraintLayout.LayoutParams(wrap, wrap).apply {
                bottomToBottom = ConstraintLayout.LayoutParams.PARENT_ID
                bottomMargin = res.getDimensionPixelSize(R.dimen.nav_menu_height) +
                    res.getDimensionPixelSize(R.dimen.scar_space_3)
                if (res.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE) {
                    endToStart = R.id.map_buttons_inner_right
                } else {
                    startToStart = ConstraintLayout.LayoutParams.PARENT_ID
                    endToEnd = ConstraintLayout.LayoutParams.PARENT_ID
                }
            }
            frame.addView(bar, params)
            return PreviewBar(bar, onShownChanged)
        }
    }
}
