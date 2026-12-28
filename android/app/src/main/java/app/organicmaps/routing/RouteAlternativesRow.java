package app.organicmaps.routing;

import android.graphics.Rect;
import android.graphics.Typeface;
import android.view.LayoutInflater;
import android.view.View;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.TextView;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.content.ContextCompat;
import androidx.core.view.OneShotPreDrawListener;
import app.organicmaps.R;
import app.organicmaps.sdk.routing.RouteAlt;
import app.organicmaps.util.ThemeUtils;
import app.organicmaps.util.UiUtils;

/**
 * The suggested routes on the plan screen: ETA and distance per variant, tap to choose, swipe sideways to see them all.
 */
final class RouteAlternativesRow
{
  interface Callback
  {
    @NonNull
    CharSequence getEta(@NonNull RouteAlt alternative);
    @NonNull
    String getDistance(@NonNull RouteAlt alternative);
    void onSelected(@NonNull RouteAlt alternative);
  }

  private static final int NONE = -1;

  @NonNull
  private final HorizontalScrollView mScroll;
  @NonNull
  private final LinearLayout mChips;
  @NonNull
  private final Callback mCallback;
  // Place of the active variant that is, or is about to be, scrolled into view.
  private int mRevealed = NONE;
  private boolean mIsRevealPending;
  // Width of all the chips when the scroll position was last settled.
  private int mSettledWidth;
  @Nullable
  private OneShotPreDrawListener mSettler;

  RouteAlternativesRow(@NonNull View panel, @NonNull Callback callback)
  {
    mScroll = panel.findViewById(R.id.route_alternatives_scroll);
    mChips = panel.findViewById(R.id.route_alternatives);
    mCallback = callback;
  }

  void show(@NonNull RouteAlt[] alternatives)
  {
    mChips.removeAllViews();
    final LayoutInflater inflater = LayoutInflater.from(mChips.getContext());
    int active = NONE;
    for (final RouteAlt alternative : alternatives)
    {
      if (alternative.isActive())
        active = mChips.getChildCount();
      mChips.addView(createChip(inflater, alternative));
    }
    UiUtils.show(mScroll);

    // The row is also rebuilt when a variant or the heights arrive late: leave it where the user scrolled it then.
    if (active != mRevealed)
    {
      mRevealed = active;
      mIsRevealPending = true;
    }
    // The row can be rebuilt several times before it is laid out: settle it once.
    if (mSettler != null)
      mSettler.removeListener();
    mSettler = OneShotPreDrawListener.add(mScroll, this::settleScroll);
  }

  void hide()
  {
    mChips.removeAllViews();
    UiUtils.hide(mScroll);
    mRevealed = NONE;
  }

  private void settleScroll()
  {
    final View active = mChips.getChildAt(mRevealed);
    if (mIsRevealPending && active != null)
      // Scrolls just enough to show the whole active variant.
      mScroll.requestChildRectangleOnScreen(
          mChips, new Rect(active.getLeft(), active.getTop(), active.getRight(), active.getBottom()), true);
    else if (mScroll.getLayoutDirection() == View.LAYOUT_DIRECTION_RTL)
      // Scrolling counts from the left, but a longer row grows to the left here.
      mScroll.scrollBy(mChips.getWidth() - mSettledWidth, 0);
    mIsRevealPending = false;
    mSettledWidth = mChips.getWidth();
  }

  @NonNull
  private View createChip(@NonNull LayoutInflater inflater, @NonNull RouteAlt alternative)
  {
    final TextView chip = (TextView) inflater.inflate(R.layout.route_alternative_item, mChips, false);
    final CharSequence eta = mCallback.getEta(alternative);
    final String distance = mCallback.getDistance(alternative);
    chip.setText(eta + "\u00A0• " + distance);
    chip.setContentDescription(eta + ", " + distance);

    final boolean active = alternative.isActive();
    chip.setBackgroundResource(active ? R.drawable.route_alternative_chip_bg_active
                                      : R.drawable.route_alternative_chip_bg);
    // SCA-228 (spec check 4) — the active chip is a filled Purple500 pill, so its label is white
    // (white on #963EFF = 4.74:1) instead of the 3.44:1 blue-on-tint it used to be.
    chip.setTextColor(active ? ContextCompat.getColor(chip.getContext(), R.color.on_accent)
                             : ThemeUtils.getColor(chip.getContext(), android.R.attr.textColorPrimary));
    chip.setTypeface(null, active ? Typeface.BOLD : Typeface.NORMAL);
    chip.setOnClickListener(v -> {
      if (!alternative.isActive())
        mCallback.onSelected(alternative);
    });
    return chip;
  }
}
