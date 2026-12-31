package app.organicmaps.sdk.car.renderer;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Rect;
import android.util.AttributeSet;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.TextView;
import androidx.annotation.ColorInt;
import androidx.annotation.DrawableRes;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import app.organicmaps.sdk.car.R;
import app.organicmaps.sdk.widgets.lanes.LanesDrawable;

/** Draws a {@link DrivePanel}: cards 70% transparent, texts and icons solid with a halo to stay readable. */
final class DrivePanelView extends FrameLayout
{
  private static final int CARD_ALPHA = Math.round(255 * 0.3f);
  private static final int INACTIVE_LANE_ALPHA = 0x80;
  private static final float WIDTH_SHARE = 0.4f;
  /** Narrower, the distance and the arrival time don't fit. */
  private static final int MIN_WIDTH_DP = 300;
  private static final int MAX_WIDTH_DP = 340;
  private static final int HALO_DP = 3;
  /** Smaller, the lanes alone are easier to read. */
  private static final int MIN_JUNCTION_DP = 110;
  /** A finger in a moving car misses by this much. */
  private static final int TOUCH_MARGIN_DP = 8;

  @NonNull
  private final Rect mTouchRect = new Rect();
  @NonNull
  private final Rect mVisibleArea = new Rect();
  // The largest visible area since the panel came: the host's buttons shrink the visible area for ten seconds
  // after each touch, and the panel must not jump away from under the finger.
  @NonNull
  private final Rect mArea = new Rect();
  @Nullable
  private DrivePanel mPanel;

  public DrivePanelView(@NonNull Context context, @Nullable AttributeSet attrs)
  {
    super(context, attrs);
    inflate(context, R.layout.drive_panel, this);
    setVisibility(GONE);
  }

  void setPanel(@Nullable DrivePanel panel)
  {
    if (panel != null && mPanel == null)
    {
      mArea.setEmpty();
      growArea();
    }
    mPanel = panel;
    setVisibility(panel == null ? GONE : VISIBLE);
    if (panel == null)
      return;

    final DrivePanel.Directions directions = panel.directions();
    findViewById(R.id.directions).setVisibility(directions == null ? GONE : VISIBLE);
    findViewById(R.id.trip).setVisibility(directions == null ? GONE : VISIBLE);
    if (directions != null)
    {
      setIcon(R.id.turn, directions.turnIcon());
      setText(R.id.distance, directions.distance());
      setText(R.id.street, directions.street());
      findViewById(R.id.then_turn).setVisibility(directions.thenIcon() == 0 ? GONE : VISIBLE);
      if (directions.thenIcon() != 0)
        setIcon(R.id.then_turn, directions.thenIcon());
      final HaloImageView lanes = findViewById(R.id.lanes);
      if (directions.lanes() != null)
      {
        lanes.setHaloColor(haloColor());
        lanes.setImageDrawable(new LanesDrawable(getContext(), directions.lanes(), textColor(),
                                                 withAlpha(textColor(), INACTIVE_LANE_ALPHA)));
      }
      setText(R.id.time_left, directions.timeLeft());
      setText(R.id.arrival, directions.arrival());
    }
    setIcon(R.id.button_icon, panel.button().icon());
    setText(R.id.button_title, panel.button().title());

    final ColorStateList card = ColorStateList.valueOf(withAlpha(haloColor(), CARD_ALPHA));
    for (final int id : new int[] {R.id.directions, R.id.trip, R.id.button})
      findViewById(id).setBackgroundTintList(card);
    showJunctionOrLanes();
  }

