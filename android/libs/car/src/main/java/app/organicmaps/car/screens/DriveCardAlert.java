package app.organicmaps.car.screens;

import android.content.Context;
import android.text.TextUtils;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.VisibleForTesting;
import androidx.car.app.AppManager;
import androidx.car.app.CarContext;
import androidx.car.app.CarToast;
import androidx.car.app.Screen;
import androidx.car.app.model.Action;
import androidx.car.app.model.Alert;
import androidx.car.app.model.CarIcon;
import androidx.car.app.model.CarText;
import androidx.car.app.versioning.CarAppApiLevels;
import androidx.core.graphics.drawable.IconCompat;
import androidx.lifecycle.DefaultLifecycleObserver;
import androidx.lifecycle.LifecycleOwner;
import app.organicmaps.sdk.location.LocationHelper;
import app.organicmaps.sdk.location.LocationListener;
import app.organicmaps.sdk.util.StringUtils;
import app.scarpirates.journey.CountryRules;
import app.scarpirates.journey.DriveCards;
import app.scarpirates.journey.R;
import app.scarpirates.journey.SpeedRules;
import app.scarpirates.trucks.TruckLimits;
import java.util.ArrayList;
import java.util.List;

/**
 * What {@link DriveCards} has to say, over the car's map: the limits of a country just entered, or the car parks near
 * the destination. It goes by itself. A limit for the truck is more important and comes first.
 */
final class DriveCardAlert implements DefaultLifecycleObserver
{
  interface ParkingOpener
  {
    void open(double lat, double lon);
  }

  @VisibleForTesting
  static final int COUNTRY_ID = 7201;
  @VisibleForTesting
  static final int PARKING_ID = 7202;
  private static final long ALERT_MS = 10_000L;

  @NonNull
  private final CarContext mCarContext;
  @NonNull
  private final LocationHelper mLocationHelper;
  @NonNull
  private final ParkingOpener mParkingOpener;
  // One instance of each: a fresh method reference in onStop would not remove the one added in onStart.
  @NonNull
  private final DriveCards.Listener mListener = this::update;
  @NonNull
  private final TruckLimits.WarningListener mTruckListener = this::update;
  @NonNull
  private final LocationListener mLocationListener;

  DriveCardAlert(@NonNull Screen screen, @NonNull LocationHelper locationHelper, @NonNull ParkingOpener parkingOpener)
  {
    mCarContext = screen.getCarContext();
    mLocationHelper = locationHelper;
    mParkingOpener = parkingOpener;
    mLocationListener = location -> DriveCards.onLocation(mCarContext, location);
    screen.getLifecycle().addObserver(this);
  }

  @Override
  public void onStart(@NonNull LifecycleOwner owner)
  {
    DriveCards.addListener(mListener);
    TruckLimits.addWarningListener(mTruckListener);
    mLocationHelper.addListener(mLocationListener);
    update();
  }

  @Override
  public void onStop(@NonNull LifecycleOwner owner)
  {
    mLocationHelper.removeListener(mLocationListener);
    TruckLimits.removeWarningListener(mTruckListener);
    DriveCards.removeListener(mListener);
  }

  private void update()
  {
    final DriveCards.Card card = take(TruckLimits.getCurrentWarning() != null);
    if (card == null)
      return;
    final Alert alert = createAlert(mCarContext, card, mParkingOpener);
    if (mCarContext.getCarAppApiLevel() >= CarAppApiLevels.LEVEL_5)
      mCarContext.getCarService(AppManager.class).showAlert(alert);
    else
      CarToast.makeText(mCarContext, alert.getTitle().toString(), CarToast.LENGTH_LONG).show();
  }

  /** The card to show now, or null. The alert has it then: another screen must not show it again. */
  @VisibleForTesting
  @Nullable
  static DriveCards.Card take(boolean isTruckWarned)
  {
    final DriveCards.Card card = isTruckWarned ? null : DriveCards.getCard();
    if (card != null)
      DriveCards.close();
    return card;
  }

  @VisibleForTesting
  @NonNull
  static Alert createAlert(@NonNull Context context, @NonNull DriveCards.Card card, @NonNull ParkingOpener opener)
  {
    if (card instanceof DriveCards.Card.Country country)
    {
      final String title = context.getString(R.string.scar_country_title, country.getName());
      final Alert.Builder builder = new Alert.Builder(COUNTRY_ID, CarText.create(title), ALERT_MS);
      final String limits = formatLimits(context, country.getRegion());
      if (limits != null)
        builder.setSubtitle(CarText.create(limits));
      return builder.build();
    }
    final DriveCards.Card.Parking parking = (DriveCards.Card.Parking) card;
    final String radius = StringUtils.nativeFormatDistance(DriveCards.PARKING_RADIUS_M).toString(context);
    return createParkingAlert(context, parking, radius, opener);
  }

  @VisibleForTesting
  @NonNull
  static Alert createParkingAlert(@NonNull Context context, @NonNull DriveCards.Card.Parking parking,
                                  @NonNull String radius, @NonNull ParkingOpener opener)
  {
    final String offer = context.getResources().getQuantityString(R.plurals.scar_parking_offer, parking.getCount(),
                                                                  parking.getCount(), radius);
    return new Alert.Builder(PARKING_ID, CarText.create(offer), ALERT_MS)
        .setIcon(new CarIcon.Builder(IconCompat.createWithResource(context, R.drawable.ic_scar_parking_p)).build())
        .addAction(new Action.Builder()
                       .setTitle(context.getString(R.string.scar_parking_show))
                       .setOnClickListener(() -> opener.open(parking.getLat(), parking.getLon()))
                       .build())
        .build();
  }

  /** Null for a country whose limits are not known. */
  @VisibleForTesting
  @Nullable
  static String formatLimits(@NonNull Context context, @NonNull String region)
  {
    final String country = CountryRules.INSTANCE.countryOf(region);
    final SpeedRules rules = country == null ? null : CountryRules.INSTANCE.of(country);
    if (rules == null)
      return null;
    final List<String> limits = new ArrayList<>();
    if (rules.getTown() != null)
      limits.add(context.getString(R.string.scar_country_town) + " " + rules.getTown());
    limits.add(context.getString(R.string.scar_country_road) + " " + rules.getCountry());
    if (rules.getMotorway() != null)
      limits.add(context.getString(R.string.scar_country_motorway) + " " + rules.getMotorway());
    return context.getString(R.string.scar_country_limits, TextUtils.join(" · ", limits));
  }
}
