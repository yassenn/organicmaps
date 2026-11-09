#include "app/organicmaps/sdk/hazards/HazardMarksJni.hpp"

#include "app/organicmaps/sdk/Framework.hpp"
#include "app/organicmaps/sdk/core/jni_helper.hpp"

#include "map/bookmark_manager.hpp"
#include "map/user_mark.hpp"

#include "drape/color.hpp"

#include "kml/types.hpp"

#include "geometry/mercator.hpp"

#include <algorithm>
#include <string>

namespace
{
HazardMark::Type HazardTypeFromOrdinal(jint ordinal)
{
  if (ordinal < 0 || ordinal >= static_cast<jint>(HazardMark::Type::Count))
    return HazardMark::Type::Hazard;
  return static_cast<HazardMark::Type>(ordinal);
}

jint HazardTypeToOrdinal(HazardMark::Type type)
{
  return static_cast<jint>(type);
}

// Enforced-segment red, packed RGBA (dp::Color layout: r<<24 | g<<16 | b<<8 | a).
uint32_t constexpr kEnforcedSegmentRGBA = 0xE53935FF;
// Drawn at UserLineLayer, above the route line (GeometryLayer): a solid red band on the road.
double constexpr kEnforcedSegmentWidthPx = 14.0;
}  // namespace

namespace hazard_marks_jni
{
jint GetHazardTypeOrdinal(JNIEnv * env, jstring typeName)
{
  std::string const type = jni::ToNativeString(env, typeName);
  // Order must match the wire values in hazard-service/API.md and
  // app.scarpirates.hazards.HazardType on the Kotlin side.
  if (type == "fixed_camera") return HazardTypeToOrdinal(HazardMark::Type::FixedCamera);
  if (type == "mobile_camera") return HazardTypeToOrdinal(HazardMark::Type::MobileCamera);
  if (type == "police") return HazardTypeToOrdinal(HazardMark::Type::Police);
  if (type == "accident") return HazardTypeToOrdinal(HazardMark::Type::Accident);
  if (type == "hazard") return HazardTypeToOrdinal(HazardMark::Type::Hazard);
  if (type == "traffic_jam") return HazardTypeToOrdinal(HazardMark::Type::TrafficJam);
  if (type == "red_light_camera") return HazardTypeToOrdinal(HazardMark::Type::RedLightCamera);
  return HazardTypeToOrdinal(HazardMark::Type::Hazard);
}

void SetHazardMarks(JNIEnv * env, jobjectArray hazardIds, jdoubleArray latlons, jintArray typeOrdinals,
                    jintArray headings)
{
  auto * fm = frm();
  auto editSession = fm->GetBookmarkManager().GetEditSession();
  editSession.ClearGroup(UserMark::Type::HAZARD);
  editSession.SetIsVisible(UserMark::Type::HAZARD, true);

  jint const count = env->GetArrayLength(hazardIds);
  jint const latlonCount = env->GetArrayLength(latlons);
  jint const typeCount = env->GetArrayLength(typeOrdinals);
  if (count != latlonCount / 2 || count != typeCount)
    return;

  std::vector<jdouble> coords(static_cast<size_t>(latlonCount));
  env->GetDoubleArrayRegion(latlons, 0, latlonCount, coords.data());
  std::vector<jint> ordinals(static_cast<size_t>(typeCount));
  env->GetIntArrayRegion(typeOrdinals, 0, typeCount, ordinals.data());

  // Optional compass heading per mark (0..359), -1 when the row carries no direction.
  std::vector<jint> headingVals;
  bool const hasHeadings = headings != nullptr && env->GetArrayLength(headings) == count;
  if (hasHeadings)
  {
    headingVals.resize(static_cast<size_t>(count));
    env->GetIntArrayRegion(headings, 0, count, headingVals.data());
  }

  for (jint i = 0; i < count; ++i)
  {
    jni::TScopedLocalRef idRef(env, env->GetObjectArrayElement(hazardIds, i));
    std::string const hazardId = jni::ToNativeString(env, static_cast<jstring>(idRef.get()));

    m2::PointD const glPoint(mercator::FromLatLon(coords[2 * i], coords[2 * i + 1]));
    auto * mark = editSession.CreateUserMark<HazardMark>(glPoint);
    mark->SetHazardId(hazardId);
    mark->SetHazardType(HazardTypeFromOrdinal(ordinals[i]));
    mark->SetHeading(hasHeadings ? headingVals[i] : -1);
  }
}

void SetHazardSegments(JNIEnv * env, jdoubleArray latlons, jintArray linePointCounts)
{
  auto & bm = frm()->GetBookmarkManager();

  jint const coordCount = latlons != nullptr ? env->GetArrayLength(latlons) : 0;
  jint const lineCount = linePointCounts != nullptr ? env->GetArrayLength(linePointCounts) : 0;
  if (coordCount < 4 || lineCount <= 0)
  {
    bm.ClearTempRelationTrack();
    return;
  }

  std::vector<jdouble> coords(static_cast<size_t>(coordCount));
  env->GetDoubleArrayRegion(latlons, 0, coordCount, coords.data());
  std::vector<jint> counts(static_cast<size_t>(lineCount));
  env->GetIntArrayRegion(linePointCounts, 0, lineCount, counts.data());

  // All red bands ride one temporary (non-persisted) track: a TrackData holds many lines,
  // each line being one camera's enforced stretch. This reuses the map's temp-track slot.
  size_t const totalPoints = static_cast<size_t>(coordCount) / 2;
  kml::TrackData data;
  size_t pointIndex = 0;
  for (jint l = 0; l < lineCount; ++l)
  {
    jint const n = counts[static_cast<size_t>(l)];
    if (n < 2)
    {
      pointIndex += static_cast<size_t>(std::max(0, n));
      continue;
    }
    kml::TrackGeometry line;
    line.reserve(static_cast<size_t>(n));
    for (jint i = 0; i < n && pointIndex < totalPoints; ++i, ++pointIndex)
      line.emplace_back(mercator::FromLatLon(coords[2 * pointIndex], coords[2 * pointIndex + 1]));
    if (line.size() >= 2)
      data.m_geometry.m_lines.push_back(std::move(line));
  }

  if (data.m_geometry.m_lines.empty())
  {
    bm.ClearTempRelationTrack();
    return;
  }

  data.m_geometry.m_timestamps.resize(data.m_geometry.m_lines.size());
  data.m_visible = true;

  kml::TrackLayer layer;
  layer.m_lineWidth = kEnforcedSegmentWidthPx;
  layer.m_color.m_rgba = kEnforcedSegmentRGBA;
  data.m_layers.emplace_back(layer);

  bm.SetHazardSegmentsTrack(std::move(data));
}
}  // namespace hazard_marks_jni