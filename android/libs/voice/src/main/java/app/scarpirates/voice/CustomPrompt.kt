package app.scarpirates.voice

/**
 * The standard navigation prompts a user may replace with their own recording
 * (Waze `CustomPromptsRecordingActivity` parity, SCA-166).
 *
 * Names mirror the hazard layer's alert kinds so the existing voice-guidance path
 * ([app.scarpirates.hazards.HazardAlertService]) can map an alert to a prompt key directly.
 */
enum class CustomPromptKey {
    FIXED_CAMERA,
    MOBILE_CAMERA,
    POLICE,
    ACCIDENT,
    HAZARD,
    TRAFFIC_JAM;

    /** Stable, file-system-safe base name for this prompt (lower-case enum name). */
    val storageName: String
        get() = name.lowercase()

    companion object {
        /** Case-insensitive lookup by [name]; returns null for an unknown key. */
        @JvmStatic
        fun fromName(raw: String?): CustomPromptKey? =
            entries.firstOrNull { it.name.equals(raw, ignoreCase = true) }
    }
}

/**
 * A user-recorded clip standing in for one [CustomPromptKey], stored as a file in the app's private
 * prompts directory. Offline-only.
 *
 * @param fileName file name relative to the prompts dir; guarded against path traversal.
 * @param durationMillis recorded length in ms.
 */
data class CustomPrompt(
    val key: CustomPromptKey,
    val fileName: String,
    val durationMillis: Long,
    val recordedAtMillis: Long = 0L,
) {
    val isValid: Boolean
        get() = fileName.isNotBlank() &&
            !fileName.contains('/') &&
            !fileName.contains('\\') &&
            durationMillis > 0L &&
            durationMillis <= MAX_DURATION_MILLIS &&
            recordedAtMillis >= 0L

    companion object {
        /** Hard cap so a stuck recording can never fill the device (30 s per prompt). */
        const val MAX_DURATION_MILLIS = 30_000L
    }
}
