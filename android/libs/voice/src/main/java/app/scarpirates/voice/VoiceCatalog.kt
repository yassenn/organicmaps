package app.scarpirates.voice

/**
 * A voice the user can pick, distilled from the platform TTS engine's voice list.
 *
 * The Android layer maps `TextToSpeech.voices` (or Organic Maps' supported-language pairs) into
 * [RawVoice] and hands them to [VoiceCatalog]; keeping this type engine-free makes the picker
 * logic pure and unit-testable without an Android runtime.
 *
 * @param id the platform voice name (opaque engine string); the value persisted in [VoiceProfile].
 * @param label the human-readable name shown in the picker.
 * @param localeCode Organic Maps internal language code this voice speaks.
 * @param downloaded whether the voice's data is present locally (offline requirement).
 */
data class RawVoice(
    val id: String,
    val label: String,
    val localeCode: String,
    val downloaded: Boolean = true,
)

/** A pickable voice option, after filtering against our supported languages. */
data class VoiceOption(
    val id: String,
    val label: String,
    val localeCode: String,
)

/**
 * Builds the offline voice picker: filters the engine's voices down to the languages Organic Maps
 * actually speaks and that are downloaded (so every option works with no network), de-duplicates
 * them, and orders them for display. Pure logic — no Android, no I/O.
 */
object VoiceCatalog {
    /**
     * @param raw every voice the platform engine reports.
     * @param supportedLocaleCodes Organic Maps internal codes we have turn notifications for.
     * @return the pickable options, sorted by label then id (stable, deterministic).
     */
    @JvmStatic
    fun options(raw: List<RawVoice>, supportedLocaleCodes: Set<String>): List<VoiceOption> =
        raw.asSequence()
            .filter { it.downloaded }
            .filter { it.localeCode in supportedLocaleCodes }
            .filter { it.id.isNotBlank() }
            .distinctBy { it.id }
            .map { VoiceOption(it.id, it.label.ifBlank { it.id }, it.localeCode) }
            .sortedWith(compareBy({ it.label.lowercase() }, { it.id }))
            .toList()

    /** The option with [id], or null when it was not offered (e.g. voice uninstalled). */
    @JvmStatic
    fun find(options: List<VoiceOption>, id: String): VoiceOption? =
        if (id.isBlank()) null else options.firstOrNull { it.id == id }
}
