#pragma once

#include <jni.h>

// JNI entry point for the "Random Drive" round-trip planner (SCA-306 / SCA-309).
// Implemented in DriveStyleJni.cpp; declared on the Java side in Framework.java.
namespace drivestyle_jni
{
/// Builds the via-points of a loop that starts and finishes at `start` and is roughly
/// `targetDistanceM` long, using the routing engine's drive-style round-trip planner.
///
/// The result is a flattened double[] laid out as
///   [ approxLoopLengthM, lat0, lon0, lat1, lon1, ... ]
/// i.e. the estimated loop length followed by the ordered via-points as lat/lon pairs. An invalid
/// request (non-positive distance or zero viaCount) yields a single-element [0.0] array.
///
/// @param style 0 = Normal, 1 = Fun, 2 = Relaxing (mirrors routing::drivestyle::DriveStyle).
jdoubleArray BuildRoundTrip(JNIEnv * env, jdouble startLat, jdouble startLon, jint style,
                            jdouble targetDistanceM, jint viaCount, jlong seed);
}  // namespace drivestyle_jni
