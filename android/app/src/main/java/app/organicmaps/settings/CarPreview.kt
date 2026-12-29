package app.organicmaps.settings

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.PorterDuffColorFilter
import android.graphics.RectF
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.util.AttributeSet
import android.view.View
import android.view.ViewGroup
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import androidx.annotation.ColorInt
import androidx.annotation.DrawableRes
import androidx.preference.Preference
import androidx.preference.PreferenceViewHolder
import app.organicmaps.R
import app.organicmaps.sdk.PositionMarker
import com.google.android.material.R as MaterialR
import com.google.android.material.color.MaterialColors

/** How the marker car looks: which one, its size in percent and its halo, null for none. */
data class CarLook(val carId: String, val size: Int, @param:ColorInt val halo: Int?)

/**
 * The car on a piece of a light and of a dark map, about as large as on the map while navigating. The pictures are made
 * by tools/python/night3d/render_cars_preview.py.
 */
class CarPreviewView(context: Context, attrs: AttributeSet?) : View(context, attrs) {
    private var look: CarLook? = null
    private var car: Bitmap? = null
    private var haloMask: Bitmap? = null

    private val groundPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val picture = Paint(Paint.FILTER_BITMAP_FLAG)
    private val halo = Paint(Paint.FILTER_BITMAP_FLAG)
    private val corners = Path()
    private val place = RectF()

    fun show(look: CarLook) {
        if (look == this.look) return
        if (look.carId != this.look?.carId) {
            car = load(pictureOf(look.carId))
            haloMask = load(haloOf(look.carId))
        }
        this.look = look
        halo.colorFilter = look.halo?.let { PorterDuffColorFilter(it, PorterDuff.Mode.SRC_IN) }
        invalidate()
    }

    private fun load(@DrawableRes id: Int) = BitmapFactory.decodeResource(resources, id)

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        val radius = 12 * resources.displayMetrics.density
        corners.reset()
        corners.addRoundRect(0f, 0f, w.toFloat(), h.toFloat(), radius, radius, Path.Direction.CW)
    }

    override fun onDraw(canvas: Canvas) {
        val look = look ?: return
        val car = car ?: return
        val height = height.toFloat()
        val half = width / 2f
        val carHeight = PICTURE_HEIGHT * DP_PER_UNIT * resources.displayMetrics.density * look.size / 100
        val carWidth = carHeight * car.width / car.height
        canvas.clipPath(corners)
        for ((i, ground) in GROUNDS.withIndex()) {
            val left = i * half
            canvas.save()
            canvas.clipRect(left, 0f, left + half, height)
            groundPaint.color = ground
            canvas.drawRect(left, 0f, left + half, height, groundPaint)
            val x = left + half / 2
            place.set(x - carWidth / 2, (height - carHeight) / 2, x + carWidth / 2, (height + carHeight) / 2)
            if (look.halo != null) haloMask?.let { canvas.drawBitmap(it, null, place, halo) }
            canvas.drawBitmap(car, null, place, picture)
            canvas.restore()
        }
    }

    private companion object {
        /** The height of the pictures in units of the mesh, see render_cars_preview.py. */
        const val PICTURE_HEIGHT = 3.8f

        /** kArrowSize * kArrow3dScaleMax of libs/drape_frontend/arrow3d.cpp. */
        const val DP_PER_UNIT = 12f * 2.2f

        /** The land of the light and of the dark map. */
        val GROUNDS = intArrayOf(0xFFF1F5F8.toInt(), 0xFF0B1428.toInt())

        fun pictureOf(carId: String) = when (carId) {
            PositionMarker.CAR_RENAULT_MEGANE -> R.drawable.car_preview_megane
            PositionMarker.CAR_FORD_KUGA -> R.drawable.car_preview_kuga
            else -> R.drawable.car_preview_208
        }

        fun haloOf(carId: String) = when (carId) {
            PositionMarker.CAR_RENAULT_MEGANE -> R.drawable.car_preview_megane_halo
            PositionMarker.CAR_FORD_KUGA -> R.drawable.car_preview_kuga_halo
            else -> R.drawable.car_preview_208_halo
        }
    }
}

/** The preview and a button that gives the car its usual size back. */
class CarPreviewPreference(context: Context, attrs: AttributeSet?) : Preference(context, attrs) {
    private var look: CarLook? = null
    private var view: CarPreviewView? = null
    private var reset: View? = null
    private var onReset: Runnable? = null

