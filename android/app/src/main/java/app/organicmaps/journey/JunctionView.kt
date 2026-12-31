package app.organicmaps.journey

import android.content.Context
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.drawable.Drawable
import android.util.AttributeSet
import android.view.View
import app.organicmaps.MwmApplication
import app.organicmaps.sdk.downloader.MapManager
import app.organicmaps.sdk.routing.RoutingInfo
import app.organicmaps.util.ThemeUtils
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/** A drawn picture of the [Junction] ahead from the driver's seat, with the lanes to take in the route's colour. */
class JunctionView @JvmOverloads constructor(context: Context, attrs: AttributeSet? = null) : View(context, attrs) {
    private val density = resources.displayMetrics.density
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val path = Path()
    private val clip = Path()
    private val arrow = Path()
    private val bounds = RectF()
    private val isNight = ThemeUtils.isDarkTheme(context)
    private var sky: Shader? = null
    private var junction: Junction? = null
    private var sign: JunctionSign? = null
    private var board: Drawable? = null

    fun show(junction: Junction, info: RoutingInfo) = show(junction, JunctionSign.of(info))

    internal fun show(junction: Junction, sign: JunctionSign?) {
        if (junction == this.junction && sign == this.sign) return
        this.junction = junction
        this.sign = sign
        updateBoard()
        invalidate()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        bounds.set(0f, 0f, w.toFloat(), h.toFloat())
        clip.rewind()
        clip.addRoundRect(bounds, CORNER_DP * density, CORNER_DP * density, Path.Direction.CW)
        val colors = if (isNight) intArrayOf(0xFF0B1220.toInt(), 0xFF25344D.toInt())
        else intArrayOf(0xFF7DB7E8.toInt(), 0xFFDCEEFA.toInt())
        sky = LinearGradient(0f, 0f, 0f, h * HORIZON, colors[0], colors[1], Shader.TileMode.CLAMP)
        updateBoard()
    }

    /** The board stands where the way to take goes. */
    private fun updateBoard() {
        val junction = junction
        board = null
        if (junction == null || width == 0) return
        val margin = (BOARD_MARGIN_DP * density).toInt()
        val sign = sign ?: return
        val region = region()
        // Smaller when it has much to say: the road must not hide its lower line.
        var boardWidth = min(width * BOARD_WIDTH, BOARD_MAX_DP * density).toInt()
        val room = height * HORIZON - margin
        var drawn = sign.board(context, region, boardWidth)
        if (drawn.intrinsicHeight > room) {
            boardWidth = (boardWidth * room / drawn.intrinsicHeight).toInt()
            drawn = sign.board(context, region, boardWidth)
        }
        board = drawn.also {
            val isAtRight = junction.isRight == junction.takesExit
            val left = if (isAtRight) width - margin - boardWidth else margin
            it.setBounds(left, margin, left + boardWidth, margin + it.intrinsicHeight)
        }
    }

    /** The colours of the board are the country's. */
    private fun region(): String {
        val location = (context.applicationContext as? MwmApplication)?.locationHelper?.savedLocation ?: return ""
        return MapManager.nativeFindCountry(location.latitude, location.longitude).orEmpty()
    }

    private fun drawBoard(canvas: Canvas) {
        val board = board ?: return
        val at = board.bounds
        paint.color = POST_COLOR
        val half = 1.5f * density
        for (post in listOf(at.left + at.width() * 0.2f, at.left + at.width() * 0.8f))
            canvas.drawRect(post - half, at.exactCenterY(), post + half, max(height * HORIZON, at.bottom.toFloat()) + 8 * density, paint)
        board.draw(canvas)
    }

