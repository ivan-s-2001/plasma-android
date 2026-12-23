package app.plasmatv.tv.playback

import android.app.Activity
import android.app.Instrumentation
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.os.Bundle
import android.graphics.Rect
import android.os.SystemClock
import android.view.KeyEvent
import android.view.accessibility.AccessibilityNodeInfo
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.unit.dp
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Modifier
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import app.plasmatv.design.*
import app.plasmatv.core.model.media.EpisodeSummary
import app.plasmatv.core.model.media.Artwork
import app.plasmatv.core.model.media.MediaDetails
import app.plasmatv.core.model.media.MediaSummary
import app.plasmatv.core.model.media.SeasonSummary
import app.plasmatv.core.model.media.EpisodeRef
import app.plasmatv.core.model.media.MediaId
import app.plasmatv.core.model.media.MediaType
import app.plasmatv.core.model.source.AttributeSource
import app.plasmatv.core.model.source.AutoPickPreferences
import app.plasmatv.core.model.source.Detected
import app.plasmatv.core.model.source.InfoHash
import app.plasmatv.core.model.source.VideoCodec
import app.plasmatv.core.model.source.VideoResolution
import app.plasmatv.core.model.source.ProviderId
import app.plasmatv.core.model.source.ReleaseAudioTrack
import app.plasmatv.core.model.source.ReleaseKind
import app.plasmatv.core.model.source.DynamicRange
import app.plasmatv.core.model.source.SourceCandidate
import app.plasmatv.core.model.source.TorrentLocator
import app.plasmatv.core.model.torrent.StreamHandle
import app.plasmatv.core.model.torrent.TorrentFile
import app.plasmatv.core.model.torrent.TorrentFileId
import app.plasmatv.core.model.torrent.TorrentMetadata
import app.plasmatv.tv.data.history.ContinueEntry
import app.plasmatv.tv.data.history.HistoryDatabase
import app.plasmatv.tv.data.history.SourceKey
import app.plasmatv.tv.data.history.WatchHistory
import app.plasmatv.tv.ui.components.ScreenBackground
import app.plasmatv.tv.ui.files.ExternalSubtitle
import app.plasmatv.tv.ui.files.SeriesFiles
import app.plasmatv.tv.ui.files.TorrentFilesScreen
import app.plasmatv.tv.ui.files.TorrentSelectionState
import app.plasmatv.tv.ui.files.TorrentSelection
import app.plasmatv.tv.ui.PlasmaTheme
import app.plasmatv.tv.ui.profile.ProfileLanguage
import app.plasmatv.tv.ui.LoadState
import app.plasmatv.tv.ui.profile.ProfileText
import app.plasmatv.tv.ui.settings.SettingsScreen
import app.plasmatv.tv.ui.sources.ReleaseFilters
import app.plasmatv.tv.ui.sources.ReleaseResults
import app.plasmatv.tv.ui.sources.SearchNotice
import java.time.Instant
import java.time.LocalDate
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import okhttp3.OkHttpClient

/**
 * Hosts one real screen with synthetic data inside MainActivity for manual remote-control
 * checks (`adb shell input keyevent`, screenshots). `-e screen player|files|settings-focus|release-focus -e seconds N`.
 * Uses a separate history database. The settings probe reads the current settings without saving changes.
 */
class UiProbe : Instrumentation() {
    private lateinit var args: Bundle
    override fun onCreate(arguments: Bundle?) { args = arguments ?: Bundle(); super.onCreate(arguments); start() }

    private val hash = InfoHash.parse("08ada5a7a6183aae1e09d831df6748d566095a10")!!
    private val series = MediaId.tmdb(MediaType.SERIES, 999_999_003)

