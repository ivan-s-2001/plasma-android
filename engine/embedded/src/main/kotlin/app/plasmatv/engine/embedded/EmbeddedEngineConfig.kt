package app.plasmatv.engine.embedded

import com.nuvio.engine.NuvioEngineConfig
import com.nuvio.engine.NuvioStorageMode
import com.nuvio.engine.NuvioTorrentProfile
import com.nuvio.engine.NuvioUploadMode
import java.io.File

/** Verified pieces the HTTP bridge keeps for repeated reads, on top of the selected storage budget. */
private const val PIECE_CACHE_BYTES = 64L * 1024 * 1024

/**
 * The stream is kept in RAM only: a disk cache rewrites everything downloaded and wears the TV's flash
 * (decision 2026-12-07). [data] still holds the small DHT, port and resume files.
 */
internal fun embeddedEngineConfig(data: File, cache: File, options: EmbeddedEngineOptions) = NuvioEngineConfig(
    dataDirectory = data,
    cacheDirectory = cache,
    memoryCacheCapacityBytes = PIECE_CACHE_BYTES,
    diskCacheCapacityBytes = 0,
    torrentProfile = when (options.profile) {
        EmbeddedTorrentProfile.SOFT -> NuvioTorrentProfile.Soft
        EmbeddedTorrentProfile.BALANCED -> NuvioTorrentProfile.Balanced
        EmbeddedTorrentProfile.FAST -> NuvioTorrentProfile.Fast
    },
    storageMode = NuvioStorageMode.Memory,
    memoryStorageCapacityBytes = options.memoryCacheMiB * 1024L * 1024,
    listenPort = options.port,
    uploadMode = if (options.upload) NuvioUploadMode.Unlimited else NuvioUploadMode.Disabled,
    enablePortMapping = options.portMapping,
    streamInactivityTimeoutMilliseconds = 0,
)
