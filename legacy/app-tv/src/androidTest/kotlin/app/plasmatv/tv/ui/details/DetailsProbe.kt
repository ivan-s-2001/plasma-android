package app.plasmatv.tv.ui.details

import android.app.Activity
import android.app.Instrumentation
import android.content.Intent
import android.graphics.Color
import android.graphics.Rect
import android.os.Bundle
import android.os.SystemClock
import android.view.KeyEvent
import android.view.accessibility.AccessibilityNodeInfo
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.lifecycle.ViewModelStore
import androidx.room.Room
import app.plasmatv.core.model.media.*
import app.plasmatv.design.PlasmaTheme
import app.plasmatv.tv.MainActivity
import app.plasmatv.tv.data.history.*
import app.plasmatv.tv.ui.DetailsViewModel
import app.plasmatv.tv.ui.components.LocalWatchStates
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking

/** Exercises the actual details screen with D-pad input and an in-memory history. */
class DetailsProbe : Instrumentation() {
    override fun onCreate(arguments: Bundle?) { super.onCreate(arguments); start() }

    override fun onStart() {
        val database = Room.inMemoryDatabaseBuilder(targetContext, HistoryDatabase::class.java).build()
        val history = WatchHistory(database, Dispatchers.IO)
        val store = ViewModelStore()
        try {
            val activity = startActivitySync(Intent(targetContext, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as ComponentActivity
            val movie = MediaId.tmdb(MediaType.MOVIE, 991)
            val series = MediaId.tmdb(MediaType.SERIES, 992)
            val episode = EpisodeRef(series, 1, 2)
            val source = SourceKey("btih:08ada5a7a6183aae1e09d831df6748d566095a10/1")
            runBlocking {
                history.record(ProgressUpdate(Viewing.Movie(movie), source, "movie.mkv", "Фильм", 65_000, 300_000, false, 2, "movie", 1))
                history.record(ProgressUpdate(Viewing.Episode(episode), source, "episode.mkv", "Сериал", 65_000, 300_000, false, 2, "episode", 1))
            }

            val short = fixture(movie, "Фильм", "Короткое описание.")
            val long = fixture(series, "Сериал", "Длинное описание для проверки прокрутки и переноса строк. ".repeat(70))
            val active = mutableStateOf(movie)
            val replay = java.util.concurrent.atomic.AtomicReference<Triple<EpisodeRef?, Boolean, Boolean>>()
            runOnMainSync {
                fun model(details: MediaDetails) = DetailsViewModel(details.id, history, flowOf(true), { details }, { season ->
                    (1..2).map { number -> EpisodeSummary(EpisodeRef(details.id, season, number), "Серия $number", null, null, null, null) }
                }).also { store.put(details.id.key, it) }
                val movieVm = model(short)
                val seriesVm = model(long)
                val states = history.observeWatchStates()
                activity.setContent {
                    PlasmaTheme {
                        val watchStates by states.collectAsState(emptyMap())
                        CompositionLocalProvider(LocalWatchStates provides watchStates) {
                            androidx.compose.runtime.key(active.value) {
                                DetailsScreen(
                                    if (active.value == movie) movieVm else seriesVm, {}, {}, {},
                                    onWatch = { ref, fromStart, auto -> replay.set(Triple(ref, fromStart, auto)) },
                                )
                            }
                        }
                    }
                }
            }

            await("movie Primary") { focused("Продолжить · 1:05") }
            check(node("Полностью ›") == null && node("Описание полностью") == null)
            rightToMark()
            key(KeyEvent.KEYCODE_DPAD_CENTER)
            await("film watched, focus stays on mark") {
                focused("Отметить непросмотренным") && node("Смотреть снова") != null && node("Отменить") != null
            }
            runBlocking {
                check(history.resume(Viewing.Movie(movie), source, fromStart = true) == ResumeDecision.FromStart(3))
            }
            key(KeyEvent.KEYCODE_DPAD_CENTER)
            await("film unmarked") { focused("Отметить просмотренным") && node("Продолжить · 1:05") != null }
            key(KeyEvent.KEYCODE_DPAD_DOWN)
            await("short description skipped") { focused("Похожий фильм") }

            runOnMainSync { active.value = series }
            await("series Primary") { focused("Продолжить · С1 Э2") && node("Полностью ›") != null }
            key(KeyEvent.KEYCODE_DPAD_DOWN)
            await("description receives Down") { focused("Описание полностью") }
            key(KeyEvent.KEYCODE_DPAD_DOWN)
            await("seasons follow description") { focused("Сезон 1 · 2 серий") }
            Thread.sleep(250)
            key(KeyEvent.KEYCODE_DPAD_UP)
            await("description receives Up from seasons") { focused("Описание полностью") }
            key(KeyEvent.KEYCODE_DPAD_CENTER)
            await("description sheet opens") { node("Сериал Original · 2026 · 45 мин · 12+") != null }
            repeat(32) { key(KeyEvent.KEYCODE_DPAD_DOWN) }
            await("D-pad scrolls to facts") { node("Студия")?.isVisibleToUser == true }
            key(KeyEvent.KEYCODE_BACK)
            await("Back restores description focus") { focused("Описание полностью") && node("Студия") == null }
            key(KeyEvent.KEYCODE_DPAD_UP)
            await("description Up returns to last action") { focused("Отметить просмотренным") }

            key(KeyEvent.KEYCODE_DPAD_CENTER)
            await("current episode watched") {
                focused("Отметить непросмотренным") && node("Смотреть снова") != null && node("Отменить") != null
            }
            check(runBlocking { database.dao().watched(episodeKey(episode))?.watched } == true)
            check(runBlocking { database.dao().watched(episodeKey(EpisodeRef(series, 1, 1))) } == null)
            val undoButton = generateSequence(node("Отменить")) { it.parent }.firstOrNull { it.isClickable }
            check(undoButton?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true) { "Undo action unavailable" }
            await("Undo restores resume") {
                focused("Отметить просмотренным") && node("Продолжить · С1 Э2") != null && node("Отменить") == null
            }
            check(runBlocking { database.dao().watched(episodeKey(episode))?.watched } == false)

            key(KeyEvent.KEYCODE_DPAD_CENTER)
            await("series marked again") { node("Смотреть снова") != null }
            longOk()
            await("long OK invokes Undo without moving focus") {
                focused("Отметить просмотренным") && node("Продолжить · С1 Э2") != null && node("Отменить") == null
            }
            key(KeyEvent.KEYCODE_DPAD_CENTER)
            await("series marked for replay") { node("Смотреть снова") != null }
            move(KeyEvent.KEYCODE_DPAD_LEFT, "В избранное")
            move(KeyEvent.KEYCODE_DPAD_LEFT, "Другие раздачи")
            move(KeyEvent.KEYCODE_DPAD_LEFT, "Смотреть снова")
            key(KeyEvent.KEYCODE_DPAD_CENTER)
            await("replay requests selected episode from start") { replay.get() == Triple(episode, true, true) }
            await("toast expires with Primary still focused") { node("Отменить") == null && focused("Смотреть снова") }

            // A later change must survive Undo from a stale toast.
            runBlocking {
                val old = history.setWatched(episodeKey(episode), true)
                val newer = history.setWatched(episodeKey(episode), true)
                history.undoWatched(old)
                check(database.dao().watched(episodeKey(episode)) == newer)
            }
            finish(Activity.RESULT_OK, Bundle().apply { putString("result", "PASS: description, sheet, focus, movie/episode marks, undo and replay") })
        } catch (e: Throwable) {
            val line = e.stackTrace.firstOrNull { it.className == DetailsProbe::class.java.name }?.lineNumber
            finish(Activity.RESULT_CANCELED, Bundle().apply { putString("result", "FAIL at line $line: ${e.message}") })
        } finally {
            runOnMainSync { store.clear() }
            database.close()
        }
    }

    private fun fixture(id: MediaId, title: String, overview: String) = MediaDetails(
        MediaSummary(id, title, "$title Original", 2026, overview, listOf("Драма"), null, Artwork(null, null)),
        releaseDate = null, runtimeMinutes = 45, tagline = null, imdbId = null, countries = listOf("Россия"),
        seasons = if (id.type == MediaType.SERIES) listOf(SeasonSummary(1, "Сезон 1", 2, null, null)) else emptyList(),
        recommendations = listOf(MediaSummary(MediaId.tmdb(MediaType.MOVIE, 993), "Похожий фильм", null, null, null, emptyList(), null, Artwork(null, null))),
        studios = listOf("Тестовая студия"), ageRating = "12+",
    )

    private fun rightToMark() {
        move(KeyEvent.KEYCODE_DPAD_RIGHT, "Другие раздачи")
        move(KeyEvent.KEYCODE_DPAD_RIGHT, "В избранное")
        move(KeyEvent.KEYCODE_DPAD_RIGHT, "Отметить просмотренным")
    }

    private fun node(label: String) = find(uiAutomation.rootInActiveWindow, label)
    private fun focused(label: String): Boolean {
        val root = uiAutomation.rootInActiveWindow
        if (find(root?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT), label) != null) return true
        val candidate = find(root, label) ?: return false
        if (candidate.isFocused) return true
        if (label != "В избранное" && !label.startsWith("Отметить ")) return false

        // Target TV can omit input focus for icon-only buttons from the accessibility window.
        // Their white focus fill is visible away from the glyph.
        val bounds = Rect().also(candidate::getBoundsInScreen)
        val bitmap = uiAutomation.takeScreenshot() ?: return false
        try {
            val x = bounds.left + bounds.width() / 5
            val y = bounds.centerY()
            if (x !in 0 until bitmap.width || y !in 0 until bitmap.height) return false
            val color = bitmap.getPixel(x, y)
            return Color.red(color) > 244 && Color.green(color) > 244 && Color.blue(color) > 244
        } finally {
            bitmap.recycle()
        }
    }

    private fun find(root: AccessibilityNodeInfo?, label: String): AccessibilityNodeInfo? {
        if (root == null) return null
        if (root.text?.toString() == label || root.contentDescription?.toString() == label) return root
        repeat(root.childCount) { find(root.getChild(it), label)?.let { return it } }
        return null
    }

    private fun move(code: Int, target: String) {
        key(code)
        await("D-pad focus reaches $target") { focused(target) }
    }

    private fun key(code: Int) {
        sendKeyDownUpSync(code)
        waitForIdleSync()
    }

    private fun longOk() {
        val downTime = SystemClock.uptimeMillis()
        val ok = KeyEvent.KEYCODE_DPAD_CENTER
        sendKeySync(KeyEvent(downTime, downTime, KeyEvent.ACTION_DOWN, ok, 0))
        sendKeySync(KeyEvent(downTime, SystemClock.uptimeMillis(), KeyEvent.ACTION_DOWN, ok, 1))
        sendKeySync(KeyEvent(downTime, SystemClock.uptimeMillis(), KeyEvent.ACTION_UP, ok, 0))
        waitForIdleSync()
    }

    private fun await(step: String, condition: () -> Boolean) {
        val deadline = SystemClock.uptimeMillis() + 7_000
        while (SystemClock.uptimeMillis() < deadline) {
            if (condition()) return
            Thread.sleep(50)
        }
        val root = uiAutomation.rootInActiveWindow
        val focused = root?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
        error("$step (focus: ${focused?.text ?: focused?.contentDescription}, mark: " +
            "${find(root, "Отметить просмотренным")?.isFocused}, description: ${find(root, "Описание полностью")?.isFocused})")
    }
}
