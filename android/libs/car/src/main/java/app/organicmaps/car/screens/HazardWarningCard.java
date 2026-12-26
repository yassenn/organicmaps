package app.organicmaps.car.screens;

import android.content.Context;
import android.util.Pair;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.VisibleForTesting;
import androidx.car.app.Screen;
import androidx.car.app.navigation.model.MessageInfo;
import androidx.car.app.navigation.model.NavigationTemplate;
import androidx.lifecycle.DefaultLifecycleObserver;
import androidx.lifecycle.LifecycleOwner;
import app.organicmaps.car.R;
import app.organicmaps.sdk.util.StringUtils;
import app.scarpirates.hazards.HazardAlertService;
import app.scarpirates.hazards.HazardTypeKt;
import app.scarpirates.hazards.HazardWarning;
import java.util.Objects;

/**
 * The hazard warning on a map screen: a message panel for as long as the warning applies. It refreshes the screen
 * when the panel's content changes, and only while the screen is started. Speech is the service's job.
 */
final class HazardWarningCard implements DefaultLifecycleObserver
{
  @NonNull
  private final Context mContext;
  // One instance: a fresh method reference in onStop would not remove the one added in onStart.
  @NonNull
  private final HazardAlertService.WarningListener mListener;
  /** What the last template showed. */
  @Nullable
  private HazardWarning mShown;

  HazardWarningCard(@NonNull Screen screen)
  {
    this(screen.getCarContext(), screen::invalidate);
    screen.getLifecycle().addObserver(this);
  }

  @VisibleForTesting
  HazardWarningCard(@NonNull Context context, @NonNull Runnable refresh)
  {
    mContext = context;
    mListener = refresh::run;
  }

  @Override
  public void onStart(@NonNull LifecycleOwner owner)
  {
    HazardAlertService.addWarningListener(mListener);
    // The host may bring back the old template after the whole app was hidden.
    if (!Objects.equals(mShown, HazardAlertService.getCurrentWarning()))
      mListener.onHazardWarningChanged();
  }

  @Override
  public void onStop(@NonNull LifecycleOwner owner)
  {
    HazardAlertService.removeWarningListener(mListener);
  }

  void addTo(@NonNull NavigationTemplate.Builder builder)
  {
    final HazardWarning warning = HazardAlertService.getCurrentWarning();
    mShown = warning;
    if (warning == null)
      return;
    String speedLimit = null;
    if (warning.getSpeedLimitMps() != null)
    {
      final Pair<String, String> speedAndUnits = StringUtils.nativeFormatSpeedAndUnits(warning.getSpeedLimitMps());
      speedLimit = speedAndUnits.first + " " + speedAndUnits.second;
    }
    builder.setNavigationInfo(createMessage(mContext, warning, speedLimit));
  }

  @VisibleForTesting
  @NonNull
  static MessageInfo createMessage(@NonNull Context context, @NonNull HazardWarning warning,
                                   @Nullable String speedLimit)
  {
    final String place = warning.getZoneKm() != null
                           ? context.getString(warning.isApproximate() ? R.string.hazards_warning_zone_approximate
                                                                     : R.string.hazards_warning_zone,
                                             warning.getZoneKm())
                           : warning.getDistanceM() + " m";
    final MessageInfo.Builder builder =
        new MessageInfo.Builder(context.getString(R.string.hazards_row_title_prefix) + " "
                                + HazardTypeKt.wireName(warning.getType()).replace('_', ' ') + ", " + place);
    if (speedLimit != null)
      builder.setText(context.getString(R.string.hazards_warning_speed_limit, speedLimit));
    return builder.build();
  }
}
