#pragma once

#include <jni.h>

// JNI entry points for the parking map layer (Scar Hazard Maps). Implemented in
// ParkingMarksJni.cpp; declared on the Java side in Framework.java.
namespace parking_marks_jni
{
/// Replaces the whole PARKING mark layer with at most one mark at `latlon`
/// (a lat, lon pair). `hasSpot == false` clears the layer (nothing remembered).
void SetParkingMark(JNIEnv * env, jdoubleArray latlon, jboolean hasSpot);
}  // namespace parking_marks_jni
