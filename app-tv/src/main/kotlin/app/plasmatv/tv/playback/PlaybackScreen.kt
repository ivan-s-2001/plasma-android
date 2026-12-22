package app.plasmatv.tv.playback

import android.view.KeyEvent
import app.plasmatv.tv.R
import kotlinx.coroutines.launch
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.focusable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.PlayerView
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import androidx.tv.material3.Button as TvButton
import androidx.tv.material3.ButtonDefaults as TvButtonDefaults
import app.plasmatv.core.model.source.AutoPickPreferences
import app.plasmatv.core.model.torrent.TorrentStats
import app.plasmatv.design.*
import app.plasmatv.tv.data.history.SourceKey
import app.plasmatv.tv.data.history.WatchHistory
import app.plasmatv.tv.ui.components.Backdrop
import app.plasmatv.tv.ui.files.EpisodePlan
import app.plasmatv.tv.ui.files.TorrentSelection
import app.plasmatv.tv.ui.files.TorrentSelectionState
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/**
 * Next file of the same torrent. [reliable]: both files are confirmed episodes, so the card may
 * count down and start it on its own; otherwise it only offers the button. [otherRelease]: the file comes
 * from another release picked automatically, the card says so.
 */
private class NextEpisode(val title: String, val reliable: Boolean, val otherRelease: Boolean = false, val file: app.plasmatv.core.model.torrent.TorrentFile? = null, val play: () -> Unit)

