#include "app/organicmaps/sdk/core/jni_helper.hpp"

#include "app/organicmaps/sdk/Framework.hpp"

#include "map/night3d_look.hpp"

extern "C"
{
JNIEXPORT jboolean Java_app_organicmaps_sdk_Night3dLook_nativeIsEnabled(JNIEnv *, jclass)
{
  return night3d_look::IsEnabled();
}

JNIEXPORT void Java_app_organicmaps_sdk_Night3dLook_nativeSetEnabled(JNIEnv *, jclass, jboolean enabled)
{
  frm()->SetNight3dLook(enabled);
}

JNIEXPORT jboolean Java_app_organicmaps_sdk_Night3dLook_nativeIsNightShowing(JNIEnv *, jclass)
{
  return night3d_look::IsNightShowing();
}
}
