package app.plasmatv.core.model.torrent

import app.plasmatv.core.model.source.InfoHash
import app.plasmatv.core.model.source.TorrentLocator
import kotlin.time.Duration

/**
 * Backend that turns a torrent into a byte stream the player can read (external TorrServer now,
 * an embedded engine later). UI and scenarios depend only on this contract.
 *
 * All functions are main-safe and cancellable. Failures are [TorrentEngineException].
 */
interface TorrentEngine {
    /** Equal namespaces share registrations and cleanup by infohash. Separate backends must differ. */
    val sessionNamespace: Any get() = this

    /** Connection check for settings; returns a backend version string. */
    suspend fun probe(): String

    /**
     * Registers the torrent with the backend and returns a session that owns it. Returns once the
     * backend accepted the torrent; metadata may still be unknown ([TorrentSession.awaitMetadata]).
     * The caller must eventually call [TorrentSession.close].
     */
    suspend fun open(locator: TorrentLocator): TorrentSession
}

/**
 * One opened torrent. Owned by the playback layer, not by a screen: leaving a screen must not
 * close it implicitly. [close] is idempotent and releases backend resources according to the
 * backend's policy (it never removes torrents the user added to the backend independently).
 */
interface TorrentSession {
    val infoHash: InfoHash

    /** Suspends until the file list is known. Throws [TorrentEngineError.MetadataTimeout]. */
    suspend fun awaitMetadata(timeout: Duration): TorrentMetadata

    /**
     * Returns a readable stream for [fileId], which must come from [awaitMetadata] of this session.
     * Unknown IDs fail with [TorrentEngineError.FileNotFound] instead of streaming another file.
     * The caller owns the returned stream until [releaseStream] or [close]. Cancellation of
     * preparation must leave previously returned streams usable.
     */
    suspend fun prepare(fileId: TorrentFileId): StreamHandle

    /**
     * Releases a stream obtained from this session after its last consumer stops. If multiple
     * handles share a URI, release it only after all those consumers are done. Calling again for
     * a released stream is safe. Backends without per-stream resources may keep the URL usable.
     */
    suspend fun releaseStream(stream: StreamHandle) = Unit

    suspend fun stats(): TorrentStats

    suspend fun close()
}

/** Engine-assigned file identifier. Stable for a torrent; not a position in a sorted UI list. */
@JvmInline
value class TorrentFileId(val value: Int) {
    override fun toString(): String = value.toString()
}

data class TorrentFile(
    val id: TorrentFileId,
    /** Path inside the torrent, `/`-separated, as published by the torrent. */
    val path: String,
    val sizeBytes: Long,
) {
    val name: String get() = path.substringAfterLast('/')
    val extension: String get() = name.substringAfterLast('.', "").lowercase()
    val isVideo: Boolean get() = extension in VIDEO_EXTENSIONS
    val isSubtitle: Boolean get() = extension in SUBTITLE_EXTENSIONS

    companion object {
        val VIDEO_EXTENSIONS = setOf("mkv", "mp4", "m4v", "avi", "mov", "ts", "m2ts", "mts", "webm", "wmv", "mpg", "mpeg", "vob")
        val SUBTITLE_EXTENSIONS = setOf("srt", "ass", "ssa", "vtt", "sub", "sup")
    }
}

data class TorrentMetadata(
    val infoHash: InfoHash,
    val name: String?,
    val files: List<TorrentFile>,
) {
    val videoFiles: List<TorrentFile> get() = files.filter(TorrentFile::isVideo)
}

/**
 * Where the player reads the file from. [requestHeaders] may carry credentials, so the handle's
 * string form is redacted.
 */
class StreamHandle(
    val uri: String,
    val sizeBytes: Long,
    val mimeType: String?,
    val requestHeaders: Map<String, String> = emptyMap(),
    val embedded: Boolean = false,
    /** Actual external cache quota selected by the native service, zero for RAM/external servers. */
    val usbCacheGiB: Int = 0,
) {
    override fun toString(): String =
        "StreamHandle(uri=$uri, sizeBytes=$sizeBytes, mimeType=$mimeType, headers=${requestHeaders.keys})"
}

/** Snapshot of transfer state; null when the backend does not report a value. */
data class TorrentStats(
    val state: TorrentState,
    val totalPeers: Int?,
    val activePeers: Int?,
    val connectedSeeders: Int?,
    val downloadSpeedBytesPerSecond: Double?,
    val preloadedBytes: Long?,
)

enum class TorrentState { ADDED, GETTING_METADATA, PRELOADING, WORKING, CLOSED, UNKNOWN }

sealed interface TorrentEngineError {
    data object Unreachable : TorrentEngineError
    data object Timeout : TorrentEngineError
    data class Unauthorized(val httpCode: Int) : TorrentEngineError
    data class HttpError(val httpCode: Int) : TorrentEngineError
    data class InvalidResponse(val reason: String) : TorrentEngineError

    /** Backend refused the locator (malformed magnet, unreachable .torrent). */
    data object Rejected : TorrentEngineError

    /** This backend cannot open such a locator (e.g. credentialed `.torrent` URL). */
    data object UnsupportedLocator : TorrentEngineError

    /** No peers delivered metadata in time; the session stays open until closed. */
    data object MetadataTimeout : TorrentEngineError

    data class FileNotFound(val fileId: TorrentFileId) : TorrentEngineError

    /** Backend answers but speaks an API this adapter does not implement (e.g. TorrServer Silo). */
    data class UnsupportedVersion(val version: String) : TorrentEngineError

    /** The torrent disappeared from the backend (closed here or removed externally). */
    data object SessionClosed : TorrentEngineError
}

open class TorrentEngineException(val error: TorrentEngineError, cause: Throwable? = null) :
    Exception(error.toString(), cause)