    override fun onStart() {
        val result = Bundle()
        if (args.getString("screen") == "home") { home(result); return }
        if (args.getString("screen") == "upnext") { upNext(result); return }
        if (args.getString("screen") == "franchise") { franchise(result); return }
        val db = HistoryDatabase.open(targetContext, DB)
        try {
            val launch = targetContext.packageManager.getLeanbackLaunchIntentForPackage(targetContext.packageName)!!
            val activity = startActivitySync(launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as ComponentActivity
            val history = WatchHistory(db, Dispatchers.IO)
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val base = args.getString("base") ?: "http://10.0.2.2:8000"
            val source = SourceCandidate(ProviderId("probe"), hash.hex, "Probe", listOf("probe"),
                TorrentLocator.Magnet("magnet:?xt=urn:btih:${hash.hex}", hash), null, null, null, null,
                Instant.EPOCH, null, null, emptySet(), null, null, emptyList(), emptyList(), setOf(1), emptySet(), null)
            val multiSeason = args.getString("screen") == "multi-files"
            val videos = if (multiSeason) {
                (1..3).flatMap { season ->
                    val first = if (season == 3) 3 else 1
                    (first..13).map { episode ->
                        val number = episode.toString().padStart(2, '0')
                        TorrentFile(TorrentFileId(season * 100 + episode),
                            "Show S01-S03/Show S0$season/Show - S0${season}E$number - Episode.mkv", 1_500_000_000)
                    }
                } + TorrentFile(TorrentFileId(301), "Show S01-S03/Show S03/Show - S03E01-E02 - Double episode.mkv", 3_000_000_000) +
                    (1..55).map { index ->
                        val name = if (index == 1) "Behind the scenes" else if (index == 2) "Deleted scenes" else "Featurette $index"
                        TorrentFile(TorrentFileId(400 + index), "Show S01-S03/Show S01/Featurettes/$name.mkv", 30_000_000L * index)
                    } + if (args.getString("unknown") == "true") {
                    listOf(
                        TorrentFile(TorrentFileId(501), "Under the Dome/Specials/Under the Dome - 2x13 & 3x01 Special.mkv", 1_900_000_000),
                        TorrentFile(TorrentFileId(502), "Under the Dome/UTD.Final.Cut.mkv", 2_400_000_000),
                    )
                } else emptyList()
            } else listOf(
                TorrentFile(TorrentFileId(1), "Show.S01/Show.S01E01.1080p.mkv", 1_500_000_000),
                TorrentFile(TorrentFileId(2), "Show.S01/Show.S01E02.1080p.mkv", 1_400_000_000),
                TorrentFile(TorrentFileId(3), "Show.S01/03.mkv", 1_300_000_000),
                TorrentFile(TorrentFileId(4), "Show.S01/Extras/Behind the scenes.mkv", 300_000_000),
                TorrentFile(TorrentFileId(5), "Show.S01/Sample.mkv", 30_000_000),
                TorrentFile(TorrentFileId(6), "Show.S01/S01E01.ru.srt", 300),
            )
            val release = source.copy(title = if (multiSeason) "Probe S01-S03" else "Probe.S01.1080p.WEB-DL",
                resolution = Detected(VideoResolution.FULL_HD, AttributeSource.TITLE),
                videoCodec = Detected(VideoCodec.H264, AttributeSource.TITLE))
            val files = TorrentSelectionState.Files(release, TorrentMetadata(hash, if (multiSeason) "Show S01-S03" else "Show — сезон 1", videos))
            val probeDetails = MediaDetails(
                MediaSummary(series, "Под куполом", "Under the Dome", 2013, null, emptyList(), null, Artwork(null, null)),
                null, 42, null, null, emptyList(), (1..3).map { SeasonSummary(it, "Сезон $it", 13, null, null) },
                originalLanguage = "en",
            )
            val sampleReleases = listOf(
                release.copy(sourceId = "pack", title = "Under the Dome (2013) S01-S03 [QxR]", sizeBytes = 75_957_741_404, seeders = 40,
                    videoCodec = Detected(VideoCodec.HEVC, AttributeSource.TITLE), dynamicRange = setOf(DynamicRange.HDR),
                    kinds = setOf(ReleaseKind.SERIES), trackers = listOf("knaben")),
                release.copy(sourceId = "dub", title = "Под куполом (1 сезон: 1–13 серии из 13) ПМ (Пифагор)",
                    sizeBytes = 9_771_000_000, seeders = 38, kinds = setOf(ReleaseKind.SERIES), trackers = listOf("rutracker"), voices = listOf("ПМ", "Пифагор"), audioLanguages = listOf("rus")),
                release.copy(sourceId = "probed", title = "Under the Dome S03E01-E02 1080p", seeders = 30,
                    videoBitrateBps = Detected(4_800_000L, AttributeSource.PROVIDER), audioLanguages = listOf("eng"),
                    audioTracks = listOf(ReleaseAudioTrack("eng", null, original = true))),
            )
            val episodeMetadata = if (args.getString("screen") == "files") {
                listOf("Первый день", "Долгая дорога", "Возвращение").mapIndexed { i, name ->
                    val still = targetContext.cacheDir.resolve("probe-episode-$i.png")
                    val bitmap = Bitmap.createBitmap(288, 162, Bitmap.Config.ARGB_8888)
                    bitmap.eraseColor(listOf(0xFF34564D, 0xFF402E63, 0xFF623852)[i].toInt())
                    still.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
                    bitmap.recycle()
                    EpisodeSummary(EpisodeRef(series, 1, i + 1), name,
                        "Герои продолжают путь через заброшенный город в поисках безопасного места.",
                        LocalDate.of(2025, 6, 1).plusWeeks(i.toLong()), 42 + i, Uri.fromFile(still).toString())
                }
            } else emptyList()
            runOnMainSync {
                activity.setContent {
                    ProfileLanguage(args.getString("language") ?: "ru-RU") { PlasmaTheme {
                        Box(Modifier.fillMaxSize().background(ScreenBackground)) {
                            when (args.getString("screen")) {
                                "settings-focus" -> {
                                    val container = (activity.application as app.plasmatv.tv.PlasmaApp).container
                                    val settings by container.settings.settings.collectAsState(initial = null)
                                    SettingsScreen(container, settings)
                                }
                                "release-focus" -> {
                                    val saved = rememberSaveableStateHolder()
                                    val releases = remember {
                                        if (args.getString("verify") == "true") {
                                            listOf(sampleReleases.first().copy(
                                                resolution = Detected(VideoResolution.UHD_4K, AttributeSource.TITLE),
                                            )) + sampleReleases.drop(1)
                                        } else sampleReleases
                                    }
                                    var destination by remember { mutableStateOf<String?>(null) }
                                    var filter by remember { mutableStateOf(ReleaseFilters()) }
                                    BackHandler(destination != null) { destination = null }
                                    val opened = destination
                                    if (opened != null) {
                                        if (opened == "Файлы раздачи") {
                                            val first = remember { FocusRequester() }
                                            Button(onClick = { destination = "Плеер" }, modifier = Modifier.focusRequester(first)) {
                                                Text(opened)
                                            }
                                            RequestFocusOnShow(first)
                                        } else Text(opened)
                                    } else {
                                        saved.SaveableStateProvider("releases") {
                                            ReleaseResults(
                                                LoadState.Content(releases), probeDetails, resumedHash = null,
                                                onSettings = {}, onRetry = {}, onSelect = { destination = "Файлы раздачи" },
                                                restoreRow = true, modifier = Modifier.fillMaxSize().padding(
                                                    start = PlasmaSpace.ContentStart, end = PlasmaSpace.SafeEnd,
                                                    top = PlasmaSpace.SafeTop,
                                                ),
                                                sort = "size", focusFirst = true, filter = filter,
                                                onFilterChange = { filter = it },
                                            )
                                        }
                                    }
                                }
                                "release-metadata" -> ReleaseResults(LoadState.Content(sampleReleases), probeDetails,
                                    resumedHash = null, onSettings = {}, onRetry = {}, onSelect = {},
                                    restoreRow = false, modifier = Modifier.fillMaxSize().padding(48.dp))
                                "release-switching" -> {
                                    val noticeFocus = remember { FocusRequester() }
                                    val sourceFocus = remember { FocusRequester() }
                                    val focusCancel = args.getString("focused") != "false"
                                    LaunchedEffect(focusCancel) {
                                        withFrameNanos { }
                                        if (focusCancel) noticeFocus.requestFocus() else sourceFocus.requestFocus()
                                    }
                                    Column(
                                        Modifier.fillMaxSize().padding(
                                            start = PlasmaSpace.ContentStart,
                                            end = PlasmaSpace.SafeEnd,
                                            top = PlasmaSpace.x6,
                                            bottom = PlasmaSpace.SafeTop,
                                        ),
                                        verticalArrangement = Arrangement.spacedBy(PlasmaSpace.x2),
                                    ) {
                                        Row(
                                            horizontalArrangement = Arrangement.spacedBy(PlasmaSpace.x4),
                                            verticalAlignment = Alignment.CenterVertically,
                                        ) {
                                            Text("Раздачи", style = MaterialTheme.typography.headlineLarge)
                                            Column(Modifier.weight(1f)) {
                                                Text("Одиссея · 2026", style = MaterialTheme.typography.titleMedium, maxLines = 1)
                                                Text("Ищем раздачи…", style = MaterialTheme.typography.bodySmall, color = PlasmaColors.TextSecondary, maxLines = 1)
                                            }
                                            OptionChip("Источник: Авто", PlasmaIcon.Server, false, {}, Modifier.focusRequester(sourceFocus), maxWidth = PlasmaSize.SourceChipMax)
                                        }
                                        ReleaseResults(
                                            LoadState.Loading, probeDetails, resumedHash = null,
                                            onSettings = {}, onRetry = {}, onSelect = {},
                                            restoreRow = false, modifier = Modifier.weight(1f),
                                            sourceFocus = sourceFocus,
                                            searchProgress = {
                                                SearchNotice(
                                                    title = "jac-red.ru не отвечает — пробуем jac.red",
                                                    detail = "Покажем того, кто ответит первым",
                                                    count = "2 из 7",
                                                    icon = PlasmaIcon.Sync,
                                                    action = "Отмена",
                                                    onAction = {},
                                                    actionModifier = Modifier.focusRequester(noticeFocus),
                                                )
                                            },
                                        )
                                    }
                                }
                                "files", "multi-files" -> {
                                    val confirmed by history.observeEpisodeFiles(series).collectAsState(initial = emptyMap())
                                    val watched by history.observeWatchedEpisodes(series).collectAsState(initial = emptyMap())
                                    val progress by history.observeTorrent(hash.hex).collectAsState(initial = emptyMap())
                                    val manual by history.observeManualEpisodeFiles(series, hash).collectAsState(initial = null)
                                    TorrentFilesScreen(files, progress,
                                        SeriesFiles(series, confirmed, watched + (EpisodeRef(series, 1, 1) to true),
                                            if (multiSeason) setOf(1, 2, 3) else setOf(1),
                                            loadEpisodes = { season ->
                                                if (multiSeason) (1..13).map { episode ->
                                                    EpisodeSummary(EpisodeRef(series, season, episode),
                                                        "Пробная серия $season×$episode",
                                                        "Герои продолжают путь через город в поисках безопасного места.",
                                                        LocalDate.of(2013 + season, 6, 1).plusWeeks(episode.toLong()), 42, null)
                                                } else episodeMetadata
                                            }, manual = manual,
                                            onConfirm = { row, ref -> history.confirmEpisodeFiles(series, mapOf(row.source to ref)) },
                                            onBind = { row, refs -> history.saveManualEpisodeFile(series, hash, row.file, refs) }),
                                        onBack = {},
                                        onPrepare = { id, refs ->
                                            result.putInt("fileId", id.value)
                                            result.putString("episode", refs?.firstOrNull()?.let { "${it.season}x${it.episode}" } ?: "none")
                                        },
                                        preferredEpisode = if (multiSeason) null else EpisodeRef(series, 1, 2),
                                        title = args.getString("title") ?: if (multiSeason) "Под куполом" else "Пробный сериал",
                                        loadLatestViewing = if (multiSeason) ({
                                            val episode = if (args.getString("verify") == "true") 8 else 3
                                            ContinueEntry(series, EpisodeRef(series, 2, episode),
                                                SourceKey.torrent(hash, TorrentFileId(200 + episode)), "", 60_000, 2_400_000, 1, null)
                                        }) else null,
                                    )
                                }
                                else -> {
                                    val f = TorrentFile(TorrentFileId(1), "Show.S01/Show.S01E01.1080p.mkv", 1)
                                    val sub = ExternalSubtitle(TorrentFile(TorrentFileId(9), "Subs/Rus/Show.S01E01.srt", 1),
                                        StreamHandle("$base/ext-ru-cp1251.srt", 1, null), "ru", "Rus")
                                    val ready = TorrentSelectionState.Ready(files, f, StreamHandle("$base/multitrack.mkv", 1, "video/x-matroska"), listOf(sub))
                                    val playback = androidx.compose.runtime.remember {
                                        val holder = (activity.application as app.plasmatv.tv.PlasmaApp).container.torrentSessions
                                        TorrentSelection(scope, holder) { error("Probe playback does not open releases") }
                                    }
                                    val library = androidx.compose.runtime.remember {
                                        PlaybackLibrary(series, history, { probeDetails }, { episodeMetadata }, { emptyList() }, { null }, text = ProfileText(targetContext))
                                    }
                                    PlaybackScreen(ready, PlaybackTarget(series, "Show", SourceKey.torrent(hash, f.id)), history,
                                        SubtitleFetcher(OkHttpClient(), Dispatchers.IO, targetContext.cacheDir.resolve("probe-subs")), scope,
                                        playback, library, AutoPickPreferences(), backdropUrl = null,
                                        onFiles = {}, onSources = {}, onExit = {})
                                }
                            }
                        }
                    } }
                }
            }
            if (args.getString("verify") == "true") {
                waitForIdleSync()
                val passed = when (args.getString("screen")) {
                    "settings-focus" -> {
                        awaitNode("Добавить профиль", focused = false)
                        awaitNode("Профили", focused = true)
                        // Deliver all four events before Compose can lay out any intermediate section.
                        runOnMainSync {
                            for (code in List(3) { KeyEvent.KEYCODE_DPAD_DOWN } + KeyEvent.KEYCODE_DPAD_RIGHT) {
                                val now = SystemClock.uptimeMillis()
                                for (action in listOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP)) {
                                    activity.dispatchKeyEvent(KeyEvent(now, now, action, code, 0, 0, 0, 0, 0,
                                        android.view.InputDevice.SOURCE_DPAD))
                                }
                            }
                        }
                        awaitNode("Торрент-движок", focused = true)
                        "Down ×3 and immediate Right focus the engine page"
                    }
                    "release-focus" -> {
                        awaitNode("Under the Dome (2013)", focused = true)
                        remoteKey(KeyEvent.KEYCODE_DPAD_DOWN)
                        awaitNode("Под куполом (1 сезон", focused = true, step = "Down")
                        remoteKey(KeyEvent.KEYCODE_DPAD_CENTER)
                        awaitNode("Файлы раздачи", focused = true)
                        remoteKey(KeyEvent.KEYCODE_BACK)
                        awaitNode("Под куполом (1 сезон", focused = true, step = "Back from files")

                        repeat(2) { remoteKey(KeyEvent.KEYCODE_DPAD_UP) }
                        repeat(4) { remoteKey(KeyEvent.KEYCODE_DPAD_RIGHT) }
                        awaitNode("SD", focused = true)
                        repeat(2) { remoteKey(KeyEvent.KEYCODE_DPAD_LEFT) }
                        awaitNode("1080p", focused = true)
                        remoteKey(KeyEvent.KEYCODE_DPAD_CENTER)
                        awaitNode("Под куполом (1 сезон", focused = false, without = "Under the Dome (2013)")
                        remoteKey(KeyEvent.KEYCODE_DPAD_DOWN)
                        awaitNode("Под куполом (1 сезон", focused = true)
                        remoteKey(KeyEvent.KEYCODE_DPAD_DOWN)
                        awaitNode("Under the Dome S03E01-E02", focused = true)
                        remoteKey(KeyEvent.KEYCODE_DPAD_CENTER)
                        awaitNode("Файлы раздачи", focused = true)
                        remoteKey(KeyEvent.KEYCODE_DPAD_CENTER)
                        awaitNode("Плеер", focused = false)
                        remoteKey(KeyEvent.KEYCODE_BACK)
                        awaitNode("Under the Dome S03E01-E02", focused = true, step = "Back from player with the 1080p filter")
                        "Back restores the release after files and after player with the 1080p filter"
                    }
                    else -> {
                        verifyFileFocusRestore()
                        "FileSelect restores the focused row and scroll after Back"
                    }
                }
                result.putString("stream", passed)
            } else {
                Thread.sleep((args.getString("seconds")?.toLong() ?: 60) * 1000)
                result.putString("stream", "ui probe done")
            }
            finish(Activity.RESULT_OK, result)
        } catch (e: Throwable) {
            result.putString("stream", "UiProbe failed: ${e.javaClass.simpleName}: ${e.message?.take(300)}")
            finish(Activity.RESULT_CANCELED, result)
        } finally {
            db.close()
            targetContext.deleteDatabase(DB)
        }
    }

