package app.organicmaps.car.screens;

import android.content.Context;
import androidx.annotation.DrawableRes;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.VisibleForTesting;
import androidx.car.app.CarContext;
import androidx.car.app.Screen;
import androidx.car.app.model.Action;
import androidx.car.app.model.ActionStrip;
import androidx.car.app.model.CarIcon;
import androidx.car.app.model.Template;
import androidx.car.app.navigation.model.NavigationTemplate;
import androidx.core.graphics.drawable.IconCompat;
import androidx.lifecycle.Lifecycle;
import androidx.lifecycle.LifecycleOwner;
import app.organicmaps.car.R;
import app.organicmaps.car.screens.bookmarks.BookmarkCategoriesScreen;
import app.organicmaps.car.screens.search.SearchScreen;
import app.organicmaps.car.util.SuggestionsHelpers;
import app.organicmaps.car.util.UiHelpers;
import app.organicmaps.sdk.OrganicMaps;
import app.organicmaps.sdk.car.renderer.Renderer;
import app.organicmaps.sdk.car.screens.BaseMapScreen;
import app.organicmaps.sdk.util.concurrency.UiThread;
import java.util.function.Supplier;

/**
 * The opening car screen: the whole map with a few icon buttons, and a panel only while a hazard warning applies.
 * Everything else is in {@link MenuScreen}.
 */
public class MapScreen extends BaseMapScreen
{
  @NonNull
  private final AfterMapShown mAfterMapShown = new AfterMapShown();
  @NonNull
  private final HazardWarningCard mHazardWarning = new HazardWarningCard(this);
  @NonNull
  private final RadarHereCarButton mRadarHere = new RadarHereCarButton(this, /* isAnywhere */ false);

  public MapScreen(@NonNull CarContext carContext, @NonNull OrganicMaps organicMapsContext,
                   @NonNull Renderer surfaceRenderer)
  {
    super(carContext, organicMapsContext, surfaceRenderer);
    // No route, so no parking to offer near its end.
    new DriveCardAlert(this, getLocationHelper(), (lat, lon) -> {});
  }

  @NonNull
  @Override
  protected Template onGetTemplateImpl()
  {
    final NavigationTemplate.Builder builder = new NavigationTemplate.Builder();
    builder.setMapActionStrip(
        UiHelpers.createMapActionStrip(getCarContext(), getSurfaceRenderer(), getLocationHelper()));
    builder.setActionStrip(createActionStrip(
        getCarContext(), mRadarHere.createAction(),
        this::openSearch, this::openFreeDrive, this::openBookmarks, this::openMenu));
    mHazardWarning.addTo(builder);
    if (getScreenManager().getTop() == this)
      mAfterMapShown.onMapTemplate(UiThread::runLater);
    return builder.build();
  }

  @Override
  public void onStart(@NonNull LifecycleOwner owner)
  {
    super.onStart(owner);
    // Not with every template: a hazard warning refreshes the template often.
    SuggestionsHelpers.updateSuggestions(getCarContext());
  }

  @Override
  public void onStop(@NonNull LifecycleOwner owner)
  {
    super.onStop(owner);
    mAfterMapShown.clear();
  }

  /**
   * Four buttons is the template's maximum: on a radar zone [radarHere] comes first, in place of the
   * free driving button (this very map warns of radars too).
   */
  @VisibleForTesting
  @NonNull
  static ActionStrip createActionStrip(@NonNull Context context, @Nullable Action radarHere,
                                       @NonNull Runnable openSearch, @NonNull Runnable openFreeDrive, @NonNull Runnable openBookmarks,
                                       @NonNull Runnable openMenu)
  {
    final ActionStrip.Builder builder = new ActionStrip.Builder();
    if (radarHere != null)
      builder.addAction(radarHere);
    builder.addAction(createAction(context, R.drawable.ic_search, openSearch).build());
    if (radarHere == null)
      builder.addAction(createAction(context, R.drawable.ic_steering_wheel, openFreeDrive).build());
    return builder
        .addAction(createAction(context, R.drawable.ic_bookmarks_and_tracks, openBookmarks).build())
        // The host hides the buttons after some seconds without a touch; the menu button stays.
        .addAction(
            createAction(context, R.drawable.ic_menu_open, openMenu).setFlags(Action.FLAG_IS_PERSISTENT).build())
        .build();
  }

  @NonNull
  private static Action.Builder createAction(@NonNull Context context, @DrawableRes int icon, @NonNull Runnable onClick)
  {
    return new Action.Builder()
        .setIcon(new CarIcon.Builder(IconCompat.createWithResource(context, icon)).build())
        .setOnClickListener(onClick::run);
  }

  private void openSearch()
  {
    // Details in UiHelpers.createSettingsAction()
    if (getScreenManager().getTop() != this)
      return;
    getScreenManager().push(
        new SearchScreen.Builder(getCarContext(), getOrganicMapsContext(), getSurfaceRenderer()).build());
  }

  private void openFreeDrive()
  {
    // Details in UiHelpers.createSettingsAction()
    if (getScreenManager().getTop() != this)
      return;
    getScreenManager().push(new FreeDriveScreen(getCarContext(), getOrganicMapsContext(), getSurfaceRenderer()));
  }

  private void openBookmarks()
  {
    // Details in UiHelpers.createSettingsAction()
    if (getScreenManager().getTop() != this)
      return;
    getScreenManager().push(
        new BookmarkCategoriesScreen(getCarContext(), getOrganicMapsContext(), getSurfaceRenderer()));
  }

  private void openMenu()
  {
    // Details in UiHelpers.createSettingsAction()
    if (getScreenManager().getTop() != this)
      return;
    getScreenManager().push(
        new MenuScreen(getCarContext(), getOrganicMapsContext(), getSurfaceRenderer(), this::openFromMenu));
  }

  /** The menu closes itself right after this call. See {@link AfterMapShown} for the detour over the map. */
  private void openFromMenu(@NonNull Supplier<Screen> screen)
  {
    mAfterMapShown.set(() -> {
      // The car may have been disconnected, or another screen opened, in the meantime.
      if (getLifecycle().getCurrentState().isAtLeast(Lifecycle.State.STARTED) && getScreenManager().getTop() == this)
        getScreenManager().push(screen.get());
    });
  }
}
