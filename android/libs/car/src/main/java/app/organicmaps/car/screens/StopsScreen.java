package app.organicmaps.car.screens;

import android.content.Context;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.VisibleForTesting;
import androidx.car.app.CarContext;
import androidx.car.app.constraints.ConstraintManager;
import androidx.car.app.model.Action;
import androidx.car.app.model.Header;
import androidx.car.app.model.ItemList;
import androidx.car.app.model.ListTemplate;
import androidx.car.app.model.Row;
import androidx.car.app.model.Template;
import androidx.car.app.navigation.model.MapWithContentTemplate;
import app.organicmaps.car.util.UiHelpers;
import app.organicmaps.sdk.OrganicMaps;
import app.organicmaps.sdk.car.renderer.Renderer;
import app.organicmaps.sdk.car.screens.BaseMapScreen;
import app.organicmaps.sdk.routing.RoutingController;
import app.organicmaps.sdk.util.StringUtils;
import app.scarpirates.fuel.FuelStops;
import app.scarpirates.journey.DriveCards;
import app.scarpirates.journey.FoundStop;
import app.scarpirates.journey.R;
import app.scarpirates.journey.RouteStop;
import app.scarpirates.journey.StopFilter;
import app.scarpirates.journey.StopSearch;
import app.scarpirates.journey.StopText;
import app.scarpirates.journey.StopsAhead;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.DoubleFunction;

/** Places to stop at on the route ahead, or the car parks near its end. One tap adds the place to the route. */
final class StopsScreen extends BaseMapScreen
{
  @NonNull
  private final String mTitle;
  @NonNull
  private final String mNothing;
  /** Null while the maps are searched. */
  @Nullable
  private List<FoundStop> mStops;

  private StopsScreen(@NonNull CarContext carContext, @NonNull OrganicMaps organicMapsContext,
                      @NonNull Renderer surfaceRenderer, @NonNull String title, @NonNull String nothing)
  {
    super(carContext, organicMapsContext, surfaceRenderer);
    mTitle = title;
    mNothing = nothing;
  }

  @NonNull
  static StopsScreen ahead(@NonNull CarContext carContext, @NonNull OrganicMaps organicMapsContext,
                           @NonNull Renderer surfaceRenderer, @NonNull StopFilter filter)
  {
    final int title = switch (filter)
    {
      case FUEL -> R.string.scar_stops_fuel_ahead;
      case FOOD -> R.string.scar_stops_food_ahead;
      case PARKING -> R.string.scar_stops_parking_ahead;
      case ALL -> R.string.scar_stops_title;
    };
    final StopsScreen screen =
        new StopsScreen(carContext, organicMapsContext, surfaceRenderer, carContext.getString(title),
                        carContext.getString(R.string.scar_stops_none, formatDistance(carContext, StopsAhead.AHEAD_M)));
    StopSearch.ahead(organicMapsContext.getLocationHelper().getSavedLocation(),
                     stops -> screen.show(stops.stream().filter(found -> found.getStop().matches(filter)).toList()));
    return screen;
  }

  @NonNull
  static StopsScreen parking(@NonNull CarContext carContext, @NonNull OrganicMaps organicMapsContext,
                             @NonNull Renderer surfaceRenderer, double lat, double lon)
  {
    final StopsScreen screen = new StopsScreen(
        carContext, organicMapsContext, surfaceRenderer, carContext.getString(R.string.scar_stops_parking_title),
        carContext.getString(R.string.scar_stops_parking_none,
                             formatDistance(carContext, DriveCards.PARKING_RADIUS_M)));
    StopSearch.parking(lat, lon, screen::show);
    return screen;
  }

  private void show(@NonNull List<FoundStop> stops)
  {
    mStops = stops;
    invalidate();
  }

  @NonNull
  @Override
  protected Template onGetTemplateImpl()
  {
    return new MapWithContentTemplate.Builder()
        .setMapController(UiHelpers.createMapController(getCarContext(), getSurfaceRenderer(), getLocationHelper()))
        .setContentTemplate(createTemplate(getCarContext(), mTitle, mNothing, mStops, getMaxRows(),
                                           meters -> formatDistance(getCarContext(), meters), this::add))
        .build();
  }

  private int getMaxRows()
  {
    return getCarContext()
        .getCarService(ConstraintManager.class)
        .getContentLimit(ConstraintManager.CONTENT_LIMIT_TYPE_LIST);
  }

  @NonNull
  private static String formatDistance(@NonNull Context context, double meters)
  {
    return StringUtils.nativeFormatDistance(meters).toString(context);
  }

  private void add(@NonNull RouteStop stop)
  {
    // The drive may have ended meanwhile: without a route to add it to, a new one would begin unasked.
    if (RoutingController.get().isNavigating())
    {
      final FuelStops.Outcome outcome =
          FuelStops.go(StopText.name(getCarContext(), stop), stop.getLat(), stop.getLon());
      AvoidRoadScreen.tell(getCarContext(), FuelStops.message(outcome));
    }
    getScreenManager().popTo(NavigationScreen.MARKER);
  }

  /** @param stops null while they are searched for. */
  @VisibleForTesting
  @NonNull
  static ListTemplate createTemplate(@NonNull Context context, @NonNull String title, @NonNull String nothing,
                                     @Nullable List<FoundStop> stops, int maxRows,
                                     @NonNull DoubleFunction<String> distance, @NonNull Consumer<RouteStop> onStop)
  {
    final ListTemplate.Builder builder = new ListTemplate.Builder().setHeader(
        new Header.Builder().setStartHeaderAction(Action.BACK).setTitle(title).build());
    if (stops == null)
      return builder.setLoading(true).build();
    final ItemList.Builder rows = new ItemList.Builder().setNoItemsMessage(nothing);
    for (final FoundStop found : stops.subList(0, Math.min(stops.size(), maxRows)))
    {
      final String notes = StopText.notes(context, found.getStop());
      final String away = distance.apply(found.getDistanceM());
      rows.addItem(new Row.Builder()
                       .setTitle(StopText.name(context, found.getStop()))
                       .addText(notes.isEmpty() ? away : away + " · " + notes)
                       .setOnClickListener(() -> onStop.accept(found.getStop()))
                       .build());
    }
    return builder.setSingleList(rows.build()).build();
  }
}