/** Thin UI over [PlaybackController]: lifecycle wiring, remote keys and the layers of 18-design-system.md 8.7. */
@androidx.annotation.OptIn(UnstableApi::class)
@Composable
internal fun PlaybackScreen(
    initial: TorrentSelectionState.Ready,
    target: PlaybackTarget,
    history: WatchHistory,
    subtitleFetcher: SubtitleFetcher,
    appScope: CoroutineScope,
    selection: TorrentSelection,
    library: PlaybackLibrary,
    preferences: AutoPickPreferences,
    backdropUrl: String?,
    onFiles: () -> Unit,
    onSources: () -> Unit,
    onExit: () -> Unit,
    returnToFiles: Boolean = false,
    /** «Смотреть» (8.10): a stalled start offers the next picked release. */
    nextSource: NextSourceOffer? = null,
    cancelHint: String? = null,
    audioLanguage: String = TrackRules.PREFERRED_LANGUAGE,
    subtitleDefault: app.plasmatv.tv.data.SubtitleDefault? = null,
    buffer: app.plasmatv.tv.data.PlayerBuffer = app.plasmatv.tv.data.PlayerBuffer(),
    engineLabel: String = "TorrServer",
) {
    val text = app.plasmatv.tv.ui.profile.rememberProfileText()
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val container = (context.applicationContext as app.plasmatv.tv.PlasmaApp).container
    val uiLanguage = LocalUiLanguage.current
    val session = remember(initial) { PlaybackSession(context, initial, target, history, subtitleFetcher, appScope, selection, library, audioLanguage, subtitleDefault, buffer, text, uiLanguage) }
    val exit = { session.close(initial.files.takeIf { returnToFiles }); onExit() }
    val files = { session.close(initial.files); onFiles() }
    val sources = { session.close(); onSources() }
    val safeNextSource = nextSource?.let { offer ->
        NextSourceOffer(offer.onNext?.let { next -> { session.close(); next() } },
            { session.close(); offer.onAll() })
    }
    DisposableEffect(session, lifecycle) {
        val observer = playbackLifecycleObserver(start = session::start, stop = session::stop)
        val stop: suspend () -> Unit = session::closeForProfileSwitch
        container.closePlayback = stop
        lifecycle.addObserver(observer)
        if (lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) session.start()
        onDispose {
            if (container.closePlayback === stop) container.closePlayback = null
            lifecycle.removeObserver(observer)
            session.close()
        }
    }
    val active by session.active.collectAsState()
    val switching by session.switching.collectAsState()
    val ready = active.ready
    val controller = active.controller
    val state by controller.state.collectAsState()
    val settings by container.settings.settings.collectAsState(initial = null)
    val afr = remember(context) { FrameRateOutput(context.playbackActivity()?.window) }
    DisposableEffect(afr, lifecycle) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START -> afr.start()
                Lifecycle.Event.ON_STOP -> afr.stop()
                else -> Unit
            }
        }
        lifecycle.addObserver(observer)
        if (lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) afr.start()
        onDispose { lifecycle.removeObserver(observer); afr.stop(); afr.bind(null) }
    }
    LaunchedEffect(settings?.frameRateAuto, state.videoFrameRate, controller) {
        // Wait for DEVICE settings: a saved off value must never make a transient request.
        // On failure release our request before handing the Surface back to Media3.
        if (state.videoFrameRate < 0f) afr.update(settings?.frameRateAuto == true, state.videoFrameRate)
        controller.setFrameRateAuto(settings?.frameRateAuto == true, afr.ownsSurface)
        if (state.videoFrameRate >= 0f) afr.update(settings?.frameRateAuto == true, state.videoFrameRate)
    }
    val series = library.series != null
    var previous by remember(ready, state.episode) { mutableStateOf<(() -> Unit)?>(null) }
    val next by produceState<NextEpisode?>(null, ready, state.episode) {
        value = null
        if (!series || ready.playbackEpisodes?.isEmpty() == true || ready == initial && target.episodes?.isEmpty() == true) return@produceState
        val rows = playbackDataOrNull { library.rows(ready.files, library.details()) }.orEmpty()
        val current = SourceKey.torrent(ready.files.metadata.infoHash, ready.file.id)
        val (before, row) = withContext(Dispatchers.Default) {
            EpisodePlan.previous(rows, current) to EpisodePlan.next(rows, current)
        }
        if (before != null) previous = {
            session.request(PlaybackChoice(ready.files.source, before.episodeRefs.first(), file = before.file))
        }
        if (row == null) {
            // Конец сезона или неполная раздача: следующая вышедшая серия по TMDB, автоподбор (решение 2026-12-16).
            // Только если файл найден в составе раздачи: при сбое чтения состава (rows пуст) следующая серия может быть в ней же.
            val currentRow = rows.firstOrNull { it.source == current } ?: return@produceState
            // Файл из нескольких серий (С3Э9–10): следующая считается от последней, как в EpisodePlan.next.
            val episode = currentRow.episodeRefs.lastOrNull() ?: state.episode ?: return@produceState
            val prefs = container.settings.current().autoPick
            if (!prefs.enabled) return@produceState
            val details = library.details() ?: return@produceState
            val ref = nextAiredEpisode(episode, details) ?: return@produceState
            val source = library.pickNextRelease(ready.files.source, ref, prefs) ?: return@produceState
            value = NextEpisode(ref.shortLabel(text), reliable = true, otherRelease = true) {
                session.request(PlaybackChoice(source, ref, requireExact = true))
            }
            return@produceState
        }
        if (row.displaced || row.conflicting) return@produceState
        val ref = row.episodeRefs.firstOrNull()
        val currentMapped = rows.firstOrNull { it.source == current }?.let { it.manual.isNotEmpty() || it.confirmed != null } == true
        value = NextEpisode(ref?.shortLabel(text) ?: row.file.name,
            (row.manual.isNotEmpty() || row.confirmed != null) && currentMapped, file = row.file) {
            session.request(PlaybackChoice(ready.files.source, ref, file = row.file))
        }
    }
    val episodeName by produceState<String?>(null, library, state.episode) {
        value = null
        val episode = state.episode ?: return@produceState
        value = playbackDataOrNull { library.loadEpisodes(episode.season) }
            ?.firstOrNull { it.ref == episode }?.name?.takeIf { it.isNotBlank() }
    }
    val episodeLine = state.episode?.let { text(app.plasmatv.tv.R.string.player_season_episode, it.season, it.episode) }
    val remoteNext by rememberUpdatedState(next)
    DisposableEffect(controller) {
        val entry = target.media?.let { media ->
            app.plasmatv.tv.remote.ActivePlaybackRegistry.Entry(controller, media, target.title, exit,
                { remoteNext?.let { it.play(); true } ?: false }, { selection.statsAt(ready, it) }, backdropUrl)
        }
        if (entry != null) container.activePlayback.register(entry)
        onDispose { if (entry != null) container.activePlayback.unregister(entry) }
    }
    var controlsVisible by remember(ready) { mutableStateOf(true) }
    var revealKey by remember(ready) { mutableIntStateOf(-1) }
    var interaction by remember(ready) { mutableIntStateOf(0) }
    var panel by remember(ready) { mutableStateOf<PlayerPanelKind?>(null) }
    var panelPosition by remember(ready) { mutableLongStateOf(0L) }
    val profile = remember { container.currentProfile.id.value }
    var keep by rememberSaveable { mutableStateOf(false) }
    var frame by rememberSaveable { mutableStateOf(FrameMode.FIT) }
    var speed by rememberSaveable { mutableFloatStateOf(1f) }
    var loaded by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(profile) {
        if (!loaded && profile != null) {
            val saved = try { container.settings.cinemaDefaults(profile) } catch (_: java.io.IOException) { null }
            if (saved != null) {
                keep = true
                speed = saved.substringBefore('/').toFloatOrNull()?.takeIf { it in SPEEDS } ?: 1f
                frame = FrameMode.entries.find { it.name == saved.substringAfter('/') } ?: FrameMode.FIT
            }
            loaded = true
        }
    }
    LaunchedEffect(controller, speed) { controller.setSpeed(speed) }
    fun changeDefaults(rememberChoice: Boolean, mode: FrameMode, rate: Float) {
        val persist = keep || rememberChoice
        frame = mode
        speed = rate
        keep = rememberChoice
        if (profile != null && persist) appScope.launch {
            try {
                container.settings.saveCinemaDefaults(profile, if (rememberChoice) "$rate/${mode.name}" else null)
            } catch (_: java.io.IOException) {
                // Playback settings still apply for this session when storage is unavailable.
            }
        }
    }
    val activity = context.playbackActivity() as? androidx.activity.ComponentActivity
    var pip by remember(activity) { mutableStateOf(activity?.isInPictureInPictureMode == true) }
    DisposableEffect(activity) {
        val listener = androidx.core.util.Consumer<androidx.core.app.PictureInPictureModeChangedInfo> {
            pip = it.isInPictureInPictureMode
        }
        activity?.addOnPictureInPictureModeChangedListener(listener)
        onDispose { activity?.removeOnPictureInPictureModeChangedListener(listener) }
    }
    val canPip = remember(activity) {
        activity?.packageManager?.hasSystemFeature(android.content.pm.PackageManager.FEATURE_PICTURE_IN_PICTURE) == true
    }
    val scope = rememberCoroutineScope()
    var nextDismissed by remember(ready) { mutableStateOf(false) }
    var countdownStopped by remember(ready) { mutableStateOf(false) }
    val ended = state.ended
    val remaining = state.durationMs - state.positionMs
    val upcoming = next
    val atNextWindow = ended || state.durationMs > 0 && remaining in 0..NEXT_WINDOW_MS
    val nextVisible = switching == null && upcoming != null && !nextDismissed && state.started && state.error == null &&
        panel == null && atNextWindow
    fun dismissPanel() {
        if (atNextWindow) nextDismissed = true
        controlsVisible = true
        interaction++
        panel = null
    }
    // Controls hide 5 s after the last key while playing; on pause and error they stay. A rebuffer
    // does not bring them back on its own (8.7: «догрузка» shows only its indicator).
    LaunchedEffect(state.playing, state.buffering, state.error, interaction, panel, switching != null) {
        when {
            state.error != null || panel != null || switching != null -> controlsVisible = true
            !state.playing && !state.buffering -> controlsVisible = true
            state.playing -> { delay(PlasmaMotion.ControlsHide); controlsVisible = false }
        }
    }
    // While the buffer refills the controls appear only after a key pressed during that wait.
    val bufferingSince = remember(state.buffering) { interaction }
    val rebuffering = state.buffering && state.started && state.error == null
    val controlsShown = !pip && controlsVisible && switching == null && (panel == null || panel == PlayerPanelKind.TUNE) && !nextVisible && (!rebuffering || interaction > bufferingSince)
    val health = remember(controller) { PlaybackHealth() }
    var torrent by remember(ready) { mutableStateOf<TorrentStats?>(null) }
    var surplus by remember(controller) { mutableStateOf(false) }
    val statsWanted = state.started && state.player != null && state.error == null && switching == null &&
        (state.playing || rebuffering || panel == PlayerPanelKind.TUNE)
    LaunchedEffect(ready, statsWanted) {
        if (statsWanted) selection.statsAt(ready, STATS_INTERVAL_MS).collect { torrent = it }
        else torrent = null
    }
    val latestStats by rememberUpdatedState(torrent)
    LaunchedEffect(controller, statsWanted) {
        if (!statsWanted) {
            surplus = false
            controller.adaptive?.atRisk = false
            return@LaunchedEffect
        }
        while (true) {
            val sample = controller.state.value
            val stats = latestStats
            health.sample(android.os.SystemClock.elapsedRealtime(), sample.positionMs, sample.bufferedMs,
                sample.durationMs, ready.file.sizeBytes, sample.player?.playbackParameters?.speed ?: 1f,
                stats?.downloadSpeedBytesPerSecond, sample.playing, null) // Nuvio reports the file prefix, not reader-ahead bytes.
            controller.adaptive?.atRisk = sample.buffering || (health.runway ?: Double.MAX_VALUE) < 30
            surplus = health.surplus
            delay(1000)
        }
    }
    val constrainedMemory = remember(controller) { constrainedTv(context) }
    val warmFile = upcoming?.file?.takeIf {
        !constrainedMemory && ready.handle.embedded && upcoming?.reliable == true && settings?.nextEpisodeAutoPlay == true &&
            surplus && state.playing && !state.buffering && switching == null &&
            state.durationMs - state.positionMs in 30000L..90000L &&
            state.bufferedMs - state.positionMs >= 24000L && defaultHeapHeadroomBytes() > 48L * MIB
    }
    var attempted by remember(ready) { mutableStateOf(false) }
    LaunchedEffect(ready, warmFile) {
        if (warmFile != null && !attempted) {
            attempted = true
            selection.warmEpisode(ready, warmFile)
        }
    }
    // The splash subscribes at its own faster rate; remembered so recomposition does not re-subscribe.
    val preparingStats = remember(selection) { selection.statsAt(PREPARING_STATS_INTERVAL_MS) }
    val focus = remember { PlaybackControlFocus() }
    // The panel returns focus to the control that opened it; otherwise Play is the default.
    var panelOpener by remember { mutableStateOf<FocusRequester?>(null) }
    LaunchedEffect(ready, state.started, panel, switching != null) {
        if (state.started && panel == null && switching == null) {
            withFrameNanos { }
            runCatching { (panelOpener ?: focus.play).requestFocus() }
            panelOpener = null
        }
    }
    // Back-dismissal binds to the episode or movie, not to this release of it.
    val introHidden = remember { mutableSetOf<String>() }
    val introKey = introScopeKey(target.media, state.episode, SourceKey.torrent(ready.files.metadata.infoHash, ready.file.id))
    // No panel, card or state layer owns the screen.
    val introAllowed = !pip && state.started && state.error == null && switching == null && panel == null && !nextVisible
    val introShown = introAllowed && state.introVisible && introKey !in introHidden
    var introFocused by remember(controller) { mutableStateOf(false) }
    val introFocus = remember(controller) { FocusRequester() }
    // The control that had focus when the offer appeared.
    var introReturn by remember(controller) { mutableStateOf<FocusRequester?>(null) }
    // A focused offer that ended stays composed until focus has left it: when a focused node is
    // removed, Compose moves focus to the seek bar by itself.
    val introLeaving = introAllowed && introFocused && !introShown
    fun dismissIntro() {
        introHidden += introKey
        controller.dismissIntro()
    }
    LaunchedEffect(controller, introShown) { if (introShown) introReturn = focus.last }
    // controlsVisible, not controlsShown, here and below: a rebuffer hides an open panel only for
    // its own duration (a seek from the panel), and the offer must not take focus from it then.
    LaunchedEffect(controller, introShown, controlsVisible) {
        // The offer's 8 s run only while it is actually on screen.
        controller.introDisplayed(introShown)
        if (introShown && !controlsVisible) {
            withFrameNanos { }
            runCatching { introFocus.requestFocus() }
        }
    }
    LaunchedEffect(controller, introLeaving) {
        if (!introLeaving) return@LaunchedEffect
        // Hidden controls always get Play: left on the seek bar, OK would not pause and arrows would seek.
        runCatching { (introReturn.takeIf { controlsVisible } ?: focus.play).requestFocus() }
        if (introFocused) runCatching { focus.play.requestFocus() }
    }
    // Back closes the top layer first, then the controls, then playback.
    BackHandler { exit() }
    BackHandler(enabled = controlsShown && state.playing && state.error == null) { controlsVisible = false }
    BackHandler(enabled = introShown && introFocused) { dismissIntro() }
    // No app screensaver over the player (8.18); the OLED guard below covers a long pause instead.
    app.plasmatv.tv.ui.components.BlockScreensaver()
    // OLED guard (section 14): 3 min on pause without a key → black screen with the artwork and title.
    // Any key brings the player back as it was; the press does nothing else and the pause stays.
    var oled by remember(ready) { mutableStateOf(false) }
    val oledPress = remember { app.plasmatv.design.KeySwallow() }
    val idlePause = switching == null && panel == null && state.started && !state.playing && !state.buffering && state.error == null && state.resumeOffer == null
    LaunchedEffect(idlePause, interaction) {
        oled = false
        if (idlePause) { delay(app.plasmatv.design.ScreensaverTiming.OLED_PAUSE_MS); oled = true }
    }

    Box(Modifier.fillMaxSize().background(PlasmaColors.Video).onPreviewKeyEvent { event ->
        val native = event.nativeKeyEvent
        val code = native.keyCode
        if (oledPress.filter(native.action == KeyEvent.ACTION_DOWN, code, native.repeatCount)) return@onPreviewKeyEvent true
        if (oled && native.action == KeyEvent.ACTION_DOWN) {
            oledPress.arm(code)
            interaction++
            return@onPreviewKeyEvent true
        }
        if (code == KeyEvent.KEYCODE_BACK) return@onPreviewKeyEvent false
        if (switching != null || state.resumeOffer != null || state.error != null || !state.started || panel != null) return@onPreviewKeyEvent false
        if (native.action == KeyEvent.ACTION_DOWN) { interaction++; if (nextVisible) countdownStopped = true }
        if (code == revealKey) {
            if (native.action == KeyEvent.ACTION_UP) revealKey = -1
            return@onPreviewKeyEvent true
        }
        // OK acts directly on the intro offer, even with hidden controls.
        if (introShown && introFocused && code in setOf(KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER)) return@onPreviewKeyEvent false
        if (native.action == KeyEvent.ACTION_DOWN) {
            val wasHidden = !controlsShown
            controlsVisible = true
            if (wasHidden && introFocused && code in REVEAL_KEYS) {
                runCatching { focus.play.requestFocus() }
                revealKey = code
                return@onPreviewKeyEvent true
            }
            // The first press only reveals hidden controls; the next card keeps working directly.
            if (wasHidden && !nextVisible && code in REVEAL_KEYS) {
                revealKey = code
                return@onPreviewKeyEvent true
            }
        }
        val handled = code in MEDIA_KEYS
        if (handled && native.action == KeyEvent.ACTION_DOWN) when (code) {
            KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> controller.togglePlay()
            KeyEvent.KEYCODE_MEDIA_PLAY -> controller.play()
            KeyEvent.KEYCODE_MEDIA_PAUSE -> controller.pause()
            KeyEvent.KEYCODE_MEDIA_REWIND -> controller.seekBack()
            KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> controller.seekForward()
        }
        handled
    }) {
        if (state.error == null) AndroidView(factory = { ctx -> PlayerView(ctx).apply {
            useController = false
            setShowBuffering(PlayerView.SHOW_BUFFERING_NEVER) // Compose owns the only loading indicator.
            // Bars around a scaled video stay pure black (PlasmaColors.Video), also before the first frame.
            setBackgroundColor(android.graphics.Color.BLACK)
            setShutterBackgroundColor(android.graphics.Color.BLACK)
            isFocusable = false
            descendantFocusability = android.view.ViewGroup.FOCUS_BLOCK_DESCENDANTS
            setKeepContentOnPlayerReset(true)
            afr.bind(videoSurfaceView as? android.view.SurfaceView)
            session.bindOutput { this.player = it }
        } }, update = {
            val output = session.active.value.controller.state.value.player
            if (it.player !== output) it.player = output
            it.keepScreenOn = state.playing
            it.resizeMode = frame.resizeMode
            // Keep subtitles above the control panel while it is shown.
            it.subtitleView?.setBottomPaddingFraction(if (controlsShown) SUBTITLES_ABOVE_CONTROLS else androidx.media3.ui.SubtitleView.DEFAULT_BOTTOM_PADDING_FRACTION)
        }, onRelease = { afr.bind(null); session.bindOutput(null); it.player = null; it.keepScreenOn = false }, modifier = Modifier.fillMaxSize())

        val offer = state.resumeOffer
        val failure = state.failure
        val pending = switching
        when {
            pending != null -> SwitchLayer(pending) {
                countdownStopped = true
                dismissPanel()
                session.cancelSwitch()
            }
            offer != null -> {
              val first = remember(offer) { FocusRequester() }
              ModalLayer(null, first) { Dimmed(backdropUrl, PlasmaScrim.DialogDim) {
                // 8.15, dialog-resume.html: the position is from another release of the same movie.
                DialogCard(text(app.plasmatv.tv.R.string.player_offer_title, clock(offer.positionMs)), Modifier.align(Alignment.Center),
                    body = text(app.plasmatv.tv.R.string.player_offer_body, target.title?.let { "«$it»" } ?: text(app.plasmatv.tv.R.string.player_offer_this_movie))) {
                    OutlinedButton(onClick = { controller.answerOffer(resume = true) }, modifier = Modifier.focusRequester(first)) {
                        Text(text(app.plasmatv.tv.R.string.player_offer_continue) + " (${clock(offer.positionMs)})")
                    }
                    OutlinedButton(onClick = { controller.answerOffer(resume = false) }) { Text(text(app.plasmatv.tv.R.string.player_offer_restart)) }
                }
              } }
            }
            failure != null -> ErrorLayer(failure, target.title ?: ready.file.name, episodeLine, state.positionMs,
                saved = state.started && target.media != null && state.durationMs > 0, backdropUrl,
                if (state.started) null else files, sources, controller::retry, exit)
            !state.started -> PreparingView(target.title, episodeLine, PreparePhase.BUFFERING, ready.files.metadata, ready.file,
                backdropUrl, onCancel = exit, onSources = sources, stats = preparingStats, nextSource = safeNextSource, cancelHint = cancelHint,
                bufferedFraction = (state.bufferedMs - state.positionMs).takeIf { it > 0 }?.let { it.toFloat() / startIndicatorMs(session.buffer) },
                titleLogoUrl = target.titleLogoUrl)
            else -> {
                if (rebuffering && panel == null) BufferingLayer(state, if (session.buffer.custom) rebufferIndicatorMs(session.buffer) else controller.refill.goalMs.toFloat())
                Controls(state, target.title ?: ready.file.name, series, previous, upcoming, visible = controlsShown, episodeName = episodeName,
                    onExit = exit, onFrame = { changeDefaults(keep, FrameMode.entries[(frame.ordinal + 1) % FrameMode.entries.size], speed) },
                    onPip = if (canPip && activity != null) ({
                        val entered = runCatching { activity.enterPictureInPictureMode(android.app.PictureInPictureParams.Builder().build()) }
                            .getOrDefault(false)
                        if (entered) controlsVisible = false
                    }) else null,
                    focus = focus, onPanel = { kind, opener ->
                        panelOpener = opener
                        panelPosition = state.positionMs
                        panel = kind
                    }, controller = controller,
                    onSeekInteraction = { interaction++ })
                if (introShown || introLeaving) Box(Modifier.align(Alignment.BottomEnd)
                    .padding(end = PlasmaSpace.x10, bottom = if (controlsShown) PlasmaSize.PlayerBottomShade2 else PlasmaSpace.x10)
                    .onFocusChanged { introFocused = it.hasFocus }.focusGroup()) {
                    OutlinedButton(onClick = { controller.skipIntro() }, modifier = Modifier.focusRequester(introFocus)) {
                        // The profile language, not the system resource: an EN profile must not get a Russian button.
                        Text(text(app.plasmatv.tv.R.string.skip_intro))
                    }
                }
                when (val open = panel) {
                    PlayerPanelKind.AUDIO, PlayerPanelKind.SUBTITLES -> TracksPanel(state, open, controller, ::dismissPanel)
                    PlayerPanelKind.CHOICE -> PlaybackChoicePanel(library, ready, state.episode, panelPosition, controller.state, preferences, history,
                        title = target.title ?: ready.file.name,
                        onChoose = { choice -> session.request(choice); panel = null }, onDismiss = ::dismissPanel)
                    PlayerPanelKind.TUNE -> TunePanel(speed, frame, { changeDefaults(keep, frame, it) }, { changeDefaults(keep, it, speed) }, ::dismissPanel,
                        keep, { changeDefaults(it, frame, speed) }, settings?.nextEpisodeAutoPlay, { enabled ->
                            scope.launch { container.settings.set(app.plasmatv.tv.data.SettingKeys.NEXT_EPISODE_AUTO_PLAY, enabled.toString()) }
                        }, state, controller, target.media,
                        if (ready.handle.usbCacheGiB > 0) text(R.string.player_engine_usb, ready.handle.usbCacheGiB) else engineLabel,
                        health, torrent, ready.handle.embedded)
                    null -> Unit
                }
                if (nextVisible) NextEpisodeCard(upcoming, ended, counting = shouldCountNextEpisode(settings?.nextEpisodeAutoPlay == true, upcoming.reliable, countdownStopped),
                    Modifier.align(Alignment.BottomEnd), onStay = { nextDismissed = true; runCatching { focus.play.requestFocus() } })
            }
        }
        if (oled) app.plasmatv.design.Screensaver(backdropUrl, title = target.title ?: ready.file.name, clock = false)
    }
}

