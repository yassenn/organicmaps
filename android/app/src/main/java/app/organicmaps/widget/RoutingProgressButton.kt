package app.organicmaps.widget

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.util.AttributeSet
import android.view.MotionEvent
import androidx.appcompat.widget.AppCompatButton
import androidx.core.content.ContextCompat
import app.organicmaps.R

class RoutingProgressButton @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = android.R.attr.buttonStyle,
) : AppCompatButton(context, attrs, defStyleAttr) {

    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = ContextCompat.getColor(context, R.color.button_accent_normal)
    }

    init {
        clipToOutline = true
    }

    var buildProgress: Int = 0
        set(value) {
            val clamped = value.coerceIn(0, 100)
            if (clamped == field) return
            field = clamped
            invalidate()
        }

    /** A disabled view gets no clicks, but the user still wants to know why the button is grey. */
    var disabledTapListener: Runnable? = null

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (isEnabled) return super.onTouchEvent(event)
        val isInside = event.x >= 0 && event.x < width && event.y >= 0 && event.y < height
        if (event.actionMasked == MotionEvent.ACTION_UP && isInside) disabledTapListener?.run()
        return true
    }

    override fun onDraw(canvas: Canvas) {
        if (buildProgress > 0) {
            val fillWidth = width * buildProgress / 100f
            if (layoutDirection == LAYOUT_DIRECTION_RTL) {
                canvas.drawRect(width - fillWidth, 0f, width.toFloat(), height.toFloat(), fillPaint)
            } else {
                canvas.drawRect(0f, 0f, fillWidth, height.toFloat(), fillPaint)
            }
        }
        super.onDraw(canvas)
    }
}