    private fun remoteKey(code: Int) {
        android.os.ParcelFileDescriptor.AutoCloseInputStream(uiAutomation.executeShellCommand("input keyevent $code"))
            .use { it.readBytes() }
        waitForIdleSync()
    }

    private fun awaitNode(label: String, focused: Boolean, step: String = label, without: String? = null) {
        fun matches(node: AccessibilityNodeInfo?, needle: String): Boolean {
            if (node == null) return false
            return listOf(node.text, node.contentDescription).any { it?.contains(needle) == true } ||
                (0 until node.childCount).any { matches(node.getChild(it), needle) }
        }

        fun focusedControl(node: AccessibilityNodeInfo?): AccessibilityNodeInfo? {
            if (node == null) return null
            for (index in 0 until node.childCount) {
                focusedControl(node.getChild(index))?.let { return it }
            }
            return node.takeIf { it.isFocused && it.isClickable }
        }

        val deadline = SystemClock.uptimeMillis() + 5_000
        do {
            if (android.os.Build.VERSION.SDK_INT >= 34) uiAutomation.clearCache()
            val root = uiAutomation.rootInActiveWindow?.also { it.refresh() }
            if (matches(if (focused) focusedControl(root) else root, label) &&
                (without == null || !matches(root, without))) return
            SystemClock.sleep(25)
        } while (SystemClock.uptimeMillis() < deadline)
        fun labels(node: AccessibilityNodeInfo?): List<String> = if (node == null) emptyList() else
            listOfNotNull(node.text?.toString(), node.contentDescription?.toString()) +
                (0 until node.childCount).flatMap { labels(node.getChild(it)) }
        val root = uiAutomation.rootInActiveWindow
        error("$step: expected ${if (focused) "focus on " else ""}$label, " +
            "focus=${labels(focusedControl(root)).take(2)}")
    }

