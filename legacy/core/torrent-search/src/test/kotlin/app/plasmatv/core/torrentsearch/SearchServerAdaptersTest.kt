package app.plasmatv.core.torrentsearch

import app.plasmatv.core.model.source.*
import kotlinx.coroutines.test.runTest
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.*
import org.junit.Test

class SearchServerAdaptersTest {
    private class Factory(override val type: SearchServerType, override val acceptsApiKey: Boolean) : SearchServerAdapterFactory {
        val configs = mutableListOf<SearchEndpointConfig>()
        override fun create(config: SearchEndpointConfig): SearchServerAdapter {
            configs += config
            return object : SearchServerAdapter {
                override val id = config.id
                override suspend fun search(query: TorrentSearchQuery) = emptyList<SourceCandidate>()
                override suspend fun probe() = SearchProbeResult.Ok(1, SearchProbeDetails())
            }
        }
    }
    private val jacred = Factory(SearchServerType.JACRED, false)
    private val jackett = Factory(SearchServerType.JACKETT, true)
    private val adapters = SearchServerAdapters(listOf(jacred, jackett))
    private val first = BuiltinSearchServers.all.first()
    private val second = BuiltinSearchServers.all[1]

    @Test fun `endpoints keep server order and reuse adapters while type url and key are unchanged`() = runTest {
        val servers = listOf(second, first)
        val a = adapters.endpoints(servers, emptyMap())
        val b = adapters.endpoints(servers, emptyMap())
        assertEquals(servers, a.map { it.server })
        a.zip(b).forEach { (x, y) -> assertSame(x.provider, y.provider) }
        assertEquals(ProviderId(second.id.value), a.first().provider.id)
        assertEquals(SearchProbeResult.Ok(1, SearchProbeDetails()), a.first().probe())
    }
    @Test fun `changed key url or type creates a new adapter`() {
        var server = first
        var key = "one"
        var previous = adapters.endpoints(listOf(server), mapOf(server.id to key)).single().provider
        repeat(3) { index ->
            when (index) {
                0 -> key = "two"
                1 -> server = server.copy(baseUrl = "https://changed.example/prefix/")
                2 -> server = server.copy(type = SearchServerType.JACKETT)
            }
            val next = adapters.endpoints(listOf(server), mapOf(server.id to key)).single().provider
            assertNotSame(previous, next)
            previous = next
        }
    }
    @Test fun `removed servers are dropped`() {
        val a = adapters.endpoints(listOf(first), emptyMap()).single().provider
        adapters.endpoints(emptyList(), emptyMap())
        assertNotSame(a, adapters.endpoints(listOf(first), emptyMap()).single().provider)
    }
    @Test fun `missing key means none`() {
        adapters.endpoints(listOf(first), emptyMap())
        assertNull(jacred.configs.single().apiKey)
        adapters.open(first, "   ")
        assertNull(jacred.configs.last().apiKey)
    }
    private fun notConfigured(block: () -> Unit) {
        try { block(); fail("expected NotConfigured") }
        catch (e: TorrentSearchException) { assertEquals(TorrentSearchError.NotConfigured, e.error) }
    }
    @Test fun `bad url throws NotConfigured`() {
        listOf("garbage", "ftp://example.org/").forEach { url ->
            notConfigured { adapters.open(first.copy(baseUrl = url), null) }
            notConfigured { adapters.endpoints(listOf(first.copy(baseUrl = url)), emptyMap()) }
        }
    }
    @Test fun `unknown type throws NotConfigured`() {
        notConfigured { SearchServerAdapters(emptyList()).open(first, null) }
    }
    @Test fun `acceptsApiKey follows the factory`() {
        assertFalse(adapters.acceptsApiKey(SearchServerType.JACRED))
        assertTrue(adapters.acceptsApiKey(SearchServerType.JACKETT))
        assertFalse(SearchServerAdapters(emptyList()).acceptsApiKey(SearchServerType.JACKETT))
    }
    @Test(expected = IllegalArgumentException::class) fun `duplicate factory type is rejected`() {
        SearchServerAdapters(listOf(jacred, jacred))
    }
    @Test fun `config toString hides api key`() {
        val config = SearchEndpointConfig(ProviderId("test"), "https://user:password@example.org/?apikey=key".toHttpUrl(), "secret")
        listOf("password", "user", "key", "secret").forEach { assertFalse(config.toString().contains(it)) }
    }
}
