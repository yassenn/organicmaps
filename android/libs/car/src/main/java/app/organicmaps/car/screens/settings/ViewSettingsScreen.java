package app.organicmaps.car.screens.settings;

import android.content.Context;
import androidx.annotation.ArrayRes;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.StringRes;
import androidx.annotation.VisibleForTesting;
import androidx.car.app.CarContext;
import androidx.car.app.model.Action;
import androidx.car.app.model.Header;
import androidx.car.app.model.ItemList;
import androidx.car.app.model.ListTemplate;
import androidx.car.app.model.Row;
import androidx.car.app.model.Template;
import androidx.car.app.model.Toggle;
import androidx.car.app.navigation.model.MapWithContentTemplate;
import app.organicmaps.car.R;
import app.organicmaps.car.util.UiHelpers;
import app.organicmaps.sdk.Detail3d;
import app.organicmaps.sdk.Framework;
import app.organicmaps.sdk.Night3dLook;
import app.organicmaps.sdk.OrganicMaps;
import app.organicmaps.sdk.PositionMarker;
import app.organicmaps.sdk.Terrain3d;
import app.organicmaps.sdk.car.renderer.Renderer;
import app.organicmaps.sdk.car.screens.BaseMapScreen;
import app.organicmaps.sdk.util.PowerManagment;
import app.scarpirates.journey.JourneySettings;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.IntConsumer;

/**
 * The phone's settings of how the map looks, for the car: the same values, applied at once. A car shows six rows and
 * lets an app go only a few lists deep, so a row with several choices goes to the next one with each tap.
 */
final class ViewSettingsScreen extends BaseMapScreen
{
  private enum Page
  {
    MAIN(R.string.scar_view_settings),
    MAP_3D(R.string.scar_view_3d),
    CAMERA(R.string.scar_view_camera);

    @StringRes
    final int mTitle;

    Page(@StringRes int title)
    {
      mTitle = title;
    }
  }

  /** Those of the array detail3d_choices. */
  private static final int[] DETAILS = {Detail3d.AUTOMATIC, Detail3d.HIGH, Detail3d.MEDIUM, Detail3d.LOW, Detail3d.OFF};

  @NonNull
  private final Page mPage;

  ViewSettingsScreen(@NonNull CarContext carContext, @NonNull OrganicMaps organicMapsContext,
                     @NonNull Renderer surfaceRenderer)
  {
    this(carContext, organicMapsContext, surfaceRenderer, Page.MAIN);
  }

  private ViewSettingsScreen(@NonNull CarContext carContext, @NonNull OrganicMaps organicMapsContext,
                             @NonNull Renderer surfaceRenderer, @NonNull Page page)
  {
    super(carContext, organicMapsContext, surfaceRenderer);
    mPage = page;
  }

  @NonNull
  @Override
  protected Template onGetTemplateImpl()
  {
    return new MapWithContentTemplate.Builder()
        .setMapController(UiHelpers.createMapController(getCarContext(), getSurfaceRenderer(), getLocationHelper()))
        .setContentTemplate(createTemplate())
        .build();
  }

  @NonNull
  private ListTemplate createTemplate()
  {
    final ItemList.Builder rows = new ItemList.Builder();
    switch (mPage)
    {
    case MAIN -> addMain(rows);
    case MAP_3D -> add3d(rows);
    case CAMERA -> addCamera(rows);
    }
    final Header header = new Header.Builder()
                              .setStartHeaderAction(Action.BACK)
                              .setTitle(getCarContext().getString(mPage.mTitle))
                              .build();
    return new ListTemplate.Builder().setHeader(header).setSingleList(rows.build()).build();
  }

  private void addMain(@NonNull ItemList.Builder rows)
  {
    final JourneySettings journey = new JourneySettings(getCarContext());
    rows.addItem(createPageRow(Page.MAP_3D));
    rows.addItem(createPageRow(Page.CAMERA));
    rows.addItem(createDetailRow());
    rows.addItem(createChoice(R.string.pref_position_marker_title, R.array.position_marker_entries,
                              PositionMarker.isCar() ? 1 : 0, index -> PositionMarker.setCar(index == 1)));
    rows.addItem(
        createToggle(R.string.scar_pref_junction_view, journey::getHasJunctionView, journey::setHasJunctionView));
    rows.addItem(createToggle(R.string.scar_pref_country_card, journey::getHasCountryCard, journey::setHasCountryCard));
  }

  private void add3d(@NonNull ItemList.Builder rows)
  {
    rows.addItem(createToggle(R.string.pref_night3d_look_title, Night3dLook::isEnabled, Night3dLook::setEnabled));
    rows.addItem(createPerspectiveRow());
    rows.addItem(createBuildingsRow());
    rows.addItem(createToggle(R.string.pref_terrain3d_title, Terrain3d::isEnabled, Terrain3d::setEnabled));
    rows.addItem(createChoice(R.string.pref_terrain3d_height_title, R.array.terrain3d_heights,
                              Terrain3d.getHeightLevel(), Terrain3d::setHeightLevel));
    rows.addItem(createChoice(R.string.pref_buildings_height_title, R.array.buildings_heights,
                              Terrain3d.getBuildingsHeightLevel(), Terrain3d::setBuildingsHeightLevel));
  }

