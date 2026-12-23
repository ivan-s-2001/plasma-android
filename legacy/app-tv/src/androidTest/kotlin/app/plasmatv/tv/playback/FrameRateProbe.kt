package app.plasmatv.tv.playback

import android.app.Activity
import android.app.Instrumentation
import android.content.Intent
import android.os.Bundle
import android.view.SurfaceView
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import android.view.KeyEvent
import android.view.accessibility.AccessibilityNodeInfo
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import kotlinx.coroutines.*

/** Synthetic HTTP fixture; exercises the production Surface/lifecycle adapter on a single-mode AVD. */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class FrameRateProbe : Instrumentation() {
    private var url = "http://10.0.2.2:8574/playback.mkv"
    override fun onCreate(arguments: Bundle?) {
        url = arguments?.getString("url") ?: url
        super.onCreate(arguments)
        start()
    }

    private fun nodes(): List<AccessibilityNodeInfo> = buildList {
        if (android.os.Build.VERSION.SDK_INT >= 34) uiAutomation.clearCache()
        fun visit(node: AccessibilityNodeInfo) {
            add(node)
            repeat(node.childCount) { node.getChild(it)?.let(::visit) }
        }
        uiAutomation.rootInActiveWindow?.let(::visit)
    }

    private fun capture(name: String) {
        val bitmap = checkNotNull(uiAutomation.takeScreenshot())
        try {
            targetContext.cacheDir.resolve(name).outputStream().use {
                check(bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it))
            }
        } finally { bitmap.recycle() }
    }

    override fun onStart() {
        val result = Bundle()
        var player: ExoPlayer? = null
        var afr: FrameRateOutput? = null
        try {
            val intent = checkNotNull(targetContext.packageManager.getLeanbackLaunchIntentForPackage(targetContext.packageName))
            val activity = startActivitySync(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as ComponentActivity
            runBlocking {
                val main = Dispatchers.Main.immediate
                val original = withContext(main) { activity.window.attributes.preferredDisplayModeId }
                val estimatedRate = java.util.concurrent.atomic.AtomicReference<Float?>()
                val estimates = java.util.concurrent.atomic.AtomicInteger()
                withContext(main) {
                    player = ExoPlayer.Builder(activity).build().also {
                        it.setVideoChangeFrameRateStrategy(C.VIDEO_CHANGE_FRAME_RATE_STRATEGY_ONLY_IF_SEAMLESS)
                        it.setVideoFrameMetadataListener(PlaybackFrameRateListener({ true }) { rate ->
                            estimates.incrementAndGet(); estimatedRate.set(rate)
                        })
                    }
                    val view = PlayerView(activity).apply { useController = false; this.player = player }
                    activity.setContentView(view)
                    afr = FrameRateOutput(activity.window).also {
                        it.update(false, 60f)
                        it.bind(view.videoSurfaceView as SurfaceView)
                        it.start()
                    }
                    player!!.setMediaItem(MediaItem.fromUri(url))
                    player!!.prepare()
                    player!!.play()
                }
                withTimeout(30_000) {
                    while (!withContext(main) { player!!.isPlaying && player!!.currentPosition > 1_000 }) delay(100)
                }
                withContext(main) {
                    check(activity.window.attributes.preferredDisplayModeId == 0) { "off changed the window" }
                    check(checkNotNull(player!!.videoFormat).frameRate <= 0f) { "fixture must have unknown Format.frameRate (MKV/TS)" }
                    check(activity.window.attributes.preferredDisplayModeId == 0)
                }
                withTimeout(15_000) { while (estimatedRate.get()?.takeIf { it > 0f } == null) delay(50) }
                withContext(main) {
                    check(estimatedRate.get() == 25f) { "expected estimated 25 fps, got ${estimatedRate.get()}" }
                    player!!.setVideoChangeFrameRateStrategy(C.VIDEO_CHANGE_FRAME_RATE_STRATEGY_OFF)
                    check(!useMedia3FrameRateHint(true, estimatedRate.get()!!))
                    afr!!.update(true, estimatedRate.get()!!) // Single 60-Hz mode: no request.
                }
                delay(3_000)
                withContext(main) {
                    afr!!.update(true, 60f)
                    player!!.seekTo(player!!.currentPosition + 10_000)
                }
                delay(3_000)
                withContext(main) {
                    check(estimates.get() == 1 && estimatedRate.get() == 25f) { "seek changed or repeated the fixed estimate" }
                    check(afr!!.ownsSurface) { "seek released display request" }
                }
                withContext(main) {
                    check(player!!.playerError == null && player!!.currentPosition > 3_000)
                    afr!!.update(true, 60f) // Exercise a valid Surface request, then foreground release.
                    player!!.pause()
                    player!!.play() // Native OFF must not clear or replace the AFR request.
                    check(player!!.videoChangeFrameRateStrategy == C.VIDEO_CHANGE_FRAME_RATE_STRATEGY_OFF)
                    afr!!.update(true, 0f) // Unknown new source stays pending until estimation fails.
                    check(afr!!.ownsSurface && !useMedia3FrameRateHint(true, 0f, afr!!.ownsSurface))
                    check(activity.window.attributes.preferredDisplayModeId == original)
                    afr!!.update(true, 25f) // New source without a mode must clear the previous hint.
                    check(activity.window.attributes.preferredDisplayModeId == original)
                    afr!!.update(true, 60f)
                    afr!!.update(true, -1f) // New unknown-format source releases its predecessor too.
                    check(!afr!!.ownsSurface && useMedia3FrameRateHint(true, -1f, afr!!.ownsSurface))
                    check(activity.window.attributes.preferredDisplayModeId == original)
                    afr!!.update(true, 60f)
                    afr!!.stop()
                    check(activity.window.attributes.preferredDisplayModeId == original)
                    afr!!.start()
                    afr!!.update(false, 60f)
                    check(activity.window.attributes.preferredDisplayModeId == original)
                }
                val bitmap = checkNotNull(uiAutomation.takeScreenshot())
                try {
                    targetContext.cacheDir.resolve("probe-afr.png").outputStream().use {
                        check(bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it))
                    }
                } finally { bitmap.recycle() }
            }
            runBlocking {
                val main = Dispatchers.Main.immediate
                val container = (targetContext.applicationContext as app.plasmatv.tv.PlasmaApp).container
                val before = container.settings.current()
                try {
                    withContext(main) {
                        activity.setContent {
                            val settings by container.settings.settings.collectAsState(initial = before)
                            app.plasmatv.tv.ui.PlasmaTheme {
                                app.plasmatv.tv.ui.settings.SettingsScreen(container, settings, "PLAYBACK")
                            }
                        }
                    }
                    withTimeout(10_000) {
                        while (nodes().none { it.text?.toString() == "Частота кадров" }) delay(100)
                    }
                    delay(500)
                    sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_UP) // auto-pick's entry focus -> AFR row
                    delay(200)
                    check(nodes().any { it.text?.toString() == "Частота кадров" && generateSequence(it) { n -> n.parent }.any { n -> n.isFocused } })
                    capture("probe-afr-settings.png")
                    sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_CENTER)
                    delay(300)
                    capture("probe-afr-options.png")
                    sendKeyDownUpSync(if (before.frameRateAuto) KeyEvent.KEYCODE_DPAD_DOWN else KeyEvent.KEYCODE_DPAD_UP)
                    sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_CENTER)
                    withTimeout(5_000) {
                        while (container.settings.current().frameRateAuto == before.frameRateAuto) delay(100)
                    }
                } finally {
                    container.settings.setAll(mapOf(app.plasmatv.tv.data.SettingKeys.FRAME_RATE_AUTO to before.frameRateAuto.toString()))
                }
            }
            result.putString("stream", "PASS: fixed PTS estimate 25fps; 10s seek preserves request without repeated estimate; Media3 OFF on pause/resume; pending source preserved; exit preference 0; settings D-pad persists\n")
            finish(Activity.RESULT_OK, result)
        } catch (error: Throwable) {
            result.putString("stream", error.stackTraceToString().take(2500))
            finish(Activity.RESULT_CANCELED, result)
        } finally {
            runOnMainSync { afr?.stop(); afr?.bind(null); player?.release() }
        }
    }
}
