package app.scarpirates.voice

/**
 * The user's navigation-voice selection plus speaking parameters, persisted locally.
 *
 * This is the offline "voice picker" state (Waze `CustomVoicesFallbackVoicePickerActivity`
 * parity, SCA-166): which system TTS voice is used, how fast/pitched/loud it speaks, and
 * whether the user's own recorded prompts should replace TTS for the standard alerts.
 *
 * Nothing here is uploaded or synced. [voiceId] is the platform TTS voice *name* (an opaque
 * engine string); an empty value means "let Organic Maps pick the default for the language".
 *
 * @param localeCode Organic Maps internal language code the voice speaks (e.g. "en", "es").
 * @param customPromptsEnabled when true, recorded prompts replace TTS for the standard alerts.
 */
data class VoiceProfile(
    val voiceId: String = DEFAULT_VOICE_ID,
    val localeCode: String = "",
    val speechRate: Float = DEFAULT_SPEECH_RATE,
    val pitch: Float = DEFAULT_PITCH,
    val volume: Float = DEFAULT_VOLUME,
    val customPromptsEnabled: Boolean = false,
    val updatedAtMillis: Long = 0L,
) {
    /** True when every numeric field is inside the safe, engine-accepted range. */
    val isValid: Boolean
        get() = speechRate in SPEECH_RATE_RANGE &&
            pitch in PITCH_RANGE &&
            volume in VOLUME_RANGE &&
            updatedAtMillis >= 0L

    /** Returns a copy with all numeric fields clamped into range and the id trimmed. */
    fun normalized(): VoiceProfile = copy(
        voiceId = voiceId.trim(),
        localeCode = localeCode.trim(),
        speechRate = speechRate.coerceIn(SPEECH_RATE_RANGE),
        pitch = pitch.coerceIn(PITCH_RANGE),
        volume = volume.coerceIn(VOLUME_RANGE),
    )

    companion object {
        const val DEFAULT_VOICE_ID = ""
        const val DEFAULT_SPEECH_RATE = 1.0f
        const val DEFAULT_PITCH = 1.0f
        const val DEFAULT_VOLUME = 1.0f

        val SPEECH_RATE_RANGE = 0.5f..2.0f
        val PITCH_RANGE = 0.5f..2.0f
        val VOLUME_RANGE = 0.0f..1.0f

        val DEFAULT = VoiceProfile()
    }
}