    /**
     * The driver sits over the lanes to take: these lie straight ahead up to the fork, so the way on the picture leans
     * only where the driver turns. From the lane's edge, counted  from the left of the road, and the way ahead (0 at the car,
     * 1 at the horizon).
     */
    private fun x(edge: Float, ahead: Float, junction: Junction, isLeaving: Boolean): Float {
        val scale = scale(ahead)
        val laneWidth = width * ROAD_WIDTH / junction.lanes.coerceAtLeast(MIN_LANES)
        val side = if (junction.isRight) 1 else -1
        val beyond = ((ahead - FORK) / (1 - FORK)).coerceAtLeast(0f)
        val shift = if (isLeaving) side * beyond * beyond * LEAVE_LANES else 0f
        val driver = (junction.first + junction.last + 1) / 2f
        val eye = width / 2f + (driver - junction.lanes / 2f) * laneWidth * EYE_ASIDE
        return eye + (edge - driver + shift) * laneWidth * scale
    }

    private fun y(ahead: Float) = height * HORIZON + height * (1 - HORIZON) * (scale(ahead) - scale(1f)) / (1 - scale(1f))

    /** How large things are there, 1 at the car. */
    private fun scale(ahead: Float) = 1 / (1 + ahead * DEPTH)

    override fun onDraw(canvas: Canvas) {
        val junction = junction ?: return
        canvas.save()
        canvas.clipPath(clip)
        paint.style = Paint.Style.FILL
        paint.shader = sky
        canvas.drawRect(0f, 0f, bounds.right, height * HORIZON, paint)
        paint.shader = null
        paint.color = if (isNight) 0xFF16261C.toInt() else 0xFF8DB36B.toInt()
        canvas.drawRect(0f, height * HORIZON, bounds.right, bounds.bottom, paint)

        // It stands behind the road.
        drawBoard(canvas)

        val exitFrom = if (junction.isRight) junction.lanes - junction.exitLanes else 0
        val exitTo = if (junction.isRight) junction.lanes else junction.exitLanes
        val mainFrom = if (junction.isRight) 0 else junction.exitLanes
        val mainTo = if (junction.isRight) exitFrom else junction.lanes
        // The road that is not taken lies under the other one where they part.
        for (isLeaving in listOf(!junction.takesExit, junction.takesExit)) {
            val from = if (isLeaving) exitFrom else mainFrom
            val to = if (isLeaving) exitTo else mainTo
            if (from < to) drawRoad(canvas, junction, from, to, isLeaving)
        }
        // The lanes to take keep their colour also where the other road was drawn over them.
        drawWay(canvas, junction)
        canvas.restore()
    }

    private fun drawRoad(canvas: Canvas, junction: Junction, from: Int, to: Int, isLeaving: Boolean) {
        paint.style = Paint.Style.FILL
        paint.color = if (isNight) 0xFF343A44.toInt() else 0xFF5A616B.toInt()
        strip(from - SHOULDER, to + SHOULDER, 0f, 1f, junction, isLeaving)
        canvas.drawPath(path, paint)
        paint.color = 0xFFF2F4F7.toInt()
        // Between the two roads there is a broken line up to where they part and a solid one after it.
        val inner = if (isLeaving == junction.isRight) from else to
        for (edge in from..to) {
            val isOuter = edge == from || edge == to
            if (!isOuter || edge == inner && junction.exitLanes < junction.lanes) dashes(canvas, edge, junction, isLeaving, isOuter)
            else line(canvas, edge.toFloat(), 0f, 1f, junction, isLeaving)
        }
    }

    private fun line(canvas: Canvas, edge: Float, from: Float, to: Float, junction: Junction, isLeaving: Boolean) {
        strip(edge - LINE / 2, edge + LINE / 2, from, to, junction, isLeaving)
        canvas.drawPath(path, paint)
    }

    private fun dashes(canvas: Canvas, edge: Int, junction: Junction, isLeaving: Boolean, isSolidAfterFork: Boolean) {
        var at = 0.02f
        while (at < if (isSolidAfterFork) FORK else 1f) {
            line(canvas, edge.toFloat(), at, at + DASH, junction, isLeaving)
            at += 2.1f * DASH
        }
        if (isSolidAfterFork) line(canvas, edge.toFloat(), FORK, 1f, junction, isLeaving)
    }

