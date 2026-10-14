package app.organicmaps.sdk.routing;

import androidx.annotation.Keep;
import androidx.annotation.NonNull;

/**
 * One route variant offered while planning, as reported by the native engine.
 *
 * <p>The native {@code RoutingManager} computes (at most) one alternative per full build and draws it
 * alongside the active route. This is a read-only snapshot of {@code RoutesResult.m_routes}; the list is
 * re-read after every build, including after {@link RoutingController#swapActiveAlternative(int)} re-fires
 * the built-route callback.
 *
 * <p>Alternatives exist only while planning (never while navigating): in follow mode the engine returns a
 * single route by design, so {@link RoutingController#getCachedRouteAlternatives()} is null then.
 */
@Keep
@SuppressWarnings("unused")
public final class RouteAlt
{
  /** Index of this route inside the native result; the value to pass to swapActiveAlternative(). */
  private final int mIdx;
  /** Estimated travel time for this route, in seconds. */
  private final int mEtaSec;
  /** Total route length, in meters. */
  private final double mDistM;
  /** True when this is the route currently being followed/drawn as the primary variant. */
  private final boolean mIsActive;
  /** Latitude of the route's divergence midpoint (fallback: geometric midpoint) — used to place the entry. */
  private final double mDiffMidLat;
  /** Longitude of the route's divergence midpoint (fallback: geometric midpoint). */
  private final double mDiffMidLon;

  // Called from JNI.
  @Keep
  public RouteAlt(int idx, int etaSec, double distM, boolean isActive, double diffMidLat, double diffMidLon)
  {
    mIdx = idx;
    mEtaSec = etaSec;
    mDistM = distM;
    mIsActive = isActive;
    mDiffMidLat = diffMidLat;
    mDiffMidLon = diffMidLon;
  }

  public int getIdx()
  {
    return mIdx;
  }

  public int getEtaSec()
  {
    return mEtaSec;
  }

  public double getDistM()
  {
    return mDistM;
  }

  public boolean isActive()
  {
    return mIsActive;
  }

  public double getDiffMidLat()
  {
    return mDiffMidLat;
  }

  public double getDiffMidLon()
  {
    return mDiffMidLon;
  }

  @NonNull
  @Override
  public String toString()
  {
    return "RouteAlt{idx=" + mIdx + ", etaSec=" + mEtaSec + ", distM=" + mDistM + ", active=" + mIsActive + '}';
  }
}