@Composable
private fun SwitchLayer(switch: PlaybackSwitch, onReturn: () -> Unit) {
    val focus = remember { FocusRequester() }
    ModalLayer(onReturn, focus, Modifier.fillMaxSize().background(PlasmaColors.Bg.copy(alpha = .45f)),
        contentAlignment = Alignment.Center) {
        val error = switch.error
        val text = app.plasmatv.tv.ui.profile.rememberProfileText()
        val prevLabel = switch.previous?.shortLabel(text) ?: text(app.plasmatv.tv.R.string.player_switch_previous_playback)
        if (error != null) {
            StateBlock(text(app.plasmatv.tv.R.string.player_error_title), body = error, icon = PlayerIcon.Error) {
                OutlinedButton(onClick = onReturn, modifier = Modifier.focusRequester(focus)) {
                    Text(text(app.plasmatv.tv.R.string.player_return_to, prevLabel))
                }
            }
            RequestFocusOnShow(focus, error)
        } else {
            Column(Modifier.focusRequester(focus).focusable().padding(horizontal = PlasmaSpace.x10),
                horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(PlasmaSpace.x3)) {
                BufferingRing(switch.fraction)
                Text(switch.destination?.let { text(app.plasmatv.tv.R.string.player_switch_to, it.shortLabel(text)) } ?: text(app.plasmatv.tv.R.string.player_switch_release),
                    style = MaterialTheme.typography.titleLarge)
                val transfers = playbackStatItems(null, switch.stats, text).filter { it.icon == PlayerIcon.StatDown || it.icon == PlayerIcon.StatUp }
                TorrentStatLine(listOf(StatItem(releaseSummary(switch.choice.source))) + transfers, style = MaterialTheme.typography.bodyMedium)
                Text(text(app.plasmatv.tv.R.string.player_back_return_at, prevLabel, clock(switch.positionMs)),
                    color = PlasmaColors.TextTertiary, style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}

/** Which floating panel of 8.7 is open. */
private enum class PlayerPanelKind { AUDIO, SUBTITLES, CHOICE, TUNE }

private class PlaybackControlFocus {
    val play = FocusRequester()
    val seek = FocusRequester()
    val previous = FocusRequester()
    val pip = FocusRequester()
    val back = FocusRequester()
    val frame = FocusRequester()
    val replay = FocusRequester()
    val forward = FocusRequester()
    val subtitles = FocusRequester()
    val audio = FocusRequester()
    val choice = FocusRequester()
    val next = FocusRequester()
    val tune = FocusRequester()
    /** The transport control that had focus last; the intro offer returns focus to it. */
    var last: FocusRequester? = null
}

/** «Формат кадра» of the playback settings. */
@androidx.annotation.OptIn(UnstableApi::class)
private enum class FrameMode(val labelRes: Int, val resizeMode: Int) {
    FIT(app.plasmatv.tv.R.string.player_frame_fit, androidx.media3.ui.AspectRatioFrameLayout.RESIZE_MODE_FIT),
    ZOOM(app.plasmatv.tv.R.string.player_frame_zoom, androidx.media3.ui.AspectRatioFrameLayout.RESIZE_MODE_ZOOM),
    FILL(app.plasmatv.tv.R.string.player_frame_fill, androidx.media3.ui.AspectRatioFrameLayout.RESIZE_MODE_FILL),
}

/** Engine label in the player top bar: «TorrServer» or the profile-language name for the built-in engine. */
internal fun playbackEngineLabel(engineMode: String, text: app.plasmatv.tv.ui.profile.UiText): String =
    if (engineMode == "external") "TorrServer" else text(app.plasmatv.tv.R.string.player_engine_embedded)

/** Buffer, speed, seeders and peers of the torrent; unknown values are skipped (8.7). */
internal fun playbackStatItems(bufferAheadMs: Long?, stats: TorrentStats?, text: app.plasmatv.tv.ui.profile.UiText): List<StatItem> = listOfNotNull(
    bufferAheadMs?.takeIf { it >= 0 }?.let { ms ->
        val sec = (ms / 1000).toInt()
        StatItem(text(app.plasmatv.tv.R.string.player_stat_buffer, sec), PlayerIcon.StatBuffer, if (ms < LOW_BUFFER_MS) PlasmaColors.Warning else PlasmaColors.Success)
    },
    stats?.downloadSpeedBytesPerSecond?.takeIf { it >= MIN_SPEED }?.let { StatItem(speed(it, text), PlayerIcon.StatDown) },
    stats?.connectedSeeders?.takeIf { it >= 0 }?.let { StatItem(seedersWord(it, text), PlayerIcon.StatUp) },
    (stats?.activePeers ?: stats?.totalPeers)?.takeIf { it >= 0 }?.let { StatItem(peersWord(it, text), PlayerIcon.StatPeers) },
)

/** Догрузка (8.7): one determinate ring over a 35% dim, no second progress indicator. */
@Composable
private fun BufferingLayer(state: PlaybackUiState, refillMs: Float) {
    val ahead = (state.bufferedMs - state.positionMs).coerceAtLeast(0)
    Box(Modifier.fillMaxSize().background(PlasmaColors.Bg.copy(alpha = PlasmaScrim.BufferingDim)), contentAlignment = Alignment.Center) {
        BufferingRing(ahead.toFloat() / refillMs)
    }
}

@Composable
private fun Dimmed(backdropUrl: String?, dim: Float, content: @Composable BoxScope.() -> Unit) {
    Box(Modifier.fillMaxSize().background(PlasmaColors.Bg)) {
        Backdrop(backdropUrl, Modifier.fillMaxSize())
        Box(Modifier.fillMaxSize().background(PlasmaColors.Bg.copy(alpha = dim)))
        content()
    }
}

@Composable
private fun TopBar(title: String, line: String?, endTitle: String, endCaption: String?, modifier: Modifier = Modifier,
                   stats: List<StatItem> = emptyList()) {
    Row(modifier.fillMaxWidth().height(PlasmaSize.PlayerTopShade2).playerTopShade()
        .padding(horizontal = PlasmaSpace.x12, vertical = PlasmaSpace.x6), horizontalArrangement = Arrangement.spacedBy(PlasmaSpace.x8)) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(PlasmaSpace.x1)) {
            Text(buildAnnotatedString {
                append(title)
                line?.let { withStyle(SpanStyle(color = PlasmaColors.TextSecondary, fontWeight = FontWeight.Medium)) { append(" · $it") } }
            }, style = MaterialTheme.typography.titleLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
            TorrentStatLine(stats)
        }
        Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(PlasmaSpace.x1)) {
            Text(endTitle, style = MaterialTheme.typography.titleLarge)
            endCaption?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = PlasmaColors.TextSecondary) }
        }
    }
}

