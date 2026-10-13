package app.scarpirates.voice

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class CustomPromptRecordingManagerTest {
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

    /** Writes a byte on start so the committed file is non-empty; stop reports the given duration. */
    private class FakeRecorder(var durationMillis: Long = 2_000L, private val writeBytes: Boolean = true) : PromptRecorder {
        private var file: File? = null
        override var isRecording: Boolean = false
            private set

        override fun start(outputFile: File) {
            file = outputFile
            if (writeBytes) outputFile.writeBytes(byteArrayOf(1, 2, 3, 4))
            isRecording = true
        }

        override fun stop(): Long {
            isRecording = false
            return durationMillis
        }

        override fun cancel() {
            isRecording = false
            file?.delete()
        }
    }

    private var now = 5_000L
    private fun manager(recorder: PromptRecorder, store: CustomPromptStore, dir: File) =
        CustomPromptRecordingManager(recorder, store, dir) { now }

    @Test
    fun `start then stop commits a playable prompt`() {
        val store = InMemoryPromptStore()
        val dir = tmp.newFolder()
        val recorder = FakeRecorder(durationMillis = 1_500L)
        val m = manager(recorder, store, dir)

        m.start(CustomPromptKey.POLICE)
        assertTrue(m.isRecording)
        val prompt = m.stop(CustomPromptKey.POLICE)

        assertNotNull(prompt)
        assertEquals(CustomPromptKey.POLICE, prompt!!.key)
        assertEquals(1_500L, prompt.durationMillis)
        assertEquals(now, prompt.recordedAtMillis)
        assertTrue(m.hasPrompt(CustomPromptKey.POLICE))
        assertTrue(m.promptFile(CustomPromptKey.POLICE).isFile)
        assertFalse(m.tempFile(CustomPromptKey.POLICE).exists())
    }

    @Test
    fun `too-short recordings are discarded`() {
        val store = InMemoryPromptStore()
        val m = manager(FakeRecorder(durationMillis = 100L), store, tmp.newFolder())
        m.start(CustomPromptKey.ACCIDENT)
        assertNull(m.stop(CustomPromptKey.ACCIDENT))
        assertFalse(m.hasPrompt(CustomPromptKey.ACCIDENT))
        assertNull(store.load(CustomPromptKey.ACCIDENT))
    }

    @Test
    fun `over-long recordings are discarded`() {
        val store = InMemoryPromptStore()
        val m = manager(FakeRecorder(durationMillis = CustomPrompt.MAX_DURATION_MILLIS + 1), store, tmp.newFolder())
        m.start(CustomPromptKey.HAZARD)
        assertNull(m.stop(CustomPromptKey.HAZARD))
        assertFalse(m.hasPrompt(CustomPromptKey.HAZARD))
    }

    @Test
    fun `start twice is rejected and stop without start too`() {
        val dir = tmp.newFolder()
        val m = manager(FakeRecorder(), InMemoryPromptStore(), dir)
        m.start(CustomPromptKey.TRAFFIC_JAM)
        assertThrows(IllegalStateException::class.java) { m.start(CustomPromptKey.POLICE) }
        m.stop(CustomPromptKey.TRAFFIC_JAM)

        val idle = manager(FakeRecorder(), InMemoryPromptStore(), dir)
        assertThrows(IllegalStateException::class.java) { idle.stop(CustomPromptKey.POLICE) }
    }

    @Test
    fun `cancel removes the scratch file and records nothing`() {
        val store = InMemoryPromptStore()
        val dir = tmp.newFolder()
        val m = manager(FakeRecorder(), store, dir)
        m.start(CustomPromptKey.MOBILE_CAMERA)
        assertTrue(m.tempFile(CustomPromptKey.MOBILE_CAMERA).exists())
        m.cancel(CustomPromptKey.MOBILE_CAMERA)
        assertFalse(m.isRecording)
        assertFalse(m.tempFile(CustomPromptKey.MOBILE_CAMERA).exists())
        assertNull(store.load(CustomPromptKey.MOBILE_CAMERA))
    }

    @Test
    fun `delete removes both the clip and the metadata`() {
        val store = InMemoryPromptStore()
        val dir = tmp.newFolder()
        val m = manager(FakeRecorder(), store, dir)
        m.start(CustomPromptKey.FIXED_CAMERA)
        m.stop(CustomPromptKey.FIXED_CAMERA)
        assertTrue(m.hasPrompt(CustomPromptKey.FIXED_CAMERA))

        assertTrue(m.delete(CustomPromptKey.FIXED_CAMERA))
        assertFalse(m.hasPrompt(CustomPromptKey.FIXED_CAMERA))
        assertFalse(m.promptFile(CustomPromptKey.FIXED_CAMERA).exists())
        assertNull(store.load(CustomPromptKey.FIXED_CAMERA))
    }

    @Test
    fun `existingPromptFile ignores metadata whose file is gone`() {
        val store = InMemoryPromptStore()
        val dir = tmp.newFolder()
        val m = manager(FakeRecorder(), store, dir)
        store.save(CustomPrompt(CustomPromptKey.POLICE, "police.m4a", 1_000L, now))
        assertNull(m.existingPromptFile(CustomPromptKey.POLICE))
    }
}
