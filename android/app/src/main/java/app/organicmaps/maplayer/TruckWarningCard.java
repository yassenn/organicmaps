package app.organicmaps.maplayer;

import android.view.View;
import android.widget.ImageView;
import android.widget.TextView;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import app.organicmaps.R;
import app.organicmaps.util.UiUtils;
import app.scarpirates.trucks.TruckLimit;
import app.scarpirates.trucks.TruckLimits;
import app.scarpirates.trucks.TruckSigns;
import app.scarpirates.trucks.TruckText;
import app.scarpirates.trucks.TruckWarning;

/**
 * The truck limit ahead, on the phone's navigation screen: under the turn instruction for as long as the
 * warning applies. Speech is the service's job.
 */
final class TruckWarningCard
{
  @NonNull
  private final View mCard;
  @NonNull
  private final ImageView mSign;
  /** What the sign shows. */
  @Nullable
  private TruckLimit mLimit;
  @NonNull
  private final TextView mTitle;
  @NonNull
  private final TextView mPlace;
  // One instance: a fresh method reference would not remove the one added.
  @NonNull
  private final TruckLimits.WarningListener mListener = this::update;

  private TruckWarningCard(@NonNull View card)
  {
    mCard = card;
    mSign = card.findViewById(R.id.truck_warning_sign);
    mTitle = card.findViewById(R.id.truck_warning_title);
    mPlace = card.findViewById(R.id.truck_warning_place);
  }

  /** Null on the screens without navigation: there is no route to warn about. */
  @Nullable
  static TruckWarningCard create(@NonNull View frame)
  {
    final View card = frame.findViewById(R.id.truck_warning_card);
    return card == null ? null : new TruckWarningCard(card);
  }

  void start()
  {
    TruckLimits.addWarningListener(mListener);
    update();
  }

  void stop()
  {
    TruckLimits.removeWarningListener(mListener);
  }

  private void update()
  {
    final TruckWarning warning = TruckLimits.getCurrentWarning();
    UiUtils.showIf(warning != null, mCard);
    if (warning == null)
      return;
    // The first limit is the one the title begins with.
    final TruckLimit limit = warning.getSpots().get(0).getLimit();
    if (!limit.equals(mLimit))
    {
      mLimit = limit;
      mSign.setImageDrawable(TruckSigns.of(mCard.getContext(), limit, mSign.getLayoutParams().width));
    }
    mTitle.setText(TruckText.title(mCard.getContext(), warning));
    mPlace.setText(TruckText.place(mCard.getContext(), warning));
  }
}
