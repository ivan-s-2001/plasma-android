package app.plasmatv.engine.embedded

import app.plasmatv.core.model.source.InfoHash
import app.plasmatv.core.model.torrent.*
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

class EmbeddedServiceSessionsTest {
    private val hash = requireNotNull(InfoHash.parse("1".repeat(40)))
    private val file = TorrentFileId(7)

    @Test fun tokensOwnTheirRoutesAndLastCloseShutsDownEngine() = runTest {
        val foreground = mutableListOf<Boolean>()
        val native = RecordingEngine()
        val service = EmbeddedServiceSessions(backgroundScope) { foreground += it }

        val firstToken = service.open(hash, "magnet", null) { native }
        val secondToken = service.open(hash, "magnet", null) { error("Engine should be reused") }
        val first = service.get(firstToken)
        val second = service.get(secondToken)
        assertNotEquals(firstToken, secondToken)
        val firstStream = first.prepare(file)
        val secondStream = second.prepare(file)
        assertNotEquals(firstStream.uri, secondStream.uri)
        assertEquals(1, native.adds)

        service.close(firstToken)
        try {
            service.get(firstToken)
            fail("Closed token was still registered")
        } catch (e: TorrentEngineException) {
            assertEquals(TorrentEngineError.SessionClosed, e.error)
        }
        assertEquals(listOf("1"), native.stopped)
        assertEquals(0, native.removes)
        assertEquals(0, native.shutdowns)
        assertEquals(listOf(true), foreground)
        assertEquals(listOf(file), second.awaitMetadata(1.seconds).files.map { it.id })

        service.close(secondToken)
        assertEquals(1, native.removes)
        assertEquals(1, native.shutdowns)
        assertEquals(listOf(true, false), foreground)
    }

    @Test fun failedStartupReleasesForegroundAndCanRetry() = runTest {
        val foreground = mutableListOf<Boolean>()
        val service = EmbeddedServiceSessions(backgroundScope) { foreground += it }
        try {
            service.open(hash, "magnet", null) { error("No engine") }
            fail("Expected startup failure")
        } catch (_: IllegalStateException) {
            assertEquals(listOf(true, false), foreground)
        }
        val native = RecordingEngine()
        val token = service.open(hash, "magnet", null) { native }
        service.close(token)
        assertEquals(listOf(true, false, true, false), foreground)
        assertEquals(1, native.shutdowns)
    }

    @Test fun sessionStatsReturnsValuesAndNullsWithoutError() = runTest {
        val native = RecordingEngine()
        val service = EmbeddedServiceSessions(backgroundScope) {}
        val token = service.open(hash, "magnet", null) { native }
        val session = service.get(token)
        session.awaitMetadata(1.seconds)

        val populated = TorrentStats(TorrentState.WORKING, 30, 12, 5, 16384.0, 4096L)
        native.statsResult = populated
        assertEquals(populated, session.stats())

        val empty = TorrentStats(TorrentState.WORKING, null, null, null, null, null)
        native.statsResult = empty
        assertEquals(empty, session.stats())

        service.close(token)
    }

    private inner class RecordingEngine : NativeEngine {
        var adds = 0
        var removes = 0
        var shutdowns = 0
        private var streams = 0
        val stopped = mutableListOf<String>()
        var statsResult = TorrentStats(TorrentState.WORKING, null, null, null, null, null)

        override suspend fun add(hash: String, magnet: String?, bytes: ByteArray?): String {
            adds++
            return hash
        }
        override suspend fun files(hash: String) = listOf(TorrentFile(file, "video.mp4", 10))
        override suspend fun prepare(hash: String, file: Int): Pair<String, StreamHandle> {
            val token = (++streams).toString()
            return token to StreamHandle("http://127.0.0.1:1234/stream/$token", 10, null)
        }
        override suspend fun stop(stream: String) { stopped += stream }
        override suspend fun remove(hash: String) { removes++ }
        override suspend fun stats(hash: String, stream: String?): TorrentStats = statsResult
        override suspend fun shutdown() { shutdowns++ }
    }
}
