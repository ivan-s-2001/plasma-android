package app.plasmatv.providers.torrentsearch.jacred

import app.plasmatv.core.torrentsearch.SearchEndpointConfig

import app.plasmatv.core.model.source.ProviderId
import app.plasmatv.core.model.source.SearchProbeDetails
import app.plasmatv.core.model.source.SearchProbeResult
import app.plasmatv.core.model.source.TorrentSearchQuery
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class JacredSearchAdaptersTest {
    private lateinit var server: MockWebServer
    private val client = OkHttpClient.Builder().readTimeout(1, TimeUnit.SECONDS).build()

    @Before fun setUp() { server = MockWebServer().apply { start() } }

    @After fun tearDown() { server.close() }

    private fun provider(prefix: String = "/") = JacredSearchAdapters(client, Dispatchers.IO).create(
        SearchEndpointConfig(ProviderId("p"), server.url(prefix)))

    private fun json(body: String, code: Int = 200) = MockResponse.Builder()
        .code(code).addHeader("Content-Type", "application/json; charset=utf-8").body(body).build()

    private val query = TorrentSearchQuery(
        title = "Интерстеллар",
        originalTitle = "Interstellar",
        year = 2014,
        kind = TorrentSearchQuery.Kind.MOVIE,
    )

    @Test
    fun `jacred request carries title fields and is_serial, keeps path prefix`() = runBlocking {
        server.enqueue(json(fixture("jacred/v2-movie.json")))
        val items = provider(prefix = "/jacred/").search(query)
        assertEquals(12, items.size)
        val url = server.takeRequest().url
        assertEquals("/jacred/api/v2.0/indexers/all/results", url.encodedPath)
        assertEquals("Интерстеллар", url.queryParameter("Query"))
        assertEquals("Интерстеллар", url.queryParameter("title"))
        assertEquals("Interstellar", url.queryParameter("title_original"))
        assertEquals("2014", url.queryParameter("year"))
        assertEquals("1", url.queryParameter("is_serial"))
        assertNull(url.queryParameter("apikey"))
    }

    @Test
    fun `probe accepts an empty list on JacRed without a marker or conf request`() = runBlocking {
        server.enqueue(json("""{"Results":[]}"""))
        val result = provider().probe() as SearchProbeResult.Ok
        assertTrue(result.ms >= 0)
        assertEquals(SearchProbeDetails(), result.details)
        val url = server.takeRequest().url
        assertEquals("/api/v2.0/indexers/all/results", url.encodedPath)
        assertTrue(url.queryParameter("Query").orEmpty().isNotBlank())
        assertEquals(1, server.requestCount)
    }

    @Test fun `jacred peers are leechers`() = runBlocking {
        server.enqueue(json("""{"Results":[{"Title":"fixture","MagnetUri":"magnet:?xt=urn:btih:0000000000000000000000000000000000000001","Seeders":10,"Peers":4}]}"""))
        assertEquals(4, provider().search(query).single().peers)
    }
    @Test fun `jacred does not accept api key`() {
        assertFalse(JacredSearchAdapters(client, Dispatchers.IO).acceptsApiKey)
    }
    private fun fixture(path: String): String = checkNotNull(javaClass.getResource("/fixtures/$path")).readText()
}
