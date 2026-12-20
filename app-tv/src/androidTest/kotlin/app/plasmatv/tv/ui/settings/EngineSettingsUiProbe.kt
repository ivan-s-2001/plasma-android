package app.plasmatv.tv.ui.settings

import android.app.Activity
import android.app.Instrumentation
import android.content.Intent
import android.graphics.Bitmap
import android.os.Bundle
import android.os.SystemClock
import android.view.KeyEvent
import android.view.accessibility.AccessibilityNodeInfo
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.ui.Modifier
import app.plasmatv.core.model.media.MediaId
import app.plasmatv.core.model.source.InfoHash
import app.plasmatv.core.model.source.ProviderId
import app.plasmatv.core.model.source.SourceCandidate
import app.plasmatv.core.model.source.TorrentLocator
import app.plasmatv.core.model.torrent.*
import app.plasmatv.design.PlasmaColors
import app.plasmatv.tv.PlasmaApp
import app.plasmatv.tv.data.EngineSettings
import app.plasmatv.tv.data.PlayerBuffer
import app.plasmatv.tv.data.SettingKeys
import app.plasmatv.tv.data.history.SourceKey
import app.plasmatv.tv.playback.PlaybackController
import app.plasmatv.tv.playback.PlaybackTarget
import app.plasmatv.tv.remote.ActivePlaybackRegistry
import app.plasmatv.tv.ui.PlasmaTheme
import app.plasmatv.tv.ui.files.TorrentSelectionState
import java.io.File
import java.time.Instant
import kotlin.time.Duration
import kotlinx.coroutines.runBlocking

