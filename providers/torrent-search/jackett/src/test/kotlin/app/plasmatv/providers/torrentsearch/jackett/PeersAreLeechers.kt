package app.plasmatv.providers.torrentsearch.jackett
import app.plasmatv.core.model.source.TorrentSearchQuery
import okhttp3.HttpUrl
internal object PeersAreLeechers : JackettDialect {
    override fun addSearchParameters(url: HttpUrl.Builder, query: TorrentSearchQuery) = Unit
    override fun leechers(peers: Int?, seeders: Int?): Int? = peers
    override val reportsServerDetails = false
}
