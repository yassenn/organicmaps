package app.organicmaps.journey

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.view.View
import androidx.annotation.DrawableRes
import androidx.appcompat.content.res.AppCompatResources
import androidx.core.content.ContextCompat
import app.organicmaps.R
import app.scarpirates.journey.BarView

/** The route as a line up the side of the map: the car at the bottom, what is ahead at its distance above it. */
class RouteBarView(context: Context) : View(context) {
    /** What stands on the bar. */
    data class Icon(@DrawableRes val image: Int)

    private val density = resources.displayMetrics.density
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val line = RectF()
    private val car = Path()
    private val icons = HashMap<Int, android.graphics.drawable.Drawable?>()
    private var content: BarView<Icon>? = null
    private var topText = ""

    private val iconSize = ICON_DP * density
    private val top get() = (LABEL_DP + ICON_DP / 2) * density
    private val bottom get() = height - CAR_DP * density

    /** The smallest distance between two icons, as a part of the bar. */
    val minGap: Float get() = if (bottom > top) iconSize / (bottom - top) else 1f

    fun show(content: BarView<Icon>, topText: String) {
        if (content == this.content && topText == this.topText) return
        this.content = content
        this.topText = topText
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        val content = content ?: return
        val middle = width / 2f
        val half = LINE_DP * density / 2
        paint.style = Paint.Style.FILL
        line.set(middle - half - 2 * density, top - 2 * density, middle + half + 2 * density, bottom + 2 * density)
        paint.color = ContextCompat.getColor(context, R.color.white_primary)
        canvas.drawRoundRect(line, half + 2 * density, half + 2 * density, paint)
        line.inset(2 * density, 2 * density)
        paint.color = ContextCompat.getColor(context, R.color.scar_legend_route_normal)
        canvas.drawRoundRect(line, half, half, paint)

        for ((at, mark) in content.marks) draw(canvas, mark.what.image, middle, bottom - at * (bottom - top))
        if (content.hasEnd) draw(canvas, R.drawable.ic_scar_bar_finish, middle, top)
        drawCar(canvas, middle)
        drawLabel(canvas, middle)
    }

    private fun draw(canvas: Canvas, @DrawableRes image: Int, x: Float, y: Float) {
        val drawable = icons.getOrPut(image) { AppCompatResources.getDrawable(context, image)?.mutate() } ?: return
        val half = iconSize / 2
        drawable.setBounds((x - half).toInt(), (y - half).toInt(), (x + half).toInt(), (y + half).toInt())
        drawable.draw(canvas)
    }

    private fun drawCar(canvas: Canvas, x: Float) {
        val size = 9 * density
        val y = bottom + 2 * density
        car.rewind()
        car.moveTo(x, y - size)
        car.lineTo(x + size, y + size)
        car.lineTo(x, y + size * 0.45f)
        car.lineTo(x - size, y + size)
        car.close()
        paint.color = ContextCompat.getColor(context, R.color.scar_legend_route_normal)
        canvas.drawPath(car, paint)
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 2 * density
        paint.strokeJoin = Paint.Join.ROUND
        paint.color = ContextCompat.getColor(context, R.color.white_primary)
        canvas.drawPath(car, paint)
        paint.style = Paint.Style.FILL
    }

    /** How far the top is: white on dark, readable over every map. */
    private fun drawLabel(canvas: Canvas, x: Float) {
        paint.textAlign = Paint.Align.CENTER
        paint.textSize = 12 * resources.displayMetrics.density * resources.configuration.fontScale.coerceAtMost(1.3f)
        val fits = width - 6 * density
        val measured = paint.measureText(topText)
        if (measured > fits) paint.textSize *= fits / measured
        line.set(0f, 0f, width.toFloat(), 18 * density)
        paint.color = LABEL_BACKGROUND
        canvas.drawRoundRect(line, 9 * density, 9 * density, paint)
        paint.color = ContextCompat.getColor(context, R.color.white_primary)
        canvas.drawText(topText, x, line.centerY() - (paint.ascent() + paint.descent()) / 2, paint)
    }

    companion object {
        private const val ICON_DP = 26
        private const val LINE_DP = 7
        private const val LABEL_DP = 22
        private const val CAR_DP = 14
        private const val LABEL_BACKGROUND = 0xE6202124.toInt()
    }
}
