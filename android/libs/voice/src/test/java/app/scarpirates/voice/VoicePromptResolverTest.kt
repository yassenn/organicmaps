package app.scarpirates.voice

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class VoicePromptResolverTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private class InMemoryPromptStore : CustomPromptStore {
        val entries = mutableMapOf<CustomPromptKey, CustomPrompt>()
        override fun load(key: CustomPromptKey): CustomPrompt? = entries[key]
        override fun save(prompt: CustomPrompt) {
            entries[prompt.key] = prompt
        }

        override fun remove(key: CustomPromptKey) {
            entries.remove(key)
        }

        override fun all(): Map<CustomPromptKey, CustomPrompt> = entries.toMap()
    }

    private var profile = VoiceProfile(customPromptsEnabled = true)
    private lateinit var dir: File

    /** Fresh temp prompts dir + resolver over the given store. */
    private fun resolver(store: CustomPromptStore): VoicePromptResolver {
        dir = tmp.newFolder()
        return VoicePromptResolver({ profile }, store, dir)
    }

    /** A store whose entry for [key] points at a real clip of [bytes] in the current dir. */
    private fun storeWithClip(key: CustomPromptKey, bytes: ByteArray = byteArrayOf(1, 2, 3)): CustomPromptStore {
        val store = InMemoryPromptStore()
        val file = File(dir, key.storageName + ".m4a")
        file.writeBytes(bytes)
        store.save(CustomPrompt(key, file.name, 1_200L, 10L))
        return store
    }

    @Test
    fun `custom prompts disabled always falls back to TTS`() {
        resolver(InMemoryPromptStore())
        val store = storeWithClip(CustomPromptKey.POLICE)
        profile = VoiceProfile(customPromptsEnabled = false)
        val r = VoicePromptResolver({ profile }, store, dir)
        assertTrue(r.resolve(CustomPromptKey.POLICE) is VoicePromptSource.TtsFallback)
    }

    @Test
    fun `missing recording falls back to TTS`() {
        val r = resolver(InMemoryPromptStore())
        assertTrue(r.resolve(CustomPromptKey.POLICE) is VoicePromptSource.TtsFallback)
    }

    @Test
    fun `present recording is chosen`() {
        resolver(InMemoryPromptStore())
        val store = storeWithClip(CustomPromptKey.ACCIDENT)
        val r = VoicePromptResolver({ profile }, store, dir)
        val source = r.resolve(CustomPromptKey.ACCIDENT)
        assertTrue(source is VoicePromptSource.CustomRecording)
        assertEquals(1_200L, (source as VoicePromptSource.CustomRecording).durationMillis)
    }

    @Test
    fun `empty clip falls back to TTS`() {
        resolver(InMemoryPromptStore())
        val store = storeWithClip(CustomPromptKey.HAZARD, ByteArray(0))
        val r = VoicePromptResolver({ profile }, store, dir)
        assertTrue(r.resolve(CustomPromptKey.HAZARD) is VoicePromptSource.TtsFallback)
    }
}
