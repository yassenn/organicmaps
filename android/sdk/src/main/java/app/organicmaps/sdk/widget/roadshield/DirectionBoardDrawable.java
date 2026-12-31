package app.organicmaps.sdk.widget.roadshield;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.drawable.Drawable;
import androidx.annotation.ColorInt;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import app.organicmaps.sdk.routing.roadshield.RoadShield;
import app.organicmaps.sdk.widgets.roadsigns.RoadSignFont;
import java.util.ArrayList;
import java.util.List;

/**
 * The direction board over or beside a junction, with its exit number on a plate above it, in the colours of the
 * country: white letters on blue on motorways and black on white elsewhere; Moroccan motorway exits are green.
 * The width is given, the height follows from the content: ask {@link #getIntrinsicHeight()}.
 */
public final class DirectionBoardDrawable extends Drawable
{
  public enum Arrow
  {
    STRAIGHT(0),
    SLIGHT_RIGHT(45),
    SLIGHT_LEFT(-45);

    private final float mDegrees;

    Arrow(float degrees)
    {
      mDegrees = degrees;
    }
  }

  @ColorInt
  private static final int BLUE = 0xFF0B4DA2;
  @ColorInt
  private static final int GREEN = 0xFF00793A;
  @ColorInt
  private static final int BLACK = 0xFF1A1A1A;

  // Everything below is in shares of the board's width.
  private static final float PADDING = 0.055f;
  private static final float EDGE = 0.014f;
  private static final float CORNER = 0.045f;
  private static final float GAP = 0.04f;
  private static final float TEXT = 0.115f;
  private static final float MIN_TEXT = 0.07f;
  private static final float SHIELD_TEXT = 0.095f;
  private static final float ARROW = 0.2f;
  private static final float PLATE_HEIGHT = 0.16f;

  private record Shield(@NonNull String text, @ColorInt int ground, @ColorInt int letters, @NonNull RectF rect)
  {
  }
  private record Line(@NonNull String text, float size, float x, float baseline)
  {
  }

  private final int mWidth;
  private final int mHeight;
  private final float mBoardTop;
  @ColorInt
  private final int mGround;
  @ColorInt
  private final int mLetters;
  @NonNull
  private final String mExit;
  private final float mExitWidth;
  @NonNull
  private final Arrow mArrow;
  private final List<Shield> mShields = new ArrayList<>();
  private final List<Line> mLines = new ArrayList<>();
  private final Paint mPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
  private final Paint mTextPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
  private final Rect mTextBounds = new Rect();

  /**
   * @param exit    the exit's number, empty when it has none.
   * @param places  one line for each destination, empty ones are left out.
   * @param country the name of the map region, like "Morocco_Southern" or "Spain_Catalonia_Provincia de Barcelona".
   */
  public DirectionBoardDrawable(@NonNull Context context, @Nullable RoadShield[] shields, @NonNull String exit,
                                @NonNull List<String> places, @NonNull Arrow arrow, boolean isMotorway,
                                @NonNull String country, int widthPx)
  {
    mWidth = widthPx;
    mExit = exit;
    mArrow = arrow;
    mGround = !isMotorway ? Color.WHITE : !exit.isEmpty() && country.startsWith("Morocco") ? GREEN : BLUE;
    mLetters = isMotorway ? Color.WHITE : BLACK;
    mTextPaint.setTypeface(RoadSignFont.get(context));

    final float w = widthPx;
    mTextPaint.setTextSize(PLATE_HEIGHT * 0.72f * w);
    mExitWidth = exit.isEmpty() ? 0 : mTextPaint.measureText(exit) + (PLATE_HEIGHT + 2.5f * GAP) * w;
    // The plate stands on the board, sharing its edge.
    mBoardTop = exit.isEmpty() ? 0 : (PLATE_HEIGHT - EDGE) * w;

    final boolean isArrowLeft = arrow == Arrow.SLIGHT_LEFT;
    final float left = (PADDING + (isArrowLeft ? ARROW + GAP : 0)) * w;
    final float right = (1 - PADDING - (isArrowLeft ? 0 : ARROW + GAP)) * w;
    float y = mBoardTop + PADDING * w;
    y = placeShields(shields, left, right, y);
    for (final String place : places)
      if (!place.isBlank())
        y = placeLine(place.trim(), left, right, y);
    if (!mLines.isEmpty())
      y -= GAP / 2 * w;
    else if (!mShields.isEmpty())
      y -= GAP * w;
    mHeight = Math.round(Math.max(y, mBoardTop + (PADDING + ARROW) * w) + PADDING * w);
  }

