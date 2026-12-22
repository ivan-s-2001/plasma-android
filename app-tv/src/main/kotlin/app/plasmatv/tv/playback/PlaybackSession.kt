package app.plasmatv.tv.playback

import android.content.Context
import android.graphics.SurfaceTexture
import android.view.Surface
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import app.plasmatv.core.model.media.EpisodeRef
import app.plasmatv.core.model.source.TorrentLocator
import app.plasmatv.core.model.torrent.TorrentSession
import app.plasmatv.core.model.torrent.TorrentStats
import app.plasmatv.tv.data.history.SourceKey
import app.plasmatv.tv.data.history.WatchHistory
import app.plasmatv.tv.ui.files.TorrentSelection
import app.plasmatv.tv.ui.files.TorrentSelectionState
import app.plasmatv.tv.ui.files.isSample
import app.plasmatv.tv.ui.toUserMessage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

internal data class ActivePlayback(val ready: TorrentSelectionState.Ready, val controller: PlaybackController)

internal data class PlaybackSwitch(
    val choice: PlaybackChoice,
    val previous: EpisodeRef?,
    val positionMs: Long,
    val destination: EpisodeRef? = choice.episode,
    val stats: TorrentStats? = null,
    val fraction: Float = 0f,
    val error: String? = null,
) {
}

