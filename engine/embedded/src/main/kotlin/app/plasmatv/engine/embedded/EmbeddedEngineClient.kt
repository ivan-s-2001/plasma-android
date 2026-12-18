package app.plasmatv.engine.embedded

import app.plasmatv.core.model.source.*
import app.plasmatv.core.model.torrent.*
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.time.Duration

internal interface EmbeddedRpc {
    suspend fun probe(): String
    suspend fun open(hash: InfoHash, magnet: String?, bytes: ByteArray?, options: EmbeddedEngineOptions): String
    suspend fun files(token: String, offset: Int, timeout: Duration): List<TorrentFile>
    suspend fun prepare(token: String, fileId: TorrentFileId): StreamHandle
    suspend fun stats(token: String): TorrentStats
    suspend fun stop(token: String, uri: String)
    suspend fun close(token: String)
}

internal const val FILE_PAGE_SIZE = 32

/** Manages client transactions and recovers resources from cancelled mutating calls. */
internal class EmbeddedEngineClient(
    private val rpc: EmbeddedRpc,
    private val fetcher: TorrentFileFetcher,
    private val configuration: suspend () -> EmbeddedEngineOptions,
) : TorrentEngine {
    override suspend fun probe() = embeddedCall { rpc.probe() }

    override suspend fun open(locator: TorrentLocator): TorrentSession {
        var magnet: String? = null
        var bytes: ByteArray? = null
        val hash = when (locator) {
            is TorrentLocator.Magnet -> { magnet = locator.uri; locator.infoHash }
            is TorrentLocator.TorrentFile -> {
                val fetched = embeddedCall(TorrentEngineError.Rejected) { fetcher.fetch(locator.url) }
                when (fetched) {
                    is FetchedTorrent.Redirect -> { magnet = fetched.magnet.uri; fetched.magnet.infoHash }
                    is FetchedTorrent.Metainfo -> { bytes = fetched.metainfo.bytes; fetched.metainfo.infoHash }
                }
            }
        }
        if ((bytes?.size ?: 0) > 4 * 1024 * 1024) throw EmbeddedEngineException(TorrentEngineError.UnsupportedLocator)
        val options = withContext(Dispatchers.IO) { configuration() }
        currentCoroutineContext().ensureActive()
        val session = withContext(NonCancellable) {
            Session(hash, embeddedCall { rpc.open(hash, magnet, bytes, options) })
        }
        try { currentCoroutineContext().ensureActive(); return session }
        catch (e: CancellationException) { withContext(NonCancellable) { session.close() }; throw e }
    }

    private inner class Session(override val infoHash: InfoHash, private val token: String) : TorrentSession {
        private val closeLock = Mutex()
        @Volatile private var closed = false
        private fun checkOpen() { if (closed) throw EmbeddedEngineException(TorrentEngineError.SessionClosed) }
        override suspend fun awaitMetadata(timeout: Duration): TorrentMetadata {
            checkOpen()
            val files = mutableListOf<TorrentFile>()
            withTimeoutOrNull(timeout) {
                do {
                    val page = embeddedCall { rpc.files(token, files.size, timeout) }
                    files += page
                } while (page.size == FILE_PAGE_SIZE)
                true
            } ?: throw EmbeddedEngineException(TorrentEngineError.MetadataTimeout)
            return TorrentMetadata(infoHash, null, files)
        }
        override suspend fun prepare(fileId: TorrentFileId): StreamHandle {
            checkOpen()
            val stream = withContext(NonCancellable) { embeddedCall { rpc.prepare(token, fileId) } }
            // A staged episode/subtitle may share the currently playing torrent: stop only its route.
            try { currentCoroutineContext().ensureActive() }
            catch (e: CancellationException) {
                withContext(NonCancellable) {
                    try { releaseStream(stream) }
                    catch (failure: TorrentEngineException) { e.addSuppressed(failure) }
                }
                throw e
            }
            return stream
        }
        override suspend fun releaseStream(stream: StreamHandle) {
            if (closed) return
            try { embeddedCall { rpc.stop(token, stream.uri) } }
            catch (e: TorrentEngineException) { if (e.error != TorrentEngineError.SessionClosed) throw e }
        }

        override suspend fun stats(): TorrentStats {
            checkOpen()
            return embeddedCall { rpc.stats(token) }
        }
        override suspend fun close() = closeLock.withLock {
            if (!closed) {
                try { withContext(NonCancellable) { embeddedCall { rpc.close(token) } } }
                catch (e: TorrentEngineException) { if (e.error != TorrentEngineError.SessionClosed) throw e }
                closed = true
            }
        }
    }
}

/** Carries the engine identity with the error for UI presentation. */
class EmbeddedEngineException(error: TorrentEngineError, cause: Throwable? = null) :
    TorrentEngineException(error, cause)

private suspend fun <T> embeddedCall(
    error: TorrentEngineError = TorrentEngineError.Unreachable,
    block: suspend () -> T,
): T = try {
    guarded(error, block)
} catch (e: TorrentEngineException) {
    throw EmbeddedEngineException(e.error, e)
}
