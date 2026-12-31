package app.organicmaps.car.screens;

import android.text.TextUtils;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.VisibleForTesting;
import androidx.car.app.AppManager;
import androidx.car.app.CarContext;
import androidx.car.app.CarToast;
import androidx.car.app.Screen;
import androidx.car.app.model.Alert;
import androidx.car.app.model.CarIcon;
import androidx.car.app.model.CarText;
import androidx.car.app.versioning.CarAppApiLevels;
import androidx.core.graphics.drawable.IconCompat;
import androidx.lifecycle.DefaultLifecycleObserver;
import androidx.lifecycle.LifecycleOwner;
import app.scarpirates.trucks.TruckLimits;
import app.scarpirates.trucks.TruckSigns;
import app.scarpirates.trucks.TruckText;
import app.scarpirates.trucks.TruckWarning;
import java.util.List;

/**
 * The truck limit ahead, over the car's navigation screen: once when it comes up and once shortly before it.
 * The turn instruction stays. Speech is the service's job.
 */
final class TruckWarningAlert implements DefaultLifecycleObserver
{
  private static final int ALERT_ID = 7101;
  private static final long ALERT_MS = 10_000L;
  private static final int NEAR_M = 400;
  private static final int BACK_M = 500;
  private static final int SIGN_PX = 192;

  @NonNull
  private final CarContext mCarContext;
  // One instance: a fresh method reference in onStop would not remove the one added in onStart.
  @NonNull
  private final TruckLimits.WarningListener mListener = this::update;
  @Nullable
  private List<Object> mShown;
  private boolean mShownNear;

  TruckWarningAlert(@NonNull Screen screen)
  {
    mCarContext = screen.getCarContext();
    screen.getLifecycle().addObserver(this);
  }

  @Override
  public void onStart(@NonNull LifecycleOwner owner)
  {
    TruckLimits.addWarningListener(mListener);
    update();
  }

  @Override
  public void onStop(@NonNull LifecycleOwner owner)
  {
    TruckLimits.removeWarningListener(mListener);
  }

  private void update()
  {
    final TruckWarning warning = TruckLimits.getCurrentWarning();
    if (warning == null || !isDue(warning))
      return;
    final String title = TruckText.title(mCarContext, warning);
    final String place = TruckText.place(mCarContext, warning);
    if (mCarContext.getCarAppApiLevel() < CarAppApiLevels.LEVEL_5)
    {
      CarToast.makeText(mCarContext, TextUtils.join(" · ", List.of(title, place)), CarToast.LENGTH_LONG).show();
      return;
    }
    // The same id: a newer alert takes the place of the one on screen.
    mCarContext.getCarService(AppManager.class)
        .showAlert(new Alert.Builder(ALERT_ID, CarText.create(title), ALERT_MS)
                       .setSubtitle(CarText.create(place))
                       .setIcon(new CarIcon
                                    .Builder(IconCompat.createWithBitmap(TruckSigns.bitmapOf(
                                        mCarContext, warning.getSpots().get(0).getLimit(), SIGN_PX)))
                                    .build())
                       .build());
  }

  /** Whether [warning] is to be shown now; it then counts as shown. */
  @VisibleForTesting
  boolean isDue(@NonNull TruckWarning warning)
  {
    final boolean isNear = warning.getDistanceM() <= NEAR_M;
    // Far from it again after it was near: the driver is on his way back.
    final boolean isBack = mShownNear && warning.getDistanceM() > BACK_M;
    if (warning.isAbout(mShown) && !isBack && (mShownNear || !isNear))
      return false;
    mShown = warning.getPlaces();
    mShownNear = isNear;
    return true;
  }
}