  /** The picture gets the height that the cards leave, up to its own; without enough of it the lanes stay. */
  private void showJunctionOrLanes()
  {
    final DrivePanel.Directions directions = mPanel == null ? null : mPanel.directions();
    if (directions == null)
      return;
    final ImageView view = findViewById(R.id.junction);
    final View lanes = findViewById(R.id.lanes);
    final Bitmap picture = directions.junction();
    view.setVisibility(GONE);
    lanes.setVisibility(GONE);
    int height = 0;
    if (picture != null && !mArea.isEmpty())
    {
      final LayoutParams size = (LayoutParams) getLayoutParams();
      measure(MeasureSpec.makeMeasureSpec(size.width, MeasureSpec.EXACTLY),
              MeasureSpec.makeMeasureSpec(size.height, MeasureSpec.EXACTLY));
      final View card = findViewById(R.id.directions);
      final int width = card.getMeasuredWidth() - card.getPaddingLeft() - card.getPaddingRight();
      final int taken = heightWithMargins(card) + heightWithMargins(findViewById(R.id.bottom))
                      + ((MarginLayoutParams) view.getLayoutParams()).topMargin;
      height = Math.min(size.height - taken, width * picture.getHeight() / picture.getWidth());
    }
    if (height >= dp(MIN_JUNCTION_DP))
    {
      view.getLayoutParams().height = height;
      view.setImageBitmap(picture);
      view.setVisibility(VISIBLE);
    }
    else
    {
      view.setImageDrawable(null);
      lanes.setVisibility(directions.lanes() == null ? GONE : VISIBLE);
    }
  }

  private static int heightWithMargins(@NonNull View view)
  {
    final MarginLayoutParams margins = (MarginLayoutParams) view.getLayoutParams();
    return view.getMeasuredHeight() + margins.topMargin + margins.bottomMargin;
  }

  /** @param visibleArea in the pixels of the car's map surface. */
  void onVisibleAreaChanged(@NonNull Rect visibleArea)
  {
    mVisibleArea.set(visibleArea);
    if (mPanel != null)
      growArea();
  }

  /** The new surface may be smaller; its visible area comes next. */
  void onSurfaceReplaced()
  {
    mArea.setEmpty();
  }

  private void growArea()
  {
    if (mVisibleArea.isEmpty())
      return;
    mArea.union(mVisibleArea);
    final LayoutParams params = (LayoutParams) getLayoutParams();
    params.leftMargin = mArea.left;
    params.topMargin = mArea.top;
    final int share = Math.round(mArea.width() * WIDTH_SHARE);
    params.width = Math.min(Math.max(dp(MIN_WIDTH_DP), Math.min(share, dp(MAX_WIDTH_DP))), mArea.width());
    params.gravity = Gravity.NO_GRAVITY; // From the left in every language, like the area itself.
    params.height = mArea.height();
    setLayoutParams(params);
    showJunctionOrLanes();
  }

  /**
   * The car sends taps as points on the map's surface, not as touch events.
   *
   * @return true when the tap was on the button.
   */
  boolean onTap(float x, float y)
  {
    if (mPanel == null)
      return false;
    final View button = findViewById(R.id.button);
    mTouchRect.set(0, 0, button.getWidth(), button.getHeight());
    ((ViewGroup) getParent()).offsetDescendantRectToMyCoords(button, mTouchRect);
    final int margin = dp(TOUCH_MARGIN_DP);
    mTouchRect.inset(-margin, -margin);
    if (!mTouchRect.contains(Math.round(x), Math.round(y)))
      return false;
    mPanel.button().onTap().run();
    return true;
  }

  private void setIcon(int id, @DrawableRes int icon)
  {
    final HaloImageView view = findViewById(id);
    view.setImageResource(icon);
    view.setHaloColor(haloColor());
    view.setImageTintList(ColorStateList.valueOf(textColor()));
  }

  private void setText(int id, @NonNull String text)
  {
    final TextView view = findViewById(id);
    view.setText(text);
    view.setVisibility(text.isEmpty() ? GONE : VISIBLE);
    view.setTextColor(textColor());
    view.setShadowLayer(dp(HALO_DP), 0, 0, haloColor());
  }

  @ColorInt
  private int textColor()
  {
    return isNight() ? Color.WHITE : Color.BLACK;
  }

  @ColorInt
  private int haloColor()
  {
    return isNight() ? Color.BLACK : Color.WHITE;
  }

  private boolean isNight()
  {
    return mPanel != null && mPanel.isNight();
  }

  @ColorInt
  private static int withAlpha(@ColorInt int color, int alpha)
  {
    return Color.argb(alpha, Color.red(color), Color.green(color), Color.blue(color));
  }

  private int dp(int value)
  {
    return Math.round(value * getResources().getDisplayMetrics().density);
  }
}
