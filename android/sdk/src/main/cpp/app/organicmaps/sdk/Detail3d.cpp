#include "app/organicmaps/sdk/core/jni_helper.hpp"

#include "app/organicmaps/sdk/Framework.hpp"

#include "base/math.hpp"

extern "C"
{
JNIEXPORT jint Java_app_organicmaps_sdk_Detail3d_nativeGetChoice(JNIEnv *, jclass)
{
  auto const detail = ::Framework::Load3dDetail();
  return detail ? static_cast<jint>(*detail) : -1;
}

JNIEXPORT void Java_app_organicmaps_sdk_Detail3d_nativeSetChoice(JNIEnv *, jclass, jint choice)
{
  ::Framework::Detail3d detail;
  if (choice >= 0)
    detail = static_cast<df::DetailLevel>(math::Clamp(static_cast<int>(choice), static_cast<int>(df::DetailLevel::Off),
                                                      static_cast<int>(df::DetailLevel::High)));
  ::Framework::Save3dDetail(detail);
  frm()->Set3dDetail(detail);
}

JNIEXPORT jint Java_app_organicmaps_sdk_Detail3d_nativeGetLevel(JNIEnv *, jclass)
{
  return static_cast<jint>(frm()->Get3dDetailLevel());
}

JNIEXPORT void Java_app_organicmaps_sdk_Detail3d_nativeSetHeat(JNIEnv *, jclass, jint heat)
{
  frm()->SetHeat(static_cast<df::Heat>(
      math::Clamp(static_cast<int>(heat), static_cast<int>(df::Heat::Normal), static_cast<int>(df::Heat::Critical))));
}

JNIEXPORT void Java_app_organicmaps_sdk_Detail3d_nativeOnMemoryCritical(JNIEnv *, jclass)
{
  frm()->OnMemoryCritical();
}
}
