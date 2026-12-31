package app.organicmaps.car.screens;

import androidx.car.app.CarContext;
import androidx.annotation.NonNull;
import androidx.car.app.model.Action;
import androidx.car.app.model.ActionStrip;
import androidx.car.app.model.CarIcon;
import androidx.car.app.model.Template;
import androidx.car.app.navigation.model.NavigationTemplate;
import androidx.core.graphics.drawable.IconCompat;
import app.organicmaps.car.R;
import app.organicmaps.car.util.UiHelpers;
import app.organicmaps.sdk.OrganicMaps;
import app.organicmaps.sdk.car.renderer.Renderer;
import app.organicmaps.sdk.car.screens.BaseMapScreen;

/**
 * Free-driving car screen (SCA-2 §7): the upstream NavigationTemplate with a
 * {@link HazardWarningCard} layered on top. An approaching hazard is spoken by
 * HazardAlertService through the shared TtsPlayer (voice), driven by the same
 * engine state so the phone and the car never double-alert. No custom drawing —
 * templates only.
 */
public class FreeDriveScreen extends BaseMapScreen
{
  @NonNull
  private final HazardWarningCard mHazardWarning = new HazardWarningCard(this);
  @NonNull
  private final RadarHereCarButton mRadarHere = new RadarHereCarButton(this, /* isAnywhere */ true);

  public FreeDriveScreen(@NonNull CarContext carContext, @NonNull OrganicMaps organicMapsContext,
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
    builder.setActionStrip(createActionStrip());
    mHazardWarning.addTo(builder);
    return builder.build();
  }

  @NonNull
  private ActionStrip createActionStrip()
  {
    final Action.Builder finishActionBuilder = new Action.Builder();
    finishActionBuilder.setIcon(
        new CarIcon.Builder(IconCompat.createWithResource(getCarContext(), R.drawable.ic_close)).build());
    finishActionBuilder.setOnClickListener(this::finish);

    final ActionStrip.Builder builder = new ActionStrip.Builder();
    final Action radarHere = mRadarHere.createAction();
    if (radarHere != null)
      builder.addAction(radarHere);
    builder.addAction(finishActionBuilder.build());
    builder.addAction(UiHelpers.createSettingsAction(this, getSurfaceRenderer()));
    return builder.build();
  }
}
