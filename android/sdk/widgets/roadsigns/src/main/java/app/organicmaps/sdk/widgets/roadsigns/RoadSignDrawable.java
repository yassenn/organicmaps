package app.organicmaps.sdk.widgets.roadsigns;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.drawable.Drawable;
import androidx.annotation.ColorInt;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.graphics.PathParser;

/**
 * A round sign with a number on it, as it stands beside the road: the Spanish and the Moroccan ones are the same.
 * Signs without a number are vector drawables.
 */
public final class RoadSignDrawable extends Drawable
{
  public enum Kind
  {
    /** R-301, 323. */
    SPEED_LIMIT,
    /** R-205, 316. */
    MAX_HEIGHT,
    /** R-204, 315. */
    MAX_WIDTH,
    /** R-203, 319. */
    MAX_LENGTH,
    /** R-201, 317. */
    MAX_WEIGHT,
    /** R-202, 318. */
    MAX_AXLE_WEIGHT,
    /** R-106 and, with the weight it starts at, R-107; 307. */
    NO_TRUCKS,
  }

  @ColorInt
  static final int RED = 0xFFD8141C;
  @ColorInt
  static final int BLACK = 0xFF1A1A1A;
  /** Everything is drawn on a square of this many units. */
  private static final float GRID = 100;
  private static final float RIM_RADIUS = 49;
  private static final float RING_RADIUS = 47;
  private static final float INNER_RADIUS = 35;

  // Drives to the left; 60 wide, 28 tall, as in tools/python/scar_road_signs.py.
  private static final Path TRUCK =
      PathParser.createPathFromPathData("M17,0H60V22H17ZM15,5V22H1C0.4,22 0,21.6 0,21V14L4.5,6.2C5,5.4 5.6,5 6.6,5Z");
  private static final Path TRUCK_WINDOW = PathParser.createPathFromPathData("M6.8,7.2H12.5V13H3.6Z");
  private static final Path HEIGHT_MARKS =
      PathParser.createPathFromPathData("M41,16.5H59L50,29.5ZM41,83.5H59L50,70.5Z");
  private static final Path WIDTH_MARKS = PathParser.createPathFromPathData("M16.5,41V59L28.5,50ZM83.5,41V59L71.5,50Z");
  private static final Path AXLE = PathParser.createPathFromPathData(
      "M32,55h8v9h4a6.5,6.5 0 0,1 12,0h4v-9h8v23h-8v-9h-4a6.5,6.5 0 0,1 -12,0h-4v9h-8Z");
  private static final Path LENGTH_MARKS =
      PathParser.createPathFromPathData("M19,68L29,61.5V74.5ZM81,68L71,61.5V74.5Z");

  @NonNull
  private final Kind mKind;
  @NonNull
  private final String mValue;
  private final int mSizePx;
  private final Paint mPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
  private final Paint mTextPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
  private final Rect mTextBounds = new Rect();

  /** @param value the number alone, with a dot: "80", "3.8"; empty for a ban on all trucks. */
  public RoadSignDrawable(@NonNull Context context, @NonNull Kind kind, @NonNull String value, int sizePx)
  {
    mKind = kind;
    // Both countries write a comma.
    mValue = value.replace('.', ',');
    mSizePx = sizePx;
    mTextPaint.setTypeface(RoadSignFont.get(context));
    mTextPaint.setTextAlign(Paint.Align.CENTER);
  }

  @Override
  public void draw(@NonNull Canvas canvas)
  {
    final Rect bounds = getBounds();
    final float scale = Math.min(bounds.width(), bounds.height()) / GRID;
    canvas.save();
    canvas.translate(bounds.exactCenterX(), bounds.exactCenterY());
    canvas.scale(scale, scale);
    canvas.translate(-GRID / 2, -GRID / 2);
    disc(canvas, RIM_RADIUS, Color.WHITE);
    disc(canvas, RING_RADIUS, RED);
    disc(canvas, INNER_RADIUS, Color.WHITE);
    switch (mKind)
    {
    case SPEED_LIMIT -> text(canvas, mValue, 50, 50, 56, 35, BLACK);
    case MAX_WEIGHT -> text(canvas, mValue + "t", 50, 50, 58, 30, BLACK);
    case MAX_HEIGHT ->
    {
      path(canvas, HEIGHT_MARKS, BLACK);
      text(canvas, mValue + "m", 50, 50, 60, 27, BLACK);
    }
    case MAX_WIDTH ->
    {
      path(canvas, WIDTH_MARKS, BLACK);
      text(canvas, mValue + "m", 50, 50, 39, 27, BLACK);
    }
    case MAX_LENGTH ->
    {
      truck(canvas, 26, 26, 0.8f);
      path(canvas, LENGTH_MARKS, BLACK);
      text(canvas, mValue + "m", 50, 68, 38, 15, BLACK);
    }
    case MAX_AXLE_WEIGHT ->
    {
      text(canvas, mValue + "t", 50, 36, 44, 22, BLACK);
      path(canvas, AXLE, BLACK);
    }
    case NO_TRUCKS ->
    {
      truck(canvas, 21.5f, 37, 0.95f);
      if (!mValue.isEmpty())
        text(canvas, mValue + "t", 58, 47.5f, 35, 14, Color.WHITE);
    }
    }
    canvas.restore();
  }

  private void disc(@NonNull Canvas canvas, float radius, @ColorInt int color)
  {
    mPaint.setColor(color);
    canvas.drawCircle(GRID / 2, GRID / 2, radius, mPaint);
  }

  private void path(@NonNull Canvas canvas, @NonNull Path path, @ColorInt int color)
  {
    mPaint.setColor(color);
    canvas.drawPath(path, mPaint);
  }

  private void truck(@NonNull Canvas canvas, float x, float y, float scale)
  {
    canvas.save();
    canvas.translate(x, y);
    canvas.scale(scale, scale);
    path(canvas, TRUCK, BLACK);
    path(canvas, TRUCK_WINDOW, Color.WHITE);
    for (final float wheel : new float[] {9, 49})
    {
      mPaint.setColor(Color.WHITE);
      canvas.drawCircle(wheel, 22.5f, 6.6f, mPaint);
      mPaint.setColor(BLACK);
      canvas.drawCircle(wheel, 22.5f, 5, mPaint);
    }
    canvas.restore();
  }

  /** As large as fits the box around the centre. */
  private void text(@NonNull Canvas canvas, @NonNull String text, float cx, float cy, float maxWidth, float maxHeight,
                    @ColorInt int color)
  {
    // Measured large: the bounds are whole numbers.
    final float probe = 1000;
    mTextPaint.setTextSize(probe);
    mTextPaint.getTextBounds(text, 0, text.length(), mTextBounds);
    if (mTextBounds.isEmpty())
      return;
    final float k = Math.min(maxWidth / mTextBounds.width(), maxHeight / mTextBounds.height());
    mTextPaint.setTextSize(probe * k);
    mTextPaint.setColor(color);
    // The digits' middle, whatever hangs below the line.
    mTextPaint.getTextBounds("0", 0, 1, mTextBounds);
    canvas.drawText(text, cx, cy - mTextBounds.exactCenterY(), mTextPaint);
  }

  @Override
  public int getIntrinsicWidth()
  {
    return mSizePx;
  }

  @Override
  public int getIntrinsicHeight()
  {
    return mSizePx;
  }

  @Override
  public void setAlpha(int alpha)
  {}

  @Override
  public void setColorFilter(@Nullable ColorFilter colorFilter)
  {}

  @Override
  public int getOpacity()
  {
    return PixelFormat.TRANSLUCENT;
  }
}
