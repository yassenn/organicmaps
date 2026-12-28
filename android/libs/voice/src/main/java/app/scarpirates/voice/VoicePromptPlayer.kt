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
        if (source is VoicePromptSource.CustomRecording && playFile(source.file, fallbackText)) return
        sink.speak(fallbackText)
    }

    private fun playFile(file: File, fallbackText: String): Boolean {
        var player: MediaPlayer? = null
        return try {
            player = MediaPlayer()
            player.setDataSource(file.absolutePath)
            player.setOnCompletionListener { it.release() }
            player.prepare()
            // From here on an error comes to the listener only; before, it is thrown.
            player.setOnErrorListener { mp, _, _ ->
                mp.release()
                sink.speak(fallbackText)
                true
            }
            player.start()
            true
        } catch (e: Exception) {
            Log.w(TAG, "Custom prompt playback failed, falling back to TTS", e)
            player?.release()
            false
        }
    }

    private companion object {
        const val TAG = "VoicePromptPlayer"
    }
}
