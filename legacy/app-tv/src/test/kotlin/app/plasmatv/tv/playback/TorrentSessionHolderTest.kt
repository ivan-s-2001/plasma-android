package app.plasmatv.tv.playback

import app.plasmatv.core.model.source.InfoHash
import app.plasmatv.core.model.source.ProviderId
import app.plasmatv.core.model.source.SecretUrl
import app.plasmatv.core.model.source.SourceCandidate
import app.plasmatv.core.model.source.TorrentLocator
import app.plasmatv.core.model.torrent.*
import app.plasmatv.tv.ui.files.TorrentSelection
import app.plasmatv.tv.ui.files.TorrentSelectionState
import java.time.Instant
import kotlin.time.Duration
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.*
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class TorrentSessionHolderTest {
    @Test fun inspectionDropWaitsForPlaybackLease() = runTest {
        val server = Server()
        val holder = TorrentSessionHolder(this)
        val inspector = holder.inspect(server, magnet(hashA))
        val playback = holder.open(server, magnet(hashA))
        holder.release(inspector).join()
        assertEquals(0, server.drops)
        assertTrue(hashA in server.torrents)
        holder.release(playback).join()
        assertEquals(1, server.drops)
        assertFalse(hashA in server.torrents)
    }

    @Test fun inspectionDoesNotReplaceOtherForegroundTorrent() = runTest {
        val server = Server()
        val holder = TorrentSessionHolder(this)
        val playback = holder.open(server, magnet(hashA))
        val inspector = holder.inspect(server, magnet(hashB))
        holder.release(inspector).join()
        assertEquals(setOf(hashA), server.torrents)
        holder.release(playback).join()
        assertTrue(server.torrents.isEmpty())
    }
    @Test fun `the engine counts as busy until the last drop is done`() = runTest {
        val server = Server()
        val holder = TorrentSessionHolder(this)
        assertFalse(holder.busy.value)
        val session = holder.open(server, magnet(hashA))
        assertTrue(holder.busy.value)
        holder.release(session).join()
        assertFalse(holder.busy.value)
    }

    private val hashA = InfoHash.parse("a".repeat(40))!!
    private val hashB = InfoHash.parse("b".repeat(40))!!
    private fun magnet(hash: InfoHash) = TorrentLocator.Magnet("magnet:?xt=urn:btih:${hash.hex}", hash)
    private val video = TorrentFile(TorrentFileId(1), "Movie.mkv", 1000)

    /** The network answer of one drop request. */
    private class Answer(
        val arrives: CompletableDeferred<Unit> = CompletableDeferred<Unit>().apply { complete(Unit) },
        /** The server removed the torrent before answering, otherwise it does so with a successful answer. */
        val removedAtOnce: Boolean = false,
        val lost: Boolean = false,
    )

    /**
     * One server shared by every handle, with the ownership rules of TorrServerEngine: the handle that
     * added a torrent drops it on close, a handle of an already present torrent does not.
     */
    private inner class Server : TorrentEngine {
        val torrents = mutableSetOf<InfoHash>()
        val handles = mutableListOf<Handle>()
        var adds = 0
        /** Drop requests the server received. */
        var drops = 0
        var reachable = true
        /** Answers of the next drop requests; when empty, a request succeeds at once. */
        val answers = ArrayDeque<Answer>()
        /** The hash a `.torrent` link resolves to. */
        var linked = InfoHash.parse("a".repeat(40))!!
        /** Delays the answer of the next registration. */
        var registration: CompletableDeferred<Unit>? = null

        fun hang(removedAtOnce: Boolean = false, lost: Boolean = false) =
            Answer(CompletableDeferred(), removedAtOnce, lost).also(answers::add).arrives

        fun fail(times: Int = 1) = repeat(times) { answers.add(Answer(lost = true)) }

        override suspend fun probe() = "MatriX.test"

        override suspend fun open(locator: TorrentLocator): TorrentSession {
            if (!reachable) throw TorrentEngineException(TorrentEngineError.Unreachable)
            val hash = locator.infoHash ?: linked
            val added = torrents.add(hash)
            if (added) adds++
            registration?.also { registration = null }?.await()
            return Handle(this, hash, added).also(handles::add)
        }
    }

    private inner class Handle(val server: Server, override val infoHash: InfoHash, val owns: Boolean) : TorrentSession {
        var closed = false
        /** Successful close calls of this handle. */
        var closes = 0
        /** The next stats calls fail while the server itself works. */
        var statsFailures = 0
        private var running = false

        private fun alive() {
            if (!server.reachable) throw TorrentEngineException(TorrentEngineError.Unreachable)
            if (closed || infoHash !in server.torrents) throw TorrentEngineException(TorrentEngineError.SessionClosed)
        }

        override suspend fun awaitMetadata(timeout: Duration): TorrentMetadata {
            alive()
            return TorrentMetadata(infoHash, "Test", listOf(video))
        }

        override suspend fun prepare(fileId: TorrentFileId): StreamHandle {
            alive()
            return StreamHandle("http://example.test/stream", 1000, null)
        }

        override suspend fun stats(): TorrentStats {
            if (statsFailures-- > 0) throw TorrentEngineException(TorrentEngineError.Timeout)
            alive()
            return TorrentStats(TorrentState.WORKING, null, null, null, null, null)
        }

        override suspend fun close() {
            check(!running) { "Concurrent close of one handle" }
            if (closed) return
            if (!owns) { closed = true; closes++; return }
            running = true
            try {
                if (!server.reachable) throw TorrentEngineException(TorrentEngineError.Unreachable)
                server.drops++
                val answer = server.answers.removeFirstOrNull() ?: Answer()
                if (answer.removedAtOnce) server.torrents.remove(infoHash)
                answer.arrives.await()
                if (answer.lost) throw TorrentEngineException(TorrentEngineError.Timeout)
                server.torrents.remove(infoHash)
                closed = true
                closes++
            } finally { running = false }
        }
    }

    /** Both calls a new playback makes must succeed. */
    private suspend fun assertPlayable(session: TorrentSession) {
        session.awaitMetadata(Duration.INFINITE)
        session.prepare(video.id)
        session.stats()
    }

    private fun source(hash: InfoHash) = SourceCandidate(
        ProviderId("test"), hash.hex, "Movie", listOf("Test"), magnet(hash), null, null, null, null,
        Instant.EPOCH, null, null, emptySet(), null, null, emptyList(), emptyList(), emptySet(), emptySet(), null,
    )

    // (a) Another torrent.

    @Test fun `another torrent does not wait for a hanging drop`() = runTest {
        val holder = TorrentSessionHolder(backgroundScope)
        val server = Server()
        val first = holder.open(server, magnet(hashA))
        val answer = server.hang()
        holder.release(first); runCurrent()

        val second = holder.open(server, magnet(hashB))
        assertEquals(0L, testScheduler.currentTime)
        assertFalse(answer.isCompleted)
        assertPlayable(second)
        answer.complete(Unit); runCurrent()
        assertEquals(setOf(hashB), server.torrents)
        assertEquals(1, server.drops)
    }

    @Test fun `a permanently failing drop never fails another torrent and can be retried`() = runTest {
        val holder = TorrentSessionHolder(backgroundScope)
        val server = Server().apply { fail(times = 3) }
        val first = holder.open(server, magnet(hashA))
        holder.release(first); runCurrent()
        val second = holder.open(server, magnet(hashB)) // During the retry delay.
        advanceTimeBy(5000); runCurrent()
        assertEquals(3, server.drops)
        assertTrue(holder.cleanupFailed.value)

        holder.retryCleanup(); runCurrent()
        holder.retryCleanup(); holder.release(first); runCurrent()
        assertEquals(4, server.drops)
        assertEquals(setOf(hashB), server.torrents)
        assertFalse(holder.cleanupFailed.value)
        assertPlayable(second)
    }

    // (b) The same torrent, drop not sent.

    @Test fun `a drop not sent yet is cancelled and the session is reused`() = runTest {
        val holder = TorrentSessionHolder(backgroundScope)
        val server = Server()
        val first = holder.open(server, magnet(hashA))
        val second = holder.open(server, magnet(hashA))
        runCurrent()
        assertNotSame(first, second)
        assertEquals(1, server.adds)
        assertEquals(0, server.drops)
        assertPlayable(second)

        holder.release(first); holder.release(first); runCurrent() // Stale: cannot reach the reused session.
        assertEquals(0, server.drops)
        assertPlayable(second)
        holder.release(second); holder.release(second); runCurrent()
        assertEquals(1, server.drops)
        assertEquals(listOf(1), server.handles.map { it.closes })
        assertTrue(server.torrents.isEmpty())
    }

    @Test fun `changing engine during position save opens the release on the selected backend`() = runTest {
        val holder = TorrentSessionHolder(backgroundScope)
        val external = Server()
        val embedded = Server()
        val previous = holder.open(external, magnet(hashA))
        val saved = CompletableDeferred<Unit>()
        holder.releaseAfter(previous) { saved.await() }
        runCurrent()

        val current = holder.open(embedded, magnet(hashA))
        assertEquals(1, embedded.adds)
        saved.complete(Unit)
        runCurrent()

        assertEquals(1, external.drops)
        assertPlayable(current)
        holder.release(current)
        runCurrent()
        assertEquals(1, embedded.drops)
    }

    @Test fun `reopening while the position is saved reuses the session`() = runTest {
        val holder = TorrentSessionHolder(backgroundScope)
        val server = Server()
        val first = holder.open(server, magnet(hashA))
        val save = CompletableDeferred<Unit>()
        holder.releaseAfter(first, save::await); runCurrent()
        val second = holder.open(server, magnet(hashA))
        save.complete(Unit); runCurrent()
        assertEquals(1, server.adds)
        assertEquals(0, server.drops)
        assertPlayable(second)
        holder.release(second); runCurrent()
        assertEquals(1, server.drops)
    }

    // (c) The same torrent, drop sent.

    @Test fun `a running drop is awaited before the add, whenever the server removes the torrent`() = runTest {
        for (removedAtOnce in listOf(false, true)) {
            val holder = TorrentSessionHolder(backgroundScope)
            val server = Server()
            val first = holder.open(server, magnet(hashA))
            val answer = server.hang(removedAtOnce)
            holder.release(first); runCurrent()

            val second = async { holder.open(server, magnet(hashA)) }
            runCurrent()
            assertFalse(second.isCompleted)
            assertEquals(1, server.adds)
            // Waiting for one torrent holds nothing else.
            val other = holder.open(server, magnet(hashB))
            assertPlayable(other)

            answer.complete(Unit); runCurrent()
            assertPlayable(second.await())
            assertEquals(3, server.adds) // A, B, then A again after its drop.
            holder.release(second.await()); advanceTimeBy(5000); runCurrent()
            assertTrue(server.torrents.isEmpty())
            assertEquals(listOf(1, 1, 1), server.handles.map { it.closes })
            assertEquals(3, server.drops)
        }
    }

    @Test fun `every late drop of one torrent is awaited and never removes the next session`() = runTest {
        val holder = TorrentSessionHolder(backgroundScope)
        val server = Server()
        var session = holder.open(server, magnet(hashA))
        repeat(3) {
            val answer = server.hang()
            holder.release(session); runCurrent()
            val next = async { holder.open(server, magnet(hashA)) }
            runCurrent()
            assertFalse(next.isCompleted)
            answer.complete(Unit); advanceTimeBy(5000); runCurrent()
            session = next.await()
            assertPlayable(session)
        }
        holder.release(session); runCurrent()
        assertEquals(4, server.drops)
        assertEquals(List(4) { 1 }, server.handles.map { it.closes })
        assertTrue(server.torrents.isEmpty())
    }

    @Test fun `cancelling the wait adds nothing`() = runTest {
        val holder = TorrentSessionHolder(backgroundScope)
        val server = Server()
        val first = holder.open(server, magnet(hashA))
        val answer = server.hang()
        holder.release(first); runCurrent()
        val waiting = launch { holder.open(server, magnet(hashA)) }
        runCurrent()
        waiting.cancel(); runCurrent()
        answer.complete(Unit); advanceTimeBy(5000); runCurrent()
        assertEquals(1, server.adds)
        assertEquals(1, server.drops)
        assertTrue(server.torrents.isEmpty())
    }

    @Test fun `cancelling during the registration releases the new session`() = runTest {
        val holder = TorrentSessionHolder(backgroundScope)
        val server = Server()
        val registration = CompletableDeferred<Unit>().also { server.registration = it }
        val opening = launch { holder.open(server, magnet(hashA)) }
        runCurrent()
        opening.cancel(); runCurrent()
        registration.complete(Unit); runCurrent()
        assertEquals(1, server.drops)
        assertTrue(server.torrents.isEmpty())
    }

    // The drop was sent and failed: the duty stays with the infohash.

    @Test fun `one failing stats of the old session does not lose the duty to drop`() = runTest {
        val holder = TorrentSessionHolder(backgroundScope)
        val server = Server().apply { fail() }
        val first = holder.open(server, magnet(hashA))
        holder.release(first); runCurrent() // The drop fails and the torrent stays.
        server.handles.single().statsFailures = 1
        val second = holder.open(server, magnet(hashA))
        assertFalse(server.handles.last().owns) // The server already had it.
        assertPlayable(second)
        holder.release(second); advanceTimeBy(5000); runCurrent()
        assertTrue(server.torrents.isEmpty())
        assertEquals(listOf(1, 1), server.handles.map { it.closes })
        assertEquals(2, server.drops) // The failed one and the successful one.
        assertFalse(holder.cleanupFailed.value)
    }

    @Test fun `a failed drop is done by the next attempt of any open or release`() = runTest {
        for (trigger in listOf("open", "release", "button")) {
            val holder = TorrentSessionHolder(backgroundScope)
            val server = Server()
            val other = holder.open(server, magnet(hashB))
            val first = holder.open(server, magnet(hashA), other)
            server.fail(times = 3)
            holder.release(first); advanceTimeBy(5000); runCurrent()
            assertEquals(3, server.drops)
            assertTrue(holder.cleanupFailed.value)
            assertEquals(setOf(hashA, hashB), server.torrents)
            when (trigger) {
                "open" -> holder.open(server, magnet(hashB), other)
                "release" -> holder.release(first) // Even a stale one.
                else -> holder.retryCleanup()
            }
            advanceTimeBy(5000); runCurrent()
            assertEquals(trigger, setOf(hashB), server.torrents)
            assertEquals(4, server.drops)
            assertFalse(holder.cleanupFailed.value)
            assertPlayable(other)
            holder.release(other); holder.retryCleanup(); advanceTimeBy(5000); runCurrent()
            assertEquals(5, server.drops)
            assertEquals(listOf(1, 1), server.handles.map { it.closes })
        }
    }

    @Test fun `the duty waits while the same torrent is in use`() = runTest {
        val holder = TorrentSessionHolder(backgroundScope)
        val server = Server().apply { fail() }
        val first = holder.open(server, magnet(hashA))
        holder.release(first); runCurrent()
        val second = holder.open(server, magnet(hashA))
        assertFalse(holder.cleanupFailed.value)
        val candidate = holder.open(server, magnet(hashB), second)
        holder.release(candidate); holder.release(first); holder.retryCleanup()
        advanceTimeBy(5000); runCurrent()
        assertPlayable(second)
        assertEquals(2, server.drops) // The failed one of A and the one of B.
        holder.release(second); advanceTimeBy(5000); runCurrent()
        assertTrue(server.torrents.isEmpty())
        assertEquals(listOf(1, 1, 1), server.handles.map { it.closes })
    }

    @Test fun `a lost answer after the removal is followed by a usual add`() = runTest {
        val holder = TorrentSessionHolder(backgroundScope)
        val server = Server()
        val first = holder.open(server, magnet(hashA))
        val timeout = server.hang(removedAtOnce = true, lost = true)
        holder.release(first); runCurrent()
        val second = async { holder.open(server, magnet(hashA)) }
        runCurrent()
        timeout.complete(Unit); runCurrent() // The client gave up on the answer.
        assertEquals(2, server.adds)
        assertPlayable(second.await())
        advanceTimeBy(5000); runCurrent()
        assertEquals(1, server.drops) // No retry under the new stream.
        assertPlayable(second.await())
        holder.release(second.await()); advanceTimeBy(5000); runCurrent()
        assertTrue(server.torrents.isEmpty())
        assertEquals(listOf(1, 1), server.handles.map { it.closes })
    }

    @Test fun `an unreachable server keeps its duty until a drop succeeds there`() = runTest {
        val holder = TorrentSessionHolder(backgroundScope)
        val gone = Server()
        val first = holder.open(gone, magnet(hashA))
        gone.reachable = false
        holder.release(first); advanceTimeBy(5000); runCurrent()
        assertTrue(holder.cleanupFailed.value)
        val server = Server()
        val second = holder.open(server, magnet(hashA))
        assertPlayable(second)
        holder.release(second); advanceTimeBy(5000); runCurrent()
        assertTrue(server.torrents.isEmpty())
        assertTrue(holder.cleanupFailed.value)
        assertEquals(setOf(hashA), gone.torrents)

        gone.reachable = true
        holder.retryCleanup(); runCurrent()
        assertTrue(gone.torrents.isEmpty())
        assertFalse(holder.cleanupFailed.value)
    }

    // `.torrent` links without an infohash learn it only from the registration.

    @Test fun `a link without infohash reuses a drop not sent and awaits a running one`() = runTest {
        val holder = TorrentSessionHolder(backgroundScope)
        val server = Server()
        val link = TorrentLocator.TorrentFile(SecretUrl("http://example.test/file.torrent"), null)
        val first = holder.open(server, magnet(hashA))
        val reused = holder.open(server, link)
        runCurrent()
        assertEquals(0, server.drops)
        assertPlayable(reused)

        val answer = server.hang()
        holder.release(reused); runCurrent()
        val next = async { holder.open(server, link) }
        runCurrent()
        assertFalse(next.isCompleted)
        answer.complete(Unit); runCurrent()
        assertPlayable(next.await())
        holder.release(next.await()); runCurrent()
        assertTrue(server.torrents.isEmpty())
        assertEquals(2, server.drops)
        assertNotSame(first, next.await())
    }

    @Test fun `a handle a link got during a running drop is closed too`() = runTest {
        val holder = TorrentSessionHolder(backgroundScope)
        val server = Server()
        val link = TorrentLocator.TorrentFile(SecretUrl("http://example.test/file.torrent"), null)
        val first = holder.open(server, magnet(hashA))
        val answer = server.hang(removedAtOnce = true)
        holder.release(first); runCurrent()
        val next = async { holder.open(server, link) } // Adds the removed torrent before the answer.
        runCurrent()
        assertEquals(2, server.adds)
        answer.complete(Unit); advanceTimeBy(5000); runCurrent()
        assertPlayable(next.await())
        holder.release(next.await()); advanceTimeBy(5000); runCurrent()
        assertTrue(server.torrents.isEmpty())
        assertEquals(List(server.handles.size) { 1 }, server.handles.map { it.closes })
    }

    @Test fun `a link to the playing torrent keeps its session`() = runTest {
        val holder = TorrentSessionHolder(backgroundScope)
        val server = Server()
        val playing = holder.open(server, magnet(hashA))
        val link = TorrentLocator.TorrentFile(SecretUrl("http://example.test/file.torrent"), null)
        assertSame(playing, holder.open(server, link, playing))
        runCurrent()
        assertEquals(0, server.drops)
        holder.release(playing); runCurrent()
        assertTrue(server.torrents.isEmpty())
        assertEquals(1, server.drops)
        assertEquals(listOf(1, 1), server.handles.map { it.closes })
    }

    // Through the screen state.

    @Test fun `the next launch of the same release stays opening during its drop, then plays`() = runTest {
        val holder = TorrentSessionHolder(backgroundScope)
        val server = Server()
        val selection = TorrentSelection(this, holder, StandardTestDispatcher(testScheduler)) { server }
        selection.select(source(hashA)); runCurrent()
        val answer = server.hang()
        selection.exitPlayback(); runCurrent()
        selection.select(source(hashA)); runCurrent()
        assertTrue(selection.state.value is TorrentSelectionState.Opening)
        answer.complete(Unit); runCurrent()
        assertTrue(selection.state.value is TorrentSelectionState.Ready)
        selection.clear(); runCurrent()
        assertTrue(server.torrents.isEmpty())
        assertEquals(2, server.drops)
    }

    @Test fun `discarding a switch candidate does not wait for its drop`() = runTest {
        val holder = TorrentSessionHolder(backgroundScope)
        val server = Server()
        val selection = TorrentSelection(this, holder, StandardTestDispatcher(testScheduler)) { server }
        selection.select(source(hashA)); runCurrent()
        val ready = selection.state.value as TorrentSelectionState.Ready
        val answer = server.hang()
        var failed = false
        launch {
            try { selection.stage(ready, source(hashB), onSession = {}) { error("no file") } }
            catch (_: IllegalStateException) { failed = true }
        }
        runCurrent()
        assertTrue(failed)
        assertFalse(answer.isCompleted)
        assertEquals(1, server.drops)
        selection.clear(); runCurrent()
        answer.complete(Unit); runCurrent()
        assertTrue(server.torrents.isEmpty())
        assertEquals(2, server.drops)
    }
}
