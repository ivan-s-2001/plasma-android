package app.plasmatv.tv.ui.files

import app.plasmatv.core.model.media.EpisodeRef
import app.plasmatv.core.network.execute
import app.plasmatv.core.model.source.SourceCandidate
import app.plasmatv.core.model.torrent.*
import app.plasmatv.tv.data.NetworkKind
import app.plasmatv.tv.playback.SessionSpeedMeasurement
import app.plasmatv.tv.playback.SessionSpeedSampler
import app.plasmatv.tv.playback.SessionStats
import app.plasmatv.tv.playback.TorrentSessionHolder
import app.plasmatv.tv.ui.UserMessage
import app.plasmatv.tv.ui.toUserMessage
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf

sealed interface TorrentSelectionState {
    data object Idle : TorrentSelectionState
    data class Opening(val source: SourceCandidate) : TorrentSelectionState
    data class Files(val source: SourceCandidate, val metadata: TorrentMetadata) : TorrentSelectionState
    data class Preparing(val files: Files, val file: TorrentFile, val skippedFileList: Boolean = false) : TorrentSelectionState
    class Ready(
        val files: Files,
        val file: TorrentFile,
        val handle: StreamHandle,
        /** Subtitle files of the same torrent matched to [file]. */
        val subtitles: List<ExternalSubtitle> = emptyList(),
        /** The release started directly, so there was no opportunity to select an episode row. */
        val skippedFileList: Boolean = false,
        /** null uses legacy lookup; an empty list plays with file-only progress. */
        val playbackEpisodes: List<EpisodeRef>? = null,
    ) : TorrentSelectionState {
        internal val streams: List<StreamHandle> get() = listOf(handle) + subtitles.map { it.handle }
    }
    data class Failed(val source: SourceCandidate, val message: UserMessage) : TorrentSelectionState
}

