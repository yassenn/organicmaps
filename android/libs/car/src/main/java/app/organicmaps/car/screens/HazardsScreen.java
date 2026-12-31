package app.organicmaps.car.screens;

import android.content.Context;
import android.location.Location;
import android.text.SpannableString;

import androidx.annotation.NonNull;
import androidx.annotation.VisibleForTesting;
import androidx.car.app.CarContext;
import androidx.car.app.model.Action;
import androidx.car.app.model.CarIcon;
import androidx.car.app.model.DistanceSpan;
import androidx.car.app.model.Header;
import androidx.car.app.model.ItemList;
import androidx.car.app.model.ListTemplate;
import androidx.car.app.model.Row;
import androidx.car.app.model.Template;
import androidx.core.graphics.drawable.IconCompat;
import androidx.lifecycle.LifecycleOwner;

import static android.text.Spanned.SPAN_INCLUSIVE_INCLUSIVE;

import app.organicmaps.car.R;
import app.organicmaps.sdk.OrganicMaps;
import app.organicmaps.sdk.car.renderer.Renderer;
import app.organicmaps.sdk.car.screens.BaseMapScreen;
import app.organicmaps.sdk.car.RoutingHelpers;
import app.organicmaps.sdk.location.LocationListener;
import app.organicmaps.sdk.util.StringUtils;
import app.scarpirates.hazards.Hazard;
import app.scarpirates.hazards.HazardSigns;
import app.scarpirates.hazards.HazardStore;
import app.scarpirates.hazards.HazardTimes;
import app.scarpirates.hazards.HazardType;
import app.scarpirates.hazards.WatchedZone;

/**
 * Hazards list on the car screen (SCA-2 §7): nearest active hazards from the
 * on-device store as template rows. Read-only; strictly ListTemplate — no
 * custom drawing, per the Android for Cars App Library rules.
 */
public class HazardsScreen extends BaseMapScreen
{
  private static final int MAX_ROWS = 12;

  @NonNull
  private final LocationListener mLocationListener = this::onLocationUpdated;
  private boolean mIsWaitingForLocation = false;

  public HazardsScreen(@NonNull CarContext carContext, @NonNull OrganicMaps organicMapsContext,
                       @NonNull Renderer surfaceRenderer)
  {
    super(carContext, organicMapsContext, surfaceRenderer);
  }

  @NonNull
  @Override
  protected Template onGetTemplateImpl()
  {
    final Location location = getLocationHelper().getSavedLocation();
    mIsWaitingForLocation = location == null;
    return createTemplate(getCarContext(),
                          location == null ? createWaitingList(getCarContext()) : createHazardList(location));
  }

  @Override
  public void onStart(@NonNull LifecycleOwner owner)
  {
    super.onStart(owner);
    getLocationHelper().addListener(mLocationListener);
  }

  @Override
  public void onStop(@NonNull LifecycleOwner owner)
  {
    super.onStop(owner);
    getLocationHelper().removeListener(mLocationListener);
  }

  /** Only the first location matters: the list must not change by itself while the driver reads it. */
  private void onLocationUpdated(@NonNull Location location)
  {
    if (!mIsWaitingForLocation)
      return;
    mIsWaitingForLocation = false;
    invalidate();
  }

  /** The template is never "loading": the library throws when a loading template also has a list. */
  @VisibleForTesting
  @NonNull
  static ListTemplate createTemplate(@NonNull Context context, @NonNull ItemList items)
  {
    final Header header = new Header.Builder()
                              .setStartHeaderAction(Action.BACK)
                              .setTitle(context.getString(R.string.hazards_screen_title))
                              .build();
    return new ListTemplate.Builder().setHeader(header).setSingleList(items).build();
  }

  @VisibleForTesting
  @NonNull
  static ItemList createWaitingList(@NonNull Context context)
  {
    return new ItemList.Builder()
        .setNoItemsMessage(context.getString(app.scarpirates.fuel.R.string.fuel_waiting_location))
        .build();
  }

  @NonNull
  private ItemList createHazardList(@NonNull Location location)
  {
    final ItemList.Builder items = new ItemList.Builder();

    final HazardStore store = new HazardStore(getCarContext());
    try
    {
      final double lat = location.getLatitude();
      final double lon = location.getLongitude();
      final java.util.List<Hazard> hazards = new java.util.ArrayList<>(
          store.activeHazardsInBox(HazardTimes.nowUtc(System.currentTimeMillis()),
                                   lat - 0.05, lon - 0.05, lat + 0.05, lon + 0.05));
      // A watched zone counts from its nearest point, not from its midpoint many kilometres away.
      hazards.sort(java.util.Comparator.comparingDouble(h -> WatchedZone.distanceM(h, lat, lon)));

      final int limit = Math.min(hazards.size(), MAX_ROWS);
      for (int i = 0; i < limit; i++)
        items.addItem(createRow(hazards.get(i), lat, lon));
      if (limit == 0)
        items.addItem(new Row.Builder().setTitle(getCarContext().getString(R.string.hazards_none_nearby)).build());
    }
    catch (final Exception e)
    {
      // A locked/corrupt store must never crash the car session; the screen
      // just shows "no hazards nearby" until the next template refresh.
      items.addItem(new Row.Builder().setTitle(getCarContext().getString(R.string.hazards_none_nearby)).build());
    }
    finally
    {
      store.close();
    }
    return items.build();
  }

  @NonNull
  private Row createRow(@NonNull Hazard hazard, double lat, double lon)
  {
    final double distanceM = WatchedZone.distanceM(hazard, lat, lon);
    final Row.Builder builder = new Row.Builder();
    builder.setTitle(typeName(WatchedZone.shownType(hazard)));
    builder.setImage(new CarIcon.Builder(IconCompat.createWithResource(getCarContext(), HazardSigns.of(hazard))).build(),
                     Row.IMAGE_TYPE_LARGE);
    final SpannableString distanceText = new SpannableString(" ");
    distanceText.setSpan(DistanceSpan.create(
        RoutingHelpers.createDistance(StringUtils.nativeFormatDistance(distanceM))),
        0, 1, SPAN_INCLUSIVE_INCLUSIVE);
    builder.addText(distanceText);
    final String road = hazard.getRoad();
    if (road != null && !road.isEmpty())
      builder.addText(road);
    return builder.build();
  }

  @NonNull
  @VisibleForTesting
  static String typeName(@NonNull HazardType type)
  {
    switch (type)
    {
      case FIXED_CAMERA: return "Speed camera";
      case MOBILE_CAMERA: return "Mobile camera";
      case RED_LIGHT_CAMERA: return "Red-light camera";
      case POLICE: return "Police";
      case ACCIDENT: return "Accident";
      case TRAFFIC_JAM: return "Traffic jam";
      case ROADWORKS: return "Roadworks";
      case CLOSURE: return "Road closure";
      case WEATHER: return "Weather";
      case OBSTACLE: return "Obstacle";
      case DANGER_ZONE: return "Danger zone";
      case SURVEILLANCE_CAMERA: return "Surveillance camera";
      case POSSIBLE_RADAR: return "Possible radar";
      case HAZARD:
      default: return "Hazard";
    }
  }
}
