package app.scarpirates.voice

import java.io.File

/**
 * The narrow recording capability the voice layer needs. Real recordings go through
 * [MediaRecorderPromptRecorder]; unit tests inject a fake, so [CustomPromptRecordingManager]
 * logic is testable without a microphone or Android runtime.
 */
interface PromptRecorder {
    val isRecording: Boolean

    /** Begin capturing into [outputFile] (its parent must exist). */
    fun start(outputFile: File)

    /** Stop capturing and return the recorded duration in milliseconds. */
    fun stop(): Long

    /** Abort capturing and discard the in-progress file. */
    fun cancel()
}

/**
 * Builds, commits and deletes the user's recorded navigation prompts on local storage only.
 *
 * A recording is written to a `.tmp` file first and only moved into place (and recorded in the
 * [CustomPromptStore]) once it stops cleanly, so a crash or a cancelled recording never leaves a
 * half-written clip that the voice path would try to play. Too-short clips are discarded.
 *
 * Pure logic apart from the injected [PromptRecorder]: fully JVM-unit-testable against a temp dir.
 *
 * @param promptsDir the app-private directory that holds the clips (`filesDir/voice-prompts`).
 */
class CustomPromptRecordingManager(
    private val recorder: PromptRecorder,
    private val store: CustomPromptStore,
    private val promptsDir: File,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    val isRecording: Boolean
        get() = recorder.isRecording

    /** The committed clip file for [key] (may not exist yet). */
    fun promptFile(key: CustomPromptKey): File = File(promptsDir, finalName(key))

    /** The scratch file a recording in progress writes to. */
    fun tempFile(key: CustomPromptKey): File = File(promptsDir, finalName(key) + TEMP_SUFFIX)

    fun hasPrompt(key: CustomPromptKey): Boolean = store.load(key)?.let { promptFile(key).isFile } == true

    /** A committed clip for [key] that is present on disk and non-empty, or null. */
    fun existingPromptFile(key: CustomPromptKey): File? {
        val prompt = store.load(key) ?: return null
        if (!prompt.isValid) return null
        return promptFile(key).takeIf { it.isFile && it.length() > 0L }
    }

    /**
     * Start recording [key]. Fails fast when a recording is already in progress or the directory
     * cannot be created, so the caller can surface a clear error before the mic is opened.
     */
    fun start(key: CustomPromptKey) {
        check(!recorder.isRecording) { "A prompt recording is already in progress" }
        check(promptsDir.isDirectory || promptsDir.mkdirs()) { "Cannot create prompts directory: $promptsDir" }
        val temp = tempFile(key)
        if (temp.exists()) temp.delete()
        recorder.start(temp)
    }

    /**
     * Stop recording [key], commit it locally, and return the stored prompt. Returns null (and
     * discards the clip) when the recording was too short to be useful.
     */
    fun stop(key: CustomPromptKey): CustomPrompt? {
        check(recorder.isRecording) { "No prompt recording is in progress" }
        val duration = recorder.stop()
        val temp = tempFile(key)
        if (duration <= MIN_DURATION_MILLIS || duration > CustomPrompt.MAX_DURATION_MILLIS || !temp.isFile) {
            temp.delete()
            return null
        }
        val final = promptFile(key)
        if (final.exists()) final.delete()
        if (!temp.renameTo(final)) {
            temp.delete()
            return null
        }
        val prompt = CustomPrompt(key, final.name, duration, clock())
        store.save(prompt)
        return prompt
    }

    /** Abort an in-progress recording and delete its scratch file. Safe to call when idle. */
    fun cancel(key: CustomPromptKey) {
        if (recorder.isRecording) recorder.cancel()
        tempFile(key).delete()
    }

    /** Delete [key]'s clip and its stored metadata. Returns true when something was removed. */
    fun delete(key: CustomPromptKey): Boolean {
        val existed = store.load(key) != null
        store.remove(key)
        val removed = promptFile(key).delete()
        tempFile(key).delete()
        return existed || removed
    }

    companion object {
        const val TEMP_SUFFIX = ".tmp"

        /** Clips shorter than this are treated as an accidental tap, not a prompt. */
        const val MIN_DURATION_MILLIS = 300L

        /**
         * The single permission this feature needs. Declared in the module manifest and requested
         * at runtime only when the user starts recording. Kept as a plain string so the recording
         * manager stays free of Android framework imports.
         */
        const val REQUIRED_PERMISSION = "android.permission.RECORD_AUDIO"

        private fun finalName(key: CustomPromptKey) = key.storageName + ".m4a"
    }
}
