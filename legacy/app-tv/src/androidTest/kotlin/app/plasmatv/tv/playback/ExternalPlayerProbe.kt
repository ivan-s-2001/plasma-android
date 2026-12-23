package app.plasmatv.tv.playback

import android.app.Activity
import android.app.Instrumentation
import android.content.Intent
import android.os.Bundle
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.mutableStateOf
import androidx.room.Room
import androidx.tv.material3.Text
import app.plasmatv.core.model.media.MediaId
import app.plasmatv.core.model.media.MediaType
import app.plasmatv.core.model.torrent.StreamHandle
import app.plasmatv.tv.data.history.HistoryDatabase
import app.plasmatv.tv.data.history.ProgressUpdate
import app.plasmatv.tv.data.history.ResumeDecision
import app.plasmatv.tv.data.history.SourceKey
import app.plasmatv.tv.data.history.Viewing
import app.plasmatv.tv.data.history.WatchHistory
import app.plasmatv.tv.ui.PlasmaTheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking

private const val FIXTURE_URL = "http://example.invalid/video.mkv"
private const val FIXTURE_TYPE = "video/x-matroska"

class ExternalPlayerProbe : Instrumentation() {
    private var liveVlcUrl: String? = null
    override fun onCreate(arguments: Bundle?) {
        liveVlcUrl = arguments?.getString("liveVlc")
        super.onCreate(arguments)
        start()
    }

