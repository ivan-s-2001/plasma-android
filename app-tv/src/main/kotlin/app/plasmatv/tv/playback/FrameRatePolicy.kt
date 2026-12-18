package app.plasmatv.tv.playback

import kotlin.math.abs
import kotlin.math.roundToInt

internal data class FrameRateMode(val id: Int, val width: Int, val height: Int, val rate: Float)

// Tight enough to keep 24 separate from 24000/1001, but tolerate rounded display metadata.
internal fun sameFrameRate(a: Float, b: Float): Boolean = abs(a - b) <= 0.005f

/** Keeps the display resolution; prefers seamless modes, then the lowest integer multiple. */
internal fun selectFrameRateMode(modes: List<FrameRateMode>, current: FrameRateMode, rate: Float, seamlessRates: List<Float> = emptyList()): FrameRateMode? {
    if (!rate.isFinite() || rate <= 0) return null
    return modes.filter { mode ->
        val multiple = (mode.rate / rate).roundToInt()
        mode.width == current.width && mode.height == current.height && multiple >= 1 &&
            sameFrameRate(mode.rate, rate * multiple)
    }.minWithOrNull(compareBy<FrameRateMode> { mode -> if (seamlessRates.any { sameFrameRate(it, mode.rate) }) 0 else 1 }.thenBy { it.rate }.thenBy { if (it.id == current.id) 0 else 1 }.thenBy { it.id })
}

internal enum class FrameRatePath { WINDOW, SURFACE, SURFACE_AND_WINDOW, SURFACE_SEAMLESS, SURFACE_ALWAYS }

/** API 30 has no explicit non-seamless Surface request; use the window mode as fallback. */
internal fun frameRatePath(api: Int, seamless: Boolean): FrameRatePath = when {
    api < 30 -> FrameRatePath.WINDOW
    api == 30 -> if (seamless) FrameRatePath.SURFACE else FrameRatePath.SURFACE_AND_WINDOW
    seamless -> FrameRatePath.SURFACE_SEAMLESS
    else -> FrameRatePath.SURFACE_ALWAYS
}

internal interface FrameRatePort {
    fun request(rate: Float, mode: FrameRateMode, path: FrameRatePath)
    fun clearSurface()
    fun restoreWindow()
}

/** Foreground requests shared by Android and JVM tests. Zero means format still pending. */
internal class FrameRateRequests(private val port: FrameRatePort) {
    private var windowChanged = false
    var ownsSurface = false
        private set
    fun apply(enabled: Boolean, rate: Float, mode: FrameRateMode?, path: FrameRatePath) {
        if (!enabled) { stop(); return }
        if (rate == 0f) return
        if (!rate.isFinite() || rate < 0f || mode == null) { stop(); return }
        val needsWindow = path == FrameRatePath.WINDOW || path == FrameRatePath.SURFACE_AND_WINDOW
        if (windowChanged && !needsWindow) port.restoreWindow()
        windowChanged = needsWindow
        ownsSurface = true
        port.request(rate, mode, path)
    }
    fun stop() {
        // Media3 can own a seamless hint even when we never requested a matching mode.
        port.clearSurface()
        ownsSurface = false
        if (windowChanged) { windowChanged = false; port.restoreWindow() }
    }
}
