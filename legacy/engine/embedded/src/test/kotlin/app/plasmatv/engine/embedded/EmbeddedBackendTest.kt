package app.plasmatv.engine.embedded

import app.plasmatv.core.model.source.InfoHash
import app.plasmatv.core.model.torrent.*
import com.nuvio.engine.NuvioEngineException
import com.nuvio.engine.NuvioTorrentState
import com.nuvio.engine.NuvioTorrentStats
import kotlinx.coroutines.*
import kotlinx.coroutines.test.*
import org.junit.Assert.*
import org.junit.Test
import kotlin.time.Duration.Companion.seconds

@OptIn(ExperimentalCoroutinesApi::class)
class EmbeddedBackendTest {
    private val hash = requireNotNull(InfoHash.parse("1".repeat(40)))
    private class Fake : NativeEngine {
        val metadata = CompletableDeferred<Unit>()
        var adds = 0; var removes = 0; var prepares = 0; var stops = 0
        var failRemove = false
        var prepareGate: CompletableDeferred<Unit>? = null
        var statsResult = TorrentStats(TorrentState.WORKING, 20, 8, 3, 4096.0, 10)
        var lastStatsHash: String? = null
        var lastStatsStream: String? = null
        override suspend fun add(hash: String, magnet: String?, bytes: ByteArray?): String { adds++; metadata.await(); return hash }
        override suspend fun files(hash: String) = listOf(TorrentFile(TorrentFileId(7), "show.mp4", 100), TorrentFile(TorrentFileId(12), "show.srt", 10))
        override suspend fun prepare(hash: String, file: Int): Pair<String, StreamHandle> {
            prepares++; prepareGate?.await()
            return "$file" to StreamHandle("http://127.0.0.1:1234/stream/$file", 100, null)
        }
        override suspend fun remove(hash: String) { removes++; if (failRemove) error("remove failed") }
        override suspend fun stop(stream: String) { stops++ }
        override suspend fun stats(hash: String, stream: String?): TorrentStats {
            lastStatsHash = hash
            lastStatsStream = stream
            return statsResult
        }
        override suspend fun shutdown() = Unit
    }
    @Test fun openReturnsBeforeMetadataAndTimeoutDoesNotClose() = runTest {
        val fake = Fake(); val backend = EmbeddedBackend(fake, backgroundScope)
        val session = backend.open(hash, "magnet", null)
        assertEquals(hash, session.infoHash)
        try { session.awaitMetadata(1.seconds); fail() } catch (e: TorrentEngineException) { assertEquals(TorrentEngineError.MetadataTimeout, e.error) }
        fake.metadata.complete(Unit)
        assertEquals(listOf(7, 12), session.awaitMetadata(1.seconds).files.map { it.id.value })
        session.close(); session.close(); assertEquals(1, fake.removes)
    }
    @Test fun fileIdsAreNativeIdsAndMultipleStreamsSurvive() = runTest {
        val fake = Fake().apply { metadata.complete(Unit) }
        val session = EmbeddedBackend(fake, backgroundScope).open(hash, "magnet", null)
        session.awaitMetadata(1.seconds)
        try { session.prepare(TorrentFileId(0)); fail() } catch (e: TorrentEngineException) { assertEquals(TorrentEngineError.FileNotFound(TorrentFileId(0)), e.error) }
        val video = session.prepare(TorrentFileId(7)); val sub = session.prepare(TorrentFileId(12))
        assertNotEquals(video.uri, sub.uri); assertEquals(2, fake.prepares)
        assertEquals(10L, session.stats().preloadedBytes)
        session.close(); assertEquals(1, fake.removes)
        try { session.prepare(TorrentFileId(7)); fail() } catch (e: TorrentEngineException) { assertEquals(TorrentEngineError.SessionClosed, e.error) }
    }
    @Test fun duplicateHashSharesPendingAddAndLastCloseDrops() = runTest {
        val fake = Fake(); val backend = EmbeddedBackend(fake, backgroundScope)
        val first = backend.open(hash, "magnet", null); val second = backend.open(hash, "magnet", null)
        runCurrent(); assertEquals(1, fake.adds)
        first.close(); assertEquals(0, fake.removes)
        try {
            first.stats()
            fail("A closed session still accesses the shared registration")
        } catch (e: TorrentEngineException) {
            assertEquals(TorrentEngineError.SessionClosed, e.error)
        }
        assertEquals(TorrentState.GETTING_METADATA, second.stats().state)
        second.close(); assertEquals(1, fake.removes)

        val reopened = backend.open(hash, "magnet", null)
        runCurrent()
        assertEquals(2, fake.adds)
        assertEquals("Reopen should not remove an already released registration", 1, fake.removes)
        reopened.close()
        assertEquals(2, fake.removes)
    }
    @Test fun failedDropRemainsRetryable() = runTest {
        val fake = Fake().apply { metadata.complete(Unit); failRemove = true }
        val session = EmbeddedBackend(fake, backgroundScope).open(hash, "magnet", null)
        session.awaitMetadata(1.seconds)
        try { session.close(); fail() } catch (_: TorrentEngineException) { }
        fake.failRemove = false; session.close(); session.close(); assertEquals(2, fake.removes)
    }
    @Test fun closingWhileMetadataPendingCancelsWaitAndRemoves() = runTest {
        val fake = Fake(); val session = EmbeddedBackend(fake, backgroundScope).open(hash, "magnet", null)
        runCurrent(); session.close(); assertEquals(1, fake.removes)
    }
    @Test fun cancelledPrepareRecoversAndStopsNativeRoute() = runTest {
        val fake = Fake().apply { metadata.complete(Unit); prepareGate = CompletableDeferred() }
        val session = EmbeddedBackend(fake, backgroundScope).open(hash, "magnet", null)
        session.awaitMetadata(1.seconds)
        val preparing = launch { session.prepare(TorrentFileId(7)) }
        runCurrent(); preparing.cancel(); fake.prepareGate!!.complete(Unit)
        preparing.join()
        assertEquals(1, fake.stops)
        session.close(); assertEquals(1, fake.removes)
    }
    @Test fun stoppingCancelledStagedRouteKeepsPlayingTorrent() = runTest {
        val fake = Fake().apply { metadata.complete(Unit) }
        val backend = EmbeddedBackend(fake, backgroundScope)
        val session = backend.open(hash, "magnet", null)
        session.awaitMetadata(1.seconds)
        val video = session.prepare(TorrentFileId(7))
        val subtitle = session.prepare(TorrentFileId(12))
        session.stopPrepared(subtitle.uri)
        assertEquals(1, fake.stops); assertEquals(0, fake.removes)
        assertEquals(10L, session.stats().preloadedBytes)
        assertTrue(video.uri.endsWith("/7"))
        session.close(); assertEquals(1, fake.removes)
    }
    @Test fun statsFollowSurvivingVideoAfterSwitchEvenIfSubtitleWasPreparedFirst() = runTest {
        val fake = Fake().apply { metadata.complete(Unit) }
        val session = EmbeddedBackend(fake, backgroundScope).open(hash, "magnet", null)
        session.prepare(TorrentFileId(12))
        val old = session.prepare(TorrentFileId(7))
        session.stats()
        assertEquals("7", fake.lastStatsStream)
        session.stopPrepared(old.uri)
        session.stats()
        assertNull(fake.lastStatsStream)
        session.prepare(TorrentFileId(7))
        session.stats()
        assertEquals("7", fake.lastStatsStream)
    }