    override fun onStart() {
        val result = Bundle()
        try {
            val packageName = context.packageName
            val liveVlc = liveVlcUrl
            val installed = runBlocking { installedExternalPlayers(targetContext) }.map { it.packageName }
            check(installed.all { ExternalPlayerProtocol.forPackage(it) != null }) { "Unsupported app listed: $installed" }
            if (liveVlc != null) check("org.videolan.vlc" in installed) { "VLC missing" }
            val launch = checkNotNull(targetContext.packageManager.getLeanbackLaunchIntentForPackage(targetContext.packageName))
            val activity = startActivitySync(launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as ComponentActivity
            if (liveVlc != null) {
                verifyProgress(activity, StreamHandle(liveVlc, 1, FIXTURE_TYPE), "org.videolan.vlc", ExternalPlayerProtocol.VLC, null)
                result.putString("stream", "VLC opened the HTTP fixture at the saved position and returned usable progress.")
                finish(Activity.RESULT_OK, result)
                return
            }
            val returned = mutableStateOf(false)
            val handle = StreamHandle(FIXTURE_URL, 1, FIXTURE_TYPE)
            runOnMainSync {
                activity.setContent {
                    PlasmaTheme {
                        if (returned.value) Text("Returned to Plasma")
                        // «Другой»: Android chooser, which opens this APK directly while it is the only handler on the test AVD.
                        else ExternalPlayback(handle, OTHER_PLAYER, active = true, onReturn = { returned.value = true }, onBuiltIn = {})
                    }
                }
            }
            awaitText("MKV received")
            uiAutomation.executeShellCommand("input keyevent 4").close()
            awaitText("Returned to Plasma")
            val fallback = mutableStateOf(false)
            runOnMainSync {
                activity.setContent {
                    PlasmaTheme {
                        if (fallback.value) Text("Built-in selected")
                        else ExternalPlayback(StreamHandle(FIXTURE_URL, 1, "video/mp4"), packageName, active = true,
                            onReturn = {}, onBuiltIn = { fallback.value = true })
                    }
                }
            }
            awaitText("Смотреть во встроенном плеере")
            uiAutomation.executeShellCommand("input keyevent 23").close()
            awaitText("Built-in selected")
            check(externalStreamUrl(StreamHandle(FIXTURE_URL, 1, FIXTURE_TYPE, mapOf("Authorization" to "synthetic"))) == null)
            check(externalStreamUrl(StreamHandle("http://test@example.invalid/video.mkv", 1, FIXTURE_TYPE)) == null)
            check(externalStreamUrl(StreamHandle("file:///video.mkv", 1, FIXTURE_TYPE)) == null)
            verifyProgress(activity, handle, packageName, ExternalPlayerProtocol.VIMU, "Resume at 60000")
            verifyProgress(activity, StreamHandle("http://example.invalid/vlc.mkv", 1, FIXTURE_TYPE),
                packageName, ExternalPlayerProtocol.VLC, "VLC start 60000")
            verifyProgress(activity, StreamHandle("http://example.invalid/plus.mkv", 1, FIXTURE_TYPE),
                packageName, ExternalPlayerProtocol.JUST_PLUS, "Just+ start 60000")
            // The receiver sets no result for this URL, as VLC does after restarting its own activity.
            verifyProgress(activity, handle, packageName, ExternalPlayerProtocol.VLC, "MKV received", emptyResult = true)
            result.putString("stream", "External launch, fallback, ViMu resume and completion, VLC long result, Just+ callback and empty result passed.")
            finish(Activity.RESULT_OK, result)
        } catch (e: Throwable) {
            result.putString("stream", "ExternalPlayerProbe failed: ${e.message}")
            finish(Activity.RESULT_CANCELED, result)
        }
    }

    private fun verifyProgress(
        activity: ComponentActivity, handle: StreamHandle, packageName: String, protocol: ExternalPlayerProtocol,
        launchMarker: String?, emptyResult: Boolean = false,
    ) {
        val scope = CoroutineScope(Dispatchers.Default)
        val db = Room.inMemoryDatabaseBuilder(targetContext, HistoryDatabase::class.java).build()
        try {
            val history = WatchHistory(db, Dispatchers.IO)
            val movie = MediaId.tmdb(MediaType.MOVIE, 901)
            val source = SourceKey("btih:08ada5a7a6183aae1e09d831df6748d566095a10/1")
            val viewing = Viewing.Movie(movie)
            runBlocking { history.record(ProgressUpdate(viewing, source, "video.mkv", "Probe", 65_000,
                600_000, false, 0, "before-vimu", 1)) }
            val externalHistory = ExternalPlayerHistory(protocol, history, PlaybackTarget(movie, "Probe", source), viewing, "video.mkv", emptyList(), scope)
            val returned = mutableStateOf(false)
            runOnMainSync {
                activity.setContent {
                    PlasmaTheme {
                        if (returned.value) Text("External progress saved")
                        else ExternalPlayback(handle, packageName, active = true,
                            onReturn = { returned.value = true }, onBuiltIn = {}, playbackHistory = externalHistory)
                    }
                }
            }
            if (launchMarker == null) {
                awaitWindow { it.packageName == packageName }
                SystemClock.sleep(5_000)
            } else {
                awaitText(launchMarker)
            }
            uiAutomation.executeShellCommand("input keyevent 4").close()
            awaitText("External progress saved")
            val resume = runBlocking { history.resume(viewing, source) }
            if (launchMarker == null) {
                val progress = runBlocking { db.dao().progress(viewing.key, source.value) }
                check(progress != null && progress.sessionId != "before-vimu" && progress.positionMs >= 60_000) {
                    "VLC returned no usable position"
                }
            } else if (emptyResult) {
                val progress = runBlocking { db.dao().progress(viewing.key, source.value) }
                check(progress?.sessionId == "before-vimu" && progress.positionMs == 65_000L) { "Empty result changed saved progress" }
            } else {
                check(resume == ResumeDecision.Continue(115_000, 0)) { "${protocol.name} result did not update resume" }
            }
            if (protocol == ExternalPlayerProtocol.VIMU) {
                runOnMainSync { returned.value = false }
                awaitText("Resume at 115000")
                uiAutomation.executeShellCommand("input keyevent 4").close()
                awaitText("External progress saved")
                check(runBlocking { db.dao().watched(viewing.key)?.watched == true }) { "ViMu completion did not mark the movie watched" }
            }
        } finally {
            scope.cancel()
            db.close()
        }
    }

    private fun awaitText(expected: String) {
        fun contains(node: AccessibilityNodeInfo?): Boolean =
            node != null && (node.text?.toString() == expected || (0 until node.childCount).any { contains(node.getChild(it)) })
        awaitWindow("UI did not show $expected", ::contains)
    }

    private fun awaitWindow(message: String = "External player did not open", predicate: (AccessibilityNodeInfo) -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + 10_000
        while (SystemClock.elapsedRealtime() < deadline) {
            if (uiAutomation.rootInActiveWindow?.let(predicate) == true) return
            SystemClock.sleep(100)
        }
        error(message)
    }
}