  private float placeShields(@Nullable RoadShield[] shields, float left, float right, float top)
  {
    if (shields == null || shields.length == 0)
      return top;
    mTextPaint.setTextSize(SHIELD_TEXT * mWidth);
    final float height = SHIELD_TEXT * 1.35f * mWidth;
    float x = left;
    float y = top;
    for (final RoadShield shield : shields)
    {
      final float width = Math.min(mTextPaint.measureText(shield.text) + SHIELD_TEXT * 0.8f * mWidth, right - left);
      if (x > left && x + width > right)
      {
        x = left;
        y += height + GAP / 2 * mWidth;
      }
      mShields.add(new Shield(shield.text, RoadShieldDrawable.backgroundColor(shield.type),
                              RoadShieldDrawable.textColor(shield.type), new RectF(x, y, x + width, y + height)));
      x += width + GAP / 2 * mWidth;
    }
    return y + height + GAP * mWidth;
  }

  /** Smaller letters for a long name, and three dots when even those do not fit. */
  private float placeLine(@NonNull String place, float left, float right, float top)
  {
    float size = TEXT * mWidth;
    mTextPaint.setTextSize(size);
    final float needed = mTextPaint.measureText(place);
    if (needed > right - left)
      size = Math.max(MIN_TEXT * mWidth, size * (right - left) / needed);
    final String text = android.text.TextUtils
                            .ellipsize(place, new android.text.TextPaint(sized(size)), right - left,
                                       android.text.TextUtils.TruncateAt.END)
                            .toString();
    final Paint.FontMetrics metrics = mTextPaint.getFontMetrics();
    // Arabic and Amazigh letters come from another font and need no more than this.
    final float height = Math.min(metrics.descent - metrics.ascent, size * 1.25f);
    mLines.add(new Line(text, size, left, top + height * 0.76f));
    return top + height + GAP / 2 * mWidth;
  }

  @NonNull
  private Paint sized(float size)
  {
    mTextPaint.setTextSize(size);
    return mTextPaint;
  }

  @Override
  public void draw(@NonNull Canvas canvas)
  {
    final Rect bounds = getBounds();
    canvas.save();
    canvas.translate(bounds.left, bounds.top);
    if (!mExit.isEmpty())
      drawExit(canvas);
    plate(canvas, 0, mBoardTop, mWidth, mHeight);
    for (final Shield shield : mShields)
      drawShield(canvas, shield);
    mTextPaint.setColor(mLetters);
    mTextPaint.setTextAlign(Paint.Align.LEFT);
    for (final Line line : mLines)
      canvas.drawText(line.text, line.x, line.baseline, sized(line.size));
    final float arrow = ARROW * mWidth;
    final float arrowX =
        mArrow == Arrow.SLIGHT_LEFT ? PADDING * mWidth + arrow / 2 : (1 - PADDING) * mWidth - arrow / 2;
    drawArrow(canvas, arrowX, (mBoardTop + mHeight) / 2, arrow);
    canvas.restore();
  }

  private void plate(@NonNull Canvas canvas, float left, float top, float right, float bottom)
  {
    final float edge = EDGE * mWidth;
    final float corner = CORNER * mWidth;
    mPaint.setColor(mGround);
    canvas.drawRoundRect(left, top, right, bottom, corner, corner, mPaint);
    // The line runs a little inside: the board keeps a rim of its own colour, as the real ones do.
    mPaint.setColor(mLetters);
    mPaint.setStyle(Paint.Style.STROKE);
    mPaint.setStrokeWidth(edge);
    canvas.drawRoundRect(left + edge, top + edge, right - edge, bottom - edge, corner - edge, corner - edge, mPaint);
    mPaint.setStyle(Paint.Style.FILL);
  }

