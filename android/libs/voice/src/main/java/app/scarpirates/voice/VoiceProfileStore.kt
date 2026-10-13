package app.scarpirates.voice

import android.content.Context
import org.json.JSONObject

/** Local-only persistence for the selected [VoiceProfile]. Never networked. */
interface VoiceProfileStore {
    fun load(): VoiceProfile?

    fun save(profile: VoiceProfile)

    fun clear()
}

/**
 * [VoiceProfileStore] backed by SharedPreferences. A corrupt or out-of-range stored value is
 * treated as "not set" (falls back to [VoiceProfile.DEFAULT]) rather than crashing.
 */
class SharedPrefsVoiceProfileStore(context: Context) : VoiceProfileStore {
    private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    override fun load(): VoiceProfile? {
        val raw = prefs.getString(KEY_PROFILE, null) ?: return null
        return runCatching {
            val json = JSONObject(raw)
            VoiceProfile(
                voiceId = json.optString("voiceId", VoiceProfile.DEFAULT_VOICE_ID),
                localeCode = json.optString("locale", ""),
                speechRate = json.optDouble("rate", VoiceProfile.DEFAULT_SPEECH_RATE.toDouble()).toFloat(),
                pitch = json.optDouble("pitch", VoiceProfile.DEFAULT_PITCH.toDouble()).toFloat(),
                volume = json.optDouble("volume", VoiceProfile.DEFAULT_VOLUME.toDouble()).toFloat(),
                customPromptsEnabled = json.optBoolean("customPrompts", false),
                updatedAtMillis = json.optLong("updatedAt", 0L),
            )
        }.getOrNull()?.takeIf { it.isValid }
    }

    override fun save(profile: VoiceProfile) {
        val json = JSONObject()
            .put("voiceId", profile.voiceId)
            .put("locale", profile.localeCode)
            .put("rate", profile.speechRate.toDouble())
            .put("pitch", profile.pitch.toDouble())
            .put("volume", profile.volume.toDouble())
            .put("customPrompts", profile.customPromptsEnabled)
            .put("updatedAt", profile.updatedAtMillis)
        prefs.edit().putString(KEY_PROFILE, json.toString()).apply()
    }

    override fun clear() {
        prefs.edit().remove(KEY_PROFILE).apply()
    }

    private companion object {
        const val PREFS_NAME = "scar_voice"
        const val KEY_PROFILE = "voice_profile"
    }
}
