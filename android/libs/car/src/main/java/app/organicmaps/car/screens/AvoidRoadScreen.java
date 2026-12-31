package app.organicmaps.car.screens;

import android.content.Context;
import androidx.annotation.NonNull;
import androidx.annotation.VisibleForTesting;
import androidx.car.app.CarContext;
import androidx.car.app.CarToast;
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
import app.scarpirates.journey.AvoidRoad;
import app.scarpirates.journey.R;
import java.util.function.IntConsumer;
import java.util.function.IntFunction;

/** How much of the road ahead the route is to lead around. */
final class AvoidRoadScreen extends BaseMapScreen
{
  AvoidRoadScreen(@NonNull CarContext carContext, @NonNull OrganicMaps organicMapsContext,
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
        .setContentTemplate(createTemplate(getCarContext(), AvoidRoad.isAvoiding(),
                                           km -> AvoidRoad.title(getCarContext(), km), this::avoid, this::stopAvoiding))
        .build();
  }

  private void avoid(int km)
  {
    if (RoutingController.get().isNavigating())
      AvoidRoad.avoid(km, message -> tell(getCarContext(), message));
    getScreenManager().popTo(NavigationScreen.MARKER);
  }

  private void stopAvoiding()
  {
    AvoidRoad.stop();
    getScreenManager().popTo(NavigationScreen.MARKER);
  }

  static void tell(@NonNull CarContext context, int message)
  {
    CarToast.makeText(context, message, CarToast.LENGTH_LONG).show();
  }

  @VisibleForTesting
  @NonNull
  static ListTemplate createTemplate(@NonNull Context context, boolean isAvoiding, @NonNull IntFunction<String> title,
                                     @NonNull IntConsumer onLength, @NonNull Runnable onStop)
  {
    final ItemList.Builder rows = new ItemList.Builder();
    // First, and in place of nothing: with the five lengths it makes the six rows that every car shows.
    if (isAvoiding)
      rows.addItem(new Row.Builder()
                       .setTitle(context.getString(R.string.scar_avoid_stop))
                       .setOnClickListener(onStop::run)
                       .build());
    for (final int km : AvoidRoad.LENGTHS_KM)
      rows.addItem(new Row.Builder().setTitle(title.apply(km)).setOnClickListener(() -> onLength.accept(km)).build());
    final Header header = new Header.Builder()
                              .setStartHeaderAction(Action.BACK)
                              .setTitle(context.getString(R.string.scar_avoid_title))
                              .build();
    return new ListTemplate.Builder().setHeader(header).setSingleList(rows.build()).build();
  }
}
