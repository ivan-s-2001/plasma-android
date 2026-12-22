package app.plasmatv.engine.embedded

import app.plasmatv.core.model.source.InfoHash
import app.plasmatv.core.model.torrent.*
import com.nuvio.engine.*
import java.net.URI
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.time.Duration

/** Narrow native boundary, also used by contract tests without loading JNI. */
internal interface NativeEngine {
    suspend fun add(hash: String, magnet: String?, bytes: ByteArray?): String
    suspend fun files(hash: String): List<TorrentFile>
    suspend fun prepare(hash: String, file: Int): Pair<String, StreamHandle>
    suspend fun stop(stream: String)
    suspend fun remove(hash: String)
    suspend fun stats(hash: String, stream: String?): TorrentStats
    suspend fun shutdown()
}

internal class NuvioNative(
    private val engine: NuvioEngine,
    private val payloadCache: EmbeddedPayloadCache,
    private val usbCacheGiB: Int = 0,
) : NativeEngine {
    override suspend fun add(hash: String, magnet: String?, bytes: ByteArray?) =
        if (bytes != null) engine.addTorrent(bytes) else engine.addMagnet(requireNotNull(magnet))
    override suspend fun files(hash: String) = engine.files(hash).filterNot {
        it.pathTruncated || it.path.split('/').contains(".pad")
    }.map { TorrentFile(TorrentFileId(it.index), it.path, it.size) }
    override suspend fun prepare(hash: String, file: Int): Pair<String, StreamHandle> {
        val stream = engine.prepareStream(hash, file)
        val uri = URI(stream.url)
        check(uri.scheme == "http" && uri.host == "127.0.0.1" && uri.port in 1..65535)
        return stream.id to StreamHandle(stream.url, stream.fileSize, null, embedded = true, usbCacheGiB = usbCacheGiB)
    }
    override suspend fun stop(stream: String) { engine.stopStream(stream) }
    override suspend fun remove(hash: String) {
        try { engine.removeTorrent(hash) } catch (e: NuvioEngineException) {
            if (e.status != NUVIO_STATUS_NOT_FOUND) throw e
        }
        val infoHash = InfoHash.parse(hash) ?: error("Invalid native infohash")
        if (usbCacheGiB > 0) {
            // A drive can disappear while closing a stream. Native ownership has already ended;
            // clean app-owned leftovers when this drive is selected again.
            runCatching { payloadCache.remove(infoHash) }
        } else payloadCache.remove(infoHash)
    }
    override suspend fun stats(hash: String, stream: String?): TorrentStats {
        val torrent = torrentStatsOrNull { engine.torrentStats(hash) }
        val preloaded = stream?.let { engine.currentStreamStats(it).contiguousReadyBytes }
        return torrent.toTorrentStats(TorrentState.WORKING, preloaded)
    }
    override suspend fun shutdown() { engine.shutdown() }
}

private const val NUVIO_STATUS_NOT_FOUND = 8

internal inline fun torrentStatsOrNull(block: () -> NuvioTorrentStats): NuvioTorrentStats? = try {
    block()
} catch (e: NuvioEngineException) {
    if (e.status != NUVIO_STATUS_NOT_FOUND) throw e
    null
}

internal fun NuvioTorrentStats?.toTorrentStats(
    state: TorrentState,
    preloadedBytes: Long?,
): TorrentStats = TorrentStats(
    state = state,
    totalPeers = this?.knownPeers,
    activePeers = this?.connectedPeers,
    connectedSeeders = this?.connectedSeeds,
    downloadSpeedBytesPerSecond = this?.downloadRateBytesPerSecond?.toDouble(),
    preloadedBytes = preloadedBytes,
)

internal interface EmbeddedBackendSession : TorrentSession {
    suspend fun stopPrepared(uri: String)
}

/** Owns one native registration per infohash; metadata waiting never blocks open. */
internal class EmbeddedBackend(private val native: NativeEngine, private val scope: CoroutineScope) {
    private data class Route(val owner: Session, val video: Boolean)

    private class Entry(val hash: InfoHash, val metadata: Deferred<List<TorrentFile>>) {
        var refs = 1
        @Volatile var closing = false
        val streams = mutableMapOf<String, Route>()
        val lock = Mutex()
    }
    private val entries = mutableMapOf<InfoHash, Entry>()
    private val lock = Mutex()