@Composable
private fun wallClock(): LocalTime {
    var now by remember { mutableStateOf(LocalTime.now()) }
    LaunchedEffect(Unit) { while (true) { delay(60_000L - System.currentTimeMillis() % 60_000L); now = LocalTime.now() } }
    return now
}

private val HOURS = DateTimeFormatter.ofPattern("HH:mm")

@Composable
private fun Controls(
    state: PlaybackUiState, title: String, series: Boolean, previous: (() -> Unit)?, next: NextEpisode?, visible: Boolean,
    focus: PlaybackControlFocus, onPanel: (PlayerPanelKind, FocusRequester) -> Unit, controller: PlaybackController,
    onSeekInteraction: () -> Unit, onExit: () -> Unit, onFrame: () -> Unit, onPip: (() -> Unit)?, episodeName: String?,
) {
    Box(Modifier.fillMaxSize().alpha(if (visible) 1f else 0f)) {
        // Every control reports focus gains so the intro offer can return focus to the exact
        // control that had it before the button appeared.
        fun Modifier.tracked(requester: FocusRequester): Modifier =
            focusRequester(requester).onFocusChanged { if (it.hasFocus) focus.last = requester }
        val text = app.plasmatv.tv.ui.profile.rememberProfileText()
        Box(Modifier.fillMaxSize().background(PlasmaColors.Video.copy(alpha = PlasmaScrim.PanelDim)))
        Box(Modifier.fillMaxWidth().height(PlasmaSize.PlayerTopShade2).playerTopShade())
        Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(PlasmaSize.PlayerBottomShade2).playerBottomShade())
        Row(Modifier.fillMaxWidth().padding(horizontal = PlasmaSpace.SafeEnd, vertical = PlasmaSpace.SafeTop),
            horizontalArrangement = Arrangement.spacedBy(PlasmaSpace.x3)) {
            GlassIconButton(PlayerIcon.Back, text(R.string.details_back), onExit, Modifier.tracked(focus.back),
                size = PlasmaSize.PlayerIconZone)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(PlasmaSpace.x1)) {
                Text(title, style = MaterialTheme.typography.titleLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                val note = state.recovery ?: state.resumedFromMs?.let { text(R.string.player_resuming_from, clock(it)) }
                val line = listOfNotNull(state.episode?.let { text(R.string.player_season_episode, it.season, it.episode) }, episodeName, note)
                if (line.isNotEmpty()) Text(line.joinToString(" · "), style = MaterialTheme.typography.bodyMedium,
                    color = PlasmaColors.TextSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            if (onPip != null) GlassIconButton(PlayerIcon.Pip, text(R.string.cinema_pip), onPip, Modifier.tracked(focus.pip),
                size = PlasmaSize.PlayerIconZone)
            if (visible) Box(Modifier.height(PlasmaSize.PlayerIconZone), contentAlignment = Alignment.Center) {
                Text(wallClock().format(HOURS), style = MaterialTheme.typography.titleLarge.copy(fontFeatureSettings = "tnum"))
            }
            GlassIconButton(PlayerIcon.Settings, text(R.string.cinema_settings),
                { onPanel(PlayerPanelKind.TUNE, focus.tune) }, Modifier.tracked(focus.tune), size = PlasmaSize.PlayerIconZone)
        }
        Row(Modifier.align(Alignment.Center), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(PlasmaSpace.x10)) {
            GlassIconButton(PlayerIcon.Replay, text(R.string.player_back_10s), controller::seekBack, Modifier.tracked(focus.replay), badge = "10")
            if (series) GlassIconButton(PlayerIcon.Previous, text(R.string.cinema_previous),
                { previous?.invoke() }, Modifier.tracked(focus.previous), enabled = previous != null)
            GlassIconButton(if (state.playing) PlayerIcon.Pause else PlayerIcon.Play,
                text(if (state.playing) R.string.player_pause else R.string.player_play), controller::togglePlay,
                Modifier.tracked(focus.play), size = PlasmaSize.PlayerPlay, iconSize = PlasmaSize.PlayerPlayIcon)
            if (series) GlassIconButton(PlayerIcon.Next, text(R.string.player_next_episode),
                { next?.play?.invoke() }, Modifier.tracked(focus.next), enabled = next != null)
            GlassIconButton(PlayerIcon.Forward, text(R.string.player_forward_10s), controller::seekForward, Modifier.tracked(focus.forward), badge = "10")
        }
        Column(Modifier.align(Alignment.BottomCenter).fillMaxWidth()
            .padding(horizontal = PlasmaSpace.SafeEnd, vertical = PlasmaSpace.SafeTop), horizontalAlignment = Alignment.CenterHorizontally) {
            SeekBar(state, controller, onSeekInteraction, Modifier.tracked(focus.seek))
            Spacer(Modifier.height(PlasmaSpace.x4))
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(PlasmaSpace.x3)) {
                GlassPill(PlayerIcon.Audio, text(R.string.cinema_audio),
                    { onPanel(PlayerPanelKind.AUDIO, focus.audio) }, Modifier.tracked(focus.audio))
                if (series) GlassPill(PlayerIcon.Episodes, text(R.string.player_episodes),
                    { onPanel(PlayerPanelKind.CHOICE, focus.choice) }, Modifier.tracked(focus.choice))
                if (state.tracks.any { it.kind == TrackKind.TEXT }) GlassPill(PlayerIcon.Subtitles, text(R.string.player_subtitles),
                    { onPanel(PlayerPanelKind.SUBTITLES, focus.subtitles) }, Modifier.tracked(focus.subtitles))
                GlassIconButton(PlayerIcon.Frame, text(R.string.player_frame_format), onFrame, Modifier.tracked(focus.frame))
            }
        }
    }
}

