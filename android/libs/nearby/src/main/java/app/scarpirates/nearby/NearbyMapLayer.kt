package app.scarpirates.nearby

import android.content.Context
import android.os.Handler
import android.os.Looper
import app.organicmaps.sdk.Framework

/**
 * Owns the live nearby (fuel + SOS) mark layer on the phone map (SCA-149 wave 4 §5/§7).
 *
 * Mirrors [app.scarpirates.hazards.HazardMapLayer]: the map's debounced viewport
 * callback queries the on-device store for the visible box and pushes the rows to
 * the native NEARBY mark layer through [Framework.nativeSetNearbyMarks]. The store
 * read happens off the main thread (native mark edits are UI-thread-only upstream).
 *
 * The app shell only calls [start], [stop] and [refresh]; it never imports the
 * store, the query rules or the JNI signature.
 */
class NearbyMapLayer(context: Context) : Framework.ViewportChangedListener {
    private val mainHandler = Handler(Looper.getMainLooper())
    private val store = SqliteNearbyPlaceStore(context.applicationContext)
    private val settings = NearbySettings(context.applicationContext)
    private var started = false

    /** Counts the requests, on the main thread: only the newest one may reach the map. */
    private var generation = 0

    /** Registers the viewport listener and paints the startup (Spain) bbox. Idempotent. */
    fun start() {
        if (started) return
        started = true
        sActive = this
        Framework.addViewportChangedListener(this)
        // Pins on first launch before the user pans: the bundled snapshot is
        // Spain-wide, so render the whole region once the engine is ready.
        renderViewport(SPAIN[0], SPAIN[1], SPAIN[2], SPAIN[3])
    }

    /** Unregisters the viewport listener; safe to call when never started. */
    fun stop() {
        if (!started) return
        started = false
        if (sActive === this) sActive = null
        mainHandler.removeCallbacks(debouncedRefresh)
        Framework.removeViewportChangedListener(this)
        store.close()
    }

    /** Immediate re-render of the current viewport (resume, sync, settings change). */
    fun refresh() {
        mainHandler.removeCallbacks(debouncedRefresh)
        renderCurrentViewport()
    }

    override fun onViewportChanged() {
        mainHandler.removeCallbacks(debouncedRefresh)
        mainHandler.postDelayed(debouncedRefresh, DEBOUNCE_MS)
    }

    private val debouncedRefresh = Runnable { renderCurrentViewport() }

    private fun renderCurrentViewport() {
        val bbox = Framework.nativeGetVisibleViewport() ?: return
        if (bbox.size != 4) return
        // Guard against the invalid box the engine returns before its first viewport.
        if (!(bbox[0] < bbox[2] && bbox[1] < bbox[3])) return
        renderViewport(bbox[0], bbox[1], bbox[2], bbox[3])
    }

    /**
     * Reads fuel stations and SOS providers inside the viewport box and pushes them
     * to the native layer. Async; call on the main thread. A store read failure
     * is swallowed so a locked/corrupt database never takes the process down.
     */
    private fun renderViewport(minLat: Double, minLon: Double, maxLat: Double, maxLon: Double) {
        val current = ++generation
        val fuelOn = settings.isFuelLayerEnabled()
        val sosOn = settings.isSosLayerEnabled()
        if (!fuelOn && !sosOn) {
            mainHandler.post { if (current == generation) pushToNative(emptyList(), emptyList()) }
            return
        }
        Thread {
            val fuel = if (fuelOn) runCatching { store.fuelInBox(minLat, minLon, maxLat, maxLon) }.getOrDefault(emptyList())
            else emptyList()
            val sos = if (sosOn) runCatching { store.sosInBox(minLat, minLon, maxLat, maxLon) }.getOrDefault(emptyList())
            else emptyList()
            mainHandler.post { if (current == generation) pushToNative(fuel, sos) }
        }.start()
    }

    private fun pushToNative(fuel: List<FuelStation>, sos: List<SosProvider>) {
        val fuelIds = Array(fuel.size) { fuel[it].id }
        val fuelLatlons = DoubleArray(fuel.size * 2)
        fuel.forEachIndexed { i, s ->
            fuelLatlons[2 * i] = s.lat
            fuelLatlons[2 * i + 1] = s.lon
        }

        val sosIds = Array(sos.size) { sos[it].id }
        val sosLatlons = DoubleArray(sos.size * 2)
        val sosKinds = IntArray(sos.size)
        sos.forEachIndexed { i, p ->
            sosLatlons[2 * i] = p.lat
            sosLatlons[2 * i + 1] = p.lon
            sosKinds[i] = p.category.kindOrdinal
        }

        Framework.nativeSetNearbyMarks(fuelIds, fuelLatlons, sosIds, sosLatlons, sosKinds)
    }

    companion object {
        private const val DEBOUNCE_MS = 500L

        /** Bundled snapshot region, painted once at startup (matches HazardRegions.SPAIN). */
        private val SPAIN = doubleArrayOf(27.5, -18.5, 44.5, 4.5)

        /** Current live instance (main thread), so background triggers can reach it. */
        @Volatile
        private var sActive: NearbyMapLayer? = null

        /** Re-renders on the main thread from any thread; no-op when no map is showing. */
        @JvmStatic
        fun requestRefresh() {
            val layer = sActive ?: return
            layer.mainHandler.post { layer.refresh() }
        }
    }
}
