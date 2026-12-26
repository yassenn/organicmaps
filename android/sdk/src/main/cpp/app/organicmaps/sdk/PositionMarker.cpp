#include "app/organicmaps/sdk/core/jni_helper.hpp"

#include "app/organicmaps/sdk/Framework.hpp"

#include "map/position_marker.hpp"

#include "base/logging.hpp"

namespace
{
// Runs |change| and draws the marker anew, only if it became another one.
template <class Fn>
void Change(Fn && change)
{
  auto const before = position_marker::GetDecl().m_arrowMeshPath;
  change();
  if (position_marker::GetDecl().m_arrowMeshPath != before)
    frm()->UpdatePositionMarker();
}
}  // namespace

extern "C"
{
JNIEXPORT jboolean Java_app_organicmaps_sdk_PositionMarker_nativeIsCar(JNIEnv *, jclass)
{
  return position_marker::GetKind() == position_marker::Kind::Car;
}

JNIEXPORT void Java_app_organicmaps_sdk_PositionMarker_nativeSetCar(JNIEnv *, jclass, jboolean isCar)
{
  Change([isCar] { position_marker::SetKind(isCar ? position_marker::Kind::Car : position_marker::Kind::Arrow); });
}

JNIEXPORT jstring Java_app_organicmaps_sdk_PositionMarker_nativeGetCarId(JNIEnv * env, jclass)
{
  return jni::ToJavaString(env, std::string(position_marker::GetCar().m_id));
}

JNIEXPORT jboolean Java_app_organicmaps_sdk_PositionMarker_nativeIsConnectedCarUsed(JNIEnv *, jclass)
{
  return position_marker::IsConnectedCarUsed();
}

JNIEXPORT void Java_app_organicmaps_sdk_PositionMarker_nativeUseConnectedCar(JNIEnv *, jclass, jboolean use)
{
  Change([use] { position_marker::UseConnectedCar(use); });
}

JNIEXPORT void Java_app_organicmaps_sdk_PositionMarker_nativePickCar(JNIEnv * env, jclass, jstring id)
{
  Change([carId = jni::ToNativeString(env, id)]
  {
    if (!position_marker::SetPickedCarId(carId))
      LOG(LERROR, ("No such marker car:", carId));
  });
}

JNIEXPORT void Java_app_organicmaps_sdk_PositionMarker_nativeSetConnectedCar(JNIEnv * env, jclass, jstring id)
{
  Change([carId = jni::ToNativeString(env, id)]
  {
    if (!position_marker::SetConnectedCarId(carId))
      LOG(LERROR, ("No such marker car:", carId));
  });
}
}