    @Test fun reopeningAfterFailedDropDoesNotLetStaleCloseDeleteNewTorrent() = runTest {
        val fake = Fake().apply { metadata.complete(Unit) }
        val backend = EmbeddedBackend(fake, backgroundScope)
        val old = backend.open(hash, "magnet", null)
        old.awaitMetadata(1.seconds)
        fake.failRemove = true
        try { old.close(); fail() } catch (_: TorrentEngineException) { }
        fake.failRemove = false
        val current = backend.open(hash, "magnet", null)
        current.awaitMetadata(1.seconds)
        assertEquals(2, fake.adds)
        old.close(); assertEquals(2, fake.removes)
        current.prepare(TorrentFileId(7)); current.close(); assertEquals(3, fake.removes)
    }

    @Test fun statsIncludePeersAndSpeedDuringMetadataAndAfterPrepare() = runTest {
        val fake = Fake()
        val session = EmbeddedBackend(fake, backgroundScope).open(hash, "magnet", null)
        runCurrent()

        val duringMetadata = session.stats()
        assertEquals(hash.hex, fake.lastStatsHash)
        assertNull(fake.lastStatsStream)
        assertEquals(
            TorrentStats(TorrentState.GETTING_METADATA, 20, 8, 3, 4096.0, null),
            duringMetadata,
        )

        fake.metadata.complete(Unit)
        session.awaitMetadata(1.seconds)
        session.prepare(TorrentFileId(7))
        val working = session.stats()
        assertEquals("7", fake.lastStatsStream)
        assertEquals(
            TorrentStats(TorrentState.WORKING, 20, 8, 3, 4096.0, 10L),
            working,
        )
    }

    @Test fun nuvioStatsMappingAndNotFoundReturnNullWithoutError() {
        val nativeStats = NuvioTorrentStats(
            connectedPeers = 5,
            connectedSeeds = 2,
            knownPeers = 14,
            connectCandidates = 4,
            downloadRateBytesPerSecond = 2048L,
            uploadRateBytesPerSecond = 512L,
            totalPayloadDownloadBytes = 1000L,
            totalPayloadUploadBytes = 100L,
            hasMetadata = true,
            state = NuvioTorrentState.Downloading,
        )
        assertEquals(
            TorrentStats(TorrentState.WORKING, 14, 5, 2, 2048.0, 1024L),
            nativeStats.toTorrentStats(TorrentState.WORKING, 1024L),
        )

        val notFound = torrentStatsOrNull { throw NuvioEngineException(8, "not found") }
        assertNull(notFound)
        assertEquals(
            TorrentStats(TorrentState.GETTING_METADATA, null, null, null, null, null),
            notFound.toTorrentStats(TorrentState.GETTING_METADATA, null),
        )

        try {
            torrentStatsOrNull { throw NuvioEngineException(1, "internal error") }
            fail("Expected NuvioEngineException for non-not-found status")
        } catch (e: NuvioEngineException) {
            assertEquals(1, e.status)
        }
    }
}