  private void addCamera(@NonNull ItemList.Builder rows)
  {
    rows.addItem(createToggle(R.string.pref_third_person_view_title, Terrain3d::isThirdPersonView,
                              Terrain3d::setThirdPersonView));
    rows.addItem(createChoice(R.string.pref_third_person_distance_title, R.array.third_person_distances,
                              Terrain3d.getThirdPersonDistanceLevel(), Terrain3d::setThirdPersonDistanceLevel));
    rows.addItem(createToggle(R.string.pref_map_auto_zoom, Framework::nativeGetAutoZoomEnabled,
                              Framework::nativeSetAutoZoomEnabled));
  }

  @NonNull
  private Row createPageRow(@NonNull Page page)
  {
    return new Row.Builder()
        .setTitle(getCarContext().getString(page.mTitle))
        .setBrowsable(true)
        .setOnClickListener(()
                                -> getScreenManager().push(new ViewSettingsScreen(
                                    getCarContext(), getOrganicMapsContext(), getSurfaceRenderer(), page)))
        .build();
  }

  // The 3D driving look has the perspective and the buildings always on, unless the battery is saved, as on the phone.
  @NonNull
  private Row createPerspectiveRow()
  {
    final int scheme = PowerManagment.getScheme();
    final boolean isSavingPower = scheme == PowerManagment.MEDIUM || scheme == PowerManagment.HIGH;
    if (Night3dLook.isEnabled())
      return createFixedRow(getCarContext(), R.string.pref_map_3d_title, !isSavingPower,
                            isSavingPower ? R.string.pref_3d_power_saving_summary : R.string.pref_3d_by_look_summary);
    return createToggle(R.string.pref_map_3d_title,
                        () -> get3dMode().enabled, isOn -> Framework.nativeSet3dMode(isOn, get3dMode().buildings));
  }

  @NonNull
  private Row createBuildingsRow()
  {
    if (PowerManagment.getScheme() == PowerManagment.HIGH)
      return createFixedRow(getCarContext(), R.string.pref_map_3d_buildings_title, false,
                            R.string.pref_3d_power_saving_summary);
    if (Night3dLook.isEnabled())
      return createFixedRow(getCarContext(), R.string.pref_map_3d_buildings_title, true,
                            R.string.pref_3d_by_look_summary);
    return createToggle(R.string.pref_map_3d_buildings_title,
                        () -> get3dMode().buildings, isOn -> Framework.nativeSet3dMode(get3dMode().enabled, isOn));
  }

  @NonNull
  private static Framework.Params3dMode get3dMode()
  {
    final Framework.Params3dMode mode = new Framework.Params3dMode();
    Framework.nativeGet3dMode(mode);
    return mode;
  }

  @NonNull
  private Row createDetailRow()
  {
    final String[] names = getCarContext().getResources().getStringArray(R.array.detail3d_choices);
    final int index = indexOfDetail(Detail3d.getChoice());
    if (DETAILS[index] == Detail3d.AUTOMATIC)
      names[index] =
          getCarContext().getString(R.string.pref_detail3d_automatic_now, names[indexOfDetail(Detail3d.getLevel())]);
    return createChoice(getCarContext(), R.string.pref_detail3d_title, names, index, next -> {
      Detail3d.setChoice(DETAILS[next]);
      invalidate();
    });
  }

  private static int indexOfDetail(int detail)
  {
    for (int i = 0; i < DETAILS.length; ++i)
      if (DETAILS[i] == detail)
        return i;
    return 0;
  }

  @NonNull
  private Row createToggle(@StringRes int title, @NonNull BooleanSupplier getter, @NonNull Consumer<Boolean> setter)
  {
    return createToggle(getCarContext(), title, getter, isOn -> {
      setter.accept(isOn);
      invalidate();
    });
  }

  @NonNull
  private Row createChoice(@StringRes int title, @ArrayRes int names, int index, @NonNull IntConsumer setter)
  {
    return createChoice(getCarContext(), title, getCarContext().getResources().getStringArray(names), index, next -> {
      setter.accept(next);
      invalidate();
    });
  }

  @VisibleForTesting
  @NonNull
  static Row createToggle(@NonNull Context context, @StringRes int title, @NonNull BooleanSupplier getter,
                          @NonNull Consumer<Boolean> setter)
  {
    // As it is at the tap: it may have changed on the phone or by a tap just before.
    final Toggle.OnCheckedChangeListener listener = unused -> setter.accept(!getter.getAsBoolean());
    return new Row.Builder()
        .setTitle(context.getString(title))
        .setToggle(new Toggle.Builder(listener).setChecked(getter.getAsBoolean()).build())
        .build();
  }

  /** A switch that cannot be used now, and why. It stays: a list that changes its rows counts as one more step. */
  @VisibleForTesting
  @NonNull
  static Row createFixedRow(@NonNull Context context, @StringRes int title, boolean isOn, @StringRes int reason)
  {
    return new Row.Builder()
        .setTitle(context.getString(title))
        .addText(context.getString(reason))
        .setEnabled(false)
        .setToggle(new Toggle.Builder(unused -> {}).setChecked(isOn).setEnabled(false).build())
        .build();
  }

  @VisibleForTesting
  @NonNull
  static Row createChoice(@NonNull Context context, @StringRes int title, @NonNull String[] names, int index,
                          @NonNull IntConsumer onNext)
  {
    return new Row.Builder()
        .setTitle(context.getString(title))
        .addText(names[index])
        .setOnClickListener(() -> onNext.accept((index + 1) % names.length))
        .build();
  }
}
