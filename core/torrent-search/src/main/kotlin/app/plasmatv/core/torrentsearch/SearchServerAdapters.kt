package app.plasmatv.core.torrentsearch

import app.plasmatv.core.model.source.ProviderId
import app.plasmatv.core.model.source.SearchProbeResult
import app.plasmatv.core.model.source.SearchServer
import app.plasmatv.core.model.source.SearchServerId
import app.plasmatv.core.model.source.SearchServerType
import app.plasmatv.core.model.source.TorrentSearchProvider
import app.plasmatv.core.model.source.TorrentSearchException
import app.plasmatv.core.model.source.TorrentSearchError
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.HttpUrl

/** Endpoint settings of one search server. [apiKey] is a secret and excluded from [toString]. */
class SearchEndpointConfig(
    val id: ProviderId,
    /** Base URL, e.g. `https://jac-red.ru/`. Path prefixes are kept. */
    val baseUrl: HttpUrl,
    val apiKey: String? = null,
) {
    override fun toString(): String =
        "SearchEndpointConfig(id=$id, baseUrl=${baseUrl.redact()}, apiKey=${if (apiKey.isNullOrEmpty()) "none" else "<redacted>"})"
}

/** One configured server: search plus a check for settings and the server panel. */
interface SearchServerAdapter : TorrentSearchProvider {
    /** Network, HTTP and format failures are [SearchProbeResult] values; only NotConfigured and cancellation throw. */
    suspend fun probe(): SearchProbeResult
}

/** Implementation of one server type, registered by the host. [create] performs no I/O. */
interface SearchServerAdapterFactory {
    val type: SearchServerType
    /** Whether this server type uses an API key; settings show the key field only when true. */
    val acceptsApiKey: Boolean
    fun create(config: SearchEndpointConfig): SearchServerAdapter
}

/** Host registry of server types. Prepares and reuses adapters for [DefaultSearchCoordinator]. Thread-safe. */
class SearchServerAdapters(factories: List<SearchServerAdapterFactory>) {
    private val factories = factories.associateBy { it.type }.also {
        require(it.size == factories.size) { "Duplicate search server factory type" }
    }
    private class Prepared(val type: SearchServerType, val url: String, val key: String?, val adapter: SearchServerAdapter)
    private val prepared = mutableMapOf<SearchServerId, Prepared>()

    /** False when the host has no factory for [type]. */
    fun acceptsApiKey(type: SearchServerType): Boolean = factories[type]?.acceptsApiKey == true

    /**
     * Creates an adapter without I/O, with the server ID as its provider ID; blank keys mean none.
     * Throws [TorrentSearchException] with [TorrentSearchError.NotConfigured] for invalid URLs or absent factories.
     */
    fun open(server: SearchServer, apiKey: String?): SearchServerAdapter {
        val factory = factories[server.type] ?: throw TorrentSearchException(TorrentSearchError.NotConfigured)
        val url = server.baseUrl.toHttpUrlOrNull() ?: throw TorrentSearchException(TorrentSearchError.NotConfigured)
        return factory.create(SearchEndpointConfig(ProviderId(server.id.value), url, apiKey?.takeIf { it.isNotBlank() }))
    }

    /**
     * Preserves server order and reuses adapters while type, address and key are unchanged.
     * Drops removed servers. Missing keys mean none; invalid configuration throws as in [open].
     * Preparation performs no I/O and cannot suspend; search and probe run in the caller's coroutine.
     */
    @Synchronized
    fun endpoints(servers: List<SearchServer>, apiKeys: Map<SearchServerId, String>): List<SearchEndpoint> {
        prepared.keys.retainAll(servers.mapTo(HashSet()) { it.id })
        return servers.map { server ->
            val key = apiKeys[server.id]?.takeIf { it.isNotBlank() }
            val adapter = prepared[server.id]?.takeIf {
                it.type == server.type && it.url == server.baseUrl && it.key == key
            }?.adapter ?: open(server, key).also {
                prepared[server.id] = Prepared(server.type, server.baseUrl, key, it)
            }
            SearchEndpoint(server, adapter, adapter::probe)
        }
    }
}
