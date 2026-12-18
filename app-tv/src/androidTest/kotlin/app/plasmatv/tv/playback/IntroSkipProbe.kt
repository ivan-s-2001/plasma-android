package app.plasmatv.tv.playback

import android.app.Activity
import android.app.Instrumentation
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.view.InputDevice
import android.view.KeyEvent
import android.view.accessibility.AccessibilityNodeInfo
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import app.plasmatv.core.model.media.*
import app.plasmatv.core.model.source.*
import app.plasmatv.core.model.torrent.*
import app.plasmatv.tv.data.history.HistoryDatabase
import app.plasmatv.tv.data.history.SourceKey
import app.plasmatv.tv.data.history.WatchHistory
import app.plasmatv.tv.ui.PlasmaTheme
import app.plasmatv.tv.ui.files.TorrentSelection
import app.plasmatv.tv.ui.files.TorrentSelectionState
import app.plasmatv.tv.ui.profile.ProfileText
import java.time.Instant
import kotlin.time.Duration
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.MutableStateFlow
import okhttp3.OkHttpClient

/**
 * Runs the production screen and HTTP MKV metadata path with D-pad input. Needs `opening.mkv`
 * (120 s, chapter «Opening» 0:30–1:30) on the host port 8027. All scenarios run and report one line
 * each; `-e scenario <name>` runs a single one.
 */
