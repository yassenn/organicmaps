package app.scarpirates.voice

import android.media.MediaPlayer
import android.util.Log
import java.io.File

/** The seam to the existing TTS path: whatever implements this speaks a plain phrase. */
fun interface SpeechSink {
    fun speak(text: String)
}

/**
 * Plays a resolved [VoicePromptSource] for the navigation voice path.
 *
 * A [VoicePromptSource.CustomRecording] is played through [MediaPlayer]; if playback cannot start
 * (missing codec, corrupt file, no audio focus) it degrades to the [SpeechSink] fallback so the
 * driver is never left without a warning. Android-only glue; the decision logic lives in
 * [VoicePromptResolver] and is unit-tested there.
 */
class VoicePromptPlayer(private val sink: SpeechSink) {
    fun play(source: VoicePromptSource, fallbackText: String) {
        if (source is VoicePromptSource.CustomRecording && playFile(source.file)) return
        sink.speak(fallbackText)
    }

    private fun playFile(file: File): Boolean =
        try {
            MediaPlayer().apply {
                setDataSource(file.absolutePath)
                setOnCompletionListener { it.release() }
                setOnErrorListener { mp, _, _ ->
                    mp.release()
                    true
                }
                prepare()
                start()
            }
            true
        } catch (e: Exception) {
            Log.w(TAG, "Custom prompt playback failed, falling back to TTS", e)
            false
        }

    private companion object {
        const val TAG = "VoicePromptPlayer"
    }
}
