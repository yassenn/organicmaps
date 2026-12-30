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
  auto const before = position_marker::GetDecl();
  change();
  auto const now = position_marker::GetDecl();
  if (now.m_arrowMeshPath != before.m_arrowMeshPath || now.m_haloColor != before.m_haloColor ||
      now.m_scale != before.m_scale || now.m_view != before.m_view)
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

JNIEXPORT jboolean Java_app_organicmaps_sdk_PositionMarker_nativeIsHaloEnabled(JNIEnv *, jclass)
{
  return position_marker::IsHaloEnabled();
}

JNIEXPORT void Java_app_organicmaps_sdk_PositionMarker_nativeEnableHalo(JNIEnv *, jclass, jboolean enable)
{
  Change([enable] { position_marker::EnableHalo(enable); });
}

JNIEXPORT jint Java_app_organicmaps_sdk_PositionMarker_nativeGetHaloColor(JNIEnv *, jclass)
{
  auto const color = position_marker::GetHaloColor();
  return (color.GetRed() << 16) | (color.GetGreen() << 8) | color.GetBlue();
}

JNIEXPORT void Java_app_organicmaps_sdk_PositionMarker_nativeSetHaloColor(JNIEnv *, jclass, jint rgb)
{
  Change([rgb] { position_marker::SetHaloColor(static_cast<uint32_t>(rgb)); });
}

JNIEXPORT jint Java_app_organicmaps_sdk_PositionMarker_nativeGetCarSize(JNIEnv *, jclass)
{
  return position_marker::GetCarSize();
}

JNIEXPORT void Java_app_organicmaps_sdk_PositionMarker_nativeSetCarSize(JNIEnv *, jclass, jint percent)
{
  Change([percent] { position_marker::SetCarSize(percent); });
}

JNIEXPORT jboolean Java_app_organicmaps_sdk_PositionMarker_nativeIsTiltFollowed(JNIEnv *, jclass)
{
  return position_marker::IsTiltFollowed();
}

JNIEXPORT void Java_app_organicmaps_sdk_PositionMarker_nativeFollowTilt(JNIEnv *, jclass, jboolean follow)
{
  Change([follow] { position_marker::FollowTilt(follow); });
}

JNIEXPORT jboolean Java_app_organicmaps_sdk_PositionMarker_nativeIsLowViewEnabled(JNIEnv *, jclass)
{
  return position_marker::IsLowViewEnabled();
}

JNIEXPORT void Java_app_organicmaps_sdk_PositionMarker_nativeEnableLowView(JNIEnv *, jclass, jboolean enable)
{
  Change([enable] { position_marker::EnableLowView(enable); });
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
