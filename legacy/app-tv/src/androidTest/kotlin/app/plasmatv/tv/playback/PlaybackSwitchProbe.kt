package app.plasmatv.tv.playback

import android.app.Activity
import android.app.Instrumentation
import android.content.Intent
import android.graphics.Color
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.view.InputDevice
import android.view.KeyEvent
import android.view.accessibility.AccessibilityNodeInfo
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.media3.common.util.UnstableApi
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
import kotlin.math.abs
import kotlin.time.Duration
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.MutableStateFlow
import okhttp3.OkHttpClient

/**
 * Uses an HTTP fixture and the real Media3 player. The fake engine counts session ownership.
 * `-e longStart true` switches with a custom buffer that needs 30 s to start: with a fixture of ≥ 5 Mbit/s that
 * is more than the byte cap of the staged candidate, which must still become ready.
 */
@androidx.annotation.OptIn(UnstableApi::class)
class PlaybackSwitchProbe : Instrumentation() {
    private lateinit var args: Bundle
    private val series = MediaId.tmdb(MediaType.SERIES, 999_999_041)
    private val movie = MediaId.tmdb(MediaType.MOVIE, 999_999_042)
    private val main = Dispatchers.Main.immediate
    private val scope = CoroutineScope(SupervisorJob() + main)
    private val passed = mutableListOf<String>()

    override fun onCreate(arguments: Bundle?) {
        args = arguments ?: Bundle()
        super.onCreate(arguments)
        start()
    }

