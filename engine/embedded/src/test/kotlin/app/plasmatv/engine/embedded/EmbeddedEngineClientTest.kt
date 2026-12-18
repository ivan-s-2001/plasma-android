package app.plasmatv.engine.embedded

import app.plasmatv.core.model.source.InfoHash
import app.plasmatv.core.model.source.TorrentFileFetcher
import app.plasmatv.core.model.source.TorrentLocator
import app.plasmatv.core.model.torrent.*
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.*
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

class EmbeddedEngineClientTest {
    private val hash = requireNotNull(InfoHash.parse("1".repeat(40)))
    private val locator = TorrentLocator.Magnet("magnet:?xt=urn:btih:${hash.hex}", hash)
    private val file = TorrentFileId(42)

    private class Rpc : EmbeddedRpc {
        val opening = CompletableDeferred<Unit>()
        val preparing = CompletableDeferred<Unit>()
        val openResult = CompletableDeferred<String>()
        val prepareResult = CompletableDeferred<StreamHandle>()
        val fileResult = CompletableDeferred<List<TorrentFile>>()
        val closed = mutableListOf<String>()
        val stopped = mutableListOf<Pair<String, String>>()
        var prepareError: String? = null
        var statsResult = TorrentStats(TorrentState.WORKING, null, null, null, null, null)

        override suspend fun probe() = "fixture"
        val openedWith = mutableListOf<EmbeddedEngineOptions>()
        override suspend fun open(hash: InfoHash, magnet: String?, bytes: ByteArray?, options: EmbeddedEngineOptions): String {
            openedWith += options
            opening.complete(Unit)
            return openResult.await()
        }
        override suspend fun files(token: String, offset: Int, timeout: Duration) = fileResult.await()
        override suspend fun prepare(token: String, fileId: TorrentFileId): StreamHandle {
            prepareError?.let { throw TorrentEngineException(EmbeddedRpcErrors.decode(it, fileId)) }
            preparing.complete(Unit)
            return prepareResult.await()
        }
        override suspend fun stats(token: String): TorrentStats = statsResult
        override suspend fun close(token: String) { closed += token }
        override suspend fun stop(token: String, uri: String) { stopped += token to uri }
    }

    private fun client(rpc: Rpc) = EmbeddedEngineClient(rpc, TorrentFileFetcher { error("Unused fetcher") }) { EmbeddedEngineOptions(0, false) }

    @Test fun everyOpenReadsTheCurrentOptions() = runTest {
        val rpc = Rpc().apply { openResult.complete("session") }
        var options = EmbeddedEngineOptions(51413, true, 128, EmbeddedTorrentProfile.SOFT, upload = false)
        val engine = EmbeddedEngineClient(rpc, TorrentFileFetcher { error("Unused fetcher") }) { options }
        engine.open(locator)
        options = EmbeddedEngineOptions(1, false, 512, EmbeddedTorrentProfile.FAST, upload = true)
        engine.open(locator)
        assertEquals(listOf(EmbeddedEngineOptions(51413, true, 128, EmbeddedTorrentProfile.SOFT, false), options), rpc.openedWith)
    }

    @Test fun rpcErrorsRetainTheirContractAndEngine() = runTest {
        val rpc = Rpc().apply { openResult.complete("session") }
        val session = client(rpc).open(locator)
        val errors = mapOf(
            "metadata" to TorrentEngineError.MetadataTimeout,
            "closed" to TorrentEngineError.SessionClosed,
            "rejected" to TorrentEngineError.Rejected,
            "timeout" to TorrentEngineError.Timeout,
            "locator" to TorrentEngineError.UnsupportedLocator,
            "file" to TorrentEngineError.FileNotFound(file),
            "unreachable" to TorrentEngineError.Unreachable,
        )
        for ((wireCode, error) in errors) {
            assertEquals(wireCode, EmbeddedRpcErrors.encode(error))
            rpc.prepareError = wireCode
            try {
                session.prepare(file)
                fail("Expected $error")
            } catch (e: EmbeddedEngineException) {
                assertEquals(error, e.error)
            }
        }
    }

    @Test fun metadataDeadlineDoesNotCloseSessionOrCaptureCallerTimeout() = runTest {
        val rpc = Rpc().apply { openResult.complete("session") }
        val session = client(rpc).open(locator)
        try {
            session.awaitMetadata(3.seconds)
            fail("Expected MetadataTimeout")
        } catch (e: EmbeddedEngineException) {
            assertEquals(TorrentEngineError.MetadataTimeout, e.error)
        }
        assertNull(withTimeoutOrNull(1.seconds) { session.awaitMetadata(3.seconds) })
        val files = listOf(TorrentFile(file, "video.mp4", 10))
        rpc.fileResult.complete(files)
        assertEquals(files, session.awaitMetadata(3.seconds).files)
        assertTrue(rpc.closed.isEmpty())
    }

    @Test fun cancellingOpenClosesLateServiceRegistration() = runTest {
        val rpc = Rpc()
        val pending = launch { client(rpc).open(locator) }
        rpc.opening.await()
        pending.cancel()
        rpc.openResult.complete("late")
        pending.join()
        assertEquals(listOf("late"), rpc.closed)
    }

    @Test fun cancellingPrepareStopsOnlyLateRoute() = runTest {
        val rpc = Rpc().apply { openResult.complete("session") }
        val session = client(rpc).open(locator)
        val pending = launch { session.prepare(file) }
        rpc.preparing.await()
        pending.cancel()
        val uri = "http://127.0.0.1:1234/stream/late"
        rpc.prepareResult.complete(StreamHandle(uri, 10, null))
        pending.join()
        assertEquals(listOf("session" to uri), rpc.stopped)
        assertTrue(rpc.closed.isEmpty())
    }

    @Test fun statsPreservesValuesAndNulls() = runTest {
        val rpc = Rpc().apply { openResult.complete("session") }
        val session = client(rpc).open(locator)

        val populated = TorrentStats(TorrentState.WORKING, 25, 9, 4, 8192.0, 2048L)
        rpc.statsResult = populated
        assertEquals(populated, session.stats())

        val empty = TorrentStats(TorrentState.GETTING_METADATA, null, null, null, null, null)
        rpc.statsResult = empty
        assertEquals(empty, session.stats())
    }
}
