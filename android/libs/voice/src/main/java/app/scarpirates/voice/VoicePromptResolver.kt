package app.scarpirates.voice

import java.io.File

/** Where a navigation prompt's audio comes from. */
sealed interface VoicePromptSource {
    /** Play the user's own recording from [file]. */
    data class CustomRecording(val file: File, val durationMillis: Long) : VoicePromptSource

    /** No usable recording: fall back to the existing TTS engine for the spoken phrase. */
    data object TtsFallback : VoicePromptSource
}

/**
 * Decides, for one alert, whether the existing voice-guidance path should play the user's own
 * recording or speak the standard phrase through TTS. Pure logic over the injected profile and
 * [CustomPromptStore] — unit-testable, no Android, no I/O beyond a file-existence check.
 *
 * A recording is only chosen when the user has switched custom prompts on, a valid entry is stored,
 * and the clip is actually present on disk; otherwise the path degrades to TTS (offline-safe).
 */
class VoicePromptResolver(
    private val profileProvider: () -> VoiceProfile,
    private val store: CustomPromptStore,
    private val promptsDir: File,
) {
    fun resolve(key: CustomPromptKey): VoicePromptSource {
        if (!profileProvider().customPromptsEnabled) return VoicePromptSource.TtsFallback
        val prompt = store.load(key) ?: return VoicePromptSource.TtsFallback
        if (!prompt.isValid) return VoicePromptSource.TtsFallback
        val file = File(promptsDir, prompt.fileName)
        if (!file.isFile || file.length() == 0L) return VoicePromptSource.TtsFallback
        return VoicePromptSource.CustomRecording(file, prompt.durationMillis)
    }
}