    private fun verifyFileFocusRestore() {
        fun find(root: AccessibilityNodeInfo?, text: String): AccessibilityNodeInfo? {
            if (root == null) return null
            if (root.text?.toString() == text) return root
            repeat(root.childCount) { find(root.getChild(it), text)?.let { return it } }
            return null
        }
        fun await(label: String, focused: Boolean = true): Rect {
            val deadline = SystemClock.uptimeMillis() + 6_000
            do {
                if (android.os.Build.VERSION.SDK_INT >= 33) uiAutomation.clearCache()
                val window = uiAutomation.rootInActiveWindow
                val tree = if (focused) window?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT) else window
                find(tree, label)?.let { return Rect().also(it::getBoundsInScreen) }
                SystemClock.sleep(50)
            } while (SystemClock.uptimeMillis() < deadline)
            val actual = uiAutomation.rootInActiveWindow?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
            fun texts(node: AccessibilityNodeInfo?): List<String> = if (node == null) emptyList() else
                listOfNotNull(node.text?.toString()) + (0 until node.childCount).flatMap { texts(node.getChild(it)) }
            error("Expected ${if (focused) "focus on " else ""}$label; focus=${texts(actual)}")
        }
        fun key(code: Int, longPress: Boolean = false) {
            val flags = if (longPress) "--longpress " else ""
            android.os.ParcelFileDescriptor.AutoCloseInputStream(uiAutomation.executeShellCommand("input keyevent $flags$code"))
                .use { it.readBytes() }
            waitForIdleSync()
        }

