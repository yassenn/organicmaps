package app.scarpirates.hazards

import android.content.Context
import android.location.Location
import android.os.Handler
import android.os.Looper
import androidx.annotation.VisibleForTesting
import app.organicmaps.sdk.location.LocationHelper
import app.organicmaps.sdk.location.LocationListener
import app.organicmaps.sdk.sound.TtsPlayer
import app.scarpirates.voice.CustomPromptKey
import app.scarpirates.voice.SharedPrefsCustomPromptStore
import app.scarpirates.voice.SharedPrefsVoiceProfileStore
import app.scarpirates.voice.SpeechSink
import app.scarpirates.voice.VoiceProfileManager
import app.scarpirates.voice.VoicePromptPlayer
import app.scarpirates.voice.VoicePromptResolver
import java.io.File
import java.util.concurrent.CopyOnWriteArraySet

/**
 * Owns the proximity-alert pipeline for every UI (phone banner + Android Auto
 * car screen): subscribes to [LocationHelper] once, feeds fixes into the
 * [HazardAlertEngine] against the settings-filtered active hazards, and emits
 * one alert per hazard (the engine dedups) to the listeners.
 *
 * Speech reuses the existing TtsPlayer path (no new TTS engine) and respects
 * the hazard voice toggle plus the shared TTS state.
 *
 * Singleton because both the app process and the car session must observe the
 * same engine dedup state — separate instances would double-alert.
 */
object HazardAlertService {
  private val mainHandler = Handler(Looper.getMainLooper())
  private val listeners = CopyOnWriteArraySet<Listener>()

  @VisibleForTesting
  internal var engine: HazardAlertEngine = HazardAlertEngine(HazardAlertThresholds())

  @Volatile
  private var appContext: Context? = null
  private val locationListener = LocationListener { location -> onLocationChanged(location) }

  // SCA-166 voice parity: when the user has recorded their own navigation prompts and switched
  // them on, play the recording; otherwise speak the standard phrase through the existing TTS
  // path. Built once from the app context; a null resolver (custom prompts unavailable) keeps
  // the original TTS-only behaviour.
  @Volatile
  private var promptResolver: VoicePromptResolver? = null
  private val speechSink = SpeechSink { text -> TtsPlayer.INSTANCE.speak(text) }
  private val promptPlayer by lazy { VoicePromptPlayer(speechSink) }

  /** One hazard warning; delivered on the main thread. */
  fun interface Listener {
    fun onHazardAlert(alert: HazardAlert)
  }

  @JvmStatic
  fun addListener(listener: Listener) {
    listeners.add(listener)
  }

  @JvmStatic
  fun removeListener(listener: Listener) {
    listeners.remove(listener)
  }

  /** Called once per process by the app bootstrap; the car session reuses it. */
  @JvmStatic
  fun start(context: Context, locationHelper: LocationHelper) {
    mainHandler.post {
      if (appContext != null) return@post
      appContext = context.applicationContext
      locationHelper.addListener(locationListener)
    }
  }

  /** Feeds one location fix (called by the internal LocationListener). */
  @JvmStatic
  fun onLocationChanged(location: Location) {
    val context = appContext ?: return
    val settings = HazardSettings(context)
    val store = HazardStore(context)
    try {
      val fix = HazardFix(
        lat = location.latitude,
        lon = location.longitude,
        headingDeg = if (location.hasBearing()) location.bearing.toDouble() else null,
        speedMps = if (location.hasSpeed()) location.speed.toDouble() else null,
      )
      val nowUtc = HazardTimes.nowUtc()
      val nearby = store.activeHazardsInBox(
        nowUtc, fix.lat - BOX_DEG, fix.lon - BOX_DEG, fix.lat + BOX_DEG, fix.lon + BOX_DEG,
      ).filter { settings.isTypeEnabled(it.type) }
      val alert = engine.onLocation(fix, System.currentTimeMillis(), nearby)
      if (alert != null) {
        if (settings.isVoiceEnabled() && TtsPlayer.getState().isReady) {
          speakAlert(context, alert)
        }
        listeners.forEach { listener -> mainHandler.post { listener.onHazardAlert(alert) } }
      }
    } catch (_: Exception) {
      // Runs on the main thread while driving: a locked/corrupt store must
      // never crash the app. The next fix retries; no alert is emitted.
    } finally {
      store.close()
    }
  }

  /** Drops dedup state (settings change, route restart). */
  @JvmStatic
  fun reset() {
    engine.reset()
  }

  /** Re-applies the settings distance factor after a settings change. */
  @JvmStatic
  fun applyDistanceFactor(factor: Float) {
    engine = HazardAlertEngine(HazardAlertThresholds(distanceFactor = factor.toDouble()))
  }

  /** Spoken phrase for one hazard, e.g. "Police 300 meters ahead". */
  @VisibleForTesting
  internal fun speech(alert: HazardAlert): String {
    val kind = when (alert.hazard.type) {
      HazardType.FIXED_CAMERA -> "Speed camera"
      HazardType.MOBILE_CAMERA -> "Mobile speed camera"
      HazardType.POLICE -> "Police"
      HazardType.ACCIDENT -> "Accident"
      HazardType.HAZARD -> "Hazard"
      HazardType.TRAFFIC_JAM -> "Traffic jam"
      HazardType.RED_LIGHT_CAMERA -> "Red-light camera"
    }
    return "$kind ${alert.distanceM.toInt()} meters ahead"
  }

  /**
   * Deliver one hazard warning: the user's own recording for this hazard kind when custom prompts
   * are enabled and a clip exists, otherwise the standard spoken phrase via TTS. A playback failure
   * inside [VoicePromptPlayer] degrades to the same TTS fallback, so the driver is always warned.
   */
  private fun speakAlert(context: Context, alert: HazardAlert) {
    val resolver = promptResolver ?: synchronized(this) {
      promptResolver ?: buildResolver(context).also { promptResolver = it }
    }
    promptPlayer.play(resolver.resolve(promptKey(alert.hazard.type)), speech(alert))
  }

  private fun buildResolver(context: Context): VoicePromptResolver {
    val profileManager = VoiceProfileManager(SharedPrefsVoiceProfileStore(context))
    return VoicePromptResolver(
      { profileManager.get() },
      SharedPrefsCustomPromptStore(context),
      File(context.filesDir, VOICE_PROMPTS_DIR),
    )
  }

  /** The recorded-prompt slot a hazard kind maps onto. */
  private fun promptKey(type: HazardType): CustomPromptKey = when (type) {
    HazardType.FIXED_CAMERA -> CustomPromptKey.FIXED_CAMERA
    HazardType.MOBILE_CAMERA -> CustomPromptKey.MOBILE_CAMERA
    HazardType.POLICE -> CustomPromptKey.POLICE
    HazardType.ACCIDENT -> CustomPromptKey.ACCIDENT
    HazardType.HAZARD -> CustomPromptKey.HAZARD
    HazardType.TRAFFIC_JAM -> CustomPromptKey.TRAFFIC_JAM
    HazardType.RED_LIGHT_CAMERA -> CustomPromptKey.FIXED_CAMERA
  }

  private const val BOX_DEG = 0.02 // ~2.2 km square around the fix: enough for the 1 km jam threshold.
  private const val VOICE_PROMPTS_DIR = "voice-prompts"
}
