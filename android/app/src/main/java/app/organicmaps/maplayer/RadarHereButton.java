package app.organicmaps.maplayer;

import android.content.Context;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.content.res.Resources;
import android.graphics.drawable.Drawable;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.RelativeLayout;
import android.widget.TextView;
import android.widget.Toast;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.StringRes;
import androidx.appcompat.content.res.AppCompatResources;
import androidx.constraintlayout.widget.ConstraintLayout;
import androidx.core.content.ContextCompat;
import androidx.core.view.ViewCompat;
import app.organicmaps.R;
import app.organicmaps.util.UiUtils;
import app.scarpirates.hazards.RadarHere;

/**
 * The "Radar here" button over the map. In navigation it is always there, small; in navigation and in free driving
 * it is big while {@link RadarHere} offers it, and for the seconds in which the radar just saved can be undone.
 *
 * Its place near the bottom is fixed, within reach of a thumb: at the start side above the speed box
 * (in landscape beside it) in free driving, in the middle above the menu in navigation (in landscape beside the
 * buttons of the end side). It never moves while shown: a warning card goes above it instead.
 */
public final class RadarHereButton
{
  /** Undo does not hear a second tap that belongs to the first. */
  static final long UNDO_DEAF_MS = 800;
  private static final int BIG_TEXT_SP = 22;
  /** From this width on the big button and the round ones beside it end before a car of the usual size. */
  private static final int MIN_WIDTH_BESIDE_CAR_DP = 600;
  /** Of a line of text to its size, with room for the marks above and below the letters. */
  private static final float LINE_HEIGHT = 1.34f;

  private final Context mContext;
  /** Told when it appears or goes: what lies under it makes room. */
  private final Runnable mOnShownChanged;
  /** In navigation: on any road, not only in a radar zone. */
  private final boolean mIsAnywhere;
  private final View mView;
  private final View mTouch;
  private final TextView mMain;
  private final TextView mUndo;
  @Nullable
  private final Drawable mIcon;
  private final Handler mHandler = new Handler(Looper.getMainLooper());
  private final RadarHere.Listener mListener = this::onRadarHere;
  /** The warning card on screen: it stands above the button. */
  @Nullable
  private View mCard;
  private boolean mStarted;
  private boolean mIsHidden;
  private long mTappedAtMs = -UNDO_DEAF_MS;

  /** Adds the button to the map's button frame; null when the frame is of a kind it does not know. */
  @Nullable
  static RadarHereButton create(@NonNull View frame, @NonNull Runnable onShownChanged)
  {
    final ViewGroup.MarginLayoutParams params = placeIn(frame);
    return params == null ? null : new RadarHereButton((ViewGroup) frame, params, onShownChanged);
  }

