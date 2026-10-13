// Clean-room automation surface owned by Scar Pirates. This is OUR interface, not Waze's.
// Declaring components or interfaces under com.waze.* would be SDK-squatting; see
// android/libs/interop/INTEROP-SDK.md for the Waze -> ours mapping and the trust model.
package app.scarpirates.interop;

/**
 * Bound-service contract for third-party automation of the map app (SCA-149 wave 2).
 *
 * The client binds to {@code app.scarpirates.interop.SdkService} with action
 * {@code app.scarpirates.interop.action.BIND_SDK} and must hold
 * {@code app.scarpirates.interop.permission.BIND_SDK_SERVICE}. Every method returns one of the
 * {@code SdkContract.STATUS_*} codes; a call never throws across the Binder boundary for bad input.
 */
interface ISdkService {
    /** Contract version for client-side capability negotiation. See {@code SdkContract.API_VERSION}. */
    int getApiVersion();

    /**
     * Opens a route from an explicit origin to a destination.
     *
     * @return {@code STATUS_OK} when the request was accepted, {@code STATUS_INVALID_ARGUMENTS}
     *         when a coordinate is out of range.
     */
    int openRoute(double originLat, double originLon, double destLat, double destLon, String destinationName);

    /**
     * Opens a route from the device's current location to a destination.
     *
     * @return {@code STATUS_OK} when the request was accepted, {@code STATUS_INVALID_ARGUMENTS}
     *         when the destination coordinate is out of range.
     */
    int openRouteFromCurrentLocation(double destLat, double destLon, String destinationName);

    /**
     * Runs a search for a free-text query.
     *
     * @return {@code STATUS_OK} when the request was accepted, {@code STATUS_INVALID_ARGUMENTS}
     *         when the query is blank.
     */
    int search(String query);

    /**
     * Shows a point on the map.
     *
     * @return {@code STATUS_OK} when the request was accepted, {@code STATUS_INVALID_ARGUMENTS}
     *         when the coordinate is out of range.
     */
    int showPoint(double lat, double lon, String name);
}