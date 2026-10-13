package app.scarpirates.voice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VoiceCatalogTest {
    @Test
    fun `only downloaded, supported voices are offered`() {
        val raw = listOf(
            RawVoice("en-1", "English 1", "en", downloaded = true),
            RawVoice("fr-1", "French 1", "fr", downloaded = true), // unsupported language
            RawVoice("es-1", "Spanish 1", "es", downloaded = false), // not downloaded
            RawVoice("en-2", "English 2", "en", downloaded = true),
        )
        val options = VoiceCatalog.options(raw, setOf("en", "es"))
        assertEquals(listOf("en-1", "en-2"), options.map { it.id })
    }

    @Test
    fun `options are de-duplicated and sorted by label`() {
        val raw = listOf(
            RawVoice("b", "Zulu", "en"),
            RawVoice("a", "Alpha", "en"),
            RawVoice("a", "Alpha duplicate", "en"),
        )
        val options = VoiceCatalog.options(raw, setOf("en"))
        assertEquals(listOf("a", "b"), options.map { it.id })
        assertEquals("Alpha", options.first().label)
    }

    @Test
    fun `blank label falls back to the id and blank ids are dropped`() {
        val raw = listOf(RawVoice("v1", "", "en"), RawVoice("", "No id", "en"))
        val options = VoiceCatalog.options(raw, setOf("en"))
        assertEquals(1, options.size)
        assertEquals("v1", options.first().label)
    }

    @Test
    fun `find resolves by id and treats blank as no pick`() {
        val options = VoiceCatalog.options(listOf(RawVoice("a", "A", "en")), setOf("en"))
        assertEquals("a", VoiceCatalog.find(options, "a")?.id)
        assertNull(VoiceCatalog.find(options, "missing"))
        assertNull(VoiceCatalog.find(options, ""))
    }

    @Test
    fun `no supported languages yields no options`() {
        val raw = listOf(RawVoice("fr-1", "French", "fr"))
        assertTrue(VoiceCatalog.options(raw, setOf("en")).isEmpty())
    }
}