  /**
   * How much of the screen above the navigation menu belongs to the button, so that the own car is not drawn under
   * it. Always the room of the big one: the car must not move when the button grows. 0 in landscape, where the button
   * is beside the car, unless the window is too narrow for that.
   */
  public static int getRoomOverNavMenu(@NonNull Resources res)
  {
    final Configuration config = res.getConfiguration();
    if (config.orientation == Configuration.ORIENTATION_LANDSCAPE && config.screenWidthDp >= MIN_WIDTH_BESIDE_CAR_DP)
      return 0;
    // Two lines of text with a big font need more than the usual height. The size does not grow evenly with the font.
    final float text = 2 * LINE_HEIGHT
                     * TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, BIG_TEXT_SP, res.getDisplayMetrics());
    return Math.max(res.getDimensionPixelSize(R.dimen.scar_radar_here_height), Math.round(text))
        + 2 * res.getDimensionPixelSize(R.dimen.scar_space_3);
  }

  private RadarHereButton(@NonNull ViewGroup frame, @NonNull ViewGroup.MarginLayoutParams params,
                          @NonNull Runnable onShownChanged)
  {
    mContext = frame.getContext();
    mOnShownChanged = onShownChanged;
    mIsAnywhere = frame instanceof ConstraintLayout;
    mView = LayoutInflater.from(mContext).inflate(R.layout.scar_radar_here, frame, false);
    mTouch = mView.findViewById(R.id.scar_radar_here_touch);
    mMain = mView.findViewById(R.id.scar_radar_here_main);
    mUndo = mView.findViewById(R.id.scar_radar_here_undo);
    if (mIsAnywhere)
    {
      // Undo goes above the button, off the own car in the middle of the screen: in landscape that is over the
      // button, else at the start side, higher than the search button there. The view is as wide as the screen.
      final boolean isLandscape = isLandscape(frame);
      setGravity(mUndo, isLandscape ? Gravity.END : Gravity.START);
      setGravity(mTouch, isLandscape ? Gravity.END : Gravity.CENTER_HORIZONTAL);
      if (!isLandscape)
        ((LinearLayout.LayoutParams) mUndo.getLayoutParams()).bottomMargin +=
            mContext.getResources().getDimensionPixelSize(R.dimen.scar_radar_here_undo_over_search);
    }
    else if (isLandscape(frame))
    {
      // Undo goes beside the button where the screen is low, on its open side: the button stays where it is.
      ((LinearLayout) mView).setOrientation(LinearLayout.HORIZONTAL);
      ((ViewGroup) mView).removeView(mUndo);
      ((ViewGroup) mView).addView(mUndo);
    }
    final Drawable icon = AppCompatResources.getDrawable(mContext, R.drawable.ic_scar_type_possible_radar);
    mIcon = icon == null ? null : icon.mutate();
    if (mIcon != null)
      mIcon.setTintList(ColorStateList.valueOf(ContextCompat.getColor(mContext, R.color.white_primary)));
    setBig(!mIsAnywhere);
    ViewCompat.setAccessibilityLiveRegion(mTouch, ViewCompat.ACCESSIBILITY_LIVE_REGION_POLITE);
    mTouch.setOnClickListener(v -> onTap());
    mUndo.setOnClickListener(v -> onUndo());
    frame.addView(mView, params);
    // A card appearing, growing or going away, and the button itself.
    frame.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> keepCardClear());
    mView.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> keepCardClear());
  }

  private static void setGravity(@NonNull View child, int gravity)
  {
    final LinearLayout.LayoutParams lp = (LinearLayout.LayoutParams) child.getLayoutParams();
    lp.gravity = gravity;
    child.setLayoutParams(lp);
  }

  private static boolean isLandscape(@NonNull View frame)
  {
    return frame.getResources().getConfiguration().orientation == Configuration.ORIENTATION_LANDSCAPE;
  }

  @Nullable
  private static ViewGroup.MarginLayoutParams placeIn(@NonNull View frame)
  {
    final int wrap = ViewGroup.LayoutParams.WRAP_CONTENT;
    final Resources res = frame.getResources();
    final int margin = res.getDimensionPixelSize(R.dimen.nav_frame_padding);
    if (frame instanceof RelativeLayout)
    {
      final RelativeLayout.LayoutParams lp = new RelativeLayout.LayoutParams(wrap, wrap);
      lp.addRule(RelativeLayout.ALIGN_PARENT_START);
      lp.addRule(RelativeLayout.ALIGN_PARENT_BOTTOM);
      lp.bottomMargin = res.getDimensionPixelSize(R.dimen.scar_dock_height) + margin;
      // Always clear of the room of the speed and its limit, which come and go: above, on a low screen beside it.
      if (isLandscape(frame))
        lp.setMarginStart(res.getDimensionPixelSize(R.dimen.scar_radar_here_speed_width));
      else
        lp.bottomMargin += res.getDimensionPixelSize(R.dimen.scar_radar_here_speed_room);
      return lp;
    }
    if (frame instanceof ConstraintLayout)
    {
      final ConstraintLayout.LayoutParams lp = new ConstraintLayout.LayoutParams(wrap, wrap);
      lp.bottomToBottom = ConstraintLayout.LayoutParams.PARENT_ID;
      lp.bottomMargin = res.getDimensionPixelSize(R.dimen.nav_menu_height);
      if (isLandscape(frame))
      {
        // The start side is full there: the turn and the speed limit above, the menu below.
        lp.endToStart = R.id.map_buttons_inner_right;
        return lp;
      }
      // Between the round buttons of the two sides. The view itself takes no touches.
      lp.width = 0;
      lp.startToStart = ConstraintLayout.LayoutParams.PARENT_ID;
      lp.endToEnd = ConstraintLayout.LayoutParams.PARENT_ID;
      return lp;
    }
    return null;
  }

  /** Big in a radar zone and to say what became of a tap; small on any other road. */
  private void setBig(boolean big)
  {
    final Resources res = mContext.getResources();
    final int width = big ? res.getDimensionPixelSize(R.dimen.scar_radar_here_width) : ViewGroup.LayoutParams.WRAP_CONTENT;
    final ViewGroup.LayoutParams params = mMain.getLayoutParams();
    if (params.width == width && mMain.getCompoundDrawablesRelative()[0] != null)
      return;
    params.width = width;
    mMain.setLayoutParams(params);
    final int height =
        res.getDimensionPixelSize(big ? R.dimen.scar_radar_here_height : R.dimen.scar_radar_here_small_height);
    // The layout sets both: the text's own and the view's.
    mMain.setMinHeight(height);
    mMain.setMinimumHeight(height);
    mMain.setPaddingRelative(mMain.getPaddingStart(), 0,
                             res.getDimensionPixelSize(big ? R.dimen.scar_space_2 : R.dimen.scar_space_4), 0);
    mMain.setTextSize(TypedValue.COMPLEX_UNIT_SP, big ? BIG_TEXT_SP : 16);
    if (mIcon != null)
    {
      final int size = (int) ((big ? 40 : 28) * res.getDisplayMetrics().density);
      mIcon.setBounds(0, 0, size, size);
      mMain.setCompoundDrawablesRelative(mIcon, null, null, null);
    }
  }

  void start()
  {
    mStarted = true;
    RadarHere.addListener(mListener);
    refresh();
  }

  void stop()
  {
    mStarted = false;
    RadarHere.removeListener(mListener);
    mHandler.removeCallbacksAndMessages(null);
  }

  /** Nothing can be declared from a drive that is only shown. */
  void setHidden(boolean isHidden)
  {
    if (mIsHidden == isHidden)
      return;
    mIsHidden = isHidden;
    refresh();
  }

  /** [card] was shown, or the last one is gone (null). */
  void setCard(@Nullable View card)
  {
    mCard = card;
    mView.post(this::keepCardClear);
  }

  private void onRadarHere(boolean offered)
  {
    refresh();
  }

  private void refresh()
  {
    mHandler.removeCallbacksAndMessages(null);
    // An answer may come after the map is gone from the screen.
    if (!mStarted)
      return;
    final long now = System.currentTimeMillis();
    final RadarHere.Saved saved = RadarHere.undoable(now);
    final boolean offered = RadarHere.isOffered(now);
    final boolean wasShown = isShown();
    UiUtils.showIf(!mIsHidden && (mIsAnywhere || saved != null || offered), mView);
    setBig(saved != null || offered);
    if (wasShown != isShown())
      mOnShownChanged.run();
    UiUtils.showIf(saved != null, mUndo);
    // Only on a change: setting the text again would make a screen reader say it again.
    final String text = mContext.getString(saved == null       ? R.string.scar_radar_here
                                           : saved.isStored() ? R.string.scar_radar_here_saved
                                                              : R.string.scar_radar_here_saving);
    if (!text.contentEquals(mMain.getText()))
    {
      mMain.setText(text);
      mTouch.setContentDescription(saved != null ? text : mContext.getString(R.string.scar_radar_here_cd));
    }
    // No fix may come to end these: a tunnel, or the car standing still.
    if (saved != null)
      mHandler.postDelayed(this::refresh, Math.max(1, saved.untilMs - now));
    else if (offered)
      mHandler.postDelayed(this::refresh, RadarHere.LOST_MS);
  }

  boolean isShown()
  {
    return UiUtils.isVisible(mView);
  }

  private void onTap()
  {
    // Felt at once, like the change on screen; the driver need not look.
    mTouch.performHapticFeedback(Build.VERSION.SDK_INT >= Build.VERSION_CODES.R ? HapticFeedbackConstants.CONFIRM
                                                                                : HapticFeedbackConstants.LONG_PRESS);
    mTappedAtMs = SystemClock.elapsedRealtime();
    RadarHere.tap(mContext, System.currentTimeMillis(), mIsAnywhere, this::onTapDone);
    // "Saving" and Undo at once: the answer comes when the mark is really stored.
    refresh();
  }

  private void onTapDone(@NonNull RadarHere.Result result)
  {
    switch (result)
    {
    case SAVED -> {}
    // A tap on "Radar saved" itself: it is already there to read.
    case ALREADY_MARKED ->
    {
      if (RadarHere.undoable(System.currentTimeMillis()) == null)
        say(R.string.scar_radar_here_already);
    }
    case NO_POSITION -> say(R.string.scar_radar_here_no_position);
    case NO_DIRECTION -> say(R.string.scar_radar_here_no_direction);
    case NOT_IN_ZONE -> say(R.string.scar_radar_here_left_zone);
    case FAILED -> say(R.string.scar_radar_here_failed);
    }
    refresh();
  }

  private void onUndo()
  {
    if (SystemClock.elapsedRealtime() - mTappedAtMs < UNDO_DEAF_MS)
      return;
    final RadarHere.Saved saved = RadarHere.undoable(System.currentTimeMillis());
    if (saved != null)
      RadarHere.remove(mContext, saved.mark.getId(), removed -> {
        say(removed ? R.string.scar_radar_here_removed : R.string.scar_radar_mark_remove_failed);
        refresh();
      });
    refresh();
  }

  private void say(@StringRes int text)
  {
    Toast.makeText(mContext.getApplicationContext(), text, Toast.LENGTH_SHORT).show();
  }

  /** The card on screen moves above the button, as far as the screen allows, and never the button itself. */
  private void keepCardClear()
  {
    if (mCard == null)
      return;
    float up = 0;
    if (mView.getVisibility() == View.VISIBLE && mCard.getTop() < mView.getBottom() && mCard.getBottom() > mView.getTop()
        && mCard.getLeft() < mView.getRight() && mCard.getRight() > mView.getLeft())
      up = Math.max(mView.getTop() - mCard.getBottom(), -mCard.getTop());
    mCard.setTranslationY(up);
  }
}