@androidx.annotation.OptIn(UnstableApi::class)
class IntroSkipProbe : Instrumentation() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var only: String? = null
    private lateinit var activity: ComponentActivity
    private var exits = 0

    override fun onCreate(arguments: Bundle?) {
        super.onCreate(arguments)
        only = arguments?.getString("scenario")
        start()
    }

    private val scenarios: List<Pair<String, suspend Run.() -> Unit>> = listOf(
        // Hidden panel: the button takes focus; after it goes, Play has focus and OK, OK pauses.
        "skip" to {
            showOffer()
            awaitFocus(SKIP)
            shot()
            press(KeyEvent.KEYCODE_DPAD_CENTER)
            check(position() >= 90_000) { "OK did not skip: ${position()}" }
            awaitGone()
            awaitPlaying()
            awaitFocus(PAUSE)
            okOkPauses()
            check(position() >= 90_000) { "Jumped back after the skip: ${position()}" }
        },
        "back" to {
            showOffer()
            awaitFocus(SKIP)
            press(KeyEvent.KEYCODE_BACK)
            awaitGone()
            check(exits == 0) { "Back left playback" }
            check(position() < 45_000) { "Back skipped: ${position()}" }
            awaitFocus(PAUSE)
            okOkPauses()
            assertNoRepeat()
        },
        "timeout" to {
            showOffer()
            awaitFocus(SKIP)
            awaitGone()
            check(position() in 30_000..87_000) { "Playback jumped at timeout: ${position()}" }
            awaitFocus(PAUSE)
            okOkPauses()
            assertNoRepeat()
        },
        // The panel was hidden with focus left on the seek bar: arrows must not rewind afterwards.
        "hidden-seek-bar" to {
            press(KeyEvent.KEYCODE_DPAD_CENTER)
            press(KeyEvent.KEYCODE_DPAD_UP)
            delay(6_500)
            showOffer()
            awaitFocus(SKIP)
            awaitGone()
            val before = position()
            press(KeyEvent.KEYCODE_DPAD_LEFT)
            press(KeyEvent.KEYCODE_DPAD_LEFT)
            delay(1_500)
            check(position() >= before) { "Arrows rewound: $before -> ${position()}" }
            awaitFocus(PAUSE)
            press(KeyEvent.KEYCODE_DPAD_CENTER)
            check(!playWhenReady()) { "OK did not pause" }
        },
        // Open panel: focus stays on its control and returns there from the button.
        "panel-timeout" to {
            offerOverPanel()
            awaitGone()
            awaitFocus(REPLAY)
        },
        "panel-back" to {
            offerOverPanel()
            press(KeyEvent.KEYCODE_BACK)
            awaitGone()
            check(exits == 0) { "Back left playback" }
            awaitFocus(REPLAY)
        },
        "panel-skip" to {
            offerOverPanel()
            press(KeyEvent.KEYCODE_DPAD_CENTER)
            check(position() >= 90_000) { "OK did not skip: ${position()}" }
            awaitGone()
            delay(1_000)
            awaitFocus(REPLAY)
        },
        // 12 s in the background are not part of the 8 s of the offer.
        "background" to {
            showOffer()
            delay(2_000)
            val old = player
            withContext(Dispatchers.Main) { check(activity.moveTaskToBack(true)) }
            delay(12_000)
            check(!foreground().contains(targetContext.packageName)) { "App did not go to the background" }
            shell("am start -a android.intent.action.MAIN -c android.intent.category.LEANBACK_LAUNCHER -f 0x10200000 " +
                "-n ${activity.componentName.flattenToString()}")
            player = awaitPlayer(not = old)
            awaitPlaying()
            delay(1_000)
            check(offerShown()) { "Offer spent its time in the background" }
            awaitGone()
            awaitFocus(PAUSE)
        },
    )

    override fun onStart() {
        val db = HistoryDatabase.open(targetContext, "intro-probe.db")
        val report = StringBuilder()
        var failed = 0
        try {
            activity = startActivitySync(checkNotNull(targetContext.packageManager.getLeanbackLaunchIntentForPackage(targetContext.packageName))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as ComponentActivity
            val history = WatchHistory(db, Dispatchers.IO)
            val subtitles = SubtitleFetcher(OkHttpClient(), Dispatchers.IO, targetContext.cacheDir.resolve("intro-probe"))
            val selected = scenarios.withIndex().filter { only == null || it.value.first == only }
            check(selected.isNotEmpty()) { "Unknown scenario $only" }
            runBlocking {
                for ((index, scenario) in selected) {
                    val (name, body) = scenario
                    var selection: TorrentSelection? = null
                    try {
                        exits = 0
                        val release = Release(27 + index, listOf(1))
                        val engine = ProbeEngine("http://10.0.2.2:8027/opening.mkv", listOf(release))
                        val current = TorrentSelection(scope, TorrentSessionHolder(scope)) { engine }.also { selection = it }
                        withContext(Dispatchers.Main) { current.select(release.source, preferredFile = release.files.first().id) }
                        val ready = withTimeout(15_000) { current.state.first { it is TorrentSelectionState.Ready } } as TorrentSelectionState.Ready
                        // One movie per scenario: saved progress of one must not reach the next.
                        val media = MediaId.tmdb(MediaType.MOVIE, 999_999_027L + index)
                        val details = MediaDetails(MediaSummary(media, "Проба заставки", null, null, null, emptyList(), null, Artwork(null, null)),
                            null, 2, null, null, emptyList(), emptyList())
                        val library = PlaybackLibrary(media, history, { details }, { emptyList() }, { listOf(release.source) }, { null }, text = ProfileText(targetContext))
                        withContext(Dispatchers.Main) {
                            activity.setContent { PlasmaTheme {
                                PlaybackScreen(ready, PlaybackTarget(media, "Самое длинное русское название пробной серии с заставкой",
                                    SourceKey.torrent(release.hash, ready.file.id)), history, subtitles, scope, current, library,
                                    AutoPickPreferences(), null, {}, {}, { exits++ })
                            } }
                        }
                        val run = Run(awaitPlayer(not = null))
                        run.awaitPlaying()
                        delay(6_000) // The start panel hides after 5 s of playback.
                        run.body()
                        check(exits == 0) { "onExit called $exits times" }
                        report.appendLine("PASS $name")
                    } catch (error: Throwable) {
                        failed++
                        report.appendLine("FAIL $name: ${error.message}")
                    } finally {
                        withContext(Dispatchers.Main) { activity.setContent { }; selection?.clear() }
                        delay(500) // Dispose the old AndroidView before looking up the next player.
                    }
                }
            }
            report.appendLine(if (failed == 0) "PASS all ${selected.size}" else "FAILED $failed of ${selected.size}")
        } catch (error: Throwable) {
            failed++
            report.appendLine(error.stackTraceToString().take(3000))
        } finally { scope.cancel(); db.close(); targetContext.deleteDatabase("intro-probe.db") }
        finish(if (failed == 0) Activity.RESULT_OK else Activity.RESULT_CANCELED, Bundle().apply { putString("stream", report.toString()) })
    }

    private inner class Run(var player: ExoPlayer) {
        suspend fun position() = withContext(Dispatchers.Main) { player.currentPosition }
        suspend fun playWhenReady() = withContext(Dispatchers.Main) { player.playWhenReady }
        suspend fun seek(positionMs: Long) = withContext(Dispatchers.Main) { player.seekTo(positionMs) }
        suspend fun awaitPlaying() = withTimeout(20_000) { while (!withContext(Dispatchers.Main) { player.isPlaying }) delay(100) }
        fun offerShown() = nodes().any { it.text?.toString() == SKIP }
        suspend fun awaitOffer() = withTimeout(12_000) { while (!offerShown()) delay(100) }
        /** 8 s of display plus the 1 Hz ticker. */
        suspend fun awaitGone() {
            checkNotNull(withTimeoutOrNull(13_000) { while (offerShown()) delay(100) }) { "Offer did not go away" }
            delay(600)
        }

        suspend fun showOffer() {
            seek(28_000)
            awaitOffer()
            check(position() in 30_000..38_000) { "Offer at ${position()}" }
        }

        /** Pauses with the panel open, focuses «Назад 10 с», lets the offer appear and walks up to it. */
        suspend fun offerOverPanel() {
            press(KeyEvent.KEYCODE_DPAD_CENTER)
            press(KeyEvent.KEYCODE_DPAD_CENTER)
            check(!playWhenReady()) { "Setup: not paused" }
            press(KeyEvent.KEYCODE_DPAD_RIGHT)
            awaitFocus(REPLAY)
            seek(31_000)
            awaitOffer()
            delay(600)
            awaitFocus(REPLAY) // The open panel keeps focus.
            press(KeyEvent.KEYCODE_DPAD_UP)
            press(KeyEvent.KEYCODE_DPAD_UP)
            awaitFocus(SKIP)
        }

        /** The first OK reveals the hidden panel, the second reaches the focused Play. */
        suspend fun okOkPauses() {
            press(KeyEvent.KEYCODE_DPAD_CENTER)
            press(KeyEvent.KEYCODE_DPAD_CENTER)
            check(!playWhenReady()) { "OK, OK did not pause" }
        }

        suspend fun assertNoRepeat() {
            seek(35_000)
            delay(1_500)
            check(!offerShown()) { "Offer repeated after seek" }
        }

        /** The focused node, found by input focus, must carry [label] in its own subtree and nothing else. */
        suspend fun awaitFocus(label: String) {
            var seen = emptyList<List<String>>()
            val found = withTimeoutOrNull(3_000) {
                while (true) {
                    seen = nodes().filter { node -> node.isFocused && subtree(node).none { it !== node && it.isFocused } }
                        .map { node -> subtree(node).mapNotNull { (it.text ?: it.contentDescription)?.toString() }.filter { it != "10" }.distinct() }
                    if (seen.singleOrNull() == listOf(label)) break
                    delay(100)
                }
            }
            checkNotNull(found) { "Focus not on «$label», focused: $seen" }
        }

        suspend fun shot() {
            uiAutomation.takeScreenshot().let { bitmap ->
                targetContext.getExternalFilesDir(null)!!.resolve("a27-intro.png").outputStream().use {
                    bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it)
                }
                bitmap.recycle()
            }
        }

        suspend fun press(code: Int) {
            check(foreground().contains(targetContext.packageName)) { "App not in foreground" }
            val down = SystemClock.uptimeMillis()
            fun event(action: Int) = KeyEvent(down, SystemClock.uptimeMillis(), action, code, 0, 0, 0, 0, 0, InputDevice.SOURCE_DPAD)
            sendKeySync(event(KeyEvent.ACTION_DOWN))
            delay(80)
            sendKeySync(event(KeyEvent.ACTION_UP))
            delay(600)
        }
    }

    private suspend fun awaitPlayer(not: ExoPlayer?): ExoPlayer = withTimeout(25_000) {
        var found: ExoPlayer? = null
        while (found == null || found === not) {
            delay(100)
            withContext(Dispatchers.Main) {
                fun find(view: android.view.View): ExoPlayer? {
                    if (view is PlayerView) return view.player as? ExoPlayer
                    if (view is android.view.ViewGroup) for (i in 0 until view.childCount) find(view.getChildAt(i))?.let { return it }
                    return null
                }
                found = find(activity.window.decorView)
            }
        }
        checkNotNull(found)
    }

    private fun shell(command: String): String = android.os.ParcelFileDescriptor.AutoCloseInputStream(
        uiAutomation.executeShellCommand(command)).bufferedReader().use { it.readText() }

    private fun foreground(): String = shell("dumpsys activity activities").lineSequence()
        .firstOrNull { it.contains("mResumedActivity") || it.contains("topResumedActivity=") || it.contains("Resumed: ActivityRecord") }.orEmpty()

    private fun subtree(node: AccessibilityNodeInfo): List<AccessibilityNodeInfo> {
        val all = mutableListOf<AccessibilityNodeInfo>()
        fun visit(next: AccessibilityNodeInfo) { all += next; for (i in 0 until next.childCount) next.getChild(i)?.let(::visit) }
        visit(node)
        return all
    }

    private fun nodes(): List<AccessibilityNodeInfo> {
        // Without a cache reset the tree may be stale; the call exists from API 34.
        if (Build.VERSION.SDK_INT >= 34) uiAutomation.clearCache()
        return uiAutomation.rootInActiveWindow?.let(::subtree).orEmpty()
    }

    private companion object {
        const val SKIP = "Пропустить заставку"
        const val PAUSE = "Пауза"
        const val REPLAY = "Назад 10 с"
    }

    private class Release(number: Int, episodes: List<Int>, val slow: Boolean = false, val broken: Boolean = false) {
        val hash = checkNotNull(InfoHash.parse(number.toString(16).padStart(40, '0')))
        val source = SourceCandidate(ProviderId("switch-probe"), hash.hex, "Пробная раздача $number", listOf("probe"),
            TorrentLocator.Magnet("magnet:?xt=urn:btih:${hash.hex}", hash), null, 10_000_000, 5, null, Instant.EPOCH,
            null, null, emptySet(), null, null, emptyList(), emptyList(), setOf(1), emptySet(), null)
        val files = episodes.map { TorrentFile(TorrentFileId(it), "Probe.S01E${it.toString().padStart(2, '0')}.mp4", 2_000_000) }
    }

    private class ProbeEngine(private val url: String, releases: List<Release>) : TorrentEngine {
        private val releases = releases.associateBy { it.hash }
        val active = mutableSetOf<InfoHash>()
        var peak = 0
            private set

        override suspend fun probe() = "probe"

        override suspend fun open(locator: TorrentLocator): TorrentSession {
            val release = releases.getValue(checkNotNull(locator.infoHash))
            check(active.add(release.hash))
            peak = maxOf(peak, active.size)
            return object : TorrentSession {
                override val infoHash = release.hash

                override suspend fun awaitMetadata(timeout: Duration): TorrentMetadata {
                    if (release.slow) awaitCancellation()
                    return TorrentMetadata(infoHash, null, release.files)
                }

                override suspend fun prepare(fileId: TorrentFileId): StreamHandle =
                    StreamHandle(if (release.broken) "$url.invalid" else url, 2_000_000, "video/mp4")

                override suspend fun stats() = TorrentStats(TorrentState.WORKING, 5, 5, 5, 2_000_000.0, null)

                override suspend fun close() { check(active.remove(infoHash)) }
            }
        }
    }
}
