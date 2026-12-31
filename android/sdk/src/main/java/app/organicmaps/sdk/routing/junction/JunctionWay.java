package app.organicmaps.sdk.routing.junction;

import androidx.annotation.IntDef;
import androidx.annotation.Keep;
import androidx.annotation.NonNull;
import app.organicmaps.sdk.routing.roadshield.RoadShield;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;

/** A road that leaves the junction ahead, with what its road signs say. */
public final class JunctionWay
{
  /** Same order as junction_ways::RoadKind in C++. */
  public static final int MOTORWAY = 0;
  public static final int TRUNK = 1;
  public static final int PRIMARY = 2;
  public static final int SECONDARY = 3;
  public static final int TERTIARY = 4;
  public static final int MINOR = 5;

  @IntDef({MOTORWAY, TRUNK, PRIMARY, SECONDARY, TERTIARY, MINOR})
  @Retention(RetentionPolicy.SOURCE)
  public @interface Kind
  {}

  @NonNull
  public final RoadShield[] shields;
  @NonNull
  public final String name;
  /** Places divided by ';'. */
  @NonNull
  public final String destination;
  @NonNull
  public final String exitNumber;
  @Kind
  public final int kind;
  /** A slip road. */
  public final boolean isLink;
  /** The route goes there. */
  public final boolean isTaken;
  /** Degrees to the right of the way ahead. */
  public final float angle;

  // Used by JNI.
  @Keep
  public JunctionWay(@NonNull RoadShield[] shields, @NonNull String name, @NonNull String destination,
                     @NonNull String exitNumber, @Kind int kind, boolean isLink, boolean isTaken, float angle)
  {
    this.shields = shields;
    this.name = name;
    this.destination = destination;
    this.exitNumber = exitNumber;
    this.kind = kind;
    this.isLink = isLink;
    this.isTaken = isTaken;
    this.angle = angle;
  }
}
