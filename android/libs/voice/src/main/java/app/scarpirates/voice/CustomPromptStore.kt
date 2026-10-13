package app.scarpirates.voice

import android.content.Context
import org.json.JSONObject

/** Local-only persistence for recorded [CustomPrompt] metadata. Audio files live on disk separately. */
interface CustomPromptStore {
    fun load(key: CustomPromptKey): CustomPrompt?

    fun save(prompt: CustomPrompt)

    fun remove(key: CustomPromptKey)

    fun all(): Map<CustomPromptKey, CustomPrompt>
}

/**
 * [CustomPromptStore] backed by SharedPreferences: one JSON entry per prompt key mapping to a file
 * name in the prompts directory. Corrupt entries are treated as "not recorded".
 */
class SharedPrefsCustomPromptStore(context: Context) : CustomPromptStore {
    private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    override fun load(key: CustomPromptKey): CustomPrompt? {
        val raw = prefs.getString(prefKey(key), null) ?: return null
        return runCatching {
            val json = JSONObject(raw)
            CustomPrompt(
                key = key,
                fileName = json.getString("file"),
                durationMillis = json.getLong("duration"),
                recordedAtMillis = json.optLong("recordedAt", 0L),
            )
        }.getOrNull()?.takeIf { it.isValid }
    }

    override fun save(prompt: CustomPrompt) {
        val json = JSONObject()
            .put("file", prompt.fileName)
            .put("duration", prompt.durationMillis)
            .put("recordedAt", prompt.recordedAtMillis)
        prefs.edit().putString(prefKey(prompt.key), json.toString()).apply()
    }

    override fun remove(key: CustomPromptKey) {
        prefs.edit().remove(prefKey(key)).apply()
    }

    override fun all(): Map<CustomPromptKey, CustomPrompt> =
        CustomPromptKey.entries.mapNotNull { key -> load(key)?.let { key to it } }.toMap()

    private fun prefKey(key: CustomPromptKey) = "prompt_" + key.storageName

    private companion object {
        const val PREFS_NAME = "scar_voice_prompts"
    }
}
