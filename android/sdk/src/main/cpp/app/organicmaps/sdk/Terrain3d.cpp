#include "app/organicmaps/sdk/core/jni_helper.hpp"

#include "app/organicmaps/sdk/Framework.hpp"

extern "C"
{
JNIEXPORT jboolean Java_app_organicmaps_sdk_Terrain3d_nativeIsEnabled(JNIEnv *, jclass)
{
  bool enabled;
  double exaggeration;
  Framework::Load3dTerrain(enabled, exaggeration);
  return enabled;
}

JNIEXPORT jdouble Java_app_organicmaps_sdk_Terrain3d_nativeGetExaggeration(JNIEnv *, jclass)
{
  bool enabled;
  double exaggeration;
  Framework::Load3dTerrain(enabled, exaggeration);
  return exaggeration;
}

JNIEXPORT void Java_app_organicmaps_sdk_Terrain3d_nativeSet(JNIEnv *, jclass, jboolean enabled, jdouble exaggeration)
{
  Framework::Save3dTerrain(enabled, exaggeration);
  frm()->Set3dTerrain(enabled, exaggeration);
}

JNIEXPORT jboolean Java_app_organicmaps_sdk_Terrain3d_nativeIsThirdPersonView(JNIEnv *, jclass)
{
  return Framework::LoadThirdPersonView();
}

JNIEXPORT void Java_app_organicmaps_sdk_Terrain3d_nativeSetThirdPersonView(JNIEnv *, jclass, jboolean enabled)
{
  Framework::SaveThirdPersonView(enabled);
  frm()->SetThirdPersonView(enabled);
}
}