    init {
        layoutResource = R.layout.preference_car_preview
        isSelectable = false
        isPersistent = false
    }

    fun setOnResetListener(listener: Runnable) {
        onReset = listener
    }

    /** Draws at once and without a new binding of the row, for a finger on the slider. */
    fun show(look: CarLook) {
        this.look = look
        update()
    }

    private fun update() {
        val look = look ?: return
        view?.show(look)
        reset?.isEnabled = look.size != PositionMarker.DEFAULT_CAR_SIZE
    }

    override fun onBindViewHolder(holder: PreferenceViewHolder) {
        super.onBindViewHolder(holder)
        view = holder.findViewById(R.id.car_preview) as CarPreviewView
        reset = holder.findViewById(R.id.car_size_reset).also { it.setOnClickListener { onReset?.run() } }
        update()
    }
}

/** A row of colors to pick from, and one more of the user's own. */
class HaloColorPreference(context: Context, attrs: AttributeSet?) : Preference(context, attrs) {
    interface Listener {
        fun onHaloColorPicked(@ColorInt color: Int)
        fun onCustomHaloColor()
    }

    var listener: Listener? = null

    @ColorInt
    private var color = 0
    private val presets = context.resources.getIntArray(R.array.marker_halo_colors)
    private var row: LinearLayout? = null

    init {
        layoutResource = R.layout.preference_halo_color
        isSelectable = false
        isPersistent = false
    }

    /** Changes the circles in place, so that a screen reader stays on the one just tapped. */
    fun setColor(@ColorInt color: Int) {
        this.color = color
        update()
    }

    override fun onBindViewHolder(holder: PreferenceViewHolder) {
        super.onBindViewHolder(holder)
        val row = holder.findViewById(R.id.halo_colors) as LinearLayout
        this.row = row
        if (row.childCount == 0) {
            for (name in context.resources.getStringArray(R.array.marker_halo_color_names)) row.addView(circle(name))
            row.addView(circle(context.getString(R.string.marker_halo_custom_color)))
        }
        for ((i, preset) in presets.withIndex()) {
            row.getChildAt(i).setOnClickListener { listener?.onHaloColorPicked(preset) }
        }
        row.getChildAt(presets.size).setOnClickListener { listener?.onCustomHaloColor() }
        update()
    }

    private fun update() {
        val row = row ?: return
        for ((i, preset) in presets.withIndex()) paint(row.getChildAt(i), preset, preset == color)

        val own = color !in presets
        val custom = row.getChildAt(presets.size) as ImageView
        paint(custom, if (own) color else MaterialColors.getColor(row, MaterialR.attr.colorSurface), own)
        custom.setImageResource(R.drawable.ic_plus)
        custom.setColorFilter(
            when {
                !own -> MaterialColors.getColor(row, android.R.attr.textColorSecondary)
                MaterialColors.isColorLight(color) -> Color.BLACK
                else -> Color.WHITE
            },
        )
    }

    private fun circle(name: String) = ImageButton(context).apply {
        val size = (TOUCH_DP * resources.displayMetrics.density).toInt()
        layoutParams = ViewGroup.LayoutParams(size, size)
        scaleType = ImageView.ScaleType.CENTER
        contentDescription = name
    }

    private fun paint(circle: View, @ColorInt fill: Int, isPicked: Boolean) {
        val dp = circle.resources.displayMetrics.density
        // The thin line is for a white circle on a white screen.
        val layers = mutableListOf(oval(fill, dp.toInt().coerceAtLeast(1), RIM) to (9 * dp).toInt())
        if (isPicked) {
            val accent = MaterialColors.getColor(circle, androidx.appcompat.R.attr.colorAccent)
            layers += oval(Color.TRANSPARENT, (3 * dp).toInt(), accent) to (3 * dp).toInt()
        }
        circle.background = LayerDrawable(layers.map { it.first }.toTypedArray()).apply {
            for ((i, layer) in layers.withIndex()) {
                setLayerInset(i, layer.second, layer.second, layer.second, layer.second)
            }
        }
        circle.setPadding(0, 0, 0, 0)
        circle.isSelected = isPicked
    }

    private fun oval(@ColorInt fill: Int, stroke: Int, @ColorInt line: Int) = GradientDrawable().apply {
        shape = GradientDrawable.OVAL
        setColor(fill)
        setStroke(stroke, line)
    }

    private companion object {
        const val TOUCH_DP = 48
        const val RIM = 0x66808080
    }
}
