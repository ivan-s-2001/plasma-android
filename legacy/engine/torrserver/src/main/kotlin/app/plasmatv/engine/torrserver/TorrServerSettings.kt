package app.plasmatv.engine.torrserver

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull

/**
 * Typed TorrServer settings (`BTSets`, `POST /settings`; field names verified against TorrServer
 * MatriX.152, `server/settings/btsets.go`). Unknown server fields are kept in the hidden [raw]
 * JSON and are sent back unchanged by [TorrServerSettingsClient.set]; fields the server omitted
 * take their default here and are written back only when changed.
 *
 * Instances are only created from a `get` response ([fromRaw]) or [copy] of one, so every model
 * carries the server snapshot in its hidden `raw` JSON; the constructor is internal because the
 * server applies the whole object and a model without the snapshot would allow a partial write.
 *
 * Credentials never appear here: settings carry no logins, and [toString] prints typed fields only.
 */
class TorrServerSettings internal constructor(
    /** Cache size in bytes; server field `CacheSize`, default 64 MB. */
    val cacheSizeBytes: Long = DEFAULT_CACHE_SIZE_BYTES,
    /** Preload cache percent, 0..100; server field `PreloadCache`, default 50. */
    val preloadCachePercent: Int = DEFAULT_PRELOAD_CACHE_PERCENT,
    /** Reader read-ahead percent, 0..100; server field `ReaderReadAHead`, default 95. */
    val readerReadAheadPercent: Int = DEFAULT_READER_READ_AHEAD_PERCENT,
    /** Use the disk for torrent data; server field `UseDisk`. */
    val useDisk: Boolean = false,
    /** Path where torrent data is saved; server field `TorrentsSavePath`. */
    val torrentsSavePath: String = "",
    /** Remove the cache when a torrent is closed; server field `RemoveCacheOnDrop`. */
    val removeCacheOnDrop: Boolean = false,
    /** Connection limit; server field `ConnectionsLimit`, default 25. */
    val connectionsLimit: Int = DEFAULT_CONNECTIONS_LIMIT,
    /** Download rate limit in KB/s, 0 = unlimited; server field `DownloadRateLimit`. */
    val downloadRateLimitKbs: Int = 0,
    /** Upload rate limit in KB/s, 0 = unlimited; server field `UploadRateLimit`. */
    val uploadRateLimitKbs: Int = 0,
    /** Disable uploading; server field `DisableUpload`. */
    val disableUpload: Boolean = false,
    /** 0 = do not add, 1 = add retrackers (default), 2 = remove, 3 = replace; server field `RetrackersMode`. */
    val retrackersMode: Int = DEFAULT_RETRACKERS_MODE,
) {
    /**
     * Original server JSON including unknown fields, set when the model is parsed from a `get`
     * response and carried over by [copy]. Null marks a model built without the server snapshot;
     * [TorrServerSettingsClient.set] refuses such a model, because the server applies the whole
     * object and a partial one could wipe live settings. Hidden from [toString].
     */
    internal var raw: JsonObject? = null
        internal set

    /** Copy with changed values; [raw] (the server snapshot) is carried over unchanged. */
    fun copy(
        cacheSizeBytes: Long = this.cacheSizeBytes,
        preloadCachePercent: Int = this.preloadCachePercent,
        readerReadAheadPercent: Int = this.readerReadAheadPercent,
        useDisk: Boolean = this.useDisk,
        torrentsSavePath: String = this.torrentsSavePath,
        removeCacheOnDrop: Boolean = this.removeCacheOnDrop,
        connectionsLimit: Int = this.connectionsLimit,
        downloadRateLimitKbs: Int = this.downloadRateLimitKbs,
        uploadRateLimitKbs: Int = this.uploadRateLimitKbs,
        disableUpload: Boolean = this.disableUpload,
        retrackersMode: Int = this.retrackersMode,
    ): TorrServerSettings {
        val result = TorrServerSettings(
            cacheSizeBytes = cacheSizeBytes,
            preloadCachePercent = preloadCachePercent,
            readerReadAheadPercent = readerReadAheadPercent,
            useDisk = useDisk,
            torrentsSavePath = torrentsSavePath,
            removeCacheOnDrop = removeCacheOnDrop,
            connectionsLimit = connectionsLimit,
            downloadRateLimitKbs = downloadRateLimitKbs,
            uploadRateLimitKbs = uploadRateLimitKbs,
            disableUpload = disableUpload,
            retrackersMode = retrackersMode,
        )
        result.raw = raw
        return result
    }

    /**
     * Server field names whose typed value differs from the server state in [raw] (default when
     * the server omitted the field); only these are written back by `set`. Comparing final values
     * with the original snapshot means a field changed and changed back is not written (review
     * PILOT-Q1 P3), whatever the length of the [copy] chain.
     */
    internal fun changedFieldNames(): Set<String> = buildSet {
        val base = raw
        if (cacheSizeBytes != (base?.longField("CacheSize") ?: DEFAULT_CACHE_SIZE_BYTES)) add("CacheSize")
        if (preloadCachePercent != (base?.intField("PreloadCache") ?: DEFAULT_PRELOAD_CACHE_PERCENT)) add("PreloadCache")
        if (readerReadAheadPercent != (base?.intField("ReaderReadAHead") ?: DEFAULT_READER_READ_AHEAD_PERCENT)) add("ReaderReadAHead")
        if (useDisk != (base?.boolField("UseDisk") ?: false)) add("UseDisk")
        if (torrentsSavePath != (base?.stringField("TorrentsSavePath") ?: "")) add("TorrentsSavePath")
        if (removeCacheOnDrop != (base?.boolField("RemoveCacheOnDrop") ?: false)) add("RemoveCacheOnDrop")
        if (connectionsLimit != (base?.intField("ConnectionsLimit") ?: DEFAULT_CONNECTIONS_LIMIT)) add("ConnectionsLimit")
        if (downloadRateLimitKbs != (base?.intField("DownloadRateLimit") ?: 0)) add("DownloadRateLimit")
        if (uploadRateLimitKbs != (base?.intField("UploadRateLimit") ?: 0)) add("UploadRateLimit")
        if (disableUpload != (base?.boolField("DisableUpload") ?: false)) add("DisableUpload")
        if (retrackersMode != (base?.intField("RetrackersMode") ?: DEFAULT_RETRACKERS_MODE)) add("RetrackersMode")
    }

    override fun toString(): String =
        "TorrServerSettings(cacheSizeBytes=$cacheSizeBytes, preloadCachePercent=$preloadCachePercent, " +
            "readerReadAheadPercent=$readerReadAheadPercent, useDisk=$useDisk, " +
            "torrentsSavePath=$torrentsSavePath, removeCacheOnDrop=$removeCacheOnDrop, " +
            "connectionsLimit=$connectionsLimit, downloadRateLimitKbs=$downloadRateLimitKbs, " +
            "uploadRateLimitKbs=$uploadRateLimitKbs, disableUpload=$disableUpload, " +
            "retrackersMode=$retrackersMode)"

    companion object {
        internal const val DEFAULT_CACHE_SIZE_BYTES = 64L * 1024 * 1024
        internal const val DEFAULT_PRELOAD_CACHE_PERCENT = 50
        internal const val DEFAULT_READER_READ_AHEAD_PERCENT = 95
        internal const val DEFAULT_CONNECTIONS_LIMIT = 25
        internal const val DEFAULT_RETRACKERS_MODE = 1

        /** Parses a `get` response: typed fields with defaults for missing ones, everything kept in [raw]. */
        internal fun fromRaw(raw: JsonObject): TorrServerSettings {
            val settings = TorrServerSettings(
                cacheSizeBytes = raw.longField("CacheSize") ?: DEFAULT_CACHE_SIZE_BYTES,
                preloadCachePercent = raw.intField("PreloadCache") ?: DEFAULT_PRELOAD_CACHE_PERCENT,
                readerReadAheadPercent = raw.intField("ReaderReadAHead") ?: DEFAULT_READER_READ_AHEAD_PERCENT,
                useDisk = raw.boolField("UseDisk") ?: false,
                torrentsSavePath = raw.stringField("TorrentsSavePath") ?: "",
                removeCacheOnDrop = raw.boolField("RemoveCacheOnDrop") ?: false,
                connectionsLimit = raw.intField("ConnectionsLimit") ?: DEFAULT_CONNECTIONS_LIMIT,
                downloadRateLimitKbs = raw.intField("DownloadRateLimit") ?: 0,
                uploadRateLimitKbs = raw.intField("UploadRateLimit") ?: 0,
                disableUpload = raw.boolField("DisableUpload") ?: false,
                retrackersMode = raw.intField("RetrackersMode") ?: DEFAULT_RETRACKERS_MODE,
            )
            settings.raw = raw
            return settings
        }
    }
}

