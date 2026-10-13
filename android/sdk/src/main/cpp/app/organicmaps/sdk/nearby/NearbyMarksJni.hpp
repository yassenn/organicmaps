#pragma once

#include <jni.h>

// JNI entry points for the nearby fuel/SOS map layer (Scar Hazard Maps).
// Implemented in NearbyMarksJni.cpp; declared on the Java side in Framework.java.
namespace nearby_marks_jni
{
/// Replaces the whole NEARBY mark layer with the given fuel stations and SOS
/// providers. All arrays are parallel: `fuelIds`/`fuelLatlons` (lat, lon pairs),
/// and `sosIds`/`sosLatlons`/`sosKinds`, where `sosKinds` carries the
/// `NearbyMark::Kind` ordinal per SOS row (the Android side filters what it
/// wants shown before crossing JNI).
void SetNearbyMarks(JNIEnv * env, jobjectArray fuelIds, jdoubleArray fuelLatlons, jobjectArray sosIds,
                    jdoubleArray sosLatlons, jintArray sosKinds);
}  // namespace nearby_marks_jni