/** Focusable bar: arrows move a target shown above the thumb; the seek is committed after a pause. */
@Composable
private fun SeekBar(state: PlaybackUiState, controller: PlaybackController, onInteraction: () -> Unit, modifier: Modifier = Modifier) {
    var target by remember { mutableStateOf<Long?>(null) }
    val source = remember { MutableInteractionSource() }
    val focused by source.collectIsFocusedAsState()
    LaunchedEffect(target) {
        val t = target ?: return@LaunchedEffect
        delay(PlasmaMotion.SeekCommit)
        controller.seekTo(t)
        target = null
    }
    Row(modifier.fillMaxWidth().focusable(interactionSource = source).onKeyEvent { event ->
        val native = event.nativeKeyEvent
        val step = when (native.keyCode) { KeyEvent.KEYCODE_DPAD_LEFT -> -SEEK_STEP_MS; KeyEvent.KEYCODE_DPAD_RIGHT -> SEEK_STEP_MS; else -> 0L }
        if (step == 0L || state.durationMs <= 0) return@onKeyEvent false
        if (native.action == KeyEvent.ACTION_DOWN) {
            target = ((target ?: state.positionMs) + step).coerceIn(0, state.durationMs)
            onInteraction()
        }
        true
    }, verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(PlasmaSpace.x4)) {
        Text(clock(target ?: state.positionMs), style = MaterialTheme.typography.titleMedium, modifier = Modifier.widthIn(min = PlasmaSpace.x12))
        PlayerProgress(state.positionMs, state.bufferedMs, state.durationMs, Modifier.weight(1f), focused = focused, seekTargetMs = target, label = ::clock)
        Text(if (state.durationMs > 0) clock(state.durationMs) else "—", style = MaterialTheme.typography.titleMedium,
            color = PlasmaColors.TextSecondary, textAlign = TextAlign.End, modifier = Modifier.widthIn(min = PlasmaSpace.x12))
    }
}