        val initial = await("Пробная серия 2×8")
        check(find(uiAutomation.rootInActiveWindow, "Пробная серия 2×1") == null) { "List did not scroll for the fixture" }
        val ok = KeyEvent.KEYCODE_DPAD_CENTER
        key(ok, longPress = true)
        await("Исправить серию")
        key(ok)
        await("Указать серию", focused = false)
        key(KeyEvent.KEYCODE_BACK)
        check(await("Пробная серия 2×8") == initial) { "Cancel moved the list" }

    }

    /**
     * Real home screen with two temporary history entries in the app's own history (removed after).
     * `-e markAtSeconds N`: after N seconds marks the movie watched (the key both the card button and
     * the card menu use) — «Продолжить просмотр» must drop it live; the mark is removed after.
     */
    private fun home(result: Bundle) {
        // Instrumentation starts before Application.onCreate: the container exists only after an activity launch.
        val launch = targetContext.packageManager.getLeanbackLaunchIntentForPackage(targetContext.packageName)!!
        startActivitySync(launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
        val history = (targetContext.applicationContext as app.plasmatv.tv.PlasmaApp).container.history
        val movieKey = MediaId.tmdb(MediaType.MOVIE, 157336).key
        val episodeKey = app.plasmatv.tv.data.history.episodeKey(EpisodeRef(MediaId.tmdb(MediaType.SERIES, 1399), 1, 2))
        try {
            kotlinx.coroutines.runBlocking {
                history.record(app.plasmatv.tv.data.history.ProgressUpdate(app.plasmatv.tv.data.history.Viewing.Movie(MediaId.tmdb(MediaType.MOVIE, 157336)),
                    SourceKey.torrent(hash, TorrentFileId(1)), "Interstellar/Interstellar.mkv", "Интерстеллар", 3_000_000, 10_140_000, false, 0, "uiprobe-1", 1))
                history.record(app.plasmatv.tv.data.history.ProgressUpdate(app.plasmatv.tv.data.history.Viewing.Episode(EpisodeRef(MediaId.tmdb(MediaType.SERIES, 1399), 1, 2)),
                    SourceKey.torrent(hash, TorrentFileId(2)), "GoT/S01E02.mkv", "Игра престолов", 1_200_000, 3_300_000, false, 0, "uiprobe-2", 1))
            }
            val totalMs = (args.getString("seconds")?.toLong() ?: 30) * 1000
            val markAtMs = args.getString("markAtSeconds")?.toLong()?.times(1000)
            if (markAtMs != null && markAtMs in 1 until totalMs) {
                Thread.sleep(markAtMs)
                kotlinx.coroutines.runBlocking { history.setWatched(movieKey, true) }
                Thread.sleep(totalMs - markAtMs)
            } else {
                Thread.sleep(totalMs)
            }
            cleanup(history, listOf(movieKey, episodeKey))
            result.putString("stream", "home probe done, test history removed")
            finish(Activity.RESULT_OK, result)
        } catch (e: Throwable) {
            // finish() ends the process: clean up before it, never in a finally after it.
            runCatching { cleanup(history, listOf(movieKey, episodeKey)) }
            result.putString("stream", "UiProbe failed: ${e.javaClass.simpleName}: ${e.message?.take(300)}")
            finish(Activity.RESULT_CANCELED, result)
        }
    }

    /**
     * «Продолжить просмотр» with a next and a new episode (docs/29-recommendations.md). Two series get a finished episode in the
     * app's own history: Game of Thrones S1E1 (the next one aired long ago) and the first popular series whose latest aired
     * episode is inside the 28-day window (the finished one is the episode before it). Everything is removed afterwards.
     */
    private fun upNext(result: Bundle) {
        val launch = targetContext.packageManager.getLeanbackLaunchIntentForPackage(targetContext.packageName)!!
        startActivitySync(launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
        val container = (targetContext.applicationContext as app.plasmatv.tv.PlasmaApp).container
        val history = container.history
        val keys = mutableListOf<String>()
        // A run killed before its cleanup (force-stop, emulator kill) leaves its rows: remove them first.
        cleanup(history)
        fun finish(ref: EpisodeRef, title: String, n: Int) {
            keys += app.plasmatv.tv.data.history.episodeKey(ref)
            kotlinx.coroutines.runBlocking {
                history.record(app.plasmatv.tv.data.history.ProgressUpdate(app.plasmatv.tv.data.history.Viewing.Episode(ref),
                    SourceKey.torrent(hash, TorrentFileId(n)), "Show/S${ref.season}E${ref.episode}.mkv", title, 3_000_000, 3_000_000, true, 0, "uiprobe-up-$n", 1))
            }
        }
        try {
            val chosen = mutableListOf<String>()
            kotlinx.coroutines.runBlocking {
                val catalog = container.catalog()
                finish(EpisodeRef(MediaId.tmdb(MediaType.SERIES, 1399), 1, 1), "Игра престолов", 1)
                chosen += "next: Game of Thrones S1E1"
                val today = java.time.LocalDate.now()
                for (candidate in catalog.section("tv_popular").items) {
                    val last = catalog.details(candidate.id).lastAiredEpisode ?: continue
                    val aired = last.airDate ?: continue
                    if (last.ref.season >= 1 && last.ref.episode >= 2 && !aired.isBefore(today.minusDays(28)) && !aired.isAfter(today)) {
                        finish(EpisodeRef(candidate.id, last.ref.season, last.ref.episode - 1), candidate.title, 2)
                        chosen += "new: ${candidate.title} S${last.ref.season}E${last.ref.episode} aired $aired"
                        break
                    }
                }
            }
            result.putString("stream", chosen.joinToString("; "))
            Thread.sleep((args.getString("seconds")?.toLong() ?: 60) * 1000)
            cleanup(history, keys)
            finish(Activity.RESULT_OK, result)
        } catch (e: Throwable) {
            runCatching { cleanup(history, keys) }
            result.putString("stream", "UiProbe failed: ${e.javaClass.simpleName}: ${e.message?.take(300)}")
            finish(Activity.RESULT_CANCELED, result)
        }
    }

    /**
     * Recommendations over one franchise (docs/29-recommendations.md, «Коллекции»): the three «Iron Man» films finished in the app's own
     * history. The collection stage must learn that they are one collection and merge them into one anchor. Removed afterwards.
     */
    private fun franchise(result: Bundle) {
        val launch = targetContext.packageManager.getLeanbackLaunchIntentForPackage(targetContext.packageName)!!
        startActivitySync(launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
        val history = (targetContext.applicationContext as app.plasmatv.tv.PlasmaApp).container.history
        val ids = listOf(1726L, 10138L, 68721L)
        cleanup(history, ids.map { MediaId.tmdb(MediaType.MOVIE, it).key })
        try {
            kotlinx.coroutines.runBlocking {
                ids.forEachIndexed { i, id ->
                    history.record(app.plasmatv.tv.data.history.ProgressUpdate(app.plasmatv.tv.data.history.Viewing.Movie(MediaId.tmdb(MediaType.MOVIE, id)),
                        SourceKey.torrent(hash, TorrentFileId(i + 1)), "Film$id.mkv", "Фильм $id", 7_000_000, 7_200_000, true, 0, "uiprobe-fr-$i", 1))
                }
            }
            result.putString("stream", "franchise seeded: $ids")
            Thread.sleep((args.getString("seconds")?.toLong() ?: 120) * 1000)
            cleanup(history, ids.map { MediaId.tmdb(MediaType.MOVIE, it).key })
            finish(Activity.RESULT_OK, result)
        } catch (e: Throwable) {
            runCatching { cleanup(history, ids.map { MediaId.tmdb(MediaType.MOVIE, it).key }) }
            result.putString("stream", "UiProbe failed: ${e.javaClass.simpleName}: ${e.message?.take(300)}")
            finish(Activity.RESULT_CANCELED, result)
        }
    }

    private fun cleanup(history: WatchHistory, watchedKeys: List<String> = emptyList()) {
        history.db.openHelper.writableDatabase.apply {
            execSQL("DELETE FROM playback_progress WHERE session_id LIKE 'uiprobe-%'")
            // A finished viewing also writes a watched mark.
            watchedKeys.forEach { execSQL("DELETE FROM watched WHERE entity_key = ?", arrayOf(it)) }
        }
    }

    private companion object { const val DB = "history-ui-probe.db" }
}
