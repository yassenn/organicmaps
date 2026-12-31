package app.organicmaps.car.screens.settings;

import androidx.annotation.NonNull;
import androidx.car.app.CarContext;
import androidx.car.app.model.Action;
import androidx.car.app.model.Header;
import androidx.car.app.model.Item;
import androidx.car.app.model.ItemList;
import androidx.car.app.model.ListTemplate;
import androidx.car.app.model.Row;
import androidx.car.app.model.Template;
import androidx.car.app.navigation.model.MapWithContentTemplate;
import app.organicmaps.car.R;
import app.organicmaps.car.util.ThemeUtils;
import app.organicmaps.car.util.UiHelpers;
import app.organicmaps.sdk.OrganicMaps;
import app.organicmaps.sdk.car.renderer.Renderer;
import app.organicmaps.sdk.car.screens.BaseMapScreen;

public class SettingsScreen extends BaseMapScreen
{
  public SettingsScreen(@NonNull CarContext carContext, @NonNull OrganicMaps organicMapsContext,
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
    builder.setContentTemplate(createSettingsListTemplate());
    return builder.build();
  }

  @NonNull
  private Header createHeader()
  {
    final Header.Builder builder = new Header.Builder();
    builder.setStartHeaderAction(Action.BACK);
    builder.setTitle(getCarContext().getString(R.string.settings));
    return builder.build();
  }

  @NonNull
  private ListTemplate createSettingsListTemplate()
  {
    final ItemList.Builder builder = new ItemList.Builder();
    builder.addItem(createThemeItem());
    builder.addItem(createRoutingOptionsItem());
    builder.addItem(createViewItem(ViewSettingsScreen.Page.MAP_3D));
    builder.addItem(createViewItem(ViewSettingsScreen.Page.CAMERA));
    builder.addItem(createViewItem(ViewSettingsScreen.Page.TEXT));
    builder.addItem(createHelpItem());
    return new ListTemplate.Builder().setHeader(createHeader()).setSingleList(builder.build()).build();
  }

  @NonNull
  private Item createThemeItem()
  {
    final Row.Builder builder = new Row.Builder();
    builder.setTitle(getCarContext().getString(R.string.pref_map_style_title));
    builder.addText(getCarContext().getString(ThemeUtils.getThemeMode(getCarContext()).getTitleId()));
    builder.setOnClickListener(
        () -> getScreenManager().push(new ThemeScreen(getCarContext(), getOrganicMapsContext(), getSurfaceRenderer())));
    builder.setBrowsable(true);
    return builder.build();
  }

  @NonNull
  private Item createRoutingOptionsItem()
  {
    final Row.Builder builder = new Row.Builder();
    builder.setTitle(getCarContext().getString(R.string.driving_options_title));
    builder.setOnClickListener(
        ()
            -> getScreenManager().pushForResult(
                new DrivingOptionsScreen(getCarContext(), getOrganicMapsContext(), getSurfaceRenderer()),
                this::setResult));
    builder.setBrowsable(true);
    return builder.build();
  }

  @NonNull
  private Item createViewItem(@NonNull ViewSettingsScreen.Page page)
  {
    return new Row.Builder()
        .setTitle(getCarContext().getString(page.mTitle))
        .setOnClickListener(()
                                -> getScreenManager().push(new ViewSettingsScreen(
                                    getCarContext(), getOrganicMapsContext(), getSurfaceRenderer(), page)))
        .setBrowsable(true)
        .build();
  }

  @NonNull
  private Item createHelpItem()
  {
    final Row.Builder builder = new Row.Builder();
    builder.setTitle(getCarContext().getString(R.string.help));
    builder.setOnClickListener(
        () -> getScreenManager().push(new HelpScreen(getCarContext(), getOrganicMapsContext(), getSurfaceRenderer())));
    builder.setBrowsable(true);
    return builder.build();
  }
}