/**
 * «Аудио · Субтитры» (8.7): full-screen track selection; a choice applies at once. With more than
 * [LANGUAGE_GROUPING] subtitle languages the languages come first, then the tracks of one language.
 */
@Composable
private fun TracksPanel(state: PlaybackUiState, opened: PlayerPanelKind, controller: PlaybackController, onDismiss: () -> Unit) {
    var language by remember { mutableStateOf<String?>(null) }
    val first = remember { FocusRequester() }
    val audio = remember(state.tracks) { state.tracks.filter { it.kind == TrackKind.AUDIO } }
    val text = remember(state.tracks) { state.tracks.filter { it.kind == TrackKind.TEXT } }
    val textUi = app.plasmatv.tv.ui.profile.rememberProfileText()
    val uiLang = LocalUiLanguage.current
    val focusAudio = audio.firstOrNull { it.selected && it.supported } ?: audio.firstOrNull { it.supported }
    val isAudio = opened == PlayerPanelKind.AUDIO
    PlayerPanel({ if (!isAudio && language != null) language = null else onDismiss() }, first, textUi(if (isAudio) R.string.cinema_audio else R.string.player_subtitles),
        textUi(R.string.remote_close), closeFocus = if (isAudio && focusAudio == null) first else null) {
        if (isAudio) {
              Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(vertical = PlasmaSpace.x1)) {
                    if (audio.isEmpty()) Text(state.audioStatus?.message(textUi) ?: textUi(app.plasmatv.tv.R.string.player_no_audio_tracks),
                    style = MaterialTheme.typography.bodyMedium, color = PlasmaColors.TextSecondary)
                    audio.forEach { option ->
                        key(option.key) {
                            OptionRow(TrackRules.shortName(option, textUi), TrackRules.details(option, textUi), option.selected, { controller.selectTrack(option); onDismiss() },
                                if (option == focusAudio) Modifier.focusRequester(first) else Modifier, enabled = option.supported, compact = true)
                        }
                    }
                }
                if (focusAudio != null) {
                    Spacer(Modifier.fillMaxWidth().height(PlasmaSize.MenuBorder).background(PlasmaColors.Stroke))
                    val delayLabel = remember(state.audioDelayMs, uiLang) {
                        val fmt = if (state.audioDelayMs % 100 == 0) app.plasmatv.tv.R.string.player_sec_1 else app.plasmatv.tv.R.string.player_sec_2
                        String.format(Locale.forLanguageTag(uiLang), textUi(fmt), state.audioDelayMs / 1_000.0)
                    }
                    AudioStepper(textUi(app.plasmatv.tv.R.string.player_audio_delay), delayLabel, textUi) {
                        controller.adjustAudioDelay(it * PlaybackAudioAdjustments.DELAY_STEP_MS)
                    }
                    AudioStepper(textUi(app.plasmatv.tv.R.string.player_audio_gain), if (state.audioGainAvailable) textUi(app.plasmatv.tv.R.string.player_gain_db, state.audioGainDb) else "—",
                        textUi, enabled = state.audioGainAvailable, onStep = controller::adjustAudioGain)
                }
                RequestFocusOnShow(first)
            } else {
              Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(vertical = PlasmaSpace.x1)) {
                val onOff = { controller.subtitlesOff(); onDismiss() }
                val off = state.subtitlesOff || text.none { it.selected }
                val byLanguage = text.groupBy { TrackRules.lang(it.language) }
                val grouped = byLanguage.size > LANGUAGE_GROUPING
                val selectedTrack = text.firstOrNull { it.selected && !state.subtitlesOff }
                if (grouped && language == null) {
                    OptionRow(textUi(app.plasmatv.tv.R.string.player_subs_off), null, off, onOff, if (off) Modifier.focusRequester(first) else Modifier)
                    byLanguage.forEach { (code, tracks) ->
                        val current = selectedTrack != null && TrackRules.lang(selectedTrack.language) == code
                        OptionRow(languageName(code, uiLang, textUi), textUi.plural(app.plasmatv.tv.R.plurals.player_tracks, tracks.size, tracks.size), current, { language = code ?: NO_LANGUAGE },
                            if (current) Modifier.focusRequester(first) else Modifier)
                    }
                } else {
                    val shown = if (grouped) byLanguage[language.takeIf { it != NO_LANGUAGE }].orEmpty() else text
                    if (grouped) OptionRow(textUi(app.plasmatv.tv.R.string.player_all_languages), null, false, { language = null }) else
                        OptionRow(textUi(app.plasmatv.tv.R.string.player_subs_off), null, off, onOff, if (off) Modifier.focusRequester(first) else Modifier)
                    val focusTrack = shown.firstOrNull { it.selected && !state.subtitlesOff } ?: if (grouped) shown.firstOrNull() else null
                    shown.forEach { option ->
                        OptionRow(TrackRules.shortName(option, textUi), TrackRules.details(option, textUi), option.selected && !state.subtitlesOff,
                            { controller.selectTrack(option); onDismiss() }, if (option == focusTrack) Modifier.focusRequester(first) else Modifier, enabled = option.supported)
                    }
                }
                // Restore focus when entering or leaving a language group.
                RequestFocusOnShow(first, language)
            }
        }
    }
}