    override fun onStart() {
        val result = Bundle()
        val name = "playback-switch-probe.db"
        val db = HistoryDatabase.open(targetContext, name)
        try {
            val launch = checkNotNull(targetContext.packageManager.getLeanbackLaunchIntentForPackage(targetContext.packageName))
            val activity = startActivitySync(launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as ComponentActivity
            val history = WatchHistory(db, Dispatchers.IO)
            val subtitles = SubtitleFetcher(OkHttpClient(), Dispatchers.IO, targetContext.cacheDir.resolve("switch-probe-subs"))
            val fixture = args.getString("url") ?: "http://10.0.2.2:8016/playback.mp4"
            if (args.getString("phase") == "cancel-seek") {
                runBlocking { cancelAndSeek(activity, history, subtitles, fixture) }
            } else if (args.getString("phase") == "embedded-error") {
                runBlocking { embeddedError(activity, history, subtitles, fixture) }
            } else if (args.getString("phase") == "search-source") {
                runBlocking { choicePanel(activity, history, subtitles, fixture, movie, checkSource = true) }
            } else {
                runBlocking { switches(activity, history, subtitles, fixture) }
                runBlocking { choicePanel(activity, history, subtitles, fixture, series) }
                runBlocking { choicePanel(activity, history, subtitles, fixture, movie) }
            }
            result.putString("stream", passed.joinToString("\n", postfix = "\n"))
            finish(Activity.RESULT_OK, result)
        } catch (error: Throwable) {
            result.putString("stream", passed.joinToString("\n") + "\n" + error.stackTraceToString().take(2500))
            finish(Activity.RESULT_CANCELED, result)
        } finally {
            scope.cancel()
            db.close()
            targetContext.deleteDatabase(name)
        }
    }

    private suspend fun cancelAndSeek(
        activity: ComponentActivity, history: WatchHistory, subtitles: SubtitleFetcher, url: String,
    ) {
        val current = Release(1, listOf(1))
        val metadata = Release(2, listOf(2), slow = true)
        val prepare = Release(3, listOf(2), slowPrepare = true)
        val buffering = Release(4, listOf(2), buffer = true)
        val releases = listOf(current, metadata, prepare, buffering)
        val engine = ProbeEngine(url, releases)
        val selection = TorrentSelection(scope, TorrentSessionHolder(scope)) { engine }
        val ready = open(selection, current)
        val playback = withContext(main) {
            PlaybackSession(activity, ready, target(series, ready), history, subtitles, scope, selection,
                library(series, history, releases)).apply {
                val view = PlayerView(activity).apply { useController = false }
                activity.setContentView(view)
                start()
                bindOutput { view.player = it }
            }
        }
        val original = playback.active.value.controller
        try {
            val player = checkNotNull(withTimeout(20_000) { original.state.first { it.player != null }.player })
            withContext(main) {
                val content = activity.findViewById<android.view.ViewGroup>(android.R.id.content)
                (content.getChildAt(0) as PlayerView).player = player
            }
            suspend fun seek(position: Long) {
                withContext(main) { original.seekTo(position) }
                await("Playback failed to resume from ${position}ms") {
                    check(original.state.value.error == null) {
                        "Media3 code=${player.playerError?.errorCode}, HTTP=${httpStatusOf(player.playerError)}"
                    }
                    player.isPlaying && player.currentPosition in position + 250..position + 2_000
                }
            }
            await("original stream starts") { original.state.value.started && player.isPlaying }
            for (candidate in listOf(metadata, prepare, buffering)) {
                seek(24_000)
                withContext(main) { playback.request(PlaybackChoice(candidate.source, episode(2), requireExact = true)) }
                val bufferRequested = if (candidate.buffer) scope.async(Dispatchers.IO) {
                    withTimeout(15_000) {
                        while (java.net.URI("$url?buffering=check").toURL().readText() != "true") delay(100)
                    }
                } else CompletableDeferred(Unit)
                await("candidate phase for release ${candidate.source.title}") {
                    when (candidate) {
                        metadata -> candidate.hash in engine.metadataWaits
                        prepare -> candidate.hash in engine.prepareWaits
                        else -> bufferRequested.isCompleted
                    }
                }
                bufferRequested.await()
                withContext(main) { playback.cancelSwitch() }
                await("only the original torrent survives") {
                    engine.active == setOf(current.hash) && playback.switching.value == null
                }
                withContext(main) {
                    check(playback.active.value.controller === original)
                    check(original.state.value.player === player)
                }
                seek(7_000)
                seek(32_000)
                passed += "Cancel during ${when (candidate) { metadata -> "metadata"; prepare -> "prepare"; else -> "buffering" }}: seek back and forward resumed"
            }
        } finally {
            withContext(main) { playback.close(); selection.clear() }
        }
        await("final cleanup") { engine.active.isEmpty() }
    }

    private suspend fun embeddedError(
        activity: ComponentActivity, history: WatchHistory, subtitles: SubtitleFetcher, url: String,
    ) {
        val release = Release(1, listOf(1, 2))
        val engine = ProbeEngine(url.replaceAfterLast('/', "missing.mp4"), listOf(release), embedded = true)
        val selection = TorrentSelection(scope, TorrentSessionHolder(scope)) { engine }
        val ready = open(selection, release)
        withContext(main) {
            activity.setContent {
                PlasmaTheme {
                    PlaybackScreen(
                        ready, target(series, ready, "Долгое путешествие в поисках дороги домой"),
                        history, subtitles, scope, selection, library(series, history, listOf(release)),
                        AutoPickPreferences(), null, {}, {}, {}, returnToFiles = true,
                    )
                }
            }
        }
        try {
            awaitWindow("404 copy and initial focus") { nodes ->
                nodes.any { it.text?.toString() == "Файл больше не доступен. Откройте раздачу заново." } &&
                    nodes.none { it.text?.contains("TorrServer") == true } && hasInputFocus(nodes, "К раздачам")
            }
            capture("player-2004-embedded-error.png")
            val moves = listOf(
                KeyEvent.KEYCODE_DPAD_LEFT to "Другой файл",
                KeyEvent.KEYCODE_DPAD_RIGHT to "К раздачам",
                KeyEvent.KEYCODE_DPAD_RIGHT to "Повторить",
                KeyEvent.KEYCODE_DPAD_RIGHT to "Подробности",
            )
            for ((index, move) in moves.withIndex()) {
                val (key, label) = move
                sendKeyDownUpSync(key)
                awaitWindow("focus on $label") { hasInputFocus(it, label) }
                capture("player-2004-embedded-error-focus-${index + 1}.png")
            }
            passed += "HTTP 404 fixture: embedded copy and D-pad focus verified"
        } finally {
            withContext(main) { activity.setContent { }; selection.clear() }
        }
    }

    private suspend fun switches(activity: ComponentActivity, history: WatchHistory, subtitles: SubtitleFetcher, url: String) {
        val a = Release(1, listOf(1, 2, 4))
        val b = Release(2, listOf(2, 4))
        val nearest = Release(3, listOf(1, 4))
        val slow = Release(4, listOf(1), slow = true)
        val broken = Release(5, listOf(1), broken = true)
        val engine = ProbeEngine(url, listOf(a, b, nearest, slow, broken))
        val selection = TorrentSelection(scope, TorrentSessionHolder(scope)) { engine }
        val ready = open(selection, a)
        val library = library(series, history, listOf(a, b, nearest, slow, broken))
        val playback = withContext(main) {
            val buffer = if (args.getString("longStart") == "true") app.plasmatv.tv.data.PlayerBuffer(
                custom = true, minSec = 30, maxSec = 50, startSec = 30, rebufferSec = 30) else app.plasmatv.tv.data.PlayerBuffer()
            PlaybackSession(activity, ready, target(series, ready), history, subtitles, scope, selection, library,
                buffer = buffer).apply {
                val view = PlayerView(activity).apply { useController = false }
                activity.setContentView(view)
                bindOutput { view.player = it }
                start()
            }
        }
        try {
            val initial = playback.active.value.controller
            val initialState = withTimeout(20_000) { initial.state.first { it.player != null } }
            withContext(main) { (activity.findViewById<android.view.ViewGroup>(android.R.id.content).getChildAt(0) as PlayerView).player = initialState.player }
            withTimeout(20_000) { initial.state.first { it.started } }

            // Manual binding deliberately disagrees with the file's name.
            history.saveManualEpisodeFile(series, a.hash, a.files[1], listOf(episode(3)))
            withContext(main) { playback.request(PlaybackChoice(a.source, episode(3), requireExact = true)) }
            await("same torrent, manual episode") { playback.active.value.controller.state.value.episode == episode(3) }
            check(engine.active == setOf(a.hash))
            passed += "Переключение серии в той же раздаче использует ручную привязку"

            // Switch back to a common episode, then seek before changing its release.
            withContext(main) { playback.request(PlaybackChoice(a.source, episode(4), requireExact = true)) }
            await("common episode") { playback.active.value.controller.state.value.episode == episode(4) }
            val beforeRelease = playback.active.value.controller
            withContext(main) { beforeRelease.pause(); beforeRelease.seekTo(48_000) }
            await("seek") { abs((beforeRelease.state.value.player?.currentPosition ?: 0) - 48_000) < 1_000 }
            withContext(main) { playback.request(PlaybackChoice(b.source, episode(4))) }
            await("same episode in a new release") { playback.active.value.ready.files.metadata.infoHash == b.hash && engine.active == setOf(b.hash) }
            withContext(main) {
                val player = checkNotNull(playback.active.value.controller.state.value.player)
                check(abs(player.currentPosition - 48_000) < 1_000) { "Position was not carried over" }
                check(!player.playWhenReady)
            }
            withTimeout(5_000) {
                history.observeTorrent(a.hash.hex).first { progress ->
                    progress[SourceKey.torrent(a.hash, TorrentFileId(4))]?.positionMs == 48_000L
                }
            }
            passed += "Смена раздачи переносит позицию, сохраняет паузу и записывает точку старого потока"

            // Release 3 omits episode 2. Episode 1 is closer than episode 4.
            withContext(main) { playback.request(PlaybackChoice(b.source, episode(2), requireExact = true)) }
            await("episode two") { playback.active.value.controller.state.value.episode == episode(2) }
            withContext(main) { playback.request(PlaybackChoice(nearest.source, episode(2))) }
            await("nearest episode") { playback.active.value.controller.state.value.episode == episode(1) && engine.active == setOf(nearest.hash) }
            passed += "Если нужной серии нет, открывается ближайшая"

            val old = playback.active.value.controller
            val oldPlayer = checkNotNull(old.state.value.player)
            withContext(main) { old.play(); playback.request(PlaybackChoice(slow.source, episode(1))) }
            await("candidate registered while the old stream plays") { engine.active == setOf(nearest.hash, slow.hash) && oldPlayer.isPlaying }
            val beforeCancel = withContext(main) { oldPlayer.currentPosition }
            withContext(main) { playback.cancelSwitch() }
            await("cancel keeps advancing old player") {
                engine.active == setOf(nearest.hash) && oldPlayer.isPlaying && oldPlayer.currentPosition > beforeCancel + 250
            }
            check(playback.active.value.controller === old)
            passed += "Отмена закрывает кандидата, старый Media3-плеер продолжает играть"

            withContext(main) { playback.request(PlaybackChoice(broken.source, episode(1))) }
            await("new stream failure") { playback.switching.value?.error != null && engine.active == setOf(nearest.hash) }
            withContext(main) {
                playback.cancelSwitch()
                check(old.state.value.player === oldPlayer && oldPlayer.isPlaying)
            }
            passed += "Ошибка нового потока оставляет тот же старый плеер"

            repeat(4) {
                withContext(main) { playback.request(PlaybackChoice(slow.source, episode(1))) }
                await("register $it") { slow.hash in engine.active }
                withContext(main) { repeat(3) { playback.cancelSwitch() } }
                await("clean up $it") { engine.active == setOf(nearest.hash) }
            }
            check(engine.peak == 2)
            passed += "Быстрые отмены освобождают сессии, одновременно открыто максимум две"
        } finally {
            withContext(main) { playback.close(); selection.clear() }
        }
        await("final cleanup") { engine.active.isEmpty() }
    }

    private suspend fun choicePanel(activity: ComponentActivity, history: WatchHistory, subtitles: SubtitleFetcher,
                                    url: String, media: MediaId, checkSource: Boolean = false) {
        val release = Release(if (media == series) 11 else 12, listOf(1, 2))
        val slow = Release(13, listOf(3), slow = true)
        val releases = listOf(release, slow)
        val engine = ProbeEngine(url, releases)
        val selection = TorrentSelection(scope, TorrentSessionHolder(scope)) { engine }
        val ready = open(selection, release)
        val sourceRequests = mutableListOf<String?>()
        val sources = if (!checkSource) null else PlaybackSearchSources(
            BuiltinSearchServers.all, "auto", MutableStateFlow(SearchRuntimeState()), MutableStateFlow<SearchState?>(null),
            { id, _ -> sourceRequests += id; releases.map { it.source } }, {},
        )
        val library = library(media, history, releases, sources)
        withContext(main) {
            activity.setContent {
                PlasmaTheme {
                    PlaybackScreen(ready, target(media, ready), history, subtitles, scope, selection, library,
                        AutoPickPreferences(), null, {}, {}, {})
                }
            }
        }
        try {
            val label = if (media == series) "Серии" else "Раздачи"
            awaitWindow("player controls") { nodes -> nodes.any { it.contentDescription?.toString() == label } }
            for (direction in listOf(KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_DPAD_LEFT)) {
                repeat(5) {
                    if (hasWhiteFocus(windowNodes(), label)) return@repeat
                    sendKeyDownUpSync(direction)
                    delay(150)
                }
            }
            awaitWindow("icon focus") { hasWhiteFocus(it, label) }
            pressOk()
            if (media == series) {
                awaitWindow("episode panel") { nodes -> nodes.any { it.text?.toString()?.contains("2. Пробная серия 2") == true } }
                awaitWindow("next episode focus") { hasWhiteFocus(it, "Пробная серия 2") }
                sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
                awaitWindow("return to the opening icon") { hasWhiteFocus(it, label) }
                passed += "Фокус открывается на следующей серии и возвращается на иконку после Back"

                pressOk()
                awaitWindow("episodes reopened") { hasWhiteFocus(it, "Пробная серия 2") }
                sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_DOWN)
                awaitWindow("missing episode focused") { hasWhiteFocus(it, "Пробная серия 3") }
                pressOk()
                awaitWindow("episode-filtered release") { nodes ->
                    nodes.any { it.text?.toString()?.startsWith("С1 Э3 · По вашим правилам") == true } &&
                        nodes.none { it.text?.toString() == release.source.title } &&
                        hasWhiteFocus(nodes, slow.source.title)
                }
                pressOk()
                await("slow release opened") { slow.hash in engine.active }
                awaitWindow("switch overlay") { nodes -> nodes.any { it.text?.toString() == "Переключаем на С1 Э3" } }
                sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
                await("Back cleaned the candidate") { engine.active == setOf(release.hash) }
                awaitWindow("Back restored the opening icon") { hasWhiteFocus(it, label) }
                passed += "Отсутствующая серия открывает отфильтрованные раздачи, Back отменяет подготовку"

                pressOk()
                awaitWindow("episodes tab") { hasWhiteFocus(it, "Пробная серия 2") }
                repeat(3) { sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_UP); delay(150) }
                sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_RIGHT)
                awaitWindow("releases tab focus") { hasWhiteFocus(it, "Раздачи") }
                pressOk()
                awaitWindow("unfiltered releases tab") { nodes ->
                    nodes.any { it.text?.toString()?.startsWith("По вашим правилам") == true } &&
                        hasWhiteFocus(nodes, release.source.title)
                }
                passed += "Вкладка «Раздачи» переключается кнопкой OK"
            } else {
                awaitWindow("movie releases without tabs") { nodes ->
                    nodes.any { it.text?.toString()?.startsWith("По вашим правилам") == true } &&
                        nodes.none { it.text?.toString() == "Серии" }
                }
                passed += "У фильма открывается список раздач без табов"
                if (checkSource) {
                    capture("probe-player-releases.png")
                    awaitWindow("source row focused") { hasInputFocus(it, "Источник: Авто") }
                    pressOk()
                    awaitWindow("sources replace release rows") { nodes ->
                        nodes.any { it.text?.toString() == "Источник раздач" } &&
                            nodes.none { it.text?.toString()?.startsWith("По вашим правилам") == true } &&
                            hasInputFocus(nodes, "Авто")
                    }
                    capture("probe-player-release-sources.png")
                    sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
                    awaitWindow("Back restores the source row") { hasInputFocus(it, "Источник: Авто") }
                    pressOk()
                    awaitWindow("auto selected when reopened") { hasInputFocus(it, "Авто") }
                    sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_DOWN)
                    awaitWindow("first server focused") { hasInputFocus(it, "jac-red.ru") }
                    pressOk()
                    awaitWindow("selected server shown and focused") { hasInputFocus(it, "Источник: jac-red.ru") }
                    val requested = withContext(main) { sourceRequests.lastOrNull() }
                    check(requested == "builtin.jac-red.ru")
                    check(engine.active == setOf(release.hash))
                    passed += "Источник заменяет тело панели, Back и выбор восстанавливают фокус, текущая сессия остаётся открытой"
                }
            }
        } finally {
            withContext(main) { activity.setContent { }; selection.clear() }
        }
    }

    private fun hasInputFocus(nodes: List<AccessibilityNodeInfo>, label: String): Boolean =
        nodes.any { node ->
            node.text?.toString() == label && generateSequence(node) { it.parent }.any { it.isFocused }
        }

    private fun capture(name: String) {
        val image = checkNotNull(uiAutomation.takeScreenshot())
        try {
            targetContext.cacheDir.resolve(name).outputStream().use {
                check(image.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it))
            }
        } finally {
            image.recycle()
        }
    }

    private suspend fun pressOk() {
        val down = SystemClock.uptimeMillis()
        fun event(action: Int) = KeyEvent(down, SystemClock.uptimeMillis(), action, KeyEvent.KEYCODE_DPAD_CENTER,
            0, 0, 0, 0, 0, InputDevice.SOURCE_DPAD)
        sendKeySync(event(KeyEvent.ACTION_DOWN))
        delay(80)
        sendKeySync(event(KeyEvent.ACTION_UP))
    }

    /** The production controls, tabs and rows all use a white focus fill. */
    private fun hasWhiteFocus(nodes: List<AccessibilityNodeInfo>, label: String): Boolean {
        val node = nodes.firstOrNull { it.contentDescription?.toString() == label }
            ?: nodes.firstOrNull { it.text?.contains(label) == true } ?: return false
        val rect = Rect().also(node::getBoundsInScreen)
        val bitmap = uiAutomation.takeScreenshot() ?: return false
        try {
            if (!rect.intersect(0, 0, bitmap.width, bitmap.height)) return false
            val white = (1..4).sumOf { x ->
                (1..4).count { y ->
                    val pixel = bitmap.getPixel(rect.left + rect.width() * x / 5, rect.top + rect.height() * y / 5)
                    Color.red(pixel) > 244 && Color.green(pixel) > 244 && Color.blue(pixel) > 244
                }
            }
            return white >= 9
        } finally {
            bitmap.recycle()
        }
    }

    private fun windowNodes(): List<AccessibilityNodeInfo> = buildList {
        val automation = uiAutomation
        // A virtual node can retain its previous Compose subtree after a tab changes.
        if (Build.VERSION.SDK_INT >= 34) automation.clearCache()
        fun visit(node: AccessibilityNodeInfo) {
            if (Build.VERSION.SDK_INT < 34 && !node.refresh()) return
            add(node)
            repeat(node.childCount) { node.getChild(it)?.let(::visit) }
        }
        automation.rootInActiveWindow?.let(::visit)
    }

    private suspend fun awaitWindow(label: String, condition: (List<AccessibilityNodeInfo>) -> Boolean) {
        repeat(120) {
            if (condition(windowNodes())) return
            delay(100)
        }
        error("$label; visible=${windowNodes().mapNotNull { it.text ?: it.contentDescription }.take(20)}")
    }

    private suspend fun await(label: String, condition: () -> Boolean) {
        repeat(200) {
            if (withContext(main) { condition() }) return
            delay(100)
        }
        error(label)
    }

    private suspend fun open(selection: TorrentSelection, release: Release): TorrentSelectionState.Ready {
        withContext(main) { selection.select(release.source, preferredFile = release.files.first().id) }
        return withTimeout(10_000) { selection.state.first { it is TorrentSelectionState.Ready } } as TorrentSelectionState.Ready
    }

    private fun episode(number: Int) = EpisodeRef(series, 1, number)

    private fun target(media: MediaId, ready: TorrentSelectionState.Ready, title: String = "Проба") =
        PlaybackTarget(media, title, SourceKey.torrent(ready.files.metadata.infoHash, ready.file.id),
            episodes = listOf(episode(1)).takeIf { media == series })

    private fun library(media: MediaId, history: WatchHistory, releases: List<Release>,
                        sources: PlaybackSearchSources? = null): PlaybackLibrary {
        val details = MediaDetails(
            MediaSummary(media, "Проба", null, null, null, emptyList(), null, Artwork(null, null)),
            null, 2, null, null, emptyList(), listOf(SeasonSummary(1, "Сезон 1", 4, null, null)),
        )
        return PlaybackLibrary(media, history, { details }, {
            (1..4).map { EpisodeSummary(episode(it), "Пробная серия $it", null, null, 2, null) }
        }, { releases.map { it.source } }, { null }, sources, ProfileText(targetContext))
    }

    private class Release(number: Int, episodes: List<Int>, val slow: Boolean = false, val broken: Boolean = false,
                          val slowPrepare: Boolean = false, val buffer: Boolean = false) {
        val hash = checkNotNull(InfoHash.parse(number.toString(16).padStart(40, '0')))
        // Attributes in the title so the panel row shows its chips (REV-A59-P5 F7 measures rows with chips).
        val source = SourceCandidate(ProviderId("switch-probe"), hash.hex, "Пробная раздача $number 1080p WEB-DL", listOf("probe"),
            TorrentLocator.Magnet("magnet:?xt=urn:btih:${hash.hex}", hash), null, 10_000_000, 5, null, Instant.EPOCH,
            null, null, emptySet(), null, null, emptyList(), emptyList(), setOf(1), emptySet(), null)
        val files = episodes.map { TorrentFile(TorrentFileId(it), "Probe.S01E${it.toString().padStart(2, '0')}.mp4", 2_000_000) }
    }

    private class ProbeEngine(
        private val url: String, releases: List<Release>, private val embedded: Boolean = false,
    ) : TorrentEngine {
        private val releases = releases.associateBy { it.hash }
        val active = mutableSetOf<InfoHash>()
        val metadataWaits = mutableSetOf<InfoHash>()
        val prepareWaits = mutableSetOf<InfoHash>()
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
                    if (release.slow) { metadataWaits += infoHash; awaitCancellation() }
                    return TorrentMetadata(infoHash, null, release.files)
                }

                override suspend fun prepare(fileId: TorrentFileId): StreamHandle {
                    if (release.slowPrepare) { prepareWaits += infoHash; awaitCancellation() }
                    val streamUrl = when {
                        release.broken -> "$url.invalid"
                        release.buffer -> "$url?buffering=stall"
                        else -> url
                    }
                    return StreamHandle(streamUrl, 2_000_000, "video/mp4", embedded = embedded)
                }

                override suspend fun stats() = TorrentStats(TorrentState.WORKING, 5, 5, 5, 2_000_000.0, null)

                override suspend fun close() { check(active.remove(infoHash)) }
            }
        }
    }
}