/** Foreground owner of playback. Only a candidate with a decoded frame can replace the active stream. */
@androidx.annotation.OptIn(UnstableApi::class)
internal class PlaybackSession(
    context: Context,
    ready: TorrentSelectionState.Ready,
    private val target: PlaybackTarget,
    private val history: WatchHistory,
    private val subtitles: SubtitleFetcher,
    private val appScope: CoroutineScope,
    private val selection: TorrentSelection,
    private val library: PlaybackLibrary,
    private val audioLanguage: String = TrackRules.PREFERRED_LANGUAGE,
    private val subtitleDefault: app.plasmatv.tv.data.SubtitleDefault? = null,
    /** Taken once at the launch: a change in the settings applies to the next one. */
    val buffer: app.plasmatv.tv.data.PlayerBuffer = app.plasmatv.tv.data.PlayerBuffer(),
    /** Text and language of the profile: every message the session builds is in it. */
    private val text: app.plasmatv.tv.ui.profile.UiText = app.plasmatv.tv.ui.profile.ProfileText(context.applicationContext),
    private val language: String = "ru-RU",
) {
    private val context = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val _active = MutableStateFlow(ActivePlayback(ready, newController(ready, target)))
    val active = _active.asStateFlow()
    private val _switch = MutableStateFlow<PlaybackSwitch?>(null)
    val switching = _switch.asStateFlow()
    private var operation: Job? = null
    private var bindOutput: ((ExoPlayer?) -> Unit)? = null
    private var foreground = false
    private var closed = false

    init { library.remember(ready.files) }

    fun bindOutput(bind: ((ExoPlayer?) -> Unit)?) {
        bindOutput = bind
    }

    fun start() {
        foreground = true
        _active.value.controller.start()
    }

    fun stop() {
        foreground = false
        cancelSwitch()
        _active.value.controller.stop()
    }

    fun close(files: TorrentSelectionState.Files? = null) {
        if (closed) return
        closed = true
        stop()
        val controller = _active.value.controller
        controller.close()
        selection.exitPlayback(files) { controller.awaitPositionSave() }
        bindOutput = null
        scope.cancel()
    }

    suspend fun closeForProfileSwitch() {
        close()
        _active.value.controller.awaitPositionSave()
    }

    fun cancelSwitch() {
        if (operation?.isActive == true && _switch.value?.let { it.error == null } == true) {
            _active.value.controller.noteCancelledSwitch()
        }
        operation?.cancel()
        _switch.value = null
    }

    fun request(choice: PlaybackChoice) {
        val old = _active.value
        val oldState = old.controller.state.value
        if (!foreground || oldState.player == null || oldState.error != null || operation?.isActive == true) return
        val previous = oldState.episode
        val status = PlaybackSwitch(choice, previous, old.controller.saveBeforeSwitch())
        val retired = operation
        _switch.value = status
        operation = scope.launch {
            try {
                withContext(NonCancellable) { retired?.join() }
                ensureActive()
                val finished = withTimeoutOrNull(90_000) { switch(old, status) }
                if (finished == null) _switch.value = status.copy(error = text(app.plasmatv.tv.R.string.player_switch_timeout))
            } catch (e: CancellationException) {
                throw e
            } catch (e: SwitchFailed) {
                _switch.value = status.copy(error = checkNotNull(e.message))
            } catch (e: Exception) {
                _switch.value = status.copy(error = e.toUserMessage(language).text)
            }
        }
    }

    /** Runs on Main to serialize first frame, Back, promotion and lifecycle. */
    private suspend fun switch(old: ActivePlayback, status: PlaybackSwitch): Unit = coroutineScope {
        var staged: TorrentSelection.Standby? = null
        var texture: SurfaceTexture? = null
        var output: Surface? = null
        var controller: PlaybackController? = null
        var statsPoll: Job? = null
        var bufferPoll: Job? = null
        var suspendedOld = false
        var previousPlay = true
        var episode = status.choice.episode
        var episodeRefs = listOfNotNull(episode)
        try {
            val choice = status.choice
            var matchingEpisodes: List<EpisodeRef>? = null
            val standby = selection.stage(old.ready, choice.source, onSession = { torrent ->
                statsPoll = launch {
                    switchStatsFlow(selection, torrent, 1_000).collect { stats ->
                        _switch.value = _switch.value?.copy(stats = stats)
                    }
                }
            }) { files ->
                library.remember(files)
                if (choice.file != null && episode == null) {
                    choice.file
                } else {
                    val chosen = if (library.series == null) null else {
                        val rows = library.rows(files, library.details())
                        withContext(Dispatchers.Default) { chooseEpisode(playableEpisodes(rows), episode, choice.requireExact) }
                    }
                    if (chosen != null) {
                        episode = chosen.episode
                        episodeRefs = listOf(chosen.episode) + chosen.row.episodeRefs.filterNot { it == chosen.episode }
                        _switch.value = _switch.value?.copy(destination = episode)
                        chosen.row.file
                    } else if (episode != null) {
                        throw SwitchFailed(text(app.plasmatv.tv.R.string.player_switch_no_episode))
                    } else {
                        files.metadata.videoFiles.filterNot { it.isSample }.maxByOrNull { it.sizeBytes }
                            ?: throw SwitchFailed(text(app.plasmatv.tv.R.string.player_switch_no_video))
                    }
                }
            }
            staged = standby
            val next = standby.ready
            val sameViewing = status.previous == episode && (episode != null || library.series == null)
            val source = SourceKey.torrent(next.files.metadata.infoHash, next.file.id)
            val playbackTarget = PlaybackTarget(target.media, target.title, source,
                (next.files.source.locator as? TorrentLocator.Magnet)?.uri, episodes = episodeRefs,
                titleLogoUrl = target.titleLogoUrl)
            val surfaceTexture = SurfaceTexture(false)
            texture = surfaceTexture
            val surface = Surface(surfaceTexture)
            output = surface
            val candidate = newController(next, playbackTarget, StagedStart(surface, episode,
                status.positionMs.takeIf { sameViewing }))
            controller = candidate
            // Low-cost TVs may not support two simultaneous hardware decoders. Keep the
            // previous stream/session for cancellation, but release its player before decoding.
            if (constrainedTv(context)) {
                previousPlay = old.controller.state.value.player?.playWhenReady ?: true
                bindOutput?.invoke(null)
                old.controller.stop()
                suspendedOld = true
            }
            candidate.start()
            bufferPoll = launch {
                while (isActive) {
                    val state = candidate.state.value
                    _switch.value = _switch.value?.copy(
                        fraction = ((state.bufferedMs - state.positionMs) / startIndicatorMs(buffer)).coerceIn(0f, 1f))
                    delay(1_000)
                }
            }
            val decoded = candidate.state.first { state ->
                state.error != null || (state.started && state.player?.playbackState == Player.STATE_READY)
            }
            decoded.error?.let { throw SwitchFailed(it) }
            ensureActive()

            val oldState = old.controller.state.value
            val play = if (suspendedOld) previousPlay else oldState.player?.playWhenReady ?: true
            val newPlayer = checkNotNull(decoded.player)
            bindOutput?.invoke(newPlayer) ?: newPlayer.clearVideoSurface(surface)
            old.controller.close()
            standby.commit()
            _active.value = ActivePlayback(next, candidate)
            controller = null
            candidate.activate(play, oldState.speed, old.controller)
            _switch.value = null
        } finally {
            statsPoll?.cancel()
            bufferPoll?.cancel()
            controller?.close()
            output?.release()
            texture?.release()
            try {
                withContext(NonCancellable) { staged?.finish() }
            } finally {
                // On failure or Back, recreate the original player at its saved position.
                // No recreation after successful promotion, backgrounding or session close.
                if (suspendedOld && foreground && !closed && _active.value === old) {
                    old.controller.start()
                }
            }
        }
    }

    private fun newController(
        ready: TorrentSelectionState.Ready,
        target: PlaybackTarget,
        staged: StagedStart? = null,
    ) = PlaybackController(context, ready, target, history, subtitles, appScope, staged, audioLanguage, subtitleDefault, buffer, text)

    private class SwitchFailed(message: String) : Exception(message)
}

/**
 * A60-3: when switching episodes within the same active torrent, reuse the single [SessionStats]
 * owner via [TorrentSelection.statsAt] instead of launching a second `stats()` loop on the active
 * session. Only a transient candidate session of a different torrent is polled directly.
 */
internal fun switchStatsFlow(
    selection: TorrentSelection,
    torrent: TorrentSession,
    intervalMs: Long = 1_000L,
): Flow<TorrentStats?> =
    if (selection.isActiveSession(torrent)) selection.statsAt(intervalMs)
    else flow {
        while (true) {
            emit(playbackDataOrNull { torrent.stats() })
            delay(intervalMs)
        }
    }
