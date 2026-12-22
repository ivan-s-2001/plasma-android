package app.plasmatv.tv.playback

import android.content.Context
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.common.Tracks
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.datasource.TransferListener
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.LoadControl
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import app.plasmatv.core.model.media.MediaId
import app.plasmatv.core.model.media.MediaType
import app.plasmatv.tv.data.history.ProgressPolicy
import app.plasmatv.tv.data.history.ProgressUpdate
import app.plasmatv.tv.data.history.ResumeDecision
import app.plasmatv.tv.data.history.SourceKey
import app.plasmatv.tv.data.history.Viewing
import app.plasmatv.tv.data.history.WatchHistory
import android.view.Surface
import app.plasmatv.core.model.media.EpisodeRef
import androidx.media3.common.C
import androidx.media3.common.MimeTypes
import androidx.media3.common.TrackSelectionOverride
import app.plasmatv.tv.ui.files.TorrentSelectionState
import java.util.UUID
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

data class PlaybackUiState(
    val player: ExoPlayer? = null,
    val positionMs: Long = 0,
    val durationMs: Long = 0,
    val bufferedMs: Long = 0,
    /** A video frame has been shown in this playback; before it the screen shows preparation. */
    val started: Boolean = false,
    val buffering: Boolean = false,
    val playing: Boolean = false,
    /** Playback reached the end; the screen offers the next episode. */
    val ended: Boolean = false,
    val audioStatus: AudioTrackStatus? = null,
    val audioDecoder: String? = null,
    val videoDecoder: String? = null,
    val recovery: String? = null,
    /** User-visible explanation, built from stable error codes only. */
    val error: String? = null,
    /** Headline, code, suggested action and typed diagnostics of [error]; never exception text. */
    val failure: PlaybackFailure? = null,
    /** Another source of the same movie has a position: the user chooses before playback. */
    val resumeOffer: ResumeDecision.Offer? = null,
    /** Shown once after an automatic resume. */
    val resumedFromMs: Long? = null,
    /** Selectable audio/subtitle tracks of the current player. */
    val tracks: List<TrackOption> = emptyList(),
    /** Subtitle tracks are disabled by the user. */
    val subtitlesOff: Boolean = false,
    /** Confirmed episode being watched, for the overlay title. */
    val episode: app.plasmatv.core.model.media.EpisodeRef? = null,
    /** Playing video and audio, e.g. «1080p HEVC», «AC-3 5.1»; null until known. */
    val videoFormat: String? = null,
    val videoFrameRate: Float = 0f,
    val audioFormat: String? = null,
    val speed: Float = 1f,
    val audioDelayMs: Int = 0,
    val audioGainDb: Int = 0,
    val audioGainAvailable: Boolean = false,
    val introChapter: IntroChapter? = null,
    val introVisible: Boolean = false,
)

/** What is being watched: identity for history, never part of the stream request. */
class PlaybackTarget(
    val media: MediaId?,
    val title: String?,
    val source: SourceKey,
    val magnet: String? = null,
    val fromStart: Boolean = false,
    val episodes: List<EpisodeRef>? = null,
    /** Localized TMDB title logo for the splash (8.7); null when the language has none. */
    val titleLogoUrl: String? = null,
) {
    internal suspend fun viewing(history: WatchHistory, ready: TorrentSelectionState.Ready, stage: StagedStart? = null): Viewing? {
        val id = media ?: return null
        if (id.type == MediaType.MOVIE) return Viewing.Movie(id)
        val refs = episodes ?: ready.playbackEpisodes
        return when {
            refs != null -> refs.firstOrNull()?.let { Viewing.Episode(it) } ?: Viewing.FileOnly(id)
            stage != null -> stage.episode?.let { Viewing.Episode(it) } ?: Viewing.FileOnly(id)
            else -> history.episodeFor(id, source)?.let { Viewing.Episode(it) } ?: Viewing.SeriesFile(id)
        }
    }
}

/** Inputs held until the new stream has rendered a frame. */
internal class StagedStart(
    val surface: Surface,
    val episode: EpisodeRef?,
    val positionMs: Long?,
)

/**
 * Owns one ExoPlayer for one Ready selection. Foreground only: [stop] releases decoders and
 * readers (position kept in memory and saved to history), [start] recreates them. Torrent
 * ownership stays with the selection/holder. Must be used from the main thread.
 *
 * Fallback budget per Ready (also across stop/start and user retry): one switch to system
 * audio after an FFmpeg audio failure, one video decoder exclusion after a MediaCodec failure.
 */
