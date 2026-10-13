#include "app/organicmaps/sdk/parking/ParkingMarksJni.hpp"

#include "app/organicmaps/sdk/Framework.hpp"
#include "app/organicmaps/sdk/core/jni_helper.hpp"

#include "map/bookmark_manager.hpp"
#include "map/parking_mark.hpp"
#include "map/user_mark.hpp"

#include "geometry/mercator.hpp"

namespace parking_marks_jni
{
void SetParkingMark(JNIEnv * env, jdoubleArray latlon, jboolean hasSpot)
{
  auto * fm = frm();
  auto editSession = fm->GetBookmarkManager().GetEditSession();
  editSession.ClearGroup(UserMark::Type::PARKING);
  editSession.SetIsVisible(UserMark::Type::PARKING, true);

  if (hasSpot == JNI_FALSE)
    return;

  if (env->GetArrayLength(latlon) < 2)
    return;

  jdouble coords[2] = {0.0, 0.0};
  env->GetDoubleArrayRegion(latlon, 0, 2, coords);

  m2::PointD const glPoint(mercator::FromLatLon(coords[0], coords[1]));
  editSession.CreateUserMark<ParkingMark>(glPoint);
}
}  // namespace parking_marks_jni