/** Validates before `set`: percentages 0..100, non-negative limits and size. Throws [IllegalArgumentException]. */
internal fun TorrServerSettings.validateForSet() {
    require(preloadCachePercent in 0..100) { "preloadCachePercent must be in 0..100, got $preloadCachePercent" }
    require(readerReadAheadPercent in 0..100) { "readerReadAheadPercent must be in 0..100, got $readerReadAheadPercent" }
    require(cacheSizeBytes >= 0) { "cacheSizeBytes must not be negative, got $cacheSizeBytes" }
    require(connectionsLimit >= 0) { "connectionsLimit must not be negative, got $connectionsLimit" }
    require(downloadRateLimitKbs >= 0) { "downloadRateLimitKbs must not be negative, got $downloadRateLimitKbs" }
    require(uploadRateLimitKbs >= 0) { "uploadRateLimitKbs must not be negative, got $uploadRateLimitKbs" }
}

/** Typed value of a server field for `set`; null for names this model does not know. */
internal fun typedSettingJson(settings: TorrServerSettings, serverField: String): JsonPrimitive? = when (serverField) {
    "CacheSize" -> JsonPrimitive(settings.cacheSizeBytes)
    "PreloadCache" -> JsonPrimitive(settings.preloadCachePercent)
    "ReaderReadAHead" -> JsonPrimitive(settings.readerReadAheadPercent)
    "UseDisk" -> JsonPrimitive(settings.useDisk)
    "TorrentsSavePath" -> JsonPrimitive(settings.torrentsSavePath)
    "RemoveCacheOnDrop" -> JsonPrimitive(settings.removeCacheOnDrop)
    "ConnectionsLimit" -> JsonPrimitive(settings.connectionsLimit)
    "DownloadRateLimit" -> JsonPrimitive(settings.downloadRateLimitKbs)
    "UploadRateLimit" -> JsonPrimitive(settings.uploadRateLimitKbs)
    "DisableUpload" -> JsonPrimitive(settings.disableUpload)
    "RetrackersMode" -> JsonPrimitive(settings.retrackersMode)
    else -> null
}

private fun JsonObject.longField(name: String): Long? = (this[name] as? JsonPrimitive)?.longOrNull
private fun JsonObject.intField(name: String): Int? = (this[name] as? JsonPrimitive)?.intOrNull
private fun JsonObject.boolField(name: String): Boolean? = (this[name] as? JsonPrimitive)?.booleanOrNull
private fun JsonObject.stringField(name: String): String? = (this[name] as? JsonPrimitive)?.contentOrNull