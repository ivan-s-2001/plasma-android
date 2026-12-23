package app.plasmatv.providers.torrentsearch.jackett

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
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test

class JackettSearchAdaptersTest {
    private lateinit var server: MockWebServer
    private val client = OkHttpClient.Builder().readTimeout(1, TimeUnit.SECONDS).build()

    @Before fun setUp() { server = MockWebServer().apply { start() } }

    @After fun tearDown() { server.close() }

    private fun provider(apiKey: String? = null, prefix: String = "/") = JackettSearchAdapters(client, Dispatchers.IO).create(
        SearchEndpointConfig(ProviderId("p"), server.url(prefix), apiKey))

    private fun json(body: String, code: Int = 200) = MockResponse.Builder()
        .code(code).addHeader("Content-Type", "application/json; charset=utf-8").body(body).build()

    private val query = TorrentSearchQuery(
        title = "Интерстеллар",
        originalTitle = "Interstellar",
        year = 2014,
        kind = TorrentSearchQuery.Kind.MOVIE,
    )

    @Test
    fun `jackett adapter sends api key and plain query only`() = runBlocking {
        server.enqueue(json(fixture("jackett/v2-synthetic.json")))
        provider(apiKey = "FIXTURE_API_KEY").search(query)
        val url = server.takeRequest().url
        assertEquals("FIXTURE_API_KEY", url.queryParameter("apikey"))
        assertEquals("Интерстеллар", url.queryParameter("Query"))
        assertNull(url.queryParameter("title"))
        assertNull(url.queryParameter("is_serial"))
    }

    @Test
    fun `probe reports Jackett version and indexer count when supplied`() = runBlocking {
        server.enqueue(json("""{"Results":[{"Title":"fixture"}],"Indexers":[{"ID":"first"},{"ID":"second"}]}"""))
        server.enqueue(json("""{"app_version":"0.22.0"}"""))
        val result = provider(apiKey = "0000", prefix = "/jackett/").probe() as SearchProbeResult.Ok
        assertEquals(SearchProbeDetails("0.22.0", 2), result.details)
        assertEquals("/jackett/api/v2.0/indexers/all/results", server.takeRequest().url.encodedPath)
        val metadata = server.takeRequest().url
        assertEquals("/jackett/api/v2.0/server/config", metadata.encodedPath)
        assertNull(metadata.queryParameter("apikey"))
    }

    private fun fixture(path: String) = checkNotNull(javaClass.getResource("/fixtures/" + path)).readText()
}