@Composable
private fun AudioStepper(label: String, value: String, text: app.plasmatv.tv.ui.profile.UiText, enabled: Boolean = true, onStep: (Int) -> Unit) {
    Row(Modifier.fillMaxWidth().padding(horizontal = PlasmaSpace.x2, vertical = PlasmaSpace.x1),
        horizontalArrangement = Arrangement.spacedBy(PlasmaSpace.x2), verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f), style = MaterialTheme.typography.bodySmall, color = PlasmaColors.TextSecondary)
        AudioStepButton("−", text(app.plasmatv.tv.R.string.player_step_decrease, label), enabled) { onStep(-1) }
        Text(value, Modifier.width(PlasmaSize.PanelStepper * 2), style = MaterialTheme.typography.labelLarge,
            textAlign = TextAlign.Center, color = if (enabled) PlasmaColors.TextPrimary else PlasmaColors.TextTertiary)
        AudioStepButton("+", text(app.plasmatv.tv.R.string.player_step_increase, label), enabled) { onStep(1) }
    }
}

@Composable
private fun AudioStepButton(symbol: String, label: String, enabled: Boolean, onClick: () -> Unit) {
    TvButton(onClick, enabled = enabled, modifier = Modifier.size(PlasmaSize.PanelStepper).semantics { contentDescription = label },
        contentPadding = PaddingValues(PlasmaSpace.x1 / 4), shape = TvButtonDefaults.shape(CircleShape),
        scale = TvButtonDefaults.scale(focusedScale = 1f),
        colors = TvButtonDefaults.colors(containerColor = PlasmaColors.Surface4, contentColor = PlasmaColors.TextPrimary,
            focusedContainerColor = PlasmaColors.Focus, focusedContentColor = PlasmaColors.OnFocus)) {
        Text(symbol, Modifier.fillMaxWidth(), style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center)
    }
}

private fun languageName(code: String?, languageTag: String, text: app.plasmatv.tv.ui.profile.UiText): String = code?.let {
    val locale = Locale.forLanguageTag(languageTag)
    Locale.forLanguageTag(it).getDisplayLanguage(locale).replaceFirstChar { c -> c.titlecase(locale) }
        .takeIf { name -> name.isNotBlank() && name != it } ?: it.uppercase()
} ?: text(app.plasmatv.tv.R.string.player_language_unknown)

internal fun formatPlaybackSpeed(speed: Float, languageTag: String): String =
    "×" + java.text.DecimalFormat("0.##", java.text.DecimalFormatSymbols(Locale.forLanguageTag(languageTag))).format(speed)

/** «Настройки воспроизведения» (`tune`, 8.7): speed and frame format; applied at once. */
@Composable
private fun TunePanel(
    speed: Float, frame: FrameMode, onSpeed: (Float) -> Unit, onFrame: (FrameMode) -> Unit,
    onDismiss: () -> Unit, keep: Boolean, onKeep: (Boolean) -> Unit, auto: Boolean?, onAuto: (Boolean) -> Unit,
    state: PlaybackUiState, controller: PlaybackController, media: app.plasmatv.core.model.media.MediaId?, engineLabel: String, health: PlaybackHealth, stats: TorrentStats?, embedded: Boolean,
) {
    val first = remember { FocusRequester() }
    val language = LocalUiLanguage.current
    val text = app.plasmatv.tv.ui.profile.rememberProfileText()
    var qr by remember { mutableStateOf<String?>(null) }
    var diagnostics by remember { mutableStateOf(false) }
    val code = qr
    if (code != null) {
        val label = text(if (code.startsWith("https://")) R.string.cinema_share else R.string.cinema_diagnostics)
        PlayerPanel({ qr = null }, first, label, text(R.string.remote_close), compact = true) {
            Column(Modifier.fillMaxWidth().focusRequester(first).focusable(), horizontalAlignment = Alignment.CenterHorizontally) {
                app.plasmatv.tv.ui.settings.PairingQr(code, label)
                Text(code, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(PlasmaSpace.x3))
            }
        }
        return
    }
    if (diagnostics) {
        PlayerPanel({ diagnostics = false }, first, text(R.string.cinema_diagnostics), text(R.string.remote_close), compact = true) {
            val policy = controller.refill
            val memory = controller.adaptive
            val ahead = (state.bufferedMs - state.positionMs).coerceAtLeast(0)
            fun mbps(value: Double?) = value?.let { String.format(Locale.ROOT, "%.1f", it / 125000) } ?: "—"
            val reserve = health.runway?.let { clock((it * 1000).toLong()) } ?: "—"
            val total = policy.stalledMs(System.nanoTime() / 1_000_000)
            val info = text(R.string.cinema_health, engineLabel, mbps(health.speed), mbps(health.bitrate),
                clock(ahead), reserve, stats?.activePeers?.toString() ?: "—",
                stats?.preloadedBytes?.let { (it / MIB).toString() } ?: "—",
                (memory?.allocatedBytes ?: 0) / MIB, (memory?.budget ?: 0) / MIB,
                policy.stalls, clock(total), policy.lastMs, controller.startupMs?.toString() ?: "—", controller.droppedFrames,
                text(if (embedded) R.string.cinema_file_prefix else R.string.cinema_preloaded))
            Text(info, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(PlasmaSpace.x3))
            SettingRow("QR", null, { qr = listOfNotNull("Plasma " + app.plasmatv.tv.BuildConfig.VERSION_NAME,
                engineLabel, state.videoFormat, state.audioFormat, clock(state.positionMs)).joinToString(" / ") },
                Modifier.focusRequester(first), icon = PlasmaIcon.Info)
        }
        return
    }
    PlayerPanel(onDismiss, first, text(R.string.cinema_settings), text(R.string.remote_close), compact = true) {
        SettingRow(text(R.string.player_speed), null, { onSpeed(SPEEDS[(SPEEDS.indexOf(speed) + 1) % SPEEDS.size]) },
            Modifier.focusRequester(first), icon = PlasmaIcon.Gauge) {
            Text(if (speed == 1f) text(R.string.player_speed_normal) + " (1×)" else formatPlaybackSpeed(speed, language))
            PlasmaIconImage(PlasmaIcon.Chevron)
        }
        if (auto != null) SwitchRow(text(R.string.cinema_autoplay), null, auto, onAuto, icon = PlasmaIcon.Forward)
        if (state.audioGainAvailable) SwitchRow(text(R.string.cinema_boost),
            text(R.string.player_gain_db, state.audioGainDb), state.audioGainDb > 0,
            { controller.adjustAudioGain((if (it) 6 else 0) - state.audioGainDb) }, icon = PlasmaIcon.Tune)
        SwitchRow(text(R.string.cinema_remember), null, keep, onKeep, icon = PlasmaIcon.Bookmark)
        SettingRow(text(R.string.player_frame_format), text(frame.labelRes),
            { onFrame(FrameMode.entries[(frame.ordinal + 1) % FrameMode.entries.size]) }, icon = PlasmaIcon.Display)
        if (media?.namespace == "tmdb" && media.value.toLongOrNull() != null) {
            SettingRow(text(R.string.cinema_share), null, { qr = "https://www.themoviedb.org/${media.type.key}/${media.value}" }, icon = PlasmaIcon.Open)
        }
        SettingRow(text(R.string.cinema_diagnostics), null, { diagnostics = true }, icon = PlasmaIcon.Info)
    }
}

internal fun shouldCountNextEpisode(enabled: Boolean, reliable: Boolean, stopped: Boolean): Boolean = enabled && reliable && !stopped