@androidx.annotation.OptIn(UnstableApi::class)
class PlaybackController internal constructor(
    context: Context,
    private val ready: TorrentSelectionState.Ready,
    private val target: PlaybackTarget,
    private val history: WatchHistory,
    private val subtitleFetcher: SubtitleFetcher,
    /** Outlives the controller: the final save after [close] must not be cancelled. */
    private val appScope: CoroutineScope,
    stagedStart: StagedStart? = null,
    private val audioLanguage: String = TrackRules.PREFERRED_LANGUAGE,
    private val subtitleDefault: app.plasmatv.tv.data.SubtitleDefault? = null,
    private val buffer: app.plasmatv.tv.data.PlayerBuffer = app.plasmatv.tv.data.PlayerBuffer(),
    /** Text of the profile language; the default follows the system language (tests, probes). */
    private val text: app.plasmatv.tv.ui.profile.UiText = app.plasmatv.tv.ui.profile.ProfileText(context.applicationContext),
) {
    private val context = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val _state = MutableStateFlow(PlaybackUiState())
    val state: StateFlow<PlaybackUiState> = _state.asStateFlow()

    private val introWindow = IntroSkipWindow()
    /** The screen reports whether the offer button is on screen; its 8 s run only then. */
    private var introShownOnScreen = false
    private var player: ExoPlayer? = null
    internal val refill = RefillPolicy()
    internal var adaptive: PlasmaLoadControl? = null
        private set
    private var droppedBeforeRestart = 0
    internal val droppedFrames get() = droppedBeforeRestart + (player?.videoDecoderCounters?.droppedBufferCount ?: 0)
    private var createdAt = 0L
    internal var startupMs: Long? = null
        private set
    private val positionEvents = PlaybackPositionEvents { write ->
        player?.let { save(it, write.ended, write.flush) }
    }
    private var foreground = false
    @Volatile private var frameRateAuto = false
    private var closed = false
    private var resolveJob: Job? = null
    private var usbPrimeJob: Job? = null
    private var usbPrimeAttempted = false
    private var usbPrimeStartedAt: Long? = null
    private var decision: ResumeDecision? = null

    private var positionMs = 0L
    @Volatile private var stage = stagedStart
    private var wantsPlay = stagedStart == null
    private var speed = 1f
    private val audioAdjustments = PlaybackAudioAdjustments()
    private var systemAudio = false
    private var excludedVideoDecoders = emptySet<String>()
    private var videoFallbackUsed = false
    private var forceDolbyVisionBaseLayer = false
    private var preferSoftwareMpeg4 = true
    private val recovery = PlaybackRecovery()
    private val stallWatchdog = StreamStallWatchdog()
    // A counter belongs to one player; late callbacks from a released player cannot keep a
    // new one alive. It counts only the actual media reader, not sidecars or torrent-wide speed.
    private var videoBytesRead = AtomicLong()

    private var generation = 0
    private val sessionId = UUID.randomUUID().toString()
    private var sequence = 0L
    private var lastSavedAt = 0L
    private var saveChain: Job? = null

    /** Resolved once: movie, confirmed episode or unmapped series file; null without media identity. */
    private var viewing: Viewing? = null
    private var storedTracks: TrackPreference? = null
    /** The user's choice in this playback; survives player re-creation. */
    private var chosenTracks: TrackPreference? = null
    private var tracksApplied = false
    private val subtitleDir = "subs-" + UUID.randomUUID()

    init {
        scope.launch {
            while (isActive) {
                player?.let { p ->
                    positionMs = p.currentPosition.coerceAtLeast(0)
                    _state.update { it.copy(positionMs = positionMs, durationMs = p.duration.coerceAtLeast(0),
                        bufferedMs = p.bufferedPosition.coerceAtLeast(0),
                        introVisible = it.started && introWindow.visible(it.introChapter, positionMs, android.os.SystemClock.elapsedRealtime(), introShownOnScreen)) }
                    val now = System.currentTimeMillis()
                    if (p.isPlaying && now - lastSavedAt >= ProgressPolicy.SAVE_INTERVAL_MS) positionEvents.tick()
                    observeStreamProgress(p)
                }
                // Once a second: the bar and times change in steps, a faster tick only redraws the whole screen (6.1, rule 8).
                delay(POSITION_TICK_MS)
            }
        }
    }

    /** Main thread: no extra polling, network calls or cache/engine restarts. */
    private fun observeStreamProgress(p: ExoPlayer) {
        val playbackState = p.playbackState
        val active = foreground && stage == null && p.playWhenReady &&
            p.playbackSuppressionReason == Player.PLAYBACK_SUPPRESSION_REASON_NONE &&
            (playbackState == Player.STATE_BUFFERING || playbackState == Player.STATE_READY)
        val action = stallWatchdog.sample(android.os.SystemClock.elapsedRealtime(), active,
            playbackState == Player.STATE_BUFFERING, p.isPlaying, p.currentPosition.coerceAtLeast(0),
            p.bufferedPosition.coerceAtLeast(0), videoBytesRead.get(), p.playbackParameters.speed)
            ?: return
        recoverStalledStream(action)
    }

    private fun recoverStalledStream(action: StallRecovery) {
        when (action) {
            StallRecovery.REOPEN -> {
                android.util.Log.i(TAG, "recovery=StalledStreamReopen posMs=$positionMs")
                _state.update { it.copy(buffering = true, recovery = text(app.plasmatv.tv.R.string.player_recovery_reopening)) }
                // release before recreation; keep the Ready lease, cache, source identity,
                // position, selected tracks and playback settings exactly as for codec recovery.
                restartAfterFallback(1_000L)
            }
            StallRecovery.EXHAUSTED -> {
                android.util.Log.w(TAG, "recovery=StalledStreamExhausted posMs=$positionMs")
                release(saveProgress = true)
                val failure = PlaybackFailure(
                    text(app.plasmatv.tv.R.string.player_err_title_stall),
                    text(app.plasmatv.tv.R.string.player_err_msg_stall),
                    STREAM_STALLED, PlaybackErrorAction.SOURCES,
                    text(app.plasmatv.tv.R.string.player_err_details_stall))
                _state.update { it.copy(buffering = false, recovery = null, error = failure.message, failure = failure) }
            }
        }
    }

    fun dismissIntro() {
        introWindow.dismiss()
        _state.update { it.copy(introVisible = false) }
    }

    /** The screen reports whether the offer is actually displayed; hidden time does not count. */
    internal fun introDisplayed(displayed: Boolean) { introShownOnScreen = displayed }

    fun skipIntro() {
        val chapter = _state.value.introChapter ?: return
        dismissIntro()
        seekTo(chapter.endMs)
    }

    fun start() {
        if (closed) return
        foreground = true
        when (val d = decision) {
            null -> if (resolveJob == null) resolveJob = scope.launch {
                // History is local; a failure must never block playback.
                val resolved = try { resolveHistory() } catch (e: CancellationException) { throw e } catch (_: Exception) { ResumeDecision.FromStart(0) }
                val start = stage?.positionMs
                apply(if (start != null && resolved is ResumeDecision.FromStart) ResumeDecision.Continue(start, resolved.generation) else resolved)
            }
            is ResumeDecision.Offer -> Unit
            else -> createPlayer()
        }
    }

    private suspend fun resolveHistory(): ResumeDecision {
        val stagedStart = stage
        val media = target.media ?: return ResumeDecision.FromStart(0)
        val v = target.viewing(history, ready, stagedStart) ?: return ResumeDecision.FromStart(0)
        viewing = v
        (v as? Viewing.Episode)?.let { e -> _state.update { it.copy(episode = e.ref) } }
        storedTracks = history.trackPreference(media)
        val resume = history.resume(v, target.source, fromStart = target.fromStart)
        val transferred = stagedStart?.positionMs
        return when {
            transferred != null -> ResumeDecision.Continue(transferred, when (resume) {
                is ResumeDecision.Continue -> resume.generation
                is ResumeDecision.FromStart -> resume.generation
                is ResumeDecision.Offer -> resume.generation
            })
            stagedStart != null && resume is ResumeDecision.Offer -> ResumeDecision.Continue(resume.positionMs, resume.generation)
            else -> resume
        }
    }

    private fun apply(resolved: ResumeDecision) {
        when (resolved) {
            is ResumeDecision.Offer -> {
                decision = resolved
                generation = resolved.generation
                _state.update { it.copy(resumeOffer = resolved) }
            }
            is ResumeDecision.Continue -> {
                decision = resolved
                generation = resolved.generation
                positionMs = resolved.positionMs
                _state.update { it.copy(resumedFromMs = resolved.positionMs) }
                if (foreground) createPlayer()
            }
            is ResumeDecision.FromStart -> {
                decision = resolved
                generation = resolved.generation
                if (foreground) createPlayer()
            }
        }
    }

    /** Answer to [PlaybackUiState.resumeOffer]: continue from the other source's position or start over. */
    fun answerOffer(resume: Boolean) {
        val offer = decision as? ResumeDecision.Offer ?: return
        _state.update { it.copy(resumeOffer = null) }
        apply(if (resume) ResumeDecision.Continue(offer.positionMs, offer.generation)
            else ResumeDecision.FromStart(offer.generation + 1))
    }

    fun stop() {
        foreground = false
        usbPrimeJob?.cancel()
        usbPrimeJob = null
        if (startupMs == null) { usbPrimeStartedAt = null; createdAt = 0L }
        recovery.cancelPending()
        release(saveProgress = true)
    }

    /** Final: saves, releases, stops the ticker. Torrent ownership is not touched. */
    fun close() {
        if (closed) return
        stop()
        closed = true
        scope.cancel()
        appScope.launch { runCatching { subtitleFetcher.delete(subtitleDir) } }
    }

    internal suspend fun awaitPositionSave() { saveChain?.join() }

    internal fun saveBeforeSwitch(): Long {
        val p = player ?: return positionMs
        positionEvents.stopped(p.playbackState)
        return p.currentPosition.coerceAtLeast(0)
    }

    internal suspend fun awaitProgressSave() {
        saveChain?.join()
    }

    internal fun activate(playWhenReady: Boolean, speed: Float, previous: PlaybackController) {
        check(stage != null)
        saveChain = previous.saveChain
        stage = null
        wantsPlay = playWhenReady
        setSpeed(speed)
        player?.playWhenReady = playWhenReady
    }

    fun togglePlay() {
        val p = player
        if (p == null) {
            if (foreground && _state.value.buffering && _state.value.error == null) wantsPlay = !wantsPlay
            return
        }
        if (p.playbackState == Player.STATE_ENDED) p.seekTo(0)
        p.playWhenReady = !p.playWhenReady
    }
    fun play() {
        if (player == null && foreground && _state.value.buffering && _state.value.error == null) wantsPlay = true
        player?.play()
    }
    /** Kept across stop/start (a recreated player gets it again). */
    fun setSpeed(value: Float) {
        speed = value
        player?.setPlaybackSpeed(value)
        _state.update { it.copy(speed = value) }
    }
    fun pause() {
        if (player == null && foreground && _state.value.buffering && _state.value.error == null) wantsPlay = false
        player?.pause()
    }
    internal fun setFrameRateAuto(enabled: Boolean, afrOwnsSurface: Boolean = false) {
        frameRateAuto = enabled
        player?.let { configureFrameRateHint(it, _state.value.videoFrameRate, afrOwnsSurface) }
    }

    private fun configureFrameRateHint(p: ExoPlayer, effectiveRate: Float, afrOwnsSurface: Boolean = false) {
        p.setVideoChangeFrameRateStrategy(if (useMedia3FrameRateHint(frameRateAuto, effectiveRate, afrOwnsSurface))
            C.VIDEO_CHANGE_FRAME_RATE_STRATEGY_ONLY_IF_SEAMLESS else C.VIDEO_CHANGE_FRAME_RATE_STRATEGY_OFF)
    }
    // Show the new position at once: the ticker updates only once a second.
    internal fun adjustAudioDelay(deltaMs: Int) {
        audioAdjustments.setDelay(audioAdjustments.delayMs + deltaMs)
        _state.update { it.copy(audioDelayMs = audioAdjustments.delayMs) }
    }

    internal fun adjustAudioGain(deltaDb: Int) {
        val current = _state.value
        if (!current.audioGainAvailable) return
        val gainDb = (current.audioGainDb + deltaDb).coerceIn(0, PlaybackAudioAdjustments.MAX_GAIN_DB)
        audioAdjustments.setGain(gainDb)
        _state.update { it.copy(audioGainDb = gainDb) }
    }

    fun seekBack() { player?.let { p -> p.seekBack(); _state.update { refreshIntro(it, p.currentPosition.coerceAtLeast(0)) } } }
    fun seekForward() { player?.let { p -> p.seekForward(); _state.update { refreshIntro(it, p.currentPosition.coerceAtLeast(0)) } } }
    fun seekTo(positionMs: Long) {
        val p = player ?: return
        val duration = p.duration.takeIf { it > 0 } ?: return
        val target = positionMs.coerceIn(0, duration)
        p.seekTo(target)
        // The ticker would show the old position for up to one interval after the commit; the offer
        // re-evaluates at once, so a seek out of the chapter cannot leave a stale button behind.
        _state.update { refreshIntro(it, target) }
    }

    /** Position and offer re-evaluated outside the 1 Hz ticker, e.g. right after a seek. */
    private fun refreshIntro(state: PlaybackUiState, positionMs: Long): PlaybackUiState = state.copy(positionMs = positionMs,
        introVisible = state.started && introWindow.visible(state.introChapter, positionMs, android.os.SystemClock.elapsedRealtime(), introShownOnScreen))

    fun retry() {
        if (closed) return
        recovery.resetOnUserRetry()
        stallWatchdog.resetOnUserRetry()
        if (startupMs == null) { usbPrimeStartedAt = null; createdAt = 0L }
        _state.update { it.copy(error = null, failure = null, recovery = null) }
        wantsPlay = true
        release(saveProgress = false)
        if (foreground) createPlayer()
    }

    private fun createPlayer() {
        if (player != null || closed || _state.value.error != null || _state.value.resumeOffer != null || usbPrimeJob?.isActive == true) return
        val primeBytes = usbPrimeBytes(ready.handle, positionMs, stage != null)
        if (!usbPrimeAttempted && primeBytes > 0) {
            usbPrimeAttempted = true
            usbPrimeStartedAt = android.os.SystemClock.elapsedRealtime()
            usbPrimeJob = scope.launch {
                primeUsbVideo(ready.handle, primeBytes)
                usbPrimeJob = null
                if (foreground && !closed) createPlayer()
            }
            return
        }
        // Media3's default error logger can include source URLs. Never log private locators.
        androidx.media3.common.util.Log.setLogLevel(androidx.media3.common.util.Log.LOG_LEVEL_OFF)
        val videoUri = android.net.Uri.parse(ready.handle.uri)
        val bytes = AtomicLong()
        videoBytesRead = bytes
        val http = DefaultHttpDataSource.Factory()
            .setTransferListener(object : TransferListener {
                override fun onTransferInitializing(source: DataSource, spec: DataSpec, network: Boolean) = Unit
                override fun onTransferStart(source: DataSource, spec: DataSpec, network: Boolean) = Unit
                override fun onBytesTransferred(source: DataSource, spec: DataSpec, network: Boolean, count: Int) {
                    if (network && spec.uri == videoUri) bytes.addAndGet(count.toLong())
                }
                override fun onTransferEnd(source: DataSource, spec: DataSpec, network: Boolean) = Unit
            })
            .setDefaultRequestProperties(ready.handle.requestHeaders.toMap())
            .setConnectTimeoutMs(15_000).setReadTimeoutMs(30_000)
        val low = constrainedTv(context)
        val automaticBudget = autoPlayerMiB(Runtime.getRuntime().maxMemory() / MIB, defaultHeapHeadroomBytes() / MIB, low) * MIB
        val budget = if (!buffer.custom) automaticBudget else if (low) minOf(targetBufferBytes(buffer), automaticBudget)
            else targetBufferBytes(buffer)
        val loadControl = PlasmaLoadControl(buffer, androidx.media3.exoplayer.upstream.DefaultAllocator(true, C.DEFAULT_BUFFER_SEGMENT_SIZE),
            { stage != null }, ::defaultHeapHeadroomBytes, budget, refill, constrained = low)
        adaptive = loadControl
        // Measure the whole automated startup (including recovery), not just its last attempt.
        if (createdAt == 0L) createdAt = usbPrimeStartedAt ?: android.os.SystemClock.elapsedRealtime()
        val p = ExoPlayer.Builder(context,
            PlaybackRenderers(context, systemAudio, excludedVideoDecoders, preferSoftwareMpeg4, audioAdjustments))
            // Media3 1.11 declares single-track subtitle sources at prepare time without IO.
            // Their custom URI downloads/normalizes only the selected sidecar on its loader.
            .setMediaSourceFactory(DefaultMediaSourceFactory(
                LazySubtitleDataSource.Factory(
                    androidx.media3.datasource.DefaultDataSource.Factory(context, DeferredOpenDataSource.Factory(http)),
                    ready.subtitles, subtitleFetcher, subtitleDir,
                ),
                PlaybackExtractors(context, forceDolbyVisionBaseLayer),
            ).setLoadErrorHandlingPolicy(StreamLoadPolicy(remoteStream = !ready.handle.embedded)))
            .setSeekBackIncrementMs(10_000).setSeekForwardIncrementMs(10_000)
            .setLoadControl(loadControl)
            // Media3's fixed stuck timers misjudge slow torrents and imprecise durations. The
            // controller watches actual playback, buffer and video bytes instead.
            .setStuckBufferingDetectionTimeoutMs(Int.MAX_VALUE)
            .setStuckPlayingNotEndingTimeoutMs(Int.MAX_VALUE)
            // Give slow TV hardware decoders (Amlogic/Tegra) extra time to release the surface on background/switch.
            .setDetachSurfaceTimeoutMs(DETACH_SURFACE_TIMEOUT_MS)
            // Media3 holds a partial wake lock and a Wi-Fi lock while the player is ready/buffering
            // (owner decision 2026-12-20: Wi-Fi stays awake during preparation and playback; the
            // preparing phase before the player starts is covered by the engine service lock).
            .setWakeMode(C.WAKE_MODE_NETWORK)
            .build()
        configureFrameRateHint(p, _state.value.videoFrameRate)
        val frameRateListener = PlaybackFrameRateListener({ frameRateAuto }) { rate ->
            // This callback belongs to the renderer thread. Only the resulting rate crosses
            // to Main, guarded by the owning player and current DEVICE preference.
            scope.launch {
                if (player === p && frameRateAuto) {
                    android.util.Log.i(TAG, "estimated video fps=$rate")
                    _state.update { it.copy(videoFrameRate = rate) }
                }
            }
        }
        p.setVideoFrameMetadataListener(frameRateListener)
        var videoIdentity: FrameRateVideoIdentity? = null
        player = p
        _state.update { it.copy(player = p, started = it.started && stage == null, ended = false,
            audioStatus = null, audioDecoder = null, videoDecoder = null, audioGainAvailable = false) }
        p.addAnalyticsListener(object : AnalyticsListener {
            override fun onVideoInputFormatChanged(eventTime: AnalyticsListener.EventTime, format: androidx.media3.common.Format,
                decoderReuseEvaluation: androidx.media3.exoplayer.DecoderReuseEvaluation?) {
                if (player === p) {
                    val identity = FrameRateVideoIdentity.of(format.frameRate, format.width, format.height)
                    if (identity != videoIdentity) {
                        videoIdentity = identity
                        _state.update { it.copy(videoFrameRate = standardFrameRate(format.frameRate.toDouble()) ?: 0f) }
                    }
                }
            }

            override fun onAudioTrackInitialized(eventTime: AnalyticsListener.EventTime, audioTrackConfig: AudioSink.AudioTrackConfig) {
                if (player === p) _state.update { it.copy(audioGainAvailable = audioTrackConfig.encoding == C.ENCODING_PCM_16BIT) }
            }

            override fun onAudioDisabled(eventTime: AnalyticsListener.EventTime, decoderCounters: androidx.media3.exoplayer.DecoderCounters) {
                if (player === p) _state.update { it.copy(audioGainAvailable = false) }
            }

            override fun onAudioDecoderInitialized(eventTime: AnalyticsListener.EventTime, decoderName: String, initializedTimestampMs: Long, initializationDurationMs: Long) {
                val name = safeCodecToken(decoderName)
                _state.update { it.copy(audioDecoder = name) }
                android.util.Log.i(TAG, "audioDecoder=$name")
            }
            override fun onVideoDecoderInitialized(eventTime: AnalyticsListener.EventTime, decoderName: String, initializedTimestampMs: Long, initializationDurationMs: Long) {
                val name = safeCodecToken(decoderName)
                _state.update { it.copy(videoDecoder = name) }
                android.util.Log.i(TAG, "videoDecoder=$name")
            }
        })
        p.addListener(object : Player.Listener {
            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                if (player === p && reason != Player.MEDIA_ITEM_TRANSITION_REASON_REPEAT) {
                    frameRateListener.onMediaItemChanged()
                    videoIdentity = null
                    _state.update { it.copy(videoFrameRate = 0f) }
                }
            }
            override fun onTracksChanged(tracks: Tracks) {
                val chapters = tracks.groups.flatMap { group ->
                    (0 until group.length).flatMap { index ->
                        val metadata = group.getTrackFormat(index).metadata
                        (0 until (metadata?.length() ?: 0)).mapNotNull { entry ->
                            (metadata?.get(entry) as? androidx.media3.extractor.metadata.Chapter)
                                // Hidden editions and chapters never name an intro (W6 R5).
                                ?.takeUnless { it.isHidden }
                                ?.let { IntroChapter(it.title?.value, it.startTimeMs, it.endTimeMs) }
                        }
                    }
                }
                val intro = selectIntroChapter(normalizeIntroChapters(chapters))
                val options = trackOptions(tracks)
                _state.update { it.copy(introChapter = intro ?: it.introChapter, audioStatus = audioTrackStatus(tracks), tracks = options,
                    videoFormat = TrackRules.videoFormat(tracks), audioFormat = TrackRules.audioFormat(tracks),
                    subtitlesOff = p.trackSelectionParameters.disabledTrackTypes.contains(C.TRACK_TYPE_TEXT)) }
                if (!tracksApplied && options.isNotEmpty()) {
                    tracksApplied = true
                    applyPreference(p, options, chosenTracks ?: storedTracks)
                }
            }
            override fun onTimelineChanged(timeline: Timeline, reason: Int) {
                val start = stage?.positionMs ?: return
                val duration = p.duration
                // Different cuts can end before the requested timestamp. Stage a frame near the end.
                if (duration > 0 && start >= duration && p.currentPosition >= duration) {
                    p.seekTo((duration - 1_000).coerceAtLeast(0))
                }
            }
            override fun onIsPlayingChanged(isPlaying: Boolean) {
                _state.update { it.copy(playing = isPlaying) }
            }
            override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
                if (player === p) {
                    stallWatchdog.resetObservation()
                    positionEvents.playWhenReadyChanged(playWhenReady, p.playbackState)
                }
            }
            override fun onPositionDiscontinuity(oldPosition: Player.PositionInfo, newPosition: Player.PositionInfo, reason: Int) {
                if (player === p && (reason == Player.DISCONTINUITY_REASON_SEEK ||
                    reason == Player.DISCONTINUITY_REASON_SEEK_ADJUSTMENT)) stallWatchdog.resetObservation()
            }
            override fun onRenderedFirstFrame() {
                if (player === p) {
                    if (startupMs == null) startupMs = android.os.SystemClock.elapsedRealtime() - createdAt
                    recovery.onFirstFrame()
                    _state.update { it.copy(started = true) }
                }
            }
            override fun onPlaybackStateChanged(state: Int) {
                if (player !== p) return
                val missingVideo = missingVideoFailure(state == Player.STATE_READY, p.currentTracks.groups.map { it.type }, text)
                if (missingVideo != null) {
                    release(saveProgress = false)
                    _state.update { it.copy(buffering = false, error = missingVideo.message, failure = missingVideo) }
                    return
                }
                _state.update { it.copy(buffering = state == Player.STATE_BUFFERING, ended = state == Player.STATE_ENDED) }
                if (player === p) positionEvents.playbackStateChanged(state)
            }
            override fun onPlayerError(e: PlaybackException) { if (player === p) onError(e) }
        })
        stage?.let { p.setVideoSurface(it.surface) }
        tracksApplied = false
        p.trackSelectionParameters = p.trackSelectionParameters.buildUpon()
            .setPreferredAudioLanguages(audioLanguage).build()
        p.setMediaItem(MediaItem.Builder().setUri(ready.handle.uri).setMimeType(ready.handle.mimeType)
            .setSubtitleConfigurations(ready.subtitles.mapIndexed { i, sub ->
                MediaItem.SubtitleConfiguration.Builder(lazySubtitleUri(i))
                    .setId("$EXTERNAL_ID_PREFIX$i")
                    .setMimeType(subtitleMime(sub.file.extension))
                    .setLanguage(sub.language)
                    .setLabel(sub.label)
                    .build()
            }).build(), positionMs)
        p.playWhenReady = wantsPlay
        if (speed != 1f) p.setPlaybackSpeed(speed)
        p.prepare()
    }

    private var cancelledSwitch = false

    internal fun noteCancelledSwitch() { cancelledSwitch = true }

    private fun onError(e: PlaybackException) {
        val s = _state.value
        val details = playbackFailureDetails(e, s.audioDecoder, s.videoDecoder, text)
        android.util.Log.w(TAG, details)
        val status = httpStatusOf(e)
        val embedded = ready.handle.embedded
        if (status != null) {
            val engine = if (embedded) "embedded" else "external"
            android.util.Log.w(TAG, "httpStatus=$status engine=$engine cancelledSwitch=$cancelledSwitch")
        }
        if (canFallbackAudio(e, systemAudio)) {
            systemAudio = true
            _state.update { it.copy(recovery = text(app.plasmatv.tv.R.string.player_recovery_system_audio)) }
            restartAfterFallback()
            return
        }
        val rendererFailure = e as? androidx.media3.exoplayer.ExoPlaybackException
        val conversionFailure = generateSequence(e as Throwable?) { it.cause }.take(8)
            .any { it is Dv7Converter.ConversionException }
        val dolbyVisionDecoderFailure = isVideoDecoderFailure(rendererFailure) &&
            hasDolbyVisionHevcBaseLayer(rendererFailure?.rendererFormat)
        if (!forceDolbyVisionBaseLayer && (conversionFailure || dolbyVisionDecoderFailure)) {
            forceDolbyVisionBaseLayer = true
            android.util.Log.i(TAG, "recovery=DolbyVisionBaseLayer")
            _state.update { it.copy(recovery = text(app.plasmatv.tv.R.string.player_recovery_hdr_base)) }
            restartAfterFallback()
            return
        }
        if (preferSoftwareMpeg4 && isVideoDecoderFailure(rendererFailure) &&
            rendererFailure?.rendererName == SOFTWARE_VIDEO_RENDERER &&
            rendererFailure.rendererFormat?.sampleMimeType == "video/mp4v-es"
        ) {
            preferSoftwareMpeg4 = false
            android.util.Log.i(TAG, "recovery=Mpeg4MediaCodec")
            _state.update { it.copy(recovery = text(app.plasmatv.tv.R.string.player_recovery_system_video)) }
            restartAfterFallback()
            return
        }
        if (foreground && stage == null && player?.playWhenReady == true &&
            e.errorCode in setOf(PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
                PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT)) {
            // Once this shared budget is exhausted, preserve the actual network code/details
            // in the normal error screen rather than claiming a watchdog-detected freeze.
            if (stallWatchdog.recover() == StallRecovery.REOPEN) {
                recoverStalledStream(StallRecovery.REOPEN)
                return
            }
        }
        when (val action = recovery.nextAction(e, started = s.started)) {
            is RecoveryAction.StartupRetry -> {
                android.util.Log.i(TAG, "recovery=StartupRetry attempt=${action.attempt} delayMs=${action.delayMs}")
                _state.update { it.copy(recovery = text(app.plasmatv.tv.R.string.player_recovery_reopening)) }
                restartAfterFallback(action.delayMs)
                return
            }
            RecoveryAction.MidPlaybackRestart -> {
                android.util.Log.i(TAG, "recovery=MidPlaybackRestart posMs=$positionMs")
                _state.update { it.copy(recovery = text(app.plasmatv.tv.R.string.player_recovery_restarting)) }
                restartAfterFallback()
                return
            }
            null -> Unit
        }
        val failedVideo = videoFallbackDecoder(context, e, s.videoDecoder, videoFallbackUsed)
        if (failedVideo != null) {
            excludedVideoDecoders = excludedVideoDecoders + failedVideo
            videoFallbackUsed = true
            _state.update { it.copy(recovery = text(app.plasmatv.tv.R.string.player_recovery_other_video)) }
            restartAfterFallback()
            return
        }
        // Release readers immediately; the torrent stays owned for another file/retry.
        release(saveProgress = true)
        val unsupported4k = is4kUnsupportedOnHardware(e)
        val failure = playbackFailure(e.errorCode, status, details, text, unsupported4k = unsupported4k, embedded = embedded)
        _state.update { it.copy(error = failure.message, failure = failure) }
    }

    private fun restartAfterFallback(delayMs: Long = 0L) {
        release(saveProgress = false)
        // Not from inside the failing player's callback; cancelled on stop()/close().
        recovery.schedule(scope, delayMs) { if (foreground && !closed) createPlayer() }
    }

    private fun release(saveProgress: Boolean) {
        stallWatchdog.resetObservation()
        introWindow.suspendClock()
        val p = player ?: return
        positionMs = p.currentPosition.coerceAtLeast(0)
        wantsPlay = p.playWhenReady
        if (saveProgress) positionEvents.stopped(p.playbackState)
        val a = p.audioDecoderCounters?.apply { ensureUpdated() }
        val v = p.videoDecoderCounters?.apply { ensureUpdated() }
        android.util.Log.i(TAG, "release audioOutput=${a?.renderedOutputBufferCount} videoOutput=${v?.renderedOutputBufferCount} videoDropped=${v?.droppedBufferCount}")
        droppedBeforeRestart += v?.droppedBufferCount ?: 0
        adaptive = null
        player = null
        p.release()
        _state.update { it.copy(player = null, playing = false) }
    }

    private fun trackOptions(tracks: Tracks): List<TrackOption> = tracks.groups.flatMapIndexed { g, group ->
        val kind = when (group.type) { C.TRACK_TYPE_AUDIO -> TrackKind.AUDIO; C.TRACK_TYPE_TEXT -> TrackKind.TEXT; else -> return@flatMapIndexed emptyList() }
        (0 until group.length).map { t ->
            val f = group.getTrackFormat(t)
            TrackOption(kind, g, t, f.language, f.label,
                // Subtitles parsed during extraction carry their original MIME type in codecs.
                if (f.sampleMimeType == MimeTypes.APPLICATION_MEDIA3_CUES) f.codecs else f.sampleMimeType,
                f.channelCount, group.isTrackSelected(t), group.isTrackSupported(t),
                f.selectionFlags and C.SELECTION_FLAG_FORCED != 0, f.id?.contains(EXTERNAL_ID_PREFIX) == true, f.sampleRate)
        }
    }

    private fun applyPreference(p: ExoPlayer, options: List<TrackOption>, pref: TrackPreference?) {
        val audio = TrackRules.pickAudio(options, pref)
        audio?.let { override(p, it) }
        val selectedAudio = audio ?: options.firstOrNull { it.kind == TrackKind.AUDIO && it.selected }
        when (val text = TrackRules.pickText(options, pref, selectedAudio, audioLanguage, subtitleDefault)) {
            TextChoice.Off -> disableText(p)
            is TextChoice.Select -> override(p, text.option)
            TextChoice.Keep -> Unit
        }
    }

    private fun override(p: ExoPlayer, option: TrackOption) {
        val group = p.currentTracks.groups.getOrNull(option.group) ?: return
        val type = if (option.kind == TrackKind.AUDIO) C.TRACK_TYPE_AUDIO else C.TRACK_TYPE_TEXT
        p.trackSelectionParameters = p.trackSelectionParameters.buildUpon()
            .setTrackTypeDisabled(type, false)
            .setOverrideForType(TrackSelectionOverride(group.mediaTrackGroup, option.track))
            .build()
    }

    private fun disableText(p: ExoPlayer) {
        p.trackSelectionParameters = p.trackSelectionParameters.buildUpon()
            .clearOverridesOfType(C.TRACK_TYPE_TEXT).setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true).build()
    }

    /** User choice from the track menu; remembered for this media (a series shares it). */
    fun selectTrack(option: TrackOption) {
        val p = player ?: return
        override(p, option)
        val options = _state.value.tracks
        val audio = if (option.kind == TrackKind.AUDIO) option else options.firstOrNull { it.kind == TrackKind.AUDIO && it.selected }
        val text = if (option.kind == TrackKind.TEXT) option else options.firstOrNull { it.kind == TrackKind.TEXT && it.selected }
        remember(TrackRules.preferenceFrom(audio, text, textOff = text == null && _state.value.subtitlesOff))
    }

    fun subtitlesOff() {
        val p = player ?: return
        disableText(p)
        remember(TrackRules.preferenceFrom(_state.value.tracks.firstOrNull { it.kind == TrackKind.AUDIO && it.selected }, null, textOff = true))
    }

    private fun remember(pref: TrackPreference) {
        chosenTracks = pref
        val media = target.media ?: return
        appScope.launch {
            try { history.saveTrackPreference(media, pref) } catch (e: CancellationException) { throw e
            } catch (e: Exception) { android.util.Log.w(TAG, "track preference save failed: ${e.javaClass.simpleName}") }
        }
    }

    /** Main thread snapshot, IO write on the app scope; never blocks playback. */
    private fun save(p: ExoPlayer, ended: Boolean, flush: Boolean) {
        if (stage != null || !_state.value.started) return
        val viewing = viewing ?: return
        // After a playback error the player is IDLE but still reports its last position; the
        // duration may be gone, so fall back to the last known one. Unknown length: nothing to save.
        val duration = p.duration.takeIf { it > 0 } ?: _state.value.durationMs
        if (duration <= 0) return
        lastSavedAt = System.currentTimeMillis()
        val update = ProgressUpdate(viewing, target.source, ready.file.path, target.title,
            if (ended) duration else p.currentPosition.coerceAtLeast(0), duration, ended, generation, sessionId, ++sequence, target.magnet)
        // Saves are chained so a slower earlier write never lands after a newer one.
        val previous = saveChain
        saveChain = appScope.launch {
            previous?.join()
            try { history.record(update, (target.episodes ?: ready.playbackEpisodes).orEmpty().drop(1), flush) } catch (e: CancellationException) { throw e
            } catch (e: Exception) { android.util.Log.w(TAG, "history save failed: ${e.javaClass.simpleName}") }
        }
    }

    private companion object {
        const val TAG = "PlasmaPlayback"
        const val EXTERNAL_ID_PREFIX = "plasma-ext-"
    }
}

internal fun subtitleMime(extension: String): String = when (extension.lowercase()) {
    "srt" -> MimeTypes.APPLICATION_SUBRIP
    "ass", "ssa" -> MimeTypes.TEXT_SSA
    "vtt" -> MimeTypes.TEXT_VTT
    else -> MimeTypes.APPLICATION_SUBRIP
}

private const val STREAM_STALLED = 1_000_002

private const val POSITION_TICK_MS = 1_000L

/** Media3 default is 2 s; 5 s avoids surface-detach timeouts on slow TV hardware decoders. */
internal const val DETACH_SURFACE_TIMEOUT_MS = 5_000L
