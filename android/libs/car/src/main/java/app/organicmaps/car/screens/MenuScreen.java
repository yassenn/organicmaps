package app.organicmaps.car.screens;

import androidx.annotation.DrawableRes;
import androidx.annotation.NonNull;
import androidx.annotation.StringRes;
import androidx.car.app.CarContext;
import androidx.car.app.model.Action;
import androidx.car.app.model.CarIcon;
import androidx.car.app.model.GridItem;
import androidx.car.app.model.GridTemplate;
import androidx.car.app.model.Header;
import androidx.car.app.model.ItemList;
import androidx.car.app.model.Template;
import androidx.car.app.navigation.model.MapWithContentTemplate;
import androidx.core.graphics.drawable.IconCompat;
import app.organicmaps.car.R;
import app.organicmaps.car.screens.settings.SettingsScreen;
import app.organicmaps.car.util.UiHelpers;
import app.organicmaps.sdk.OrganicMaps;
import app.organicmaps.sdk.car.renderer.Renderer;
import app.organicmaps.sdk.car.screens.BaseMapScreen;
import app.scarpirates.fuel.car.CarFuelScreen;

/** The menu opened from {@link MapScreen}. Search, free driving and bookmarks are buttons on the map itself. */
public class MenuScreen extends BaseMapScreen
{
  public MenuScreen(@NonNull CarContext carContext, @NonNull OrganicMaps organicMapsContext,
                    @NonNull Renderer surfaceRenderer)
  {
    super(carContext, organicMapsContext, surfaceRenderer);
  }

  @NonNull
  @Override
  protected Template onGetTemplateImpl()
  {
    final MapWithContentTemplate.Builder builder = new MapWithContentTemplate.Builder();
    builder.setMapController(UiHelpers.createMapController(getCarContext(), getSurfaceRenderer(), getLocationHelper()));
    builder.setContentTemplate(createGridTemplate());
    return builder.build();
  }

  @NonNull
  private GridTemplate createGridTemplate()
  {
    final Header header = new Header.Builder()
                              .setStartHeaderAction(Action.BACK)
                              .setTitle(getCarContext().getString(R.string.menu))
                              .build();
    final ItemList items =
        new ItemList.Builder()
            .addItem(createItem(R.string.categories, R.drawable.ic_address, this::openCategories))
            .addItem(createItem(R.string.hazards_screen_title, R.drawable.ic_warning_amber, this::openHazards))
            .addItem(createItem(app.scarpirates.fuel.R.string.fuel_car_and_fuel,
                                app.scarpirates.fuel.R.drawable.ic_fuel_pump, this::openFuel))
            .addItem(createItem(R.string.settings, R.drawable.ic_settings, this::openSettings))
            .build();
    return new GridTemplate.Builder().setHeader(header).setSingleList(items).build();
  }

  @NonNull
  private GridItem createItem(@StringRes int title, @DrawableRes int icon, @NonNull Runnable onClick)
  {
    return new GridItem.Builder()
        .setTitle(getCarContext().getString(title))
        .setImage(new CarIcon.Builder(IconCompat.createWithResource(getCarContext(), icon)).build())
        .setOnClickListener(() -> {
          // Details in UiHelpers.createSettingsAction()
          if (getScreenManager().getTop() == this)
            onClick.run();
        })
        .build();
  }

  private void openCategories()
  {
    getScreenManager().push(new CategoriesScreen(getCarContext(), getOrganicMapsContext(), getSurfaceRenderer()));
  }

  private void openHazards()
  {
    getScreenManager().push(new HazardsScreen(getCarContext(), getOrganicMapsContext(), getSurfaceRenderer()));
  }

  /** Car data and cheapest fuel stations (:libs:fuel). A station with no route opens as a place. */
  private void openFuel()
  {
    getScreenManager().push(new CarFuelScreen(
        getCarContext(), place
        -> getScreenManager().push(
            new PlaceScreen.Builder(getCarContext(), getOrganicMapsContext(), getSurfaceRenderer())
                .setMapObject(place)
                .build())));
  }

  private void openSettings()
  {
    getScreenManager().push(new SettingsScreen(getCarContext(), getOrganicMapsContext(), getSurfaceRenderer()));
  }
}
