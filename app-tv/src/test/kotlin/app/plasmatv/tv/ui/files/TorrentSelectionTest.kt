package app.plasmatv.tv.ui.files

import app.plasmatv.core.model.source.*
import app.plasmatv.core.model.torrent.*
import app.plasmatv.tv.playback.TorrentSessionHolder
import java.time.Instant
import kotlin.time.Duration
import kotlinx.coroutines.*
import kotlinx.coroutines.test.*
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class TorrentSelectionTest {
    private val hash = InfoHash.parse("08ada5a7a6183aae1e09d831df6748d566095a10")!!
    private val otherHash = InfoHash.parse("b".repeat(40))!!
    private fun source(hash: InfoHash = this.hash) = SourceCandidate(
        ProviderId("test"), hash.hex, "Sintel", listOf("Blender"),
        TorrentLocator.Magnet("magnet:?xt=urn:btih:${hash.hex}", hash), null, null, null, null,
        Instant.EPOCH, null, null, emptySet(), null, null, emptyList(), emptyList(), emptySet(), emptySet(), null,
    )
    private val video = TorrentFile(TorrentFileId(42), "Season 2/S02E03.mkv", 1000)
    private val subtitle = TorrentFile(TorrentFileId(7), "S02E03.ru.srt", 100)
    private inner class Session(override val infoHash: InfoHash = hash) : TorrentSession {
        val metadata = TorrentMetadata(hash, "Test", listOf(subtitle, video, TorrentFile(TorrentFileId(43), "S02E04.mkv", 1000)))
        val routes = mutableSetOf<StreamHandle>()
        fun newRoute(): StreamHandle = StreamHandle(
            "http://example.test/stream/${prepared.size}/${prepared.last()}", 1000, null, embedded = true,
        ).also(routes::add)
        override suspend fun releaseStream(stream: StreamHandle) { routes.remove(stream) }
        var closed = 0
        var closeFailures = 0
        val prepared = mutableListOf<TorrentFileId>()
        var getMetadata: suspend () -> TorrentMetadata = { metadata }
        var getStream: suspend () -> StreamHandle = { StreamHandle("http://example.test/stream", 1000, null) }
        override suspend fun awaitMetadata(timeout: Duration) = getMetadata()
        override suspend fun prepare(fileId: TorrentFileId): StreamHandle { prepared += fileId; return getStream() }
        override suspend fun close() {
            if (closeFailures-- > 0) throw TorrentEngineException(TorrentEngineError.Unreachable)
            closed++
        }
        var statsCalls = 0
        var statsError: Exception? = null
        override suspend fun stats(): TorrentStats {
            statsCalls++
            statsError?.let { throw it }
            return TorrentStats(TorrentState.WORKING, null, null, null, null, null)
        }
    }
    private class Engine(private val openSession: suspend () -> TorrentSession) : TorrentEngine {
        override suspend fun probe() = "MatriX.test"
        override suspend fun open(locator: TorrentLocator) = openSession()
    }

    @Test fun `repeated episode commits keep just the current video and subtitles`() = runTest {
        val session = Session()
        val next = session.metadata.videoFiles.last()
        val nextSubtitle = subtitle.copy(id = TorrentFileId(8), path = "S02E04.ru.srt")
        session.getMetadata = { session.metadata.copy(files = session.metadata.files + nextSubtitle) }
        session.getStream = { session.newRoute() }
        val selection = TorrentSelection(this, TorrentSessionHolder(backgroundScope), StandardTestDispatcher(testScheduler)) { Engine { session } }
        selection.select(source()); runCurrent()
        selection.prepare(video.id); runCurrent()
        var current = selection.state.value as TorrentSelectionState.Ready
        repeat(6) {
            val file = if (current.file == video) next else video
            val staged = selection.stage(current, source(), onSession = {}) { file }
            assertEquals((current.streams + staged.ready.streams).toSet(), session.routes)
            staged.commit()
            staged.finish()
            current = staged.ready
            assertEquals(1, current.subtitles.size)
            assertEquals(current.streams.toSet(), session.routes)
        }
        selection.showFiles(); runCurrent()
        assertTrue(session.routes.isEmpty())
        assertEquals(0, session.closed)
        selection.prepare(next.id); runCurrent()
        assertEquals((selection.state.value as TorrentSelectionState.Ready).streams.toSet(), session.routes)
        selection.clear(); runCurrent()
    }

    @Test fun `discard removes only candidate routes and preserves reused URIs`() = runTest {
        val session = Session()
        session.getStream = { session.newRoute() }
        val selection = TorrentSelection(this, TorrentSessionHolder(backgroundScope), StandardTestDispatcher(testScheduler)) { Engine { session } }
        selection.select(source()); runCurrent()
        selection.prepare(video.id); runCurrent()
        val current = selection.state.value as TorrentSelectionState.Ready

        val staged = selection.stage(current, source(), onSession = {}) { session.metadata.videoFiles.last() }
        staged.finish()
        assertEquals(current.streams.toSet(), session.routes)

        // Model a backend that returns the same URI when the same file is selected again.
        session.getStream = {
            current.streams.first { it.uri.endsWith("/" + session.prepared.last()) }
        }
        val same = selection.stage(current, source(), onSession = {}) { video }
        same.finish()
        assertEquals(current.streams.toSet(), session.routes)
        val promoted = selection.stage(current, source(), onSession = {}) { video }
        promoted.commit()
        promoted.finish()
        assertEquals(current.streams.toSet(), session.routes)
        selection.clear(); runCurrent()
    }

    @Test fun `cancelling subtitle preparation cleans up the partial candidate`() = runTest {
        val session = Session()
        val next = session.metadata.videoFiles.last()
        val nextSubtitle = subtitle.copy(id = TorrentFileId(8), path = "S02E04.ru.srt")
        session.getMetadata = { session.metadata.copy(files = session.metadata.files + nextSubtitle) }
        val blocked = CompletableDeferred<Unit>()
        session.getStream = {
            if (session.prepared.last() == nextSubtitle.id) {
                blocked.complete(Unit)
                awaitCancellation()
            }
            session.newRoute()
        }
        val selection = TorrentSelection(this, TorrentSessionHolder(backgroundScope), StandardTestDispatcher(testScheduler)) { Engine { session } }
        selection.select(source()); runCurrent()
        selection.prepare(video.id); runCurrent()
        val current = selection.state.value as TorrentSelectionState.Ready
        val request = launch { selection.stage(current, source(), onSession = {}) { next } }
        blocked.await()
        assertEquals(current.streams.size + 1, session.routes.size)
        request.cancelAndJoin()
        assertEquals(current.streams.toSet(), session.routes)
        selection.clear(); runCurrent()
    }

    @Test fun `exit saves before one release even if cleared again and files can be prepared again`() = runTest {
        val session = Session()
        val holder = TorrentSessionHolder(backgroundScope)
        val selection = TorrentSelection(this, holder, StandardTestDispatcher(testScheduler)) { Engine { session } }
        selection.select(source()); runCurrent()
        val files = selection.state.value as TorrentSelectionState.Files
        selection.prepare(video.id); runCurrent()
        val saved = CompletableDeferred<Unit>()
        selection.exitPlayback(files) { saved.await() }
        selection.exitPlayback(files)
        runCurrent()
        assertEquals(0, session.closed)
        assertEquals(files, selection.state.value)
        saved.complete(Unit); runCurrent()
        assertEquals(1, session.closed)
        selection.prepare(video.id); runCurrent()
        assertTrue(selection.state.value is TorrentSelectionState.Ready)
        selection.clear(); runCurrent()
    }

    @Test fun `exit during preparation cancels it and releases once`() = runTest {
        val session = Session()
        val wait = CompletableDeferred<StreamHandle>()
        session.getStream = { wait.await() }
        val selection = TorrentSelection(this, TorrentSessionHolder(backgroundScope), StandardTestDispatcher(testScheduler)) { Engine { session } }
        selection.select(source()); runCurrent()
        val files = selection.state.value as TorrentSelectionState.Files
        selection.prepare(video.id); runCurrent()
        selection.exitPlayback(files)
        selection.clear(); runCurrent()
        assertEquals(1, session.closed)
        assertEquals(TorrentSelectionState.Idle, selection.state.value)
    }

    @Test fun `next launch of another torrent waits for the position save but not for the release`() = runTest {
        // Even a failing old close does not hold the next launch.
        val first = Session().apply { closeFailures = 1 }
        val second = Session(otherHash)
        var opened = 0
        val selection = TorrentSelection(this, TorrentSessionHolder(backgroundScope), StandardTestDispatcher(testScheduler)) {
            Engine { if (opened++ == 0) first else second }
        }
        selection.select(source()); runCurrent()
        val saved = CompletableDeferred<Unit>()
        selection.exitPlayback { saved.await() }
        selection.select(source(otherHash)); runCurrent()
        assertEquals(1, opened)
        saved.complete(Unit); runCurrent() // No virtual time passes: the old close is not waited for.
        assertEquals(2, opened)
        assertTrue(selection.state.value is TorrentSelectionState.Files)
        selection.clear(); advanceTimeBy(2000); runCurrent()
        assertEquals(1, first.closed)
        assertEquals(1, second.closed)
    }

    @Test fun `single video starts directly with subtitles and back closes the session`() = runTest {
        val session = Session().apply { getMetadata = { metadata.copy(files = listOf(subtitle, video)) } }
        val selection = TorrentSelection(this, TorrentSessionHolder(backgroundScope), StandardTestDispatcher(testScheduler)) { Engine { session } }
        selection.select(source()); runCurrent()
        val ready = selection.state.value as TorrentSelectionState.Ready
        assertEquals(video, ready.file)
        assertEquals(listOf(video.id, subtitle.id), session.prepared)
        selection.back(); runCurrent()
        assertEquals(TorrentSelectionState.Idle, selection.state.value)
        assertEquals(1, session.closed)
    }

    @Test fun `sample only release waits for explicit selection`() = runTest {
        val sample = video.copy(path = "sample.mkv")
        val session = Session().apply { getMetadata = { metadata.copy(files = listOf(sample)) } }
        val selection = TorrentSelection(this, TorrentSessionHolder(backgroundScope), StandardTestDispatcher(testScheduler)) { Engine { session } }
        selection.select(source()); runCurrent()
        assertTrue(selection.state.value is TorrentSelectionState.Files)
        assertTrue(session.prepared.isEmpty())
        selection.prepare(sample.id); runCurrent()
        assertEquals(sample, (selection.state.value as TorrentSelectionState.Ready).file)
        selection.back()
        assertTrue(selection.state.value is TorrentSelectionState.Files)
        selection.clear(); runCurrent()
    }

    @Test fun `prepare sends engine file ID instead of list position and back retains session`() = runTest {
        val session = Session()
        val holder = TorrentSessionHolder(backgroundScope)
        val selection = TorrentSelection(this, holder, StandardTestDispatcher(testScheduler)) { Engine { session } }
        selection.select(source()); runCurrent()
        assertTrue(selection.state.value is TorrentSelectionState.Files)
        selection.prepare(TorrentFileId(0)); runCurrent()
        selection.prepare(subtitle.id); runCurrent()
        assertTrue(session.prepared.isEmpty())
        selection.prepare(video.id); runCurrent()
        val ready = selection.state.value as TorrentSelectionState.Ready
        assertEquals(video, ready.file)
        assertEquals(listOf(video.id, subtitle.id), session.prepared)
        assertEquals(listOf(subtitle), ready.subtitles.map { it.file })
        selection.back()
        assertTrue(selection.state.value is TorrentSelectionState.Files)
        assertEquals(0, session.closed)
        selection.back(); runCurrent()
        assertEquals(TorrentSelectionState.Idle, selection.state.value)
        assertEquals(1, session.closed)
    }

    @Test fun `cancel metadata polling closes session and cannot publish files later`() = runTest {
        val session = Session()
        val pending = CompletableDeferred<TorrentMetadata>()
        session.getMetadata = { pending.await() }
        val selection = TorrentSelection(this, TorrentSessionHolder(backgroundScope), StandardTestDispatcher(testScheduler)) { Engine { session } }
        selection.select(source()); runCurrent()
        selection.back(); runCurrent()
        pending.complete(session.metadata); runCurrent()
        assertEquals(TorrentSelectionState.Idle, selection.state.value)
        assertEquals(1, session.closed)
    }

    @Test fun `cancel while backend registers still releases returned session`() = runTest {
        val session = Session()
        val registered = CompletableDeferred<TorrentSession>()
        val selection = TorrentSelection(this, TorrentSessionHolder(backgroundScope), StandardTestDispatcher(testScheduler)) { Engine { registered.await() } }
        selection.select(source()); runCurrent()
        selection.back(); runCurrent()
        assertEquals(TorrentSelectionState.Idle, selection.state.value)
        registered.complete(session); runCurrent()
        assertEquals(1, session.closed)
        assertEquals(TorrentSelectionState.Idle, selection.state.value)
    }

    @Test fun `metadata failure closes session and exposes retryable error`() = runTest {
        val session = Session()
        session.getMetadata = { throw TorrentEngineException(TorrentEngineError.MetadataTimeout) }
        val selection = TorrentSelection(this, TorrentSessionHolder(backgroundScope), StandardTestDispatcher(testScheduler)) { Engine { session } }
        selection.select(source()); runCurrent()
        val state = selection.state.value as TorrentSelectionState.Failed
        assertTrue(state.message.text.contains("Сведения о файлах"))
        assertEquals(1, session.closed)
    }

    @Test fun `prepare failure closes the owned torrent`() = runTest {
        val session = Session()
        session.getStream = { throw TorrentEngineException(TorrentEngineError.SessionClosed) }
        val selection = TorrentSelection(this, TorrentSessionHolder(backgroundScope), StandardTestDispatcher(testScheduler)) { Engine { session } }
        selection.select(source()); runCurrent()
        selection.prepare(video.id); runCurrent()
        assertTrue(selection.state.value is TorrentSelectionState.Failed)
        assertEquals(1, session.closed)
    }

    @Test fun `back during prepare returns to files without dropping their session`() = runTest {
        val session = Session()
        val stream = CompletableDeferred<StreamHandle>()
        session.getStream = { stream.await() }
        val selection = TorrentSelection(this, TorrentSessionHolder(backgroundScope), StandardTestDispatcher(testScheduler)) { Engine { session } }
        selection.select(source()); runCurrent()
        selection.prepare(video.id); runCurrent()
        assertTrue(selection.state.value is TorrentSelectionState.Preparing)
        selection.back(); runCurrent()
        stream.complete(StreamHandle("http://example.test/stream", 1000, null)); runCurrent()
        assertTrue(selection.state.value is TorrentSelectionState.Files)
        assertEquals(0, session.closed)
        selection.clear(); runCurrent()
        assertEquals(1, session.closed)
    }

    @Test fun `switching selection cancels previous metadata and cleans it once`() = runTest {
        val old = Session().apply { getMetadata = { awaitCancellation() } }
        val newer = Session(otherHash)
        var count = 0
        val selection = TorrentSelection(this, TorrentSessionHolder(backgroundScope), StandardTestDispatcher(testScheduler)) { Engine { if (count++ == 0) old else newer } }
        selection.select(source()); runCurrent()
        selection.select(source(otherHash)); runCurrent()
        assertEquals(1, old.closed)
        assertTrue(selection.state.value is TorrentSelectionState.Files)
        assertEquals(0, newer.closed)
        selection.clear(); runCurrent()
        assertEquals(1, newer.closed)
    }

    @Test fun `covered page lets go of its torrent, keeps the files and survives the new launch`() = runTest {
        val covered = Session()
        val launched = Session(otherHash)
        var opened = 0
        val holder = TorrentSessionHolder(backgroundScope)
        val below = TorrentSelection(this, holder, StandardTestDispatcher(testScheduler)) { Engine { covered } }
        below.select(source()); runCurrent()
        val files = below.state.value as TorrentSelectionState.Files
        below.detach(); runCurrent()
        assertEquals(files, below.state.value)
        assertEquals(1, covered.closed)
        val above = TorrentSelection(this, holder, StandardTestDispatcher(testScheduler)) { opened++; Engine { launched } }
        above.select(source(otherHash)); runCurrent()
        // No heartbeat is left on the released session: the covered list does not turn into an error.
        advanceTimeBy(30000); runCurrent()
        assertEquals(files, below.state.value)
        assertEquals(1, opened)
        above.clear(); below.clear(); runCurrent()
        assertEquals(1, covered.closed)
        assertEquals(1, launched.closed)
    }

    @Test fun `sample names are separated without hiding normal episodes`() {
        fun file(path: String) = TorrentFile(TorrentFileId(1), path, 1)
        assertTrue(file("Samples/clip.mkv").isSample)
        assertTrue(file("Film.sample.1080p.mkv").isSample)
        assertTrue(file("Трейлер/movie.mp4").isSample)
        assertFalse(file("A samplemovie/S01E01.mkv").isSample)
        assertFalse(video.isSample)
    }
    @Test fun `idle file selection keeps torrent alive and stops on leaving`() = runTest {
        val session = Session()
        val selection = TorrentSelection(this, TorrentSessionHolder(backgroundScope), StandardTestDispatcher(testScheduler), nowMs = { testScheduler.currentTime }) { Engine { session } }
        selection.select(source()); runCurrent()
        advanceTimeBy(35000); runCurrent()
        assertEquals(3, session.statsCalls)
        assertTrue(selection.state.value is TorrentSelectionState.Files)
        selection.clear(); runCurrent()
        advanceTimeBy(20000); runCurrent()
        assertEquals(3, session.statsCalls)
        assertEquals(1, session.closed)
    }

    @Test fun `lost server during file selection exposes error and releases session`() = runTest {
        val session = Session().apply { statsError = TorrentEngineException(TorrentEngineError.SessionClosed) }
        val selection = TorrentSelection(this, TorrentSessionHolder(backgroundScope), StandardTestDispatcher(testScheduler), nowMs = { testScheduler.currentTime }) { Engine { session } }
        selection.select(source()); runCurrent()
        advanceTimeBy(10000); runCurrent()
        assertTrue(selection.state.value is TorrentSelectionState.Failed)
        assertEquals(1, session.closed)
    }

}
