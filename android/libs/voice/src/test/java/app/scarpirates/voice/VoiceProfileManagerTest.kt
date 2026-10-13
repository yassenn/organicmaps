package app.scarpirates.voice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VoiceProfileManagerTest {
    private class InMemoryStore : VoiceProfileStore {
        var profile: VoiceProfile? = null
        var cleared = false
        override fun load(): VoiceProfile? = profile
        override fun save(profile: VoiceProfile) {
            this.profile = profile
        }

        override fun clear() {
            profile = null
            cleared = true
        }
    }

    private var now = 1_000L
    private fun manager(store: VoiceProfileStore) = VoiceProfileManager(store) { now }

    private val available = listOf(
        VoiceOption("es-ES-x-1", "Spanish", "es"),
        VoiceOption("en-US-x-2", "English", "en"),
    )

    @Test
    fun `nothing stored yields the default profile`() {
        val m = manager(InMemoryStore())
        assertEquals(VoiceProfile.DEFAULT, m.get())
    }

    @Test
    fun `save stamps the clock and persists`() {
        val store = InMemoryStore()
        val saved = manager(store).save(VoiceProfile(voiceId = "en-US-x-2", localeCode = "en"))
        assertEquals(now, saved.updatedAtMillis)
        assertEquals("en-US-x-2", store.profile?.voiceId)
    }

    @Test
    fun `out-of-range values are clamped on save and read`() {
        val store = InMemoryStore()
        val saved = manager(store).save(VoiceProfile(speechRate = 9f, pitch = 0.1f, volume = 5f))
        assertEquals(2.0f, saved.speechRate, 0f)
        assertEquals(0.5f, saved.pitch, 0f)
        assertEquals(1.0f, saved.volume, 0f)
    }

    @Test
    fun `selectVoice accepts a known option and stores its locale`() {
        val m = manager(InMemoryStore())
        val p = m.selectVoice("es-ES-x-1", available)
        assertEquals("es-ES-x-1", p.voiceId)
        assertEquals("es", p.localeCode)
    }

    @Test
    fun `selectVoice falls back to default for a voice no longer present`() {
        val m = manager(InMemoryStore())
        val p = m.selectVoice("gone-voice", available)
        assertEquals(VoiceProfile.DEFAULT_VOICE_ID, p.voiceId)
    }

    @Test
    fun `effectiveVoiceId returns empty when the saved voice vanished`() {
        val store = InMemoryStore()
        val m = manager(store)
        m.selectVoice("en-US-x-2", available)
        assertEquals("en-US-x-2", m.effectiveVoiceId(available))
        assertEquals(VoiceProfile.DEFAULT_VOICE_ID, m.effectiveVoiceId(listOf(VoiceOption("other", "X", "en"))))
    }

    @Test
    fun `custom prompts toggle round-trips`() {
        val store = InMemoryStore()
        val m = manager(store)
        assertTrue(m.setCustomPromptsEnabled(true).customPromptsEnabled)
        assertTrue(m.get().customPromptsEnabled)
        assertTrue(!m.setCustomPromptsEnabled(false).customPromptsEnabled)
    }

    @Test
    fun `reset clears the store`() {
        val store = InMemoryStore()
        val m = manager(store)
        m.save(VoiceProfile(voiceId = "en-US-x-2"))
        m.reset()
        assertNull(store.profile)
        assertTrue(store.cleared)
        assertEquals(VoiceProfile.DEFAULT, m.get())
    }
}