/**
 * Remote-control walk through «Параметры движка» and «Буфер» on the real settings screen: asserts the focused
 * node after the keys and the stored values, saves screenshots to `files/engine-ui/`. Changes the engine and
 * buffer settings of the installed debug app and resets them to the defaults: a disposable emulator only.
 */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class EngineSettingsUiProbe : Instrumentation() {
    private lateinit var activity: ComponentActivity
    private lateinit var shots: File
    private val passed = mutableListOf<String>()
    private val container get() = (targetContext.applicationContext as PlasmaApp).container

    override fun onCreate(arguments: Bundle?) { super.onCreate(arguments); start() }

    override fun onStart() {
        val result = Bundle()
        try {
            shots = File(targetContext.filesDir, "engine-ui").apply { deleteRecursively(); mkdirs() }
            // The activity first: it waits until the application container exists.
            activity = startActivitySync(Intent(targetContext, app.plasmatv.tv.MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as ComponentActivity
            waitForIdleSync()
            // The first query connects accessibility; Compose publishes its tree only after that.
            root()
            settle(1_000)
            reset()
            engine()
            busy()
            longTitle()
            buffer()
            reset()
            result.putString("passed", passed.joinToString("\n"))
            result.putInt("count", passed.size)
            runOnMainSync { activity.finish() }
            finish(Activity.RESULT_OK, result)
        } catch (e: Throwable) {
            runCatching { shot("failure") }
            result.putString("passed", passed.joinToString("\n"))
            result.putString("failure", e.stackTraceToString())
            finish(Activity.RESULT_CANCELED, result)
        }
    }

    private fun reset() = runBlocking {
        container.settings.setAll(EngineSettings().let {
            mapOf(SettingKeys.ENGINE_MODE to "embedded", SettingKeys.ENGINE_PORT to "51413",
                SettingKeys.ENGINE_MAPPING to "true", SettingKeys.ENGINE_CACHE to it.cacheMiB.toString(),
                SettingKeys.ENGINE_UPLOAD to it.upload.toString())
        } + PlayerBuffer().stored() + mapOf(SettingKeys.PLAYER_PACKAGE to ""))
    }

    private fun stored() = runBlocking { container.settings.current() }

    private fun show(section: String?) {
        runOnMainSync { activity.setContent { } }
        settle()
        runOnMainSync {
            activity.setContent {
                PlasmaTheme {
                    val settings by container.settings.settings.collectAsState(initial = null)
                    Box(Modifier.fillMaxSize().background(PlasmaColors.Bg)) {
                        key(section) { SettingsScreen(container, settings, initialSection = section) }
                    }
                }
            }
        }
        settle(1_500)
    }

    private fun engine() {
        show(null)
        down(3)
        focus("Торрент", "section list")
        sees("Встроенный", "list names the engine")
        right()
        down()
        focus("Параметры движка", "section row")
        sees("Кеш 256 МиБ · отдача без лимита", "summary")
        shot("engine-entry")
        ok()
        focus("256 МиБ", "page opens on the chosen cache size")
        sees("Изменения применятся при следующем запуске раздачи", "idle note")
        shot("engine-page")
        right(); focus("512 МиБ", "next size")
        right(); focus("512 МиБ", "right stops at the last size")
        ok()
        check(stored().engine.cacheMiB == 512) { "512 MiB not stored" }
        // No profile row between the cache card and «Отдача» (owner decision 2026-12-20).
        down(); focus("Отдача", "down lands on upload, the removed profile row is gone")
        ok()
        check(!stored().engine.upload) { "upload off not stored" }
        sees("Выключена", "upload state")
        down(); focus("Порт BitTorrent", "port")
        down(); focus("Проброс порта UPnP / NAT-PMP", "mapping")
        shot("engine-page-bottom")
        ok()
        check(!stored().enginePortMapping) { "mapping off not stored" }
        up(3); focus("512 МиБ", "up lands on the chosen size without the removed row")
        sees("Изменения применятся при следующем запуске раздачи", "back on the first group the page returns to its top")
        left(); left(); focus("128 МиБ", "left moves along the sizes")
        ok()
        check(stored().engine.cacheMiB == 128) { "128 MiB not stored" }
        left(); focus("Торрент", "left from the first size returns to the section")
        right()
        sees("Параметры движка", "the page stays open")
        back()
        focus("Параметры движка", "Back returns to the row that opened the page")
        sees("Кеш 128 МиБ · отдача выключена", "summary follows")
        back(); focus("Торрент", "second Back returns to the section list")
    }

    private fun busy() {
        val hash = requireNotNull(InfoHash.parse("c".repeat(40)))
        val engine = object : TorrentEngine {
            override suspend fun probe() = "probe"
            override suspend fun open(locator: TorrentLocator) = object : TorrentSession {
                override val infoHash = hash
                override suspend fun awaitMetadata(timeout: Duration): TorrentMetadata = error("unused")
                override suspend fun prepare(fileId: TorrentFileId): app.plasmatv.core.model.torrent.StreamHandle = error("unused")
                override suspend fun stats(): TorrentStats = error("unused")
                override suspend fun close() = Unit
            }
        }
        val session = runBlocking { container.torrentSessions.open(engine, TorrentLocator.Magnet("magnet:?xt=urn:btih:${hash.hex}", hash)) }
        try {
            show(null)
            down(3); right(); down(); ok()
            focus("128 МиБ", "page with an open torrent keeps the usual focus")
            sees("Идёт раздача — изменения применятся после просмотра", "busy note")
            shot("engine-busy")
        } finally {
            runBlocking { container.torrentSessions.release(session).join() }
        }
        settle()
        sees("Изменения применятся при следующем запуске раздачи", "note returns to idle")
    }

    /**
     * The longest Russian title of the mockup: the note keeps one line and cuts it. The frame is the real
     * settings screen, not the page alone: the busy note names the playing title from the active-playback
     * registry, and the page opens on the chosen cache size with visible focus.
     */
    private fun longTitle() {
        val title = "Доктор Стрейнджлав, или Как я научился не волноваться и полюбил атомную бомбу"
        val hash = requireNotNull(InfoHash.parse("c".repeat(40)))
        val engine = object : TorrentEngine {
            override suspend fun probe() = "probe"
            override suspend fun open(locator: TorrentLocator) = object : TorrentSession {
                override val infoHash = hash
                override suspend fun awaitMetadata(timeout: Duration): TorrentMetadata = error("unused")
                override suspend fun prepare(fileId: TorrentFileId): StreamHandle = error("unused")
                override suspend fun stats(): TorrentStats = error("unused")
                override suspend fun close() = Unit
            }
        }
        val session = runBlocking { container.torrentSessions.open(engine, TorrentLocator.Magnet("magnet:?xt=urn:btih:${hash.hex}", hash)) }
        // The busy note takes the title from the registry; the controller is registered but never started.
        val file = TorrentFile(TorrentFileId(1), "long-title.mkv", 1L)
        val source = SourceCandidate(ProviderId("probe"), "probe", "Проба", emptyList(),
            TorrentLocator.Magnet("magnet:?xt=urn:btih:${hash.hex}", hash),
            null, null, null, null, Instant.now(), null, null, emptySet(), null, null,
            emptyList(), emptyList(), emptySet(), emptySet(), null)
        val ready = TorrentSelectionState.Ready(
            TorrentSelectionState.Files(source, TorrentMetadata(hash, "Проба", listOf(file))),
            file, StreamHandle("file:///long-title.mkv", 1L, "video/x-matroska"))
        val media = MediaId.parse("tmdb:movie:1")!!
        val controller = PlaybackController(targetContext, ready, PlaybackTarget(media, "Проба", SourceKey.torrent(hash, file.id)),
            container.history.forPlayback(), container.subtitleFetcher, container.appScope)
        val entry = ActivePlaybackRegistry.Entry(controller, media, title, { controller.close() }, { false })
        runOnMainSync { container.activePlayback.register(entry) }
        try {
            show(null)
            down(3); right(); down(); ok()
            focus("128 МиБ", "page opens on the chosen cache size")
            sees("Идёт раздача — изменения применятся после просмотра", "busy note")
            sees("«$title»", "long title in the busy note")
            sees("Воспроизведение", "section menu is on screen")
            shot("engine-busy-long-title")
        } finally {
            runOnMainSync { container.activePlayback.unregister(entry); controller.close() }
            runBlocking { container.torrentSessions.release(session).join() }
        }
    }

    private fun buffer() {
        show("PLAYBACK")
        var steps = 0
        while (!focused().startsWith("Свой буфер") && steps++ < 30) down()
        focus("Свой буфер", "buffer switch is reachable by Down")
        sees("Выключен — стандартные значения плеера", "off state")
        shot("buffer-off")
        ok()
        check(stored().buffer.custom) { "custom buffer not stored" }
        down(); focus("Минимальный буфер", "minimum")
        shot("buffer-on")
        right()
        sees("Сначала увеличьте максимальный буфер (сейчас 50 с)", "refused step explains itself")
        focus("Минимальный буфер", "right stays on the row")
        shot("buffer-refused")
        check(stored().buffer.minSec == 50) { "refused step changed the value" }
        left(); left()
        check(stored().buffer.minSec == 40) { "two steps down: ${stored().buffer}" }
        focus("Минимальный буфер", "left stays on the row")
        down(); focus("Максимальный буфер", "maximum")
        right(); check(stored().buffer.maxSec == 55) { "maximum step" }
        down(); focus("Буфер для старта", "start")
        right(); check(stored().buffer.startSec == 2) { "start step" }
        down(); focus("Буфер после подгрузки", "after rebuffer")
        right(); check(stored().buffer.rebufferSec == 3) { "rebuffer step" }
        down(); focus("Буфер назад", "back buffer")
        right(); check(stored().buffer.backSec == 5) { "back step" }
        down(); focus("Целевой размер", "target size")
        right(); check(stored().buffer.targetMb == 32) { "target step" }
        sees("Влево и вправо меняют значение.", "the explanation under the last row is scrolled into view")
        shot("buffer-bottom")
        back(); focus("Воспроизведение", "Back returns to the section list")
    }

    private fun settle(ms: Long = 450) { waitForIdleSync(); SystemClock.sleep(ms); waitForIdleSync() }
    private fun press(code: Int) { sendKeyDownUpSync(code); settle() }
    private fun ok() = press(KeyEvent.KEYCODE_DPAD_CENTER)
    private fun up(times: Int = 1) = repeat(times) { press(KeyEvent.KEYCODE_DPAD_UP) }
    private fun down(times: Int = 1) = repeat(times) { press(KeyEvent.KEYCODE_DPAD_DOWN) }
    private fun left() = press(KeyEvent.KEYCODE_DPAD_LEFT)
    private fun right() = press(KeyEvent.KEYCODE_DPAD_RIGHT)
    private fun back() = press(KeyEvent.KEYCODE_BACK)

    private fun root(): AccessibilityNodeInfo? {
        // The client-side cache lags behind focus changes made by the keys just sent.
        if (android.os.Build.VERSION.SDK_INT >= 34) uiAutomation.clearCache()
        return uiAutomation.rootInActiveWindow?.also { it.refresh() }
    }

    private fun texts(node: AccessibilityNodeInfo?, into: MutableList<String>) {
        if (node == null) return
        (node.text ?: node.contentDescription)?.let { into += it.toString().replace("\u2060", "") }
        for (i in 0 until node.childCount) texts(node.getChild(i), into)
    }

    private fun focusedNode(node: AccessibilityNodeInfo?): AccessibilityNodeInfo? {
        if (node == null) return null
        for (i in 0 until node.childCount) focusedNode(node.getChild(i))?.let { return it }
        return node.takeIf { it.isFocused }
    }

    private fun focused(): String = mutableListOf<String>().also { texts(focusedNode(root()), it) }.joinToString(" | ")
    private fun screen(): String = mutableListOf<String>().also { texts(root(), it) }.joinToString(" | ")

    private fun focus(expected: String, step: String) {
        val actual = focused()
        check(actual.startsWith(expected)) { "$step: focus '$actual', expected '$expected'; screen: ${screen()}" }
        passed += "$step: focus «$expected»"
    }

    private fun sees(text: String, step: String) {
        check(text in screen()) { "$step: '$text' is not on screen: ${screen()}" }
        passed += "$step: «$text»"
    }

    private fun shot(name: String) {
        val bitmap = checkNotNull(uiAutomation.takeScreenshot())
        File(shots, "$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }
}