/** Screen-independent operation state. Scope cancellation stops reads; app holder owns cleanup. */
class TorrentSelection(
    private val scope: CoroutineScope,
    private val holder: TorrentSessionHolder,
    private val parsingDispatcher: CoroutineDispatcher = Dispatchers.Default,
    private val nowMs: () -> Long = SessionStats.DEFAULT_CLOCK_MS,
    private val networkKind: () -> NetworkKind? = { null },
    private val onSessionSpeed: (SessionSpeedMeasurement) -> Unit = {},
    private val engineProvider: suspend () -> TorrentEngine,
) {
    private val _state = MutableStateFlow<TorrentSelectionState>(TorrentSelectionState.Idle)
    val state = _state.asStateFlow()
    private var operation: Job? = null
    /** A60-3: the single owner of the active session's stats poll; null when no session is owned. */
    private val statsOwner = MutableStateFlow<SessionStats?>(null)
    private val statsReady = MutableStateFlow<TorrentSelectionState.Ready?>(null)
    private var session: TorrentSession? = null
    private var generation = 0L
    private var pendingSave: Job? = null

    /**
     * [chooseFile] (auto-pick, 8.10): file to play right after the metadata, or null to show the
     * list. Without it the only video plays at once; [preferredFile] wins over both.
     */
    fun select(source: SourceCandidate, preferredFile: TorrentFileId? = null, playbackEpisodes: List<EpisodeRef>? = null,
               resolveEpisodes: (suspend (TorrentMetadata, TorrentFile) -> List<EpisodeRef>?)? = null,
               chooseFile: (suspend (TorrentMetadata) -> TorrentFile?)? = null) {
        clear()
        val version = generation
        _state.value = TorrentSelectionState.Opening(source)
        operation = scope.launch {
            var owned: TorrentSession? = null
            var keep = false
            try {
                pendingSave?.join()
                val engine = engineProvider()
                engine.probe()
                owned = holder.open(engine, source.locator)
                currentCoroutineContext().ensureActive()
                session = owned
                val metadata = owned.awaitMetadata(60.seconds)
                currentCoroutineContext().ensureActive()
                if (generation == version) {
                    val files = TorrentSelectionState.Files(source, metadata)
                    keep = true
                    maintain(owned, source)
                    val video = when {
                        preferredFile != null -> metadata.videoFiles.find { it.id == preferredFile }
                        chooseFile != null -> chooseFile(metadata)?.takeIf { it in metadata.videoFiles }
                        else -> metadata.videoFiles.filterNot { it.isSample }.singleOrNull()
                    }
                    currentCoroutineContext().ensureActive()
                    if (video == null) _state.value = files
                    else prepareStream(files, video, owned, version, skippedFileList = true,
                        playbackEpisodes = resolveEpisodes?.invoke(metadata, video) ?: playbackEpisodes)
                }
            } catch (e: CancellationException) { throw e
            } catch (e: Exception) {
                if (generation == version) _state.value = TorrentSelectionState.Failed(source, e.toUserMessage())
            } finally {
                if (!keep) owned?.let { if (session === it) session = null; holder.release(it) }
            }
        }
    }

    fun prepare(fileId: TorrentFileId, playbackEpisodes: List<EpisodeRef>? = null) {
        val files = _state.value as? TorrentSelectionState.Files ?: return
        val file = files.metadata.files.firstOrNull { it.id == fileId && it.isVideo } ?: return
        val active = session ?: return select(files.source, fileId, playbackEpisodes)
        val version = generation
        val previous = operation
        _state.value = TorrentSelectionState.Preparing(files, file)
        operation = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            withContext(NonCancellable) { previous?.join() }
            ensureActive()
            prepareStream(files, file, active, version, playbackEpisodes = playbackEpisodes)
        }
    }

    private suspend fun prepareStream(
        files: TorrentSelectionState.Files,
        file: TorrentFile,
        active: TorrentSession,
        version: Long,
        skippedFileList: Boolean = false,
        playbackEpisodes: List<EpisodeRef>? = null,
    ) {
        _state.value = TorrentSelectionState.Preparing(files, file, skippedFileList)
        try {
            val ready = readyFor(files, file, active, skippedFileList, playbackEpisodes)
            if (version == generation) { statsReady.value = ready; _state.value = ready }
            else releaseStreams(active, ready.streams)
        } catch (e: CancellationException) { throw e
        } catch (e: Exception) {
            if (version == generation) {
                statsOwner.value?.stop()
                statsOwner.value = null
                _state.value = TorrentSelectionState.Failed(files.source, e.toUserMessage())
                if (session === active) session = null
                holder.release(active)
            }
        }
    }

    private suspend fun readyFor(
        files: TorrentSelectionState.Files,
        file: TorrentFile,
        active: TorrentSession,
        skippedFileList: Boolean,
        playbackEpisodes: List<EpisodeRef>? = null,
        keep: List<StreamHandle> = emptyList(),
    ): TorrentSelectionState.Ready {
        val prepared = mutableListOf<StreamHandle>()
        try {
            val handle = active.prepare(file.id).also(prepared::add)
            val candidates = withContext(parsingDispatcher) { ExternalSubtitleMatcher.match(file, files.metadata.files) }
            val subtitles = candidates.mapNotNull { c ->
                try {
                    val stream = active.prepare(c.file.id).also(prepared::add)
                    ExternalSubtitle(c.file, stream, c.language, c.label)
                } catch (e: CancellationException) { throw e } catch (_: Exception) { null }
            }
            currentCoroutineContext().ensureActive()
            return TorrentSelectionState.Ready(files, file, handle, subtitles, skippedFileList, playbackEpisodes)
        } catch (e: Throwable) {
            releaseStreams(active, prepared, keep)
            throw e
        }
    }

    private suspend fun releaseStreams(
        active: TorrentSession,
        streams: List<StreamHandle>,
        keep: List<StreamHandle> = emptyList(),
    ) = withContext(NonCancellable) {
        val retainedUris = keep.mapTo(mutableSetOf()) { it.uri }
        for (stream in streams) {
            if (!retainedUris.add(stream.uri)) continue
            try {
                active.releaseStream(stream)
            } catch (e: TorrentEngineException) {
                if (e.error != TorrentEngineError.SessionClosed) {
                    android.util.Log.w("TorrentSelection", "Failed to release a prepared stream")
                }
            }
        }
    }

    /** Only the built-in loopback bridge. Never open another torrent or replace the active reader. */
    internal suspend fun warmEpisode(current: TorrentSelectionState.Ready, file: TorrentFile) {
        val active = session ?: return
        if (!current.handle.embedded || statsReady.value !== current || current.file.id == file.id ||
            file !in current.files.metadata.files || !file.isVideo) return
        try {
            withTimeoutOrNull(8000) {
                val handle = active.prepare(file.id)
                try {
                    ensureActive()
                    if (!handle.embedded || session !== active || statsReady.value !== current) return@withTimeoutOrNull
                    val request = okhttp3.Request.Builder().url(handle.uri).header("Range", "bytes=0-2097151").build()
                    if (request.url.host != "127.0.0.1") return@withTimeoutOrNull
                    warmClient.execute(request, Dispatchers.IO) { response ->
                        if (response.code == 206) {
                            val input = response.body.byteStream()
                            val chunk = ByteArray(32768)
                            var remaining = 2 * 1024 * 1024
                            while (remaining > 0) {
                                ensureActive()
                                val n = input.read(chunk, 0, minOf(chunk.size, remaining))
                                if (n <= 0) break
                                remaining -= n
                            }
                        }
                        Unit
                    }
                } finally {
                    releaseStreams(active, listOf(handle), current.streams)
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // Speculative reads must never change playback or surface an error.
        }
    }

    /** Keeps the original Ready route mounted while a second stream is staged. */
    internal inner class Standby(
        val ready: TorrentSelectionState.Ready,
        private val current: TorrentSelectionState.Ready,
        private val previous: TorrentSession,
        private val candidate: TorrentSession,
    ) {
        private var committed = false

        fun commit() {
            check(session === previous)
            if (candidate !== previous) {
                session = candidate
                maintain(candidate, ready.files.source)
            }
            statsReady.value = ready
            committed = true
        }

        /** Called after the retiring controller closes. */
        suspend fun finish() {
            if (committed) {
                if (candidate === previous) releaseStreams(previous, current.streams, ready.streams)
                else retire(previous, current)
            } else {
                if (candidate === previous) releaseStreams(candidate, ready.streams, current.streams)
                else retire(candidate, ready)
            }
        }
    }

    internal suspend fun stage(
        current: TorrentSelectionState.Ready,
        source: SourceCandidate,
        onSession: (TorrentSession) -> Unit,
        chooseFile: suspend (TorrentSelectionState.Files) -> TorrentFile,
    ): Standby {
        val previous = checkNotNull(session)
        val same = source.locator == current.files.source.locator || source.locator.infoHash == previous.infoHash
        val candidate = if (same) previous else holder.open(engineProvider(), source.locator, previous)
        try {
            onSession(candidate)
            val metadata = if (candidate === previous) current.files.metadata else candidate.awaitMetadata(60.seconds)
            val files = TorrentSelectionState.Files(source, metadata)
            val file = chooseFile(files)
            val keep = if (candidate === previous) current.streams else emptyList()
            val ready = readyFor(files, file, candidate, skippedFileList = true, keep = keep)
            return Standby(ready, current, previous, candidate)
        } catch (e: Throwable) {
            if (candidate !== previous) holder.release(candidate)
            throw e
        }
    }

    /** True when [candidate] is the currently owned active session (same-torrent episode switch). */
    internal fun isActiveSession(candidate: TorrentSession): Boolean = candidate === session

    /**
     * A60-3: subscribes to the single stats owner of the active session at [intervalMs]. The owner
     * polls the session once per fastest active subscription and shares the snapshot with every
     * consumer; with no subscription it keeps the idle heartbeat. Replacing or closing the session
     * resets the owner, so a consumer never sees another session's snapshot. Null when no session.
     */
    @OptIn(ExperimentalCoroutinesApi::class)
    fun statsAt(intervalMs: Long): Flow<TorrentStats?> = statsOwner.flatMapLatest { owner ->
        // flatMapLatest cancels AND joins the previous owner's subscription before starting the next,
        // so a collector on a multithreaded dispatcher (Dispatchers.Default) can never receive an old
        // session's snapshot after a null reset or a newer session's snapshot.
        owner?.snapshots(intervalMs) ?: flowOf(null)
    }

    /** Bind a phone playback entry to the Ready selection that created it. */
    @OptIn(ExperimentalCoroutinesApi::class)
    fun statsAt(ready: TorrentSelectionState.Ready, intervalMs: Long): Flow<TorrentStats?> =
        statsReady.flatMapLatest { current ->
            if (current === ready) statsAt(intervalMs) else flowOf(null)
        }

    fun showFiles() {
        val ready = _state.value as? TorrentSelectionState.Ready ?: return
        val active = session
        val current = statsReady.value
        statsReady.value = null
        if (active != null && current != null) {
            operation = scope.launch(start = CoroutineStart.UNDISPATCHED) { releaseStreams(active, current.streams) }
        }
        _state.value = ready.files
    }

    /** Skip the redundant single-file list on the way back, too. */
    fun back() {
        val state = _state.value
        if (!state.stepsBackToFiles) return clear()
        when (state) {
            is TorrentSelectionState.Ready -> showFiles()
            is TorrentSelectionState.Preparing -> {
                generation++
                operation?.cancel()
                _state.value = state.files
            }
            else -> Unit
        }
    }

    /** Points the single stats owner at [active]; the previous owner is stopped so its poll ends. */
    private fun maintain(active: TorrentSession, source: SourceCandidate) {
        statsOwner.value?.stop()
        val sampler = SessionSpeedSampler()
        val owner = SessionStats(
            scope = scope,
            session = active,
            nowMs = nowMs,
            onFailure = { e -> onStatsLost(active, source, e) },
            onSample = { stats, readAt -> sampler.record(stats, readAt, networkKind()) },
            onStop = { sampler.finish()?.let(onSessionSpeed) },
        )
        statsOwner.value = owner
        owner.start()
    }

    /**
     * A failed stats read is tolerated while Ready (the snapshot clears to null so stale values are
     * hidden, while the session stays alive and polling continues); otherwise the owned session is
     * lost, so the selection fails and the poll stops with it.
     */
    private fun onStatsLost(active: TorrentSession, source: SourceCandidate, e: Exception) {
        if (_state.value is TorrentSelectionState.Ready) return
        if (session === active) {
            generation++
            operation?.cancel()
            session = null
            _state.value = TorrentSelectionState.Failed(source, e.toUserMessage())
            holder.release(active)
        }
        statsOwner.value?.stop()
        statsOwner.value = null
    }

    fun clear() {
        generation++
        val ready = statsReady.value
        statsReady.value = null
        statsOwner.value?.stop()
        statsOwner.value = null
        operation?.cancel()
        session?.let { retire(it, ready) }
        session = null
        _state.value = TorrentSelectionState.Idle
    }

    private fun retire(active: TorrentSession, ready: TorrentSelectionState.Ready?) {
        if (ready?.handle?.embedded == true) {
            holder.releaseAfter(active) { releaseStreams(active, ready.streams) }
        } else holder.release(active)
    }

    /** Another launch covers this page and keeps it in the stack: let go of the torrent, keep the file list. */
    fun detach() = exitPlayback(when (val current = _state.value) {
        is TorrentSelectionState.Files -> current
        is TorrentSelectionState.Preparing -> current.files
        is TorrentSelectionState.Ready -> current.files
        else -> null
    })

    /** Detach before navigating, so onCleared cannot release ahead of the position save. */
    fun exitPlayback(files: TorrentSelectionState.Files? = null, save: suspend () -> Unit = {}) {
        generation++
        statsOwner.value?.stop()
        statsOwner.value = null
        operation?.cancel()
        val owned = session
        val ready = statsReady.value
        session = null
        statsReady.value = null
        if (owned != null) pendingSave = holder.releaseAfter(owned) {
            try { save() } finally { if (ready != null) releaseStreams(owned, ready.streams) }
        }
        _state.value = files ?: TorrentSelectionState.Idle
    }
}

/** Whether [TorrentSelection.back] from this state shows the file list instead of closing the release. */
val TorrentSelectionState.stepsBackToFiles: Boolean get() {
    val (files, skippedFileList) = when (this) {
        is TorrentSelectionState.Preparing -> files to skippedFileList
        is TorrentSelectionState.Ready -> files to skippedFileList
        else -> return false
    }
    return !skippedFileList || files.metadata.videoFiles.count { !it.isSample } != 1
}

/** Heuristic for displaying samples separately; never maps a name to an episode or file ID. */
val TorrentFile.isSample: Boolean get() = SAMPLE.containsMatchIn(path)
private val SAMPLE = Regex("(^|[/\\\\ ._\\-])(samples?|trailers?|preview|образец|трейлер)(?=$|[/\\\\ ._\\-])", RegexOption.IGNORE_CASE)


private val warmClient by lazy {
    okhttp3.OkHttpClient.Builder().proxy(java.net.Proxy.NO_PROXY).followRedirects(false)
        .retryOnConnectionFailure(false).callTimeout(6, java.util.concurrent.TimeUnit.SECONDS).build()
}
