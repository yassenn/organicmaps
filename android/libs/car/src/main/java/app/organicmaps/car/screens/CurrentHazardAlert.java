package app.organicmaps.car.screens;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import app.scarpirates.hazards.HazardAlert;

/**
 * Tiny holder for the alert currently shown on the car screen. The listener
 * writes it before invalidating, and onGetTemplateImpl reads it — the car
 * template lifecycle is single-threaded (main thread), so no lock is needed.
 */
public final class CurrentHazardAlert
{
  @Nullable
  private static volatile HazardAlert sAlert;

  private CurrentHazardAlert() {}

  public static void set(@Nullable HazardAlert alert)
  {
    sAlert = alert;
  }

  @Nullable
  public static HazardAlert get()
  {
    return sAlert;
  }
}
