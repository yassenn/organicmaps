package app.scarpirates.trucks

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.Drawable
import androidx.core.content.ContextCompat
import app.organicmaps.sdk.widgets.roadsigns.RoadSignDrawable
import app.scarpirates.hazards.R

/** The sign that stands at a truck limit, with its number. */
object TruckSigns {
  @JvmStatic
  fun of(context: Context, limit: TruckLimit, sizePx: Int): Drawable {
    val kind = kindOf(limit.kind) ?: return checkNotNull(ContextCompat.getDrawable(context, R.drawable.scar_sign_hazard))
    val value = if (limit.kind == LimitKind.BAN && limit.value <= 0) "" else TruckText.number(limit.value)
    return RoadSignDrawable(context, kind, value, sizePx)
  }

  /** For the car screen, which takes pictures only. */
  @JvmStatic
  fun bitmapOf(context: Context, limit: TruckLimit, sizePx: Int): Bitmap {
    val bitmap = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888)
    val sign = of(context, limit, sizePx)
    sign.setBounds(0, 0, sizePx, sizePx)
    sign.draw(Canvas(bitmap))
    return bitmap
  }

  /** Null when no sign says it: a danger sign takes its place. */
  internal fun kindOf(kind: LimitKind): RoadSignDrawable.Kind? = when (kind) {
    LimitKind.HEIGHT -> RoadSignDrawable.Kind.MAX_HEIGHT
    LimitKind.WEIGHT -> RoadSignDrawable.Kind.MAX_WEIGHT
    LimitKind.AXLE -> RoadSignDrawable.Kind.MAX_AXLE_WEIGHT
    LimitKind.LENGTH -> RoadSignDrawable.Kind.MAX_LENGTH
    LimitKind.WIDTH -> RoadSignDrawable.Kind.MAX_WIDTH
    LimitKind.BAN -> RoadSignDrawable.Kind.NO_TRUCKS
    LimitKind.UNSUITABLE, LimitKind.UNKNOWN_HEIGHT, LimitKind.UNSIGNED_HEIGHT -> null
  }
}
