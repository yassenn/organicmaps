package app.organicmaps.sdk.search;

import androidx.annotation.Keep;
import androidx.annotation.NonNull;

/**
 * Both ends of the route named in a search query like "Terrassa to Algeciras".
 * Instances are created from native code.
 */
// Used by JNI.
@Keep
public class PhraseRoute
{
  public static class Place
  {
    @NonNull
    public final String name;
    public final double lat;
    public final double lon;
    /** Map with this place. It may be not downloaded. */
    @NonNull
    public final String countryId;

    public Place(@NonNull String name, double lat, double lon, @NonNull String countryId)
    {
      this.name = name;
      this.lat = lat;
      this.lon = lon;
      this.countryId = countryId;
    }
  }

  @NonNull
  public final Place from;
  @NonNull
  public final Place to;

  @SuppressWarnings("unused")
  public PhraseRoute(@NonNull String fromName, double fromLat, double fromLon, @NonNull String fromCountryId,
                     @NonNull String toName, double toLat, double toLon, @NonNull String toCountryId)
  {
    from = new Place(fromName, fromLat, fromLon, fromCountryId);
    to = new Place(toName, toLat, toLon, toCountryId);
  }
}
