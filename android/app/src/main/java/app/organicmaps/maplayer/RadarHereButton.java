package app.organicmaps.maplayer;

import android.content.Context;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.graphics.drawable.Drawable;
import android.os.Handler;
import android.os.Looper;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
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
 * The "Radar here" button over the map, in navigation and in free driving: shown while
 * {@link RadarHere} offers it, and for the seconds in which the radar just saved can be undone.
 * It stands at the start side, above the speed box or the buttons there (in landscape navigation
 * beside the buttons of the end side), and moves up for the warning cards.
 */
final class RadarHereButton
{
  private final Context mContext;
  private final View mView;
  private final TextView mMain;
  private final TextView mUndo;
  private final Handler mHandler = new Handler(Looper.getMainLooper());
  private final RadarHere.Listener mListener = this::onRadarHere;
  /** A warning card is on screen: the button stands above it. */
  @Nullable
  private View mCard;
  private boolean mStarted;

  /** Adds the button to the map's button frame; null when the frame is of a kind it does not know. */
  @Nullable
  static RadarHereButton create(@NonNull View frame)
  {
    final ViewGroup.MarginLayoutParams params = placeIn(frame);
    return params == null ? null : new RadarHereButton((ViewGroup) frame, params);
  }

  private RadarHereButton(@NonNull ViewGroup frame, @NonNull ViewGroup.MarginLayoutParams params)
  {
    mContext = frame.getContext();
    mView = LayoutInflater.from(mContext).inflate(R.layout.scar_radar_here, frame, false);
    mMain = mView.findViewById(R.id.scar_radar_here_main);
    mUndo = mView.findViewById(R.id.scar_radar_here_undo);
    final Drawable icon = AppCompatResources.getDrawable(mContext, R.drawable.ic_scar_type_possible_radar);
    if (icon != null)
    {
      final Drawable tinted = icon.mutate();
      tinted.setTintList(ColorStateList.valueOf(ContextCompat.getColor(mContext, R.color.white_primary)));
      mMain.setCompoundDrawablesRelativeWithIntrinsicBounds(tinted, null, null, null);
    }
    ViewCompat.setAccessibilityLiveRegion(mMain, ViewCompat.ACCESSIBILITY_LIVE_REGION_POLITE);
    mMain.setOnClickListener(v -> onTap());
    mUndo.setOnClickListener(v -> onUndo());
    frame.addView(mView, params);
    // A card appearing, growing or going away changes the room there is.
    frame.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> keepClearOfCard());
    mView.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> keepClearOfCard());
  }

  @Nullable
  private static ViewGroup.MarginLayoutParams placeIn(@NonNull View frame)
  {
    final int wrap = ViewGroup.LayoutParams.WRAP_CONTENT;
    final int margin = frame.getResources().getDimensionPixelSize(R.dimen.nav_frame_padding);
    if (frame instanceof RelativeLayout)
    {
      final RelativeLayout.LayoutParams lp = new RelativeLayout.LayoutParams(wrap, wrap);
      lp.addRule(RelativeLayout.ALIGN_PARENT_START);
      lp.addRule(RelativeLayout.ABOVE, R.id.free_drive_speed);
      lp.setMarginStart(margin);
      lp.bottomMargin = margin;
      return lp;
    }
    if (frame instanceof ConstraintLayout)
    {
      final ConstraintLayout.LayoutParams lp = new ConstraintLayout.LayoutParams(wrap, wrap);
      lp.bottomToBottom = ConstraintLayout.LayoutParams.PARENT_ID;
      if (frame.getResources().getConfiguration().orientation == Configuration.ORIENTATION_LANDSCAPE)
      {
        // The start side is full there: the turn and the speed limit above, the menu below.
        lp.endToStart = R.id.map_buttons_inner_right;
        lp.setMarginEnd(margin);
        lp.bottomMargin = frame.getResources().getDimensionPixelSize(R.dimen.nav_menu_height) + margin;
        return lp;
      }
      lp.startToStart = ConstraintLayout.LayoutParams.PARENT_ID;
      lp.setMarginStart(margin);
      // Above the menu and the row of round buttons on it.
      lp.bottomMargin = frame.getResources().getDimensionPixelSize(R.dimen.nav_menu_height) + 2 * margin
                        + (int) (56 * frame.getResources().getDisplayMetrics().density);
      return lp;
    }
    return null;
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

  /** [card] was shown, or the last one is gone (null). */
  void setCard(@Nullable View card)
  {
    mCard = card;
    mView.post(this::keepClearOfCard);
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
    UiUtils.showIf(saved != null || offered, mView);
    UiUtils.showIf(saved != null, mUndo);
    // Only on a change: setting the text again would make a screen reader say it again.
    final String text = mContext.getString(saved == null       ? R.string.scar_radar_here
                                           : saved.isStored() ? R.string.scar_radar_here_saved
                                                              : R.string.scar_radar_here_saving);
    if (!text.contentEquals(mMain.getText()))
    {
      mMain.setText(text);
      mMain.setContentDescription(saved != null ? text : mContext.getString(R.string.scar_radar_here_cd));
    }
    // No fix may come to end these: a tunnel, or the car standing still.
    if (saved != null)
      mHandler.postDelayed(this::refresh, Math.max(1, saved.untilMs - now));
    else if (offered)
      mHandler.postDelayed(this::refresh, RadarHere.LOST_MS);
  }

  private void onTap()
  {
    RadarHere.tap(mContext, System.currentTimeMillis(), this::onTapDone);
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

  private void keepClearOfCard()
  {
    float up = 0;
    if (mCard != null && mCard.getVisibility() == View.VISIBLE && mCard.getTop() < mView.getBottom()
        && mCard.getBottom() > mView.getTop())
      up = mCard.getTop() - mView.getBottom() - mContext.getResources().getDimension(R.dimen.margin_half);
    mView.setTranslationY(up);
  }
}
