package app.scarpirates.parking

import app.organicmaps.sdk.Framework

/**
 * Pushes the remembered parking spot onto the map's PARKING user-mark layer.
 *
 * Thin JNI glue over [Framework.nativeSetParkingMark]. The mark is session-scoped — it is re-rendered
 * from the on-device [SharedPrefsParkingSpotStore] on every app start — so nothing is written into
 * the user's bookmarks. Main-thread only: native mark edits are UI-thread-only upstream.
 */
object ParkingMapLayer {
    /** Shows the parking marker at [latitude],[longitude]. */
    @JvmStatic
    fun show(latitude: Double, longitude: Double) {
        Framework.nativeSetParkingMark(doubleArrayOf(latitude, longitude), true)
    }

    /** Removes the parking marker. */
    @JvmStatic
    fun hide() {
        Framework.nativeSetParkingMark(doubleArrayOf(0.0, 0.0), false)
    }
}
