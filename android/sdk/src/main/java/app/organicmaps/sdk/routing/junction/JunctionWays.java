package app.organicmaps.sdk.routing.junction;

import androidx.annotation.Keep;
import androidx.annotation.NonNull;

/** The roads at the junction ahead, without the one the car comes from. */
public final class JunctionWays
{
  /** From left to right, exactly one of them taken. */
  @NonNull
  public final JunctionWay[] ways;
  /** The road to the junction. */
  @JunctionWay.Kind
  public final int from;
  /** The name of the map, like "Spain_Catalonia_Provincia de Barcelona". */
  @NonNull
  public final String region;

  // Used by JNI.
  @Keep
  public JunctionWays(@NonNull JunctionWay[] ways, @JunctionWay.Kind int from, @NonNull String region)
  {
    this.ways = ways;
    this.from = from;
    this.region = region;
  }
}
