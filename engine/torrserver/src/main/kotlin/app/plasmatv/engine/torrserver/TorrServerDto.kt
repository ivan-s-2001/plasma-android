package app.plasmatv.engine.torrserver

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** Torrent as returned by `POST /torrents` (`add`/`get`/`list`) on TorrServer MatriX. Zero values are often omitted. */
@Serializable
internal data class TsTorrent(
    val hash: String? = null,
    /** Torrent name, or `infohash:<hash>` until metadata arrives. */
    val name: String? = null,
    val title: String? = null,
    val stat: Int? = null,
    @SerialName("stat_string") val statString: String? = null,
    @SerialName("torrent_size") val torrentSize: Long? = null,
    @SerialName("file_stats") val fileStats: List<TsFile> = emptyList(),
    @SerialName("total_peers") val totalPeers: Int? = null,
    @SerialName("active_peers") val activePeers: Int? = null,
    @SerialName("connected_seeders") val connectedSeeders: Int? = null,
    @SerialName("download_speed") val downloadSpeed: Double? = null,
    @SerialName("preloaded_bytes") val preloadedBytes: Long? = null,
)

@Serializable
internal data class TsFile(
    val id: Int,
    val path: String,
    val length: Long,
)

/** `stat` values of TorrServer MatriX (`torr/state`). */
internal object TsStat {
    const val ADDED = 0
    const val GETTING_INFO = 1
    const val PRELOAD = 2
    const val WORKING = 3
    const val CLOSED = 4
    const val IN_DB = 5
}