@Composable
private fun NextEpisodeCard(next: NextEpisode, ended: Boolean, counting: Boolean, modifier: Modifier, onStay: () -> Unit) {
    var seconds by remember(next) { mutableIntStateOf(PlasmaMotion.NextCountdown) }
    val currentPlay by rememberUpdatedState(next.play)
    LaunchedEffect(counting) {
        while (counting && seconds > 0) { delay(1_000); seconds-- }
        if (counting && seconds == 0) currentPlay()
    }
    val watch = remember { FocusRequester() }
    val text = app.plasmatv.tv.ui.profile.rememberProfileText()
    ModalLayer(onStay, watch, Modifier.fillMaxSize(), contentAlignment = Alignment.BottomEnd) {
    Column(modifier.padding(end = PlasmaSpace.x12, bottom = PlasmaSize.PlayerBottomShade / 2).width(PlasmaSize.NextCard)
        .background(PlasmaColors.Surface1, RoundedCornerShape(PlasmaShape.Lg))
        .border(PlasmaSize.FocusWidth / 2, PlasmaColors.Stroke, RoundedCornerShape(PlasmaShape.Lg))
        .padding(PlasmaSpace.x5), verticalArrangement = Arrangement.spacedBy(PlasmaSpace.x2)) {
        Text(when {
            counting -> text(app.plasmatv.tv.R.string.player_next_in, seconds)
            ended -> text(app.plasmatv.tv.R.string.player_episode_ended)
            else -> text(app.plasmatv.tv.R.string.player_next_episode)
        }, style = MaterialTheme.typography.labelLarge, color = PlasmaColors.TextTertiary)
        Text(next.title, style = MaterialTheme.typography.titleLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
        Text(text(if (next.otherRelease) app.plasmatv.tv.R.string.player_other_release else app.plasmatv.tv.R.string.player_same_release), style = MaterialTheme.typography.bodySmall, color = PlasmaColors.TextSecondary)
        if (counting) Box(Modifier.fillMaxWidth().height(PlasmaSize.Progress).background(PlasmaColors.Focus.copy(alpha = PlasmaScrim.Track), RoundedCornerShape(50))) {
            Box(Modifier.fillMaxWidth(seconds / PlasmaMotion.NextCountdown.toFloat()).fillMaxHeight().background(PlasmaColors.Plasma, RoundedCornerShape(50)))
        }
        Row(Modifier.padding(top = PlasmaSpace.x2), horizontalArrangement = Arrangement.spacedBy(PlasmaSpace.x3)) {
            Button(onClick = next.play, modifier = Modifier.focusRequester(watch)) {
                PlayerIconImage(PlayerIcon.Play); Spacer(Modifier.width(PlasmaSpace.x2)); Text(text(app.plasmatv.tv.R.string.player_watch_now))
            }
            OutlinedButton(onClick = onStay) { Text(text(app.plasmatv.tv.R.string.player_stay)) }
        }
    }
    }
}

@Composable
private fun ErrorLayer(
    failure: PlaybackFailure, title: String, episodeLine: String?, positionMs: Long, saved: Boolean, backdropUrl: String?,
    onFiles: (() -> Unit)?, onSources: (() -> Unit)?, onRetry: () -> Unit, onExit: () -> Unit,
) {
    var details by remember(failure) { mutableStateOf(false) }
    val focus = remember(failure) { FocusRequester() }
    val text = app.plasmatv.tv.ui.profile.rememberProfileText()
    fun Modifier.helps(action: PlaybackErrorAction) = if (failure.action == action || action == PlaybackErrorAction.RETRY && onFiles == null) focusRequester(focus) else this
    // Back is left to the parent (file list); arrows stay inside the error.
    ModalLayer(null, focus) { Dimmed(backdropUrl, PlasmaScrim.ErrorDim) {
        TopBar(title, episodeLine, wallClock().format(HOURS), text(app.plasmatv.tv.R.string.player_stopped_at, clock(positionMs)))
        StateBlock(failure.title, Modifier.align(Alignment.Center), body = failure.message,
            caption = listOfNotNull(text(app.plasmatv.tv.R.string.player_position_saved).takeIf { saved }, text(app.plasmatv.tv.R.string.player_code, failure.code))
                .joinToString(" · ").replaceFirstChar { it.uppercase() }, icon = PlayerIcon.Error) {
            // All secondary: the white focus marks the suggested action, not a permanent primary colour.
            if (failure.code == NO_VIDEO) OutlinedButton(onClick = onExit) { Text(text(app.plasmatv.tv.R.string.player_back)) }
            if (failure.code != NO_VIDEO && onFiles != null) OutlinedButton(onClick = onFiles, modifier = Modifier.helps(PlaybackErrorAction.OTHER_FILE)) {
                PlayerIconImage(PlayerIcon.Episodes); Spacer(Modifier.width(PlasmaSpace.x2)); Text(text(app.plasmatv.tv.R.string.player_other_file))
            }
            if (onSources != null) OutlinedButton(onClick = onSources, modifier = Modifier.helps(PlaybackErrorAction.SOURCES)) {
                PlayerIconImage(PlayerIcon.Sources); Spacer(Modifier.width(PlasmaSpace.x2)); Text(text(app.plasmatv.tv.R.string.player_to_releases))
            }
            if (failure.code != NO_VIDEO) OutlinedButton(onClick = onRetry, modifier = Modifier.helps(PlaybackErrorAction.RETRY)) {
                PlayerIconImage(PlayerIcon.Retry); Spacer(Modifier.width(PlasmaSpace.x2)); Text(text(app.plasmatv.tv.R.string.player_retry))
            }
            GhostButton(onClick = { details = !details }) { Text(text(if (details) app.plasmatv.tv.R.string.player_hide else app.plasmatv.tv.R.string.player_details)) }
        }
        if (details) Text(failure.details, style = MaterialTheme.typography.bodySmall, color = PlasmaColors.TextTertiary,
            modifier = Modifier.align(Alignment.BottomCenter).padding(PlasmaSpace.x8))
    } }
}

internal fun clock(ms: Long): String {
    val total = ms.coerceAtLeast(0) / 1000
    return if (total >= 3600) "%d:%02d:%02d".format(total / 3600, total / 60 % 60, total % 60) else "%d:%02d".format(total / 60, total % 60)
}

private const val SEEK_STEP_MS = 10_000L
/** Statistics change in steps every 2 s while shown (6.1, rule 8). */
private const val STATS_INTERVAL_MS = 2_000L
/** The preparation splash refreshes its transfer values every second. */
private const val PREPARING_STATS_INTERVAL_MS = 1_000L
/** Below this the buffer line turns `warning` (8.7). */
private const val LOW_BUFFER_MS = 5_000L
/**
 * Full scale of the start and refill indicators with the player's own buffer (Media3 1.11.1 itself needs
 * only 1 s and 2 s). With «Свой буфер» the scale is the user's threshold.
 */
private const val START_BUFFER_MS = 3_000f
private const val REBUFFER_MS = 8_000f
internal fun startIndicatorMs(buffer: app.plasmatv.tv.data.PlayerBuffer) = if (buffer.custom) buffer.startSec * 1000f else START_BUFFER_MS
internal fun rebufferIndicatorMs(buffer: app.plasmatv.tv.data.PlayerBuffer) = if (buffer.custom) buffer.rebufferSec * 1000f else REBUFFER_MS
private const val LANGUAGE_GROUPING = 6
private const val NO_LANGUAGE = "\u0000"
private val SPEEDS = listOf(.75f, 1f, 1.25f, 1.5f, 2f)
private const val NEXT_WINDOW_MS = 30_000L
private const val SUBTITLES_ABOVE_CONTROLS = .45f
private val REVEAL_KEYS = setOf(KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_DPAD_LEFT,
    KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER)
private val MEDIA_KEYS = setOf(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, KeyEvent.KEYCODE_MEDIA_PLAY,
    KeyEvent.KEYCODE_MEDIA_PAUSE, KeyEvent.KEYCODE_MEDIA_REWIND, KeyEvent.KEYCODE_MEDIA_FAST_FORWARD)
