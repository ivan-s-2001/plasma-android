package app.plasmatv.providers.torrentsearch.jackett

import app.plasmatv.core.torrentsearch.*
import app.plasmatv.core.model.source.SearchServerType
import kotlinx.coroutines.CoroutineDispatcher
import okhttp3.OkHttpClient
class JackettSearchAdapters(private val client: OkHttpClient, private val ioDispatcher: CoroutineDispatcher) : SearchServerAdapterFactory {
    override val type = SearchServerType.JACKETT
    override val acceptsApiKey = true
    override fun create(config: SearchEndpointConfig): SearchServerAdapter =
        JackettJsonSearchProvider(config, client, StandardJackettDialect, ioDispatcher)
}
