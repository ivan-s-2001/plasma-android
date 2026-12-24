package app.plasmatv.tv.playback

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.os.Build
import android.util.Log
import android.view.Surface
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.Window

internal tailrec fun Context.playbackActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.playbackActivity()
    else -> null
}

/** Main-thread foreground owner of a Surface hint and a window preference; no playback errors. */
internal class FrameRateOutput(private val window: Window?) : SurfaceHolder.Callback {
    private var view: SurfaceView? = null
    private var surface: Surface? = null
    private var active = false
    private var enabled = true
    private var rate = 0f
    private var last: Pair<Int, Float>? = null
    private var originalMode = 0
    private var originalRefresh = 0f
    val ownsSurface: Boolean get() = requests.ownsSurface
    private val requests = FrameRateRequests(object : FrameRatePort {
        override fun clearSurface() {
            runCatching {
                if (Build.VERSION.SDK_INT >= 30) surface?.takeIf { it.isValid }?.setFrameRate(0f, Surface.FRAME_RATE_COMPATIBILITY_DEFAULT)
            }
            last = null
        }
        override fun restoreWindow() {
            runCatching {
                window?.let { target ->
                    target.attributes = target.attributes.apply {
                        preferredDisplayModeId = originalMode
                        preferredRefreshRate = originalRefresh
                    }
                }
            }
            Log.i(TAG, "original display preference restored, mode=$originalMode")
        }
        override fun request(rate: Float, mode: FrameRateMode, path: FrameRatePath) = requestMode(rate, mode, path)
    })

    fun bind(next: SurfaceView?) {
        if (view === next) return
        requests.stop()
        view?.holder?.removeCallback(this)
        view = next
        surface = next?.holder?.surface?.takeIf { it.isValid }
        next?.holder?.addCallback(this)
        apply()
    }

    fun start() {
        if (active) return
        originalMode = window?.attributes?.preferredDisplayModeId ?: 0
        originalRefresh = window?.attributes?.preferredRefreshRate ?: 0f
        active = true
        apply()
    }

    fun stop() { active = false; requests.stop(); last = null }
    fun update(auto: Boolean, frameRate: Float) {
        enabled = auto
        rate = frameRate
        if (!auto || !frameRate.isFinite() || frameRate < 0f) { requests.stop(); last = null } else apply()
    }

    private fun apply() {
        if (!active || !enabled || !rate.isFinite() || rate <= 0f) return
        val display = view?.display ?: return
        if (surface?.isValid != true) return
        val key = display.displayId to rate
        if (last == key) return
        last = key
        val current = display.mode
        fun android.view.Display.Mode.value() = FrameRateMode(modeId, physicalWidth, physicalHeight, refreshRate)
        val seamlessRates = listOf(current.refreshRate) +
            if (Build.VERSION.SDK_INT >= 31) current.alternativeRefreshRates.toList() else emptyList()
        val selected = selectFrameRateMode(display.supportedModes.map { it.value() }, current.value(), rate, seamlessRates)
        if (selected == null) {
            Log.i(TAG, "no suitable display mode (нет подходящего режима), fps=$rate")
            requests.apply(enabled, rate, null, FrameRatePath.WINDOW)
            return
        }
        val seamless = seamlessRates.any { sameFrameRate(it, selected.rate) }
        val path = frameRatePath(Build.VERSION.SDK_INT, seamless)
        Log.i(TAG, "mode=${selected.id} ${selected.width}x${selected.height}@${selected.rate}, fps=$rate, path=$path")
        requests.apply(enabled, rate, selected, path)
    }

    private fun requestMode(rate: Float, mode: FrameRateMode, path: FrameRatePath) {
        val output = surface?.takeIf { it.isValid } ?: return
        // A device rejecting an otherwise advertised mode must not fail the stream.
        runCatching {
            if (Build.VERSION.SDK_INT >= 31) {
                output.setFrameRate(rate, Surface.FRAME_RATE_COMPATIBILITY_FIXED_SOURCE, Surface.CHANGE_FRAME_RATE_ONLY_IF_SEAMLESS)
                if (path == FrameRatePath.SURFACE_ALWAYS) {
                    output.setFrameRate(rate, Surface.FRAME_RATE_COMPATIBILITY_FIXED_SOURCE, Surface.CHANGE_FRAME_RATE_ALWAYS)
                }
            } else if (Build.VERSION.SDK_INT >= 30) {
                output.setFrameRate(rate, Surface.FRAME_RATE_COMPATIBILITY_FIXED_SOURCE)
            }
            if (path == FrameRatePath.WINDOW || path == FrameRatePath.SURFACE_AND_WINDOW) {
                window?.let { target -> target.attributes = target.attributes.apply { preferredDisplayModeId = mode.id } }
            }
        }.onFailure { Log.w(TAG, "display request rejected") }
    }

    override fun surfaceCreated(holder: SurfaceHolder) { surface = holder.surface; last = null; apply() }
    override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) { surface = holder.surface; apply() }
    override fun surfaceDestroyed(holder: SurfaceHolder) { requests.stop(); surface = null; last = null }

    private companion object { const val TAG = "PlasmaAFR" }
}
