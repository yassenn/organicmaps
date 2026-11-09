#pragma once

#include "map/hazard_mark.hpp"

#include <jni.h>
#include <vector>

// JNI entry points for the hazard map layer (Scar Hazard Maps). Implemented in
// hazard_marks_jni.cpp; declared on the Java side in Framework.java.
namespace hazard_marks_jni
{
/// Returns the ordinal of `HazardMark.Type` matching a wire type name.
jint GetHazardTypeOrdinal(JNIEnv * env, jstring typeName);

/// Replaces the whole HAZARD mark layer with the given hazards.
/// `hazardIds`/`latlons`/`typeOrdinals`/`headings` are parallel arrays of equal
/// length (`headings` may be null or shorter when no mark has a direction).
void SetHazardMarks(JNIEnv * env, jobjectArray hazardIds, jdoubleArray latlons,
                    jintArray typeOrdinals, jintArray headings);

/// Replaces the red enforced-segment overlay on the active route. `latlons` is the flat
/// (lat, lon) coordinates of every polyline point concatenated; `linePointCounts[m]` is the
/// number of points in polyline m. Empty arrays clear the overlay.
void SetHazardSegments(JNIEnv * env, jdoubleArray latlons, jintArray linePointCounts);
}  // namespace hazard_marks_jni