package app.organicmaps.car.screens;

import android.text.SpannableString;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.car.app.CarContext;
import androidx.car.app.model.Action;
import androidx.car.app.model.DistanceSpan;
import androidx.car.app.model.Header;
import androidx.car.app.model.ItemList;
import androidx.car.app.model.ListTemplate;
import androidx.car.app.model.Row;
import androidx.car.app.model.Template;

import static android.text.Spanned.SPAN_INCLUSIVE_INCLUSIVE;

import app.organicmaps.car.R;
import app.organicmaps.sdk.OrganicMaps;
import app.organicmaps.sdk.car.renderer.Renderer;
import app.organicmaps.sdk.car.screens.BaseMapScreen;
import app.organicmaps.sdk.car.RoutingHelpers;
import app.organicmaps.sdk.util.StringUtils;
import app.scarpirates.hazards.Hazard;
import app.scarpirates.hazards.HazardStore;
import app.scarpirates.hazards.HazardTimes;
import app.scarpirates.hazards.HazardType;

/**
 * Hazards list on the car screen (SCA-2 §7): nearest active hazards from the
 * on-device store as template rows. Read-only; strictly ListTemplate — no
 * custom drawing, per the Android for Cars App Library rules.
 */
public class HazardsScreen extends BaseMapScreen
{
  private static final int MAX_ROWS = 12;

  public HazardsScreen(@NonNull CarContext carContext, @NonNull OrganicMaps organicMapsContext,
                       @NonNull Renderer surfaceRenderer)
  {
    super(carContext, organicMapsContext, surfaceRenderer);
  }

  @NonNull
  @Override
  protected Template onGetTemplateImpl()
  {
    final Header.Builder header = new Header.Builder();
    header.setStartHeaderAction(Action.BACK);
    header.setTitle(getCarContext().getString(R.string.hazards_screen_title));

    final ListTemplate.Builder builder = new ListTemplate.Builder();
    builder.setHeader(header.build());
    builder.setSingleList(createHazardList());
    builder.setLoading(isLoading());
    return builder.build();
  }

  private boolean isLoading()
  {
    return getLocationHelper().getSavedLocation() == null;
  }

  @NonNull
  private ItemList createHazardList()
  {
    final ItemList.Builder items = new ItemList.Builder();

    final android.location.Location location = getLocationHelper().getSavedLocation();
    final HazardStore store = new HazardStore(getCarContext());
    try
    {
      final double lat = location != null ? location.getLatitude() : 40.4168;
      final double lon = location != null ? location.getLongitude() : -3.7038;
      final java.util.List<Hazard> hazards =
          store.activeHazardsInBox(HazardTimes.nowUtc(System.currentTimeMillis()),
                                   lat - 0.05, lon - 0.05, lat + 0.05, lon + 0.05);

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
    final double distanceM = distanceMeters(lat, lon, hazard.getLat(), hazard.getLon());
    final Row.Builder builder = new Row.Builder();
    builder.setTitle(typeName(hazard.getType()));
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
  private static String typeName(@NonNull HazardType type)
  {
    switch (type)
    {
      case FIXED_CAMERA: return "Speed camera";
      case MOBILE_CAMERA: return "Mobile camera";
      case POLICE: return "Police";
      case ACCIDENT: return "Accident";
      case TRAFFIC_JAM: return "Traffic jam";
      case ROADWORKS: return "Roadworks";
      case CLOSURE: return "Road closure";
      case WEATHER: return "Weather";
      case OBSTACLE: return "Obstacle";
      case DANGER_ZONE: return "Danger zone";
      case SURVEILLANCE_CAMERA: return "Surveillance camera";
      case HAZARD:
      default: return "Hazard";
    }
  }

  private static double distanceMeters(double lat1, double lon1, double lat2, double lon2)
  {
    final double lat1r = Math.toRadians(lat1), lat2r = Math.toRadians(lat2);
    final double dLat = Math.toRadians(lat2 - lat1), dLon = Math.toRadians(lon2 - lon1);
    final double a = Math.sin(dLat / 2) * Math.sin(dLat / 2)
                         + Math.cos(lat1r) * Math.cos(lat2r) * Math.sin(dLon / 2) * Math.sin(dLon / 2);
    return 2 * 6371000.0 * Math.asin(Math.sqrt(a));
  }
}
