package app.scarpirates.hazards

import app.scarpirates.voice.CustomPromptKey
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

/** Which of the driver's own recordings announces each hazard kind. */
class HazardPromptsTest {
  @Test
  fun redLightCameraNeverPlaysTheSpeedCameraRecording() {
    assertNotEquals(CustomPromptKey.FIXED_CAMERA, HazardPrompts.promptKey(HazardType.RED_LIGHT_CAMERA))
    assertNotEquals(CustomPromptKey.MOBILE_CAMERA, HazardPrompts.promptKey(HazardType.RED_LIGHT_CAMERA))
  }

  @Test
  fun onlySpeedCamerasUseTheSpeedCameraRecordings() {
    assertEquals(listOf(HazardType.FIXED_CAMERA),
      HazardType.entries.filter { HazardPrompts.promptKey(it) == CustomPromptKey.FIXED_CAMERA })
    assertEquals(listOf(HazardType.MOBILE_CAMERA),
      HazardType.entries.filter { HazardPrompts.promptKey(it) == CustomPromptKey.MOBILE_CAMERA })
  }
}
