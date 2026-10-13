package app.scarpirates.voice

import android.media.MediaRecorder
import java.io.File

/**
 * Real [PromptRecorder] built on [MediaRecorder]: AAC in an MPEG-4 container, captured from the
 * device microphone into an app-private file. Nothing is buffered for upload and the recorder is
 * released immediately on stop, so the mic is only ever held for the duration of one prompt.
 *
 * Uses the no-arg [MediaRecorder] constructor (deprecated on API 31+ but valid on every supported
 * level) to avoid threading a Context through the offline layer.
 */
@Suppress("DEPRECATION")
class MediaRecorderPromptRecorder : PromptRecorder {
    private var recorder: MediaRecorder? = null
    private var startedAtMillis = 0L

    override val isRecording: Boolean
        get() = recorder != null

    override fun start(outputFile: File) {
        check(recorder == null) { "recorder already started" }
        val mediaRecorder = MediaRecorder()
        try {
            mediaRecorder.setAudioSource(MediaRecorder.AudioSource.MIC)
            mediaRecorder.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
            mediaRecorder.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
            mediaRecorder.setOutputFile(outputFile.absolutePath)
            mediaRecorder.prepare()
            mediaRecorder.start()
        } catch (e: Exception) {
            runCatching { mediaRecorder.release() }
            throw e
        }
        recorder = mediaRecorder
        startedAtMillis = System.currentTimeMillis()
    }

    override fun stop(): Long {
        val mediaRecorder = recorder ?: return 0L
        recorder = null
        val duration = System.currentTimeMillis() - startedAtMillis
        runCatching { mediaRecorder.stop() }
        runCatching { mediaRecorder.release() }
        return duration
    }

    override fun cancel() {
        val mediaRecorder = recorder ?: return
        recorder = null
        runCatching { mediaRecorder.stop() }
        runCatching { mediaRecorder.release() }
    }
}
