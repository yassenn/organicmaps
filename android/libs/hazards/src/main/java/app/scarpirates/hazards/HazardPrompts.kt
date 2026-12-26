package app.scarpirates.hazards

import app.scarpirates.voice.CustomPromptKey

/**
 * Which of the driver's own recorded prompts announces each hazard kind; null = never a recording,
 * always the spoken phrase.
 */
internal object HazardPrompts {
  fun promptKey(hazard: Hazard): CustomPromptKey? = promptKey(WatchedZone.shownType(hazard))

  fun promptKey(type: HazardType): CustomPromptKey? = when (type) {
    HazardType.FIXED_CAMERA -> CustomPromptKey.FIXED_CAMERA
    HazardType.MOBILE_CAMERA -> CustomPromptKey.MOBILE_CAMERA
    HazardType.POLICE -> CustomPromptKey.POLICE
    HazardType.ACCIDENT -> CustomPromptKey.ACCIDENT
    HazardType.HAZARD -> CustomPromptKey.HAZARD
    HazardType.TRAFFIC_JAM -> CustomPromptKey.TRAFFIC_JAM
    // A red-light camera does not check speed: announcing it with the driver's "speed camera"
    // recording would be wrong. The generic slot (or "Red-light camera" by TTS) is used instead.
    HazardType.RED_LIGHT_CAMERA -> CustomPromptKey.HAZARD
    // Live DATEX II incidents reuse the generic "hazard" recording slot (the voice
    // lib's prompt keys are the six reportable kinds; adding keys there is out of scope).
    HazardType.ROADWORKS -> CustomPromptKey.HAZARD
    HazardType.CLOSURE -> CustomPromptKey.HAZARD
    HazardType.WEATHER -> CustomPromptKey.HAZARD
    HazardType.OBSTACLE -> CustomPromptKey.HAZARD
    HazardType.DANGER_ZONE -> CustomPromptKey.HAZARD
    HazardType.SURVEILLANCE_CAMERA -> CustomPromptKey.HAZARD
    // The phrase carries the length of the zone, which no recording can, and it must not sound
    // like a camera at a known place.
    HazardType.POSSIBLE_RADAR -> null
  }
}
