package app.organicmaps.maplayer;

import android.content.res.Resources;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.RelativeLayout;
import android.widget.TextView;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import app.organicmaps.R;
import app.organicmaps.settings.DrivingNames;
import app.organicmaps.settings.SettingsActivity;
import app.organicmaps.util.UiUtils;
import app.scarpirates.drive.DrivingHabits;
import app.scarpirates.drive.DrivingHabitsService;
import app.scarpirates.drive.Nickname;

/**
 * The driver's first or changed nickname, on the phone's map while the car is parked after a trip. When that is,
 * and that it is never while driving, is {@link DrivingHabitsService}'s to say.
 */
final class DrivingNicknameCard
{
  @NonNull
  private final View mCard;
  /** Told when it appears or goes: what lies under it makes room. */
  @NonNull
  private final Runnable mOnShownChanged;
  // One instance: a fresh method reference would not remove the one added.
  @NonNull
  private final DrivingHabitsService.Listener mListener = this::update;
  private boolean mIsCovered;
  private boolean mIsStarted;

  private DrivingNicknameCard(@NonNull View card, @NonNull Runnable onShownChanged)
  {
    mCard = card;
    mOnShownChanged = onShownChanged;
    card.findViewById(R.id.driving_nickname_dismiss).setOnClickListener(v -> DrivingHabitsService.dismissCard());
    card.findViewById(R.id.driving_nickname_settings).setOnClickListener(v -> {
      DrivingHabitsService.dismissCard();
      SettingsActivity.startForDrivingNickname(v.getContext());
    });
  }

  /** Null on the navigation screen: it is not shown there. */
  @Nullable
  static DrivingNicknameCard create(@NonNull View frame, int bottomMargin, @NonNull Runnable onShownChanged)
  {
    if (!(frame instanceof RelativeLayout parent))
      return null;
    final View card = LayoutInflater.from(frame.getContext()).inflate(R.layout.driving_nickname_card, parent, false);
    final RelativeLayout.LayoutParams lp =
        new RelativeLayout.LayoutParams(card.getLayoutParams().width, ViewGroup.LayoutParams.WRAP_CONTENT);
    // Beside the round buttons of the end side, not over them.
    final Resources res = frame.getResources();
    lp.setMarginStart(res.getDimensionPixelSize(R.dimen.nav_frame_padding));
    lp.width = Math.min(lp.width, res.getDisplayMetrics().widthPixels - lp.getMarginStart()
                                      - res.getDimensionPixelSize(R.dimen.driving_nickname_card_end));
    lp.addRule(RelativeLayout.ALIGN_PARENT_START);
    lp.addRule(RelativeLayout.ALIGN_PARENT_BOTTOM);
    lp.bottomMargin = bottomMargin;
    parent.addView(card, lp);
    return new DrivingNicknameCard(card, onShownChanged);
  }

  void start()
  {
    mIsStarted = true;
    DrivingHabitsService.addListener(mListener);
    update();
  }

  void stop()
  {
    mIsStarted = false;
    DrivingHabitsService.removeListener(mListener);
    update();
  }

  /** A warning card needs the place. */
  void setCovered(boolean isCovered)
  {
    if (mIsCovered == isCovered)
      return;
    mIsCovered = isCovered;
    update();
  }

  /** The card while it is on screen. */
  @Nullable
  View getShown()
  {
    return UiUtils.isVisible(mCard) ? mCard : null;
  }

  /** Also when route planning opens or closes: the service is not told of that. */
  void update()
  {
    final boolean wasShown = getShown() != null;
    final Nickname nickname = mIsStarted && !mIsCovered ? DrivingHabitsService.getCard() : null;
    if (nickname != null)
      fill(nickname);
    UiUtils.showIf(nickname != null, mCard);
    if (wasShown != (nickname != null))
      mOnShownChanged.run();
  }

  private void fill(@NonNull Nickname nickname)
  {
    final DrivingHabits habits = DrivingHabitsService.getHabits();
    final boolean isFirst = habits == null || habits.getSeen() == null;
    setText(R.id.driving_nickname_title,
            isFirst ? R.string.driving_nickname_card_first : R.string.driving_nickname_card_new);
    setText(R.id.driving_nickname_name, DrivingNames.name(nickname));
    setText(R.id.driving_nickname_line, DrivingNames.line(nickname));
    UiUtils.showIf(isFirst, mCard.findViewById(R.id.driving_nickname_note));
  }

  private void setText(int view, int text)
  {
    ((TextView) mCard.findViewById(view)).setText(text);
  }
}
