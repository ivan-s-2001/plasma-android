package app.plasmatv.providers.torrentsearch.jackett

import app.plasmatv.core.model.source.TorrentSearchQuery
import okhttp3.HttpUrl

/** What differs between servers that speak the Jackett JSON API (`api/v2.0/indexers/all/results`). */
interface JackettDialect {
    /** Adds server-specific search parameters after `apikey` and `Query`. */
    fun addSearchParameters(url: HttpUrl.Builder, query: TorrentSearchQuery)

    /** Leechers from the reported `Peers` and `Seeders`; null when unknown. Negative values are dropped by the caller. */
    fun leechers(peers: Int?, seeders: Int?): Int?

    /** Probe also asks `api/v2.0/server/config` for the version and counts `Indexers`. */
    val reportsServerDetails: Boolean
}

/** Plain Jackett: per-indexer results, `Peers` = seeders + leechers. */
object StandardJackettDialect : JackettDialect {
    override fun addSearchParameters(url: HttpUrl.Builder, query: TorrentSearchQuery) = Unit
    override fun leechers(peers: Int?, seeders: Int?): Int? = if (peers != null && seeders != null) peers - seeders else null
    override val reportsServerDetails: Boolean get() = true
}
