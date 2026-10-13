package app.scarpirates.voice

/**
 * Set / read / clear the user's navigation-voice selection. Pure logic over a [VoiceProfileStore]
 * with an injectable clock, so it is unit-testable without Android and never touches the network.
 *
 * Every value read back is clamped/normalized, so a profile written by an older build (or a hand
 * edited preference) can never put the TTS engine into an invalid state.
 */
class VoiceProfileManager @JvmOverloads constructor(
    private val store: VoiceProfileStore,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    /** The effective profile, always valid ([VoiceProfile.DEFAULT] when nothing is stored). */
    fun get(): VoiceProfile = (store.load() ?: VoiceProfile.DEFAULT).normalized()

    /** Persist [profile], stamping the current time and clamping all numeric fields. */
    fun save(profile: VoiceProfile): VoiceProfile {
        val stamped = profile.copy(updatedAtMillis = clock()).normalized()
        require(stamped.isValid) { "Invalid voice profile: $stamped" }
        store.save(stamped)
        return stamped
    }

    /** Drop the stored profile and return the default. */
    fun reset(): VoiceProfile {
        store.clear()
        return VoiceProfile.DEFAULT
    }

    /**
     * Persist the user's voice pick. [id] must be one of [available] (from [VoiceCatalog]); an
     * unknown id (voice uninstalled, stale pick) falls back to the engine default rather than
     * pinning a voice the device no longer has.
     */
    fun selectVoice(id: String, available: List<VoiceOption>): VoiceProfile {
        val option = VoiceCatalog.find(available, id)
        val base = get()
        return save(
            base.copy(
                voiceId = option?.id ?: VoiceProfile.DEFAULT_VOICE_ID,
                localeCode = option?.localeCode ?: base.localeCode,
            ),
        )
    }

    /** Turn the "use my recorded prompts" switch on/off. */
    fun setCustomPromptsEnabled(enabled: Boolean): VoiceProfile = save(get().copy(customPromptsEnabled = enabled))

    /**
     * The voice id to actually use given the voices currently on the device: the saved pick when
     * it is still offered, otherwise the empty "engine default" id.
     */
    fun effectiveVoiceId(available: List<VoiceOption>): String =
        VoiceCatalog.find(available, get().voiceId)?.id ?: VoiceProfile.DEFAULT_VOICE_ID
}
