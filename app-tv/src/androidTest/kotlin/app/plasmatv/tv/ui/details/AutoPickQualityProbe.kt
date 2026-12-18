package app.plasmatv.tv.ui.details

import android.app.Activity
import android.app.Instrumentation
import android.content.Intent
import android.graphics.Bitmap
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.view.KeyEvent
import android.view.accessibility.AccessibilityNodeInfo
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.tv.material3.Text
import app.plasmatv.core.model.media.*
import app.plasmatv.core.model.source.*
import app.plasmatv.design.Button
import app.plasmatv.design.LocalUiLanguage
import app.plasmatv.tv.MainActivity
import app.plasmatv.tv.R
import app.plasmatv.tv.playback.PreparePhase
import app.plasmatv.tv.playback.PreparingView
import app.plasmatv.tv.ui.PlasmaTheme
import app.plasmatv.tv.ui.profile.rememberProfileText
import app.plasmatv.tv.ui.AutoRun
import app.plasmatv.tv.ui.sources.AutoPickFailed
import java.io.File
import java.time.Instant
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.launch

/** Runs the normal Watch picker and preparation view with an offline release search. */
class AutoPickQualityProbe : Instrumentation() {
    private var showFailure = false
    private var language = "ru-RU"

    override fun onCreate(arguments: Bundle?) {
        super.onCreate(arguments)
        language = arguments?.getString("language") ?: language
        showFailure = arguments?.getString("mode") == "failure"
        start()
    }

    override fun onStart() {
        val result = Bundle()
        var activity: ComponentActivity? = null
        val outcome = try {
            val screen = startActivitySync(Intent(targetContext, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as ComponentActivity
            activity = screen
            val summary = MediaSummary(MediaId.tmdb(MediaType.MOVIE, 1),
                "Очень длинное русское название фильма для проверки экрана подготовки",
                null, 2009, null, emptyList(), null, Artwork(null, null))
            val details = MediaDetails(summary, null, 108, null, null, emptyList(), emptyList())
            val hash = InfoHash.parse("0123456789abcdef0123456789abcdef01234567")!!
            val fullHd = SourceCandidate(ProviderId("fixture"), hash.hex, "Фильм WEB-DL 1080p Дубляж",
                emptyList(), TorrentLocator.Magnet("magnet:?xt=urn:btih:${hash.hex}", hash), null,
                8_000_000_000L, 50, 0, Instant.EPOCH, null,
                Detected(VideoResolution.FULL_HD, AttributeSource.TITLE),
                emptySet(), null, null, emptyList(), emptyList(), emptySet(), emptySet(), null)
            val picker = WatchPickSearch({ _, _ -> listOf(fullHd) }, { TvCapabilities(emptySet(), setOf(VideoCodec.H264)) })
            val prefs = AutoPickPreferences(qualities = setOf(VideoResolution.UHD_4K), minSeeders = if (showFailure) 100 else 5)
            val actionLabel = if (language == "en-US") "Watch" else "Смотреть"
            runOnMainSync {
                screen.setContent {
                    CompositionLocalProvider(LocalUiLanguage provides language) {
                        PlasmaTheme {
                            val pick by picker.state.collectAsState()
                            val scope = rememberCoroutineScope()
                            val focus = remember { FocusRequester() }
                            val text = rememberProfileText()
                            val selected = pick as? WatchPick.Picked
                            val failed = pick as? WatchPick.Failed
                            if (failed != null) {
                                AutoPickFailed(AutoRun.Failed(failed.reason, pick = failed), null, details, {}, {}, {})
                            } else if (selected == null) {
                                Button(onClick = { scope.launch { picker.run(Unit, true, prefs, details, null) } },
                                    modifier = Modifier.focusRequester(focus)) {
                                    Text(actionLabel)
                                }
                                LaunchedEffect(Unit) { focus.requestFocus() }
                            } else {
                                PreparingView(summary.title, text(R.string.rel_picked, pickSummary(selected.ranked.first(), selected.preferences, text)),
                                    PreparePhase.METADATA, null, null, null, {}, null)
                            }
                        }
                    }
                }
            }
            awaitText(actionLabel)
            sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_CENTER)
            val expected = if (showFailure) {
                if (language == "en-US") "Matching releases have fewer than 100 seeders"
                else "Подходящие раздачи есть, но у них меньше 100 сидов"
            } else if (language == "en-US") "Picked: 1080p" else "Подобрано: 1080p"
            awaitText(expected)
            if (showFailure) check(picker.state.value is WatchPick.Failed)
            else check((picker.state.value as WatchPick.Picked).ranked.first() == fullHd)
            if (Build.VERSION.SDK_INT >= 29) {
                val frame = CountDownLatch(1)
                runOnMainSync {
                    val view = screen.window.decorView
                    view.viewTreeObserver.registerFrameCommitCallback { frame.countDown() }
                    view.invalidate()
                }
                check(frame.await(5, TimeUnit.SECONDS)) { "No preparation frame was committed" }
            }
            val scenario = if (showFailure) "failure" else "watch"
            val name = "autopick-$scenario-$language.png"
            File(targetContext.filesDir, name).outputStream().use {
                check(uiAutomation.takeScreenshot().compress(Bitmap.CompressFormat.PNG, 100, it))
            }
            result.putString("passed", "$expected ($name)")
            Activity.RESULT_OK
        } catch (e: Throwable) {
            result.putString("failure", e.stackTraceToString())
            Activity.RESULT_CANCELED
        } finally {
            activity?.let { runOnMainSync { it.finish() } }
        }
        finish(outcome, result)
    }

    private fun awaitText(expected: String) {
        fun contains(node: AccessibilityNodeInfo?): Boolean = node != null &&
            (node.text?.startsWith(expected) == true || (0 until node.childCount).any { contains(node.getChild(it)) })
        val deadline = SystemClock.uptimeMillis() + 5_000
        while (SystemClock.uptimeMillis() < deadline) {
            if (Build.VERSION.SDK_INT >= 34) uiAutomation.clearCache()
            if (contains(uiAutomation.rootInActiveWindow)) return
            SystemClock.sleep(50)
        }
        error("Missing visible text: $expected")
    }
}
