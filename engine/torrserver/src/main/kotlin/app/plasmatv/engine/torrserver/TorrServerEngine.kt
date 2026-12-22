package app.plasmatv.engine.torrserver

import app.plasmatv.core.model.source.FetchedTorrent
import app.plasmatv.core.model.source.InfoHash
import app.plasmatv.core.model.source.TorrentFileFetcher
import app.plasmatv.core.model.source.TorrentMetainfo
import app.plasmatv.core.model.source.TorrentSearchException
import app.plasmatv.core.model.source.TorrentLocator
import app.plasmatv.core.model.torrent.StreamHandle
import app.plasmatv.core.model.torrent.TorrentEngine
import app.plasmatv.core.model.torrent.TorrentEngineError
import app.plasmatv.core.model.torrent.TorrentEngineException
import app.plasmatv.core.model.torrent.TorrentFile
import app.plasmatv.core.model.torrent.TorrentFileId
import app.plasmatv.core.model.torrent.TorrentMetadata
import app.plasmatv.core.model.torrent.TorrentSession
import app.plasmatv.core.model.torrent.TorrentState
import app.plasmatv.core.model.torrent.TorrentStats
import app.plasmatv.core.network.BodyTooLargeException
import app.plasmatv.core.network.NetworkCounters
import app.plasmatv.core.network.NetworkCounters.Operation.TORRSERVER_STATS
import app.plasmatv.core.network.execute
import app.plasmatv.core.network.readUtf8Limited
import java.io.IOException
import java.io.InterruptedIOException
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.SerializationException
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.Credentials
import okhttp3.HttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

/** External TorrServer endpoint. Credentials are secrets and excluded from [toString]. */
class TorrServerConfig(
    /** e.g. `http://torrserver.local:8090/`; a path prefix behind a reverse proxy is kept. */
    val baseUrl: HttpUrl,
    val username: String? = null,
    val password: String? = null,
) {
    internal val authorization: String? =
        if (!username.isNullOrEmpty()) Credentials.basic(username, password.orEmpty()) else null

    override fun toString(): String =
        "TorrServerConfig(baseUrl=${baseUrl.redact()}, auth=${if (authorization == null) "none" else "<redacted>"})"
}

/**
 * [TorrentEngine] over the TorrServer MatriX HTTP API (verified against TorrServer).
 *
 * Ownership policy (checked with `list`, which has no side effects): a torrent the app added is
 * added with `save_to_db=false` and dropped on close, which removes it from the server entirely.
 * A torrent that already existed on the server (the user's library or another client) is never
 * removed: if it was only stored in the server DB it is deactivated with `drop`, which keeps the
 * DB entry; if it was active, close leaves it untouched.
 */
