package app.plasmatv.providers.torrentsearch.jacred

import app.plasmatv.core.torrentsearch.*
import app.plasmatv.core.model.source.SearchServerType
import app.plasmatv.core.model.source.TorrentSearchQuery
import kotlinx.coroutines.CoroutineDispatcher
import okhttp3.HttpUrl
import app.plasmatv.providers.torrentsearch.jackett.JackettDialect
import app.plasmatv.providers.torrentsearch.jackett.JackettJsonSearchProvider
import okhttp3.OkHttpClient

/**
 * JacRed: Jackett JSON API with title fields; merges identical hashes; `Peers` = leechers.
 * Observed on JacRed 3.19.0-oss: title + title_original widen matching, is_serial=1 movies, 2 series; year does not filter.
 */
internal object JacredDialect : JackettDialect {
    override fun addSearchParameters(url: HttpUrl.Builder, query: TorrentSearchQuery) {
        url.addQueryParameter("title", query.title)
        query.originalTitle?.takeIf { it.isNotBlank() }?.let { url.addQueryParameter("title_original", it) }
        query.year?.let { url.addQueryParameter("year", it.toString()) }
        when (query.kind) {
            TorrentSearchQuery.Kind.MOVIE -> url.addQueryParameter("is_serial", "1")
            TorrentSearchQuery.Kind.SERIES -> url.addQueryParameter("is_serial", "2")
            null -> Unit
        }
    }
    override fun leechers(peers: Int?, seeders: Int?): Int? = peers
    override val reportsServerDetails: Boolean get() = false
}

class JacredSearchAdapters(private val client: OkHttpClient, private val ioDispatcher: CoroutineDispatcher) : SearchServerAdapterFactory {
    override val type = SearchServerType.JACRED
    override val acceptsApiKey = false
    override fun create(config: SearchEndpointConfig): SearchServerAdapter =
        JackettJsonSearchProvider(config, client, JacredDialect, ioDispatcher)
}