  /** The exit pictogram and the number, on the side to which the exit leaves. */
  private void drawExit(@NonNull Canvas canvas)
  {
    final float height = PLATE_HEIGHT * mWidth;
    final float left = mArrow == Arrow.SLIGHT_LEFT ? 0 : mWidth - mExitWidth;
    plate(canvas, left, 0, left + mExitWidth, height);
    canvas.save();
    canvas.translate(left + GAP * mWidth, height * 0.2f);
    canvas.scale(height * 0.6f / 10, height * 0.6f / 10);
    if (mArrow == Arrow.SLIGHT_LEFT)
      canvas.scale(-1, 1, 5, 5);
    // The road goes on, a lane leaves it.
    final Path road = new Path();
    road.addRect(1, 0, 3.4f, 10, Path.Direction.CW);
    road.moveTo(4.4f, 10);
    road.lineTo(4.4f, 7.5f);
    road.lineTo(7.2f, 3.6f);
    road.lineTo(5.6f, 2.4f);
    road.lineTo(10, 0.6f);
    road.lineTo(10.2f, 5.6f);
    road.lineTo(8.9f, 4.8f);
    road.lineTo(6.8f, 8);
    road.lineTo(6.8f, 10);
    road.close();
    mPaint.setColor(mLetters);
    canvas.drawPath(road, mPaint);
    canvas.restore();
    mTextPaint.setColor(mLetters);
    mTextPaint.setTextAlign(Paint.Align.RIGHT);
    centred(canvas, mExit, left + mExitWidth - GAP * mWidth, height / 2, height * 0.72f);
  }

  private void drawShield(@NonNull Canvas canvas, @NonNull Shield shield)
  {
    final RectF r = shield.rect;
    final float corner = r.height() * 0.16f;
    mPaint.setColor(shield.ground);
    canvas.drawRoundRect(r, corner, corner, mPaint);
    // A thin line keeps a blue number apart from a blue board.
    mPaint.setColor(shield.letters);
    mPaint.setStyle(Paint.Style.STROKE);
    mPaint.setStrokeWidth(r.height() * 0.05f);
    final float inset = r.height() * 0.06f;
    canvas.drawRoundRect(r.left + inset, r.top + inset, r.right - inset, r.bottom - inset, corner - inset,
                         corner - inset, mPaint);
    mPaint.setStyle(Paint.Style.FILL);
    mTextPaint.setColor(shield.letters);
    mTextPaint.setTextAlign(Paint.Align.CENTER);
    float size = SHIELD_TEXT * mWidth;
    final float needed = sized(size).measureText(shield.text) + r.height() * 0.3f;
    if (needed > r.width())
      size *= r.width() / needed;
    centred(canvas, shield.text, r.centerX(), r.centerY(), size);
  }

  private void centred(@NonNull Canvas canvas, @NonNull String text, float x, float cy, float size)
  {
    sized(size).getTextBounds("0", 0, 1, mTextBounds);
    canvas.drawText(text, x, cy - mTextBounds.exactCenterY(), mTextPaint);
  }

  private void drawArrow(@NonNull Canvas canvas, float cx, float cy, float size)
  {
    canvas.save();
    canvas.translate(cx, cy);
    canvas.rotate(mArrow.mDegrees);
    canvas.scale(size / 20, size / 20);
    final Path arrow = new Path();
    arrow.moveTo(0, -10);
    arrow.lineTo(7.5f, -1);
    arrow.lineTo(2.1f, -3.4f);
    arrow.lineTo(2.1f, 10);
    arrow.lineTo(-2.1f, 10);
    arrow.lineTo(-2.1f, -3.4f);
    arrow.lineTo(-7.5f, -1);
    arrow.close();
    mPaint.setColor(mLetters);
    canvas.drawPath(arrow, mPaint);
    canvas.restore();
  }

  @Override
  public int getIntrinsicWidth()
  {
    return mWidth;
  }

  @Override
  public int getIntrinsicHeight()
  {
    return mHeight;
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