    suspend fun open(hash: InfoHash, magnet: String?, bytes: ByteArray?): EmbeddedBackendSession = lock.withLock {
        if (entries[hash]?.closing == true) {
            withContext(NonCancellable) { guarded { engineTimeout(30_000) { native.remove(hash.hex) } } }
            entries.remove(hash)
        }
        val entry = entries[hash]?.also { it.refs++ } ?: Entry(hash, scope.async {
            guarded(TorrentEngineError.Rejected) {
                check(native.add(hash.hex, magnet, bytes) == hash.hex)
                native.files(hash.hex)
            }
        }).also { entries[hash] = it }
        Session(entry)
    }

    private inner class Session(private val entry: Entry) : EmbeddedBackendSession {
        @Volatile private var closed = false
        override val infoHash = entry.hash
        override suspend fun awaitMetadata(timeout: Duration): TorrentMetadata {
            checkOpen()
            val files = withTimeoutOrNull(timeout) { files() }
                ?: throw TorrentEngineException(TorrentEngineError.MetadataTimeout)
            checkOpen()
            return TorrentMetadata(infoHash, null, files)
        }
        override suspend fun prepare(fileId: TorrentFileId): StreamHandle = entry.lock.withLock {
            checkOpen()
            val files = withTimeoutOrNull(120_000) { files() }
                ?: throw TorrentEngineException(TorrentEngineError.MetadataTimeout)
            val file = files.find { it.id == fileId }
                ?: throw TorrentEngineException(TorrentEngineError.FileNotFound(fileId))
            // Native cancellation only cancels waiting. Recover the result before stopping it.
            val prepared = withContext(NonCancellable) {
                guarded { engineTimeout(30_000) { native.prepare(infoHash.hex, fileId.value) } }
            }
            try {
                currentCoroutineContext().ensureActive()
                entry.streams[prepared.first] = Route(this, file.isVideo)
                prepared.second
            } catch (e: CancellationException) {
                withContext(NonCancellable) { guarded { native.stop(prepared.first) } }
                throw e
            }
        }
        override suspend fun stats(): TorrentStats {
            checkOpen()
            if (!entry.metadata.isCompleted) {
                return guarded { native.stats(infoHash.hex, null) }
                    .copy(state = TorrentState.GETTING_METADATA, preloadedBytes = null)
            }
            files()
            return entry.lock.withLock {
                checkOpen()
                // Insertion order keeps the current video first while a candidate is staged.
                val video = entry.streams.entries.firstOrNull { it.value.owner === this && it.value.video }
                guarded { native.stats(infoHash.hex, video?.key) }
            }
        }
        override suspend fun close() = lock.withLock {
            if (closed) return@withLock
            if (entries[infoHash] !== entry) { closed = true; return@withLock }
            entry.lock.withLock {
                withContext(NonCancellable) {
                    if (entry.refs > 1) {
                        val streams = entry.streams.filterValues { it.owner === this@Session }.keys
                        for (stream in streams) stop(stream)
                        entry.refs--
                    } else {
                        entry.closing = true
                        entry.metadata.cancelAndJoin()
                        // remove also invalidates every stream (ENG-2), including an uncertain prepare.
                        guarded { engineTimeout(30_000) { native.remove(infoHash.hex) } }
                        entries.remove(infoHash)
                    }
                    closed = true
                }
            }
        }
        override suspend fun stopPrepared(uri: String) = entry.lock.withLock {
            checkOpen()
            val token = URI(uri).path.substringAfterLast('/')
            if (entry.streams[token]?.owner === this) stop(token)
        }
        private suspend fun stop(token: String) {
            guarded { engineTimeout(30_000) { native.stop(token) } }
            entry.streams.remove(token)
        }
        private fun checkOpen() {
            if (closed || entry.closing) throw TorrentEngineException(TorrentEngineError.SessionClosed)
        }
        private suspend fun files(): List<TorrentFile> = try { entry.metadata.await() }
        catch (e: CancellationException) { currentCoroutineContext().ensureActive(); checkOpen(); throw e }
    }
}

internal suspend fun <T> guarded(error: TorrentEngineError = TorrentEngineError.InvalidResponse("embedded engine operation failed"),
                                block: suspend () -> T): T = try { block() }
catch (e: CancellationException) { throw e }
catch (e: TorrentEngineException) { throw e }
catch (_: Exception) { throw TorrentEngineException(error) }
catch (_: LinkageError) { throw TorrentEngineException(TorrentEngineError.Unreachable) }

internal suspend fun <T : Any> engineTimeout(millis: Long, block: suspend () -> T): T =
    withTimeoutOrNull(millis) { block() } ?: throw TorrentEngineException(TorrentEngineError.Timeout)
