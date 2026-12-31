package app.organicmaps.sdk.car.renderer;

import android.annotation.SuppressLint;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffColorFilter;
import android.util.AttributeSet;
import android.widget.ImageView;
import androidx.annotation.ColorInt;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

/** An icon with an outline, to be seen on a map of any colour. */
@SuppressLint("AppCompatCustomView") // the car display's theme is not an AppCompat one
final class HaloImageView extends ImageView
{
  private static final float WIDTH_DP = 1.5f;
  private static final int[][] SIDES = {{-1, -1}, {1, -1}, {-1, 1}, {1, 1}};

  @NonNull
  private final Paint mPaint = new Paint();

  public HaloImageView(@NonNull Context context, @Nullable AttributeSet attrs)
  {
    super(context, attrs);
  }

  void setHaloColor(@ColorInt int color)
  {
    mPaint.setColorFilter(new PorterDuffColorFilter(color, PorterDuff.Mode.SRC_IN));
    invalidate();
  }

  @Override
  protected void onDraw(@NonNull Canvas canvas)
  {
    final float width = WIDTH_DP * getResources().getDisplayMetrics().density;
    for (final int[] side : SIDES)
    {
      final int saved = canvas.saveLayer(0, 0, getWidth(), getHeight(), mPaint);
      canvas.translate(side[0] * width, side[1] * width);
      super.onDraw(canvas);
      canvas.restoreToCount(saved);
    }
    super.onDraw(canvas);
  }
}
