package app.organicmaps.car.screens;

import android.content.Context;
import androidx.annotation.DrawableRes;
import androidx.annotation.NonNull;
import androidx.annotation.VisibleForTesting;
import androidx.car.app.CarContext;
import androidx.car.app.model.Action;
import androidx.car.app.model.ActionStrip;
import androidx.car.app.model.CarIcon;
import androidx.car.app.model.Template;
import androidx.car.app.navigation.model.NavigationTemplate;
import androidx.core.graphics.drawable.IconCompat;
import app.organicmaps.car.R;
import app.organicmaps.car.screens.bookmarks.BookmarkCategoriesScreen;
import app.organicmaps.car.screens.search.SearchScreen;
import app.organicmaps.car.util.SuggestionsHelpers;
import app.organicmaps.car.util.UiHelpers;
import app.organicmaps.sdk.OrganicMaps;
import app.organicmaps.sdk.car.renderer.Renderer;
import app.organicmaps.sdk.car.screens.BaseMapScreen;

/**
 * The opening car screen: the whole map with a few icon buttons, no panel. Everything else is in {@link MenuScreen}.
 */
public class MapScreen extends BaseMapScreen
{
  public MapScreen(@NonNull CarContext carContext, @NonNull OrganicMaps organicMapsContext,
                   @NonNull Renderer surfaceRenderer)
  {
    super(carContext, organicMapsContext, surfaceRenderer);
  }

  @NonNull
  @Override
  protected Template onGetTemplateImpl()
  {
    SuggestionsHelpers.updateSuggestions(getCarContext());

    final NavigationTemplate.Builder builder = new NavigationTemplate.Builder();
    builder.setMapActionStrip(
        UiHelpers.createMapActionStrip(getCarContext(), getSurfaceRenderer(), getLocationHelper()));
    builder.setActionStrip(createActionStrip(getCarContext(), this::openSearch, this::openFreeDrive,
                                             this::openBookmarks, this::openMenu));
    return builder.build();
  }

  /**
   * Four buttons is the template's maximum. Bookmarks are here and not in the menu because hosts allow five screens in
   * a row and the fifth can't be a list: menu, bookmark lists, bookmarks and sorting would break that rule.
   */
  @VisibleForTesting
  @NonNull
  static ActionStrip createActionStrip(@NonNull Context context, @NonNull Runnable openSearch,
                                       @NonNull Runnable openFreeDrive, @NonNull Runnable openBookmarks,
                                       @NonNull Runnable openMenu)
  {
    return new ActionStrip.Builder()
        .addAction(createAction(context, R.drawable.ic_search, openSearch).build())
        .addAction(createAction(context, R.drawable.ic_steering_wheel, openFreeDrive).build())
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
    getScreenManager().push(new MenuScreen(getCarContext(), getOrganicMapsContext(), getSurfaceRenderer()));
  }
}
