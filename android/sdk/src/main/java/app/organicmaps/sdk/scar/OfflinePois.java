package app.organicmaps.sdk.scar;

import androidx.annotation.Keep;
import androidx.annotation.NonNull;

/// Places read from the downloaded maps: fuel stations and emergency services.
/// Works offline. Call off the main thread: a large box reads many map cells.
@Keep
public final class OfflinePois
{
  public static final int KIND_FUEL = 1;
  public static final int KIND_HOSPITAL = 1 << 1;
  public static final int KIND_CLINIC = 1 << 2;
  public static final int KIND_PHARMACY = 1 << 3;
  public static final int KIND_POLICE = 1 << 4;

  /// Strings per place in the result of [#nativeFind]:
  /// kind, lat, lon, name, phone, opening hours, brand, open state (open, closed, unknown).
  public static final int FIELDS = 8;

  private OfflinePois() {}

  @NonNull
  public static native String[] nativeFind(double minLat, double minLon, double maxLat, double maxLon, int kindsMask,
                                           int limit);
}
