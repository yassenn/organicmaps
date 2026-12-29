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
import android.graphics.drawable.InsetDrawable
import android.graphics.drawable.LayerDrawable
import android.util.AttributeSet
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import androidx.annotation.ColorInt
import androidx.annotation.DrawableRes
import androidx.preference.Preference
import androidx.preference.PreferenceViewHolder
import app.organicmaps.R
import app.organicmaps.sdk.PositionMarker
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

    init {
        layoutResource = R.layout.preference_halo_color
        isSelectable = false
        isPersistent = false
    }

    fun setColor(@ColorInt color: Int) {
        if (color == this.color) return
        this.color = color
        notifyChanged()
    }

    override fun onBindViewHolder(holder: PreferenceViewHolder) {
        super.onBindViewHolder(holder)
        val row = holder.findViewById(R.id.halo_colors) as LinearLayout
        row.removeAllViews()
        val presets = context.resources.getIntArray(R.array.marker_halo_colors)
        val names = context.resources.getStringArray(R.array.marker_halo_color_names)
        for ((preset, name) in presets.zip(names)) {
            row.addView(circle(row, preset, name, preset == color) { listener?.onHaloColorPicked(preset) })
        }
        val own = color !in presets
        val custom = circle(
            row,
            if (own) color else MaterialColors.getColor(row, com.google.android.material.R.attr.colorSurface),
            context.getString(R.string.marker_halo_custom_color),
            own,
        ) { listener?.onCustomHaloColor() }
        custom.addView(
            ImageView(context).apply {
                setImageResource(R.drawable.ic_plus)
                scaleType = ImageView.ScaleType.CENTER
                val dark = own && MaterialColors.isColorLight(color)
                setColorFilter(
                    when {
                        !own -> MaterialColors.getColor(row, android.R.attr.textColorSecondary)
                        dark -> 0xFF000000.toInt()
                        else -> 0xFFFFFFFF.toInt()
                    },
                )
            },
        )
        row.addView(custom)
    }

    private fun circle(row: View, @ColorInt fill: Int, name: String, isPicked: Boolean, onClick: () -> Unit) =
        FrameLayout(context).apply {
            val dp = resources.displayMetrics.density
            layoutParams = ViewGroup.LayoutParams((TOUCH_DP * dp).toInt(), (TOUCH_DP * dp).toInt())
            // The thin line is for a white circle on a white screen.
            val circle = oval(fill, dp.toInt().coerceAtLeast(1), RIM)
            val inset = (9 * dp).toInt()
            background = if (isPicked) {
                val accent = MaterialColors.getColor(row, androidx.appcompat.R.attr.colorAccent)
                val ring = oval(Color.TRANSPARENT, (3 * dp).toInt(), accent)
                LayerDrawable(arrayOf(circle, ring)).apply {
                    setLayerInset(0, inset, inset, inset, inset)
                    val outer = (3 * dp).toInt()
                    setLayerInset(1, outer, outer, outer, outer)
                }
            } else {
                InsetDrawable(circle, inset)
            }
            contentDescription = name
            isSelected = isPicked
            setOnClickListener { onClick() }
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
