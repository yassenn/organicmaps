package app.organicmaps.car.screens;

import android.content.Context;
import androidx.annotation.DrawableRes;
import androidx.annotation.NonNull;
import androidx.annotation.StringRes;
import androidx.annotation.VisibleForTesting;
import androidx.car.app.CarContext;
import androidx.car.app.model.Action;
import androidx.car.app.model.CarIcon;
import androidx.car.app.model.Header;
import androidx.car.app.model.ItemList;
import androidx.car.app.model.ListTemplate;
import androidx.car.app.model.Row;
import androidx.car.app.model.Template;
import androidx.car.app.navigation.model.MapWithContentTemplate;
import androidx.core.graphics.drawable.IconCompat;
import app.organicmaps.car.screens.settings.SettingsScreen;
import app.organicmaps.car.util.UiHelpers;
import app.organicmaps.sdk.Framework;
import app.organicmaps.sdk.OrganicMaps;
import app.organicmaps.sdk.car.renderer.Renderer;
import app.organicmaps.sdk.car.screens.BaseMapScreen;
import app.organicmaps.sdk.routing.RoutingController;
import app.organicmaps.sdk.util.concurrency.UiThread;
import app.scarpirates.journey.R;
import app.scarpirates.journey.StopFilter;

/** What the settings button opens while following a route: the tools of the drive, and the settings as before. */
public final class DriveMenuScreen extends BaseMapScreen
{
  private static final long MENU_GONE_MS = 600;

  /** Where the rows lead. */
  @VisibleForTesting
  interface Actions {
    void openStops(@NonNull StopFilter filter);
    void openAvoid();
    void showWholeRoute();
    void openSettings();
  }

  @NonNull
  private final Actions mActions = new Actions() {
    @Override
    public void openStops(@NonNull StopFilter filter)
    {
      getScreenManager().push(
          StopsScreen.ahead(getCarContext(), getOrganicMapsContext(), getSurfaceRenderer(), filter));
    }

    @Override
    public void openAvoid()
    {
      getScreenManager().push(new AvoidRoadScreen(getCarContext(), getOrganicMapsContext(), getSurfaceRenderer()));
    }

    @Override
    public void showWholeRoute()
    {
      finish();
      // The car tells how much of the map is free again only after the menu has gone.
      UiThread.runLater(() -> {
        if (RoutingController.get().isNavigating())
          Framework.nativeShowRouteOverview();
      }, MENU_GONE_MS);
    }

    @Override
    public void openSettings()
    {
      getScreenManager().pushForResult(
          new SettingsScreen(getCarContext(), getOrganicMapsContext(), getSurfaceRenderer()),
          DriveMenuScreen.this::setResult);
    }
  };

  public DriveMenuScreen(@NonNull CarContext carContext, @NonNull OrganicMaps organicMapsContext,
                         @NonNull Renderer surfaceRenderer)
  {
    super(carContext, organicMapsContext, surfaceRenderer);
  }

  @NonNull
  @Override
  protected Template onGetTemplateImpl()
  {
    return new MapWithContentTemplate.Builder()
        .setMapController(UiHelpers.createMapController(getCarContext(), getSurfaceRenderer(), getLocationHelper()))
        .setContentTemplate(createTemplate(getCarContext(), mActions))
        .build();
  }

  /** Six rows is all that every car shows. */
  @VisibleForTesting
  @NonNull
  static ListTemplate createTemplate(@NonNull Context context, @NonNull Actions actions)
  {
    final ItemList rows =
        new ItemList.Builder()
            .addItem(createStopsRow(context, StopFilter.FUEL, R.string.scar_stops_fuel_ahead, R.drawable.ic_scar_fuel,
                                    actions))
            .addItem(createStopsRow(context, StopFilter.FOOD, R.string.scar_stops_food_ahead,
                                    R.drawable.ic_scar_restaurant, actions))
            .addItem(createStopsRow(context, StopFilter.PARKING, R.string.scar_stops_parking_ahead,
                                    R.drawable.ic_scar_parking_p, actions))
            .addItem(createRow(context, R.string.scar_tool_avoid, R.drawable.ic_scar_avoid, actions::openAvoid)
                         .setBrowsable(true)
                         .build())
            .addItem(
                createRow(context, R.string.scar_tool_overview, R.drawable.ic_scar_overview, actions::showWholeRoute)
                    .build())
            .addItem(createRow(context, app.organicmaps.car.R.string.settings,
                               app.organicmaps.car.R.drawable.ic_settings, actions::openSettings)
                         .setBrowsable(true)
                         .build())
            .build();
    final Header header = new Header.Builder()
                              .setStartHeaderAction(Action.BACK)
                              .setTitle(context.getString(app.organicmaps.car.R.string.menu))
                              .build();
    return new ListTemplate.Builder().setHeader(header).setSingleList(rows).build();
  }

  @NonNull
  private static Row createStopsRow(@NonNull Context context, @NonNull StopFilter filter, @StringRes int title,
                                    @DrawableRes int icon, @NonNull Actions actions)
  {
    return createRow(context, title, icon, () -> actions.openStops(filter)).setBrowsable(true).build();
  }

  @NonNull
  private static Row.Builder createRow(@NonNull Context context, @StringRes int title, @DrawableRes int icon,
                                       @NonNull Runnable onClick)
  {
    return new Row.Builder()
        .setTitle(context.getString(title))
        .setImage(new CarIcon.Builder(IconCompat.createWithResource(context, icon)).build(), Row.IMAGE_TYPE_ICON)
        .setOnClickListener(onClick::run);
  }
}
