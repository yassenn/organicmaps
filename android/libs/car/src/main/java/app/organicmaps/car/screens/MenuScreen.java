package app.organicmaps.car.screens;

import androidx.annotation.DrawableRes;
import androidx.annotation.NonNull;
import androidx.annotation.StringRes;
import androidx.car.app.CarContext;
import androidx.car.app.Screen;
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
import java.util.function.Supplier;

/**
 * The menu opened from {@link MapScreen}. Search, free driving and bookmarks are buttons on the map itself. A chosen
 * entry closes the menu and is opened by the map screen, so Back from it leads to the map.
 */
public class MenuScreen extends BaseMapScreen
{
  interface Opener
  {
    void open(@NonNull Supplier<Screen> screen);
  }

  @NonNull
  private final Opener mOpener;

  MenuScreen(@NonNull CarContext carContext, @NonNull OrganicMaps organicMapsContext,
             @NonNull Renderer surfaceRenderer, @NonNull Opener opener)
  {
    super(carContext, organicMapsContext, surfaceRenderer);
    mOpener = opener;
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
            .addItem(createItem(R.string.categories, R.drawable.ic_address, this::createCategories))
            .addItem(createItem(R.string.hazards_screen_title, R.drawable.ic_warning_amber, this::createHazards))
            .addItem(createItem(app.scarpirates.fuel.R.string.fuel_car_and_fuel,
                                app.scarpirates.fuel.R.drawable.ic_fuel_pump, this::createFuel))
            .addItem(createItem(R.string.settings, R.drawable.ic_settings, this::createSettings))
            .build();
    return new GridTemplate.Builder().setHeader(header).setSingleList(items).build();
  }

  @NonNull
  private GridItem createItem(@StringRes int title, @DrawableRes int icon, @NonNull Supplier<Screen> screen)
  {
    return new GridItem.Builder()
        .setTitle(getCarContext().getString(title))
        .setImage(new CarIcon.Builder(IconCompat.createWithResource(getCarContext(), icon)).build())
        .setOnClickListener(() -> {
          // Details in UiHelpers.createSettingsAction()
          if (getScreenManager().getTop() != this)
            return;
          mOpener.open(screen);
          finish();
        })
        .build();
  }

  @NonNull
  private Screen createCategories()
  {
    return new CategoriesScreen(getCarContext(), getOrganicMapsContext(), getSurfaceRenderer());
  }

  @NonNull
  private Screen createHazards()
  {
    return new HazardsScreen(getCarContext(), getOrganicMapsContext(), getSurfaceRenderer());
  }

  /** Car data and cheapest fuel stations (:libs:fuel). A station with no route opens as a place. */
  @NonNull
  private Screen createFuel()
  {
    return new CarFuelScreen(
        getCarContext(), place
        -> getScreenManager().push(
            new PlaceScreen.Builder(getCarContext(), getOrganicMapsContext(), getSurfaceRenderer())
                .setMapObject(place)
                .build()));
  }

  @NonNull
  private Screen createSettings()
  {
    return new SettingsScreen(getCarContext(), getOrganicMapsContext(), getSurfaceRenderer());
  }
}