    /** A band in the lanes to take, with a head at its end. */
    private fun drawWay(canvas: Canvas, junction: Junction) {
        val first = junction.first.toFloat()
        val last = junction.last + 1f
        paint.color = 0x660087FF
        strip(first + LINE, last - LINE, 0f, 1f, junction, junction.takesExit)
        canvas.drawPath(path, paint)
        arrow((first + last) / 2, junction)
        paint.style = Paint.Style.STROKE
        paint.strokeJoin = Paint.Join.ROUND
        paint.strokeWidth = OUTLINE_DP * 2 * density
        paint.color = 0xFFFFFFFF.toInt()
        canvas.drawPath(arrow, paint)
        paint.style = Paint.Style.FILL
        paint.color = 0xFF0087FF.toInt()
        canvas.drawPath(arrow, paint)
    }

    /** Its body lies on the road; its head points along the picture, so that it keeps its shape in a bend. */
    private fun arrow(middle: Float, junction: Junction) {
        val isLeaving = junction.takesExit
        strip(middle - ARROW_HALF, middle + ARROW_HALF, ARROW_FROM, ARROW_NECK, junction, isLeaving)
        arrow.set(path)
        val x = x(middle, ARROW_NECK, junction, isLeaving)
        val y = y(ARROW_NECK)
        val (dx, dy) = heading(junction)
        val size = HEAD_DP * density
        path.rewind()
        path.moveTo(x + dx * size * 1.3f, y + dy * size * 1.3f)
        path.lineTo(x - dy * size - dx * size * 0.1f, y + dx * size - dy * size * 0.1f)
        path.lineTo(x + dy * size - dx * size * 0.1f, y - dx * size - dy * size * 0.1f)
        path.close()
        arrow.op(path, Path.Op.UNION)
    }

    /** Where the head of the arrow points, one long; up is negative as on the screen. */
    internal fun heading(junction: Junction): Pair<Float, Float> {
        val middle = (junction.first + junction.last + 1) / 2f
        val dx = x(middle, ARROW_NECK + STEP, junction, junction.takesExit) - x(middle, ARROW_NECK, junction, junction.takesExit)
        val dy = y(ARROW_NECK + STEP) - y(ARROW_NECK)
        val length = hypot(dx, dy)
        return dx / length to dy / length
    }

    private fun strip(left: Float, right: Float, from: Float, to: Float, junction: Junction, isLeaving: Boolean) {
        path.rewind()
        path.moveTo(x(left, from, junction, isLeaving), y(from))
        var ahead = from + STEP
        while (ahead < to) {
            path.lineTo(x(left, ahead, junction, isLeaving), y(ahead))
            ahead += STEP
        }
        path.lineTo(x(left, to, junction, isLeaving), y(to))
        path.lineTo(x(right, to, junction, isLeaving), y(to))
        while (ahead > from) {
            if (ahead < to) path.lineTo(x(right, ahead, junction, isLeaving), y(ahead))
            ahead -= STEP
        }
        path.lineTo(x(right, from, junction, isLeaving), y(from))
        path.close()
    }

    private companion object {
        const val POST_COLOR = 0xFF7A828C.toInt()
        const val CORNER_DP = 12
        const val BOARD_MARGIN_DP = 5
        const val BOARD_MAX_DP = 150
        const val BOARD_WIDTH = 0.52f
        const val HORIZON = 0.55f
        const val ROAD_WIDTH = 0.84f

        /** How much of the way from the middle of the road to the lanes to take shows as such on the picture. */
        const val EYE_ASIDE = 0.35f
        const val MIN_LANES = 3
        const val DEPTH = 5f

        /** Where the roads part, and how far the one that leaves has gone at the horizon, in lanes. */
        const val FORK = 0.1f
        const val LEAVE_LANES = 22f
        const val SHOULDER = 0.18f
        const val LINE = 0.05f
        const val DASH = 0.045f
        const val STEP = 0.02f
        const val ARROW_FROM = 0.03f
        const val ARROW_NECK = 0.34f
        const val ARROW_HALF = 0.17f
        const val HEAD_DP = 15
        const val OUTLINE_DP = 2
    }
}
