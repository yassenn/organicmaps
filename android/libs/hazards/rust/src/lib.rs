//! Native hazard geometry for Scar Hazard Maps.
//!
//! The hot loop of `HazardRouteFilter.nearestSegment` (every hazard against every segment of
//! the route polyline) runs here, for all hazards in one JNI call. The math mirrors the Kotlin
//! code step by step (same local equirectangular projection, same clamped projection onto each
//! segment, same "first strictly smaller distance wins" rule), so the results match it.
//!
//! On top of that the route is cut into chunks of [CHUNK] segments with a bounding box each.
//! A chunk whose box is farther from the hazard than the best distance found so far cannot hold
//! the nearest segment and is skipped. The answer does not change, only the work.

pub mod geo;

use jni_sys::{jboolean, jclass, jdoubleArray, jsize, JNIEnv, JNI_FALSE, JNI_TRUE};

/// Copies a Java double[] into a Vec (None if the JNI call threw).
unsafe fn read_doubles(env: *mut JNIEnv, arr: jdoubleArray, len: usize) -> Option<Vec<f64>> {
    let mut v = vec![0.0f64; len];
    ((**env).GetDoubleArrayRegion.unwrap())(env, arr, 0, len as jsize, v.as_mut_ptr());
    if ((**env).ExceptionCheck.unwrap())(env) != JNI_FALSE {
        return None;
    }
    Some(v)
}

/// `HazardRouteNative.nativeNearestSegments(hazLatLon, route, out)`.
///
/// `hazLatLon` is `[lat0, lon0, lat1, lon1, ...]`, `route` the flat route polyline and `out`
/// gets three values per hazard: distance (m), bearing (deg) and lateral offset (m, + = left).
/// The distance is NaN for a hazard no segment could be measured against.
/// Returns false (and leaves `out` alone) when the arrays do not fit or the route is unusable.
///
/// # Safety
/// Called by the JVM with a valid `env` and non-null arrays (Kotlin non-null types).
#[no_mangle]
pub unsafe extern "system" fn Java_app_scarpirates_hazards_HazardRouteNative_nativeNearestSegments(
    env: *mut JNIEnv,
    _class: jclass,
    haz_lat_lon: jdoubleArray,
    route: jdoubleArray,
    out: jdoubleArray,
) -> jboolean {
    let len = |a| ((**env).GetArrayLength.unwrap())(env, a) as usize;
    let (n_haz, n_route, n_out) = (len(haz_lat_lon), len(route), len(out));
    if n_haz % 2 != 0 || n_out < n_haz / 2 * 3 || n_route < 4 {
        return JNI_FALSE;
    }
    let (Some(haz), Some(pts)) = (read_doubles(env, haz_lat_lon, n_haz), read_doubles(env, route, n_route)) else {
        return JNI_FALSE;
    };
    let mut res = vec![0.0f64; n_haz / 2 * 3];
    geo::nearest_segments_pruned(&haz, &pts, &mut res);
    ((**env).SetDoubleArrayRegion.unwrap())(env, out, 0, res.len() as jsize, res.as_ptr());
    if ((**env).ExceptionCheck.unwrap())(env) != JNI_FALSE {
        return JNI_FALSE;
    }
    JNI_TRUE
}
