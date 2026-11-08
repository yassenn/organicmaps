#include "app/organicmaps/sdk/hazards/HazardMarksJni.hpp"

#include "app/organicmaps/sdk/Framework.hpp"
#include "app/organicmaps/sdk/core/jni_helper.hpp"

#include "map/bookmark_manager.hpp"
#include "map/user_mark.hpp"

#include "geometry/mercator.hpp"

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
}  // namespace hazard_marks_jni
