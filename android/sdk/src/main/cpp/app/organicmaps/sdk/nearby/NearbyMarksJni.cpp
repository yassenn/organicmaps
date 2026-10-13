#include "app/organicmaps/sdk/nearby/NearbyMarksJni.hpp"

#include "app/organicmaps/sdk/Framework.hpp"
#include "app/organicmaps/sdk/core/jni_helper.hpp"

#include "map/bookmark_manager.hpp"
#include "map/nearby_mark.hpp"
#include "map/user_mark.hpp"

#include "geometry/mercator.hpp"

#include <string>
#include <vector>

namespace
{
NearbyMark::Kind KindFromOrdinal(jint ordinal)
{
  if (ordinal < 0 || ordinal >= static_cast<jint>(NearbyMark::Kind::Count))
    return NearbyMark::Kind::SosOther;
  return static_cast<NearbyMark::Kind>(ordinal);
}

/// Creates one mark per row of the given parallel arrays.
/// `ids[n]`, `latlons[2n]` (lat, lon pairs) and, when `kinds` is not null,
/// `kinds[n]` for the mark kind (SOS rows); fuel rows always get Kind::Fuel.
void CreateMarks(JNIEnv * env, BookmarkManager::EditSession & editSession, jobjectArray ids,
                 jdoubleArray latlons, jintArray kinds)
{
  jint const count = env->GetArrayLength(ids);
  jint const latlonCount = env->GetArrayLength(latlons);
  if (latlonCount != count * 2)
    return;

  std::vector<jdouble> coords(static_cast<size_t>(latlonCount));
  env->GetDoubleArrayRegion(latlons, 0, latlonCount, coords.data());

  std::vector<jint> ordinals;
  if (kinds != nullptr)
  {
    jint const kindCount = env->GetArrayLength(kinds);
    if (kindCount != count)
      return;
    ordinals.resize(static_cast<size_t>(kindCount));
    env->GetIntArrayRegion(kinds, 0, kindCount, ordinals.data());
  }

  for (jint i = 0; i < count; ++i)
  {
    jni::TScopedLocalRef idRef(env, env->GetObjectArrayElement(ids, i));
    std::string const placeId = jni::ToNativeString(env, static_cast<jstring>(idRef.get()));

    m2::PointD const glPoint(mercator::FromLatLon(coords[2 * i], coords[2 * i + 1]));
    auto * mark = editSession.CreateUserMark<NearbyMark>(glPoint);
    mark->SetPlaceId(placeId);
    mark->SetKind(kinds != nullptr ? KindFromOrdinal(ordinals[static_cast<size_t>(i)]) : NearbyMark::Kind::Fuel);
  }
}
}  // namespace

namespace nearby_marks_jni
{
void SetNearbyMarks(JNIEnv * env, jobjectArray fuelIds, jdoubleArray fuelLatlons, jobjectArray sosIds,
                    jdoubleArray sosLatlons, jintArray sosKinds)
{
  auto * fm = frm();
  auto editSession = fm->GetBookmarkManager().GetEditSession();
  editSession.ClearGroup(UserMark::Type::NEARBY);
  editSession.SetIsVisible(UserMark::Type::NEARBY, true);

  CreateMarks(env, editSession, fuelIds, fuelLatlons, nullptr);
  CreateMarks(env, editSession, sosIds, sosLatlons, sosKinds);
}
}  // namespace nearby_marks_jni