class TorrServerEngine(
    private val config: TorrServerConfig,
    private val client: OkHttpClient,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val pollInterval: Duration = 1.seconds,
    /** Downloads credentialed `.torrent` links; without it such locators are unsupported. */
    private val torrentFiles: TorrentFileFetcher? = null,
) : TorrentEngine {
    private data class ServerNamespace(val url: HttpUrl) {
        override fun toString() = "TorrServer"
    }

    override val sessionNamespace: Any = ServerNamespace(config.baseUrl.endpoint("torrents"))


    /**
     * Returns the `/echo` version. Only the MatriX API is implemented: since November 2026 upstream
     * also publishes the Silo branch with a different API, which fails with
     * [TorrentEngineError.UnsupportedVersion]. MonoServer reports `MatriX.<n> (MonoServer x)` and passes.
     */
    override suspend fun probe(): String {
        val request = config.requestBuilder(config.baseUrl.endpoint("echo")).get().build()
        val version = call(request) { code, body ->
            if (code !in 200..299) throw httpError(code)
            body.trim().takeIf { it.isNotEmpty() && it.length < 100 && !it.startsWith("<") }
                ?: throw TorrentEngineException(TorrentEngineError.InvalidResponse("not a TorrServer /echo"))
        }
        if (!version.startsWith("MatriX", ignoreCase = true)) {
            throw TorrentEngineException(TorrentEngineError.UnsupportedVersion(version))
        }
        return version
    }

    override suspend fun open(locator: TorrentLocator): TorrentSession = when (locator) {
        is TorrentLocator.Magnet -> openWith(locator.infoHash) { add(locator.uri) }
        is TorrentLocator.TorrentFile -> {
            val fetcher = torrentFiles ?: throw TorrentEngineException(TorrentEngineError.UnsupportedLocator)
            val fetched = try { fetcher.fetch(locator.url) } catch (e: TorrentSearchException) {
                // The .torrent link is unreachable/forbidden: the locator is unusable, not the server.
                throw TorrentEngineException(TorrentEngineError.Rejected, e)
            }
            when (fetched) {
                is FetchedTorrent.Redirect -> openWith(fetched.magnet.infoHash) { add(fetched.magnet.uri) }
                is FetchedTorrent.Metainfo -> openWith(fetched.metainfo.infoHash) { upload(fetched.metainfo) }
            }
        }
    }

    private suspend fun openWith(hash: InfoHash, register: suspend () -> Unit): TorrentSession {
        // `list`, not `get`: on TorrServer `get` activates a torrent that is only stored in the DB.
        val existing = list().firstOrNull { it.hash?.let(InfoHash::parse) == hash }
        val policy = when {
            existing == null -> {
                register()
                ClosePolicy.DROP
            }
            existing.stat == TsStat.IN_DB || existing.stat == TsStat.CLOSED -> ClosePolicy.DROP
            else -> ClosePolicy.KEEP
        }
        return Session(hash, policy, register)
    }

    private enum class ClosePolicy { DROP, KEEP }

    private inner class Session(override val infoHash: InfoHash, private val closePolicy: ClosePolicy,
                                private val register: suspend () -> Unit) : TorrentSession {
        private var recovered = false

        // Only restore a missing session we own, never re-add another client's torrent or retry auth failures.
        private suspend fun restoreMissing(): TsTorrent? = lock.withLock {
            ensureOpen()
            if (closePolicy != ClosePolicy.DROP || metadata == null || recovered) return@withLock null
            if (list().none { it.hash?.let(InfoHash::parse) == infoHash }) {
                recovered = true
                register()
            }
            get(infoHash)
        }

        private val lock = Mutex()
        private var closed = false
        private var metadata: TorrentMetadata? = null

        override suspend fun awaitMetadata(timeout: Duration): TorrentMetadata {
            ensureOpen()
            metadata?.let { return it }
            val result = withTimeoutOrNull(timeout) {
                while (true) {
                    val torrent = get(infoHash) ?: throw TorrentEngineException(TorrentEngineError.SessionClosed)
                    if (torrent.fileStats.isNotEmpty()) return@withTimeoutOrNull torrent.toMetadata()
                    delay(pollInterval)
                }
                @Suppress("UNREACHABLE_CODE")
                null
            } ?: throw TorrentEngineException(TorrentEngineError.MetadataTimeout)
            metadata = result
            return result
        }

        override suspend fun prepare(fileId: TorrentFileId): StreamHandle {
            ensureOpen()
            // TorrServer streams *some* file for an unknown index; validate against the real list.
            val meta = metadata ?: (get(infoHash) ?: throw TorrentEngineException(TorrentEngineError.SessionClosed))
                .takeIf { it.fileStats.isNotEmpty() }?.toMetadata()?.also { metadata = it }
                ?: throw TorrentEngineException(TorrentEngineError.FileNotFound(fileId))
            val file = meta.files.firstOrNull { it.id == fileId }
                ?: throw TorrentEngineException(TorrentEngineError.FileNotFound(fileId))
            val url = config.baseUrl.resolveBuilder("stream")
                .addPathSegment(file.name) // cosmetic; lets players infer the container from the URL
                .addQueryParameter("link", infoHash.hex)
                .addQueryParameter("index", fileId.value.toString())
                .addQueryParameter("play", null)
                .build()
            return StreamHandle(
                uri = url.toString(),
                sizeBytes = file.sizeBytes,
                mimeType = mimeTypeOf(file),
                requestHeaders = config.authorization?.let { mapOf("Authorization" to it) }.orEmpty(),
            )
        }

        override suspend fun stats(): TorrentStats = NetworkCounters.shared.measure(TORRSERVER_STATS) {
            ensureOpen()
            val t = get(infoHash) ?: restoreMissing() ?: throw TorrentEngineException(TorrentEngineError.SessionClosed)
            TorrentStats(
                state = when (t.stat) {
                    TsStat.ADDED -> TorrentState.ADDED
                    TsStat.GETTING_INFO -> TorrentState.GETTING_METADATA
                    TsStat.PRELOAD -> TorrentState.PRELOADING
                    TsStat.WORKING -> TorrentState.WORKING
                    TsStat.CLOSED, TsStat.IN_DB -> TorrentState.CLOSED
                    else -> TorrentState.UNKNOWN
                },
                totalPeers = t.totalPeers,
                activePeers = t.activePeers,
                connectedSeeders = t.connectedSeeders,
                downloadSpeedBytesPerSecond = t.downloadSpeed,
                preloadedBytes = t.preloadedBytes,
            )
        }

        override suspend fun close() {
            lock.withLock {
                if (closed) return
                if (closePolicy == ClosePolicy.DROP) action("drop", infoHash, allowNotFound = true)
                closed = true
            }
        }

        private fun ensureOpen() {
            if (closed) throw TorrentEngineException(TorrentEngineError.SessionClosed)
        }
    }

    private fun TsTorrent.toMetadata(): TorrentMetadata {
        val hash = hash?.let(InfoHash::parse)
            ?: throw TorrentEngineException(TorrentEngineError.InvalidResponse("torrent without hash"))
        return TorrentMetadata(
            infoHash = hash,
            name = name?.takeUnless { it.startsWith("infohash:") || it.isBlank() },
            files = fileStats.map { TorrentFile(TorrentFileId(it.id), it.path, it.length) },
        )
    }

    private suspend fun list(): List<TsTorrent> {
        val text = call(torrentsRequest("""{"action":"list"}""")) { code, body ->
            if (code !in 200..299) throw httpError(code)
            body
        }
        return try {
            json.decodeFromString(ListSerializer(TsTorrent.serializer()), text)
        } catch (e: SerializationException) {
            throw TorrentEngineException(TorrentEngineError.InvalidResponse("malformed JSON"), e)
        } catch (e: IllegalArgumentException) {
            throw TorrentEngineException(TorrentEngineError.InvalidResponse("malformed JSON"), e)
        }
    }

    /** `get` returns null for 404 (torrent unknown to the server). Activates DB-only torrents. */
    private suspend fun get(hash: InfoHash): TsTorrent? =
        action("get", hash, allowNotFound = true)?.let(::decodeTorrent)

    private suspend fun add(magnet: String) {
        val body = buildJsonObject {
            put("action", "add")
            put("link", magnet)
            put("save_to_db", false)
        }.toString()
        call(torrentsRequest(body)) { code, _ ->
            when (code) {
                in 200..299 -> Unit
                400 -> throw TorrentEngineException(TorrentEngineError.Rejected)
                else -> throw httpError(code)
            }
        }
    }

    /** `/torrent/upload`. No `save` field: its mere presence makes TorrServer store the torrent in its DB. */
    private suspend fun upload(metainfo: TorrentMetainfo) {
        val body = MultipartBody.Builder().setType(MultipartBody.FORM)
            .addFormDataPart("file", "${metainfo.infoHash.hex}.torrent", metainfo.bytes.toRequestBody(TORRENT))
            .build()
        val request = config.requestBuilder(config.baseUrl.endpoint("torrent/upload")).post(body).build()
        call(request) { code, _ ->
            when (code) {
                in 200..299 -> Unit
                400 -> throw TorrentEngineException(TorrentEngineError.Rejected)
                else -> throw httpError(code)
            }
        }
    }

    private suspend fun action(action: String, hash: InfoHash, allowNotFound: Boolean): String? {
        val body = buildJsonObject {
            put("action", action)
            put("hash", hash.hex)
        }.toString()
        return call(torrentsRequest(body)) { code, text ->
            when {
                code in 200..299 -> text
                code == 404 && allowNotFound -> null
                else -> throw httpError(code)
            }
        }
    }

    private fun torrentsRequest(json: String): Request =
        config.requestBuilder(config.baseUrl.endpoint("torrents")).post(json.toRequestBody(JSON)).build()

    private suspend fun <T> call(request: Request, handle: (code: Int, body: String) -> T): T =
        torrserverCall(client, request, ioDispatcher, handle)

    private fun decodeTorrent(text: String): TsTorrent = try {
        json.decodeFromString(TsTorrent.serializer(), text)
    } catch (e: SerializationException) {
        throw TorrentEngineException(TorrentEngineError.InvalidResponse("malformed JSON"), e)
    } catch (e: IllegalArgumentException) {
        throw TorrentEngineException(TorrentEngineError.InvalidResponse("malformed JSON"), e)
    }

    private fun httpError(code: Int) = torrserverHttpError(code)

    private companion object {
        val JSON = "application/json".toMediaType()
        val TORRENT = "application/x-bittorrent".toMediaType()
        val json = Json {
            ignoreUnknownKeys = true
            coerceInputValues = true
            explicitNulls = false
        }

        fun mimeTypeOf(file: TorrentFile): String? = when (file.extension) {
            "mkv" -> "video/x-matroska"
            "mp4", "m4v" -> "video/mp4"
            "webm" -> "video/webm"
            "avi" -> "video/x-msvideo"
            "ts", "m2ts", "mts" -> "video/mp2t"
            else -> null
        }
    }
}

/** Resolves a relative path against the base URL, keeping any path prefix. */
internal fun HttpUrl.resolveBuilder(path: String): HttpUrl.Builder {
    val builder = newBuilder().query(null).fragment(null)
    if (pathSegments.lastOrNull() == "") builder.removePathSegment(pathSegments.size - 1)
    return builder.addPathSegments(path)
}

private fun HttpUrl.endpoint(path: String): HttpUrl = resolveBuilder(path).build()

/** Shared TorrServer HTTP plumbing: request building with basic auth, execution and error mapping. */
internal fun TorrServerConfig.requestBuilder(url: HttpUrl): Request.Builder =
    Request.Builder().url(url).apply { authorization?.let { header("Authorization", it) } }

internal suspend fun <T> torrserverCall(
    client: OkHttpClient,
    request: Request,
    ioDispatcher: CoroutineDispatcher,
    handle: (code: Int, body: String) -> T,
): T = try {
    client.execute(request, ioDispatcher) { response -> handle(response.code, response.readUtf8Limited(MAX_BODY_BYTES)) }
} catch (e: BodyTooLargeException) {
    throw TorrentEngineException(TorrentEngineError.InvalidResponse("response too large"), e)
} catch (e: IOException) {
    throw TorrentEngineException(
        if (e is InterruptedIOException) TorrentEngineError.Timeout else TorrentEngineError.Unreachable,
        e,
    )
}

internal fun torrserverHttpError(code: Int): TorrentEngineException = TorrentEngineException(
    if (code == 401 || code == 403) TorrentEngineError.Unauthorized(code) else TorrentEngineError.HttpError(code),
)

internal const val MAX_BODY_BYTES = 8L * 1024 * 1024
