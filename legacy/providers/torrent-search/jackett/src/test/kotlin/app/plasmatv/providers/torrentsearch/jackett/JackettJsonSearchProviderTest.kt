package app.plasmatv.providers.torrentsearch.jackett

import app.plasmatv.core.torrentsearch.SearchEndpointConfig

import app.plasmatv.core.model.source.ProviderId
import app.plasmatv.core.model.source.SearchProbeDetails
import app.plasmatv.core.model.source.SearchProbeResult
import app.plasmatv.core.model.source.TorrentSearchError
import app.plasmatv.core.model.source.TorrentSearchException
import app.plasmatv.core.model.source.TorrentSearchQuery
import java.util.concurrent.TimeUnit
import java.time.Instant
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.Headers
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test

class JackettJsonSearchProviderTest {
    private lateinit var server: MockWebServer
    private val client = OkHttpClient.Builder().readTimeout(1, TimeUnit.SECONDS).build()

    @Before fun setUp() { server = MockWebServer().apply { start() } }

    @After fun tearDown() { server.close() }

    private fun provider(kind: JackettDialect = PeersAreLeechers, apiKey: String? = null, prefix: String = "/") =
        JackettJsonSearchProvider(
            SearchEndpointConfig(ProviderId("p"), server.url(prefix), apiKey),
            client,
            kind,
            Dispatchers.IO,
        )

    private fun json(body: String, code: Int = 200) = MockResponse.Builder()
        .code(code).addHeader("Content-Type", "application/json; charset=utf-8").body(body).build()

    private val query = TorrentSearchQuery(
        title = "Интерстеллар",
        originalTitle = "Interstellar",
        year = 2014,
        kind = TorrentSearchQuery.Kind.MOVIE,
    )

    private suspend fun expectError(block: suspend () -> Unit): TorrentSearchError {
        try {
            block()
        } catch (e: TorrentSearchException) {
            return e.error
        }
        fail("expected TorrentSearchException")
        error("unreachable")
    }

    @Test
    fun `jackett request sends api key and plain query only`() = runBlocking {
        server.enqueue(json(fixture("jackett/v2-synthetic.json")))
        provider(StandardJackettDialect, apiKey = "FIXTURE_API_KEY").search(query)
        val url = server.takeRequest().url
        assertEquals("FIXTURE_API_KEY", url.queryParameter("apikey"))
        assertEquals("Интерстеллар", url.queryParameter("Query"))
        assertNull(url.queryParameter("title"))
        assertNull(url.queryParameter("is_serial"))
    }

    @Test
    fun `imdb id replaces text query`() = runBlocking {
        server.enqueue(json(fixture("jacred/v2-empty.json")))
        provider().search(query.copy(imdbId = "tt0816692"))
        assertEquals("tt0816692", server.takeRequest().url.queryParameter("Query"))
    }

    @Test
    fun `empty result is not an error`() = runBlocking {
        server.enqueue(json(fixture("jacred/v2-empty.json")))
        assertTrue(provider().search(query).isEmpty())
    }

    @Test
    fun `auth errors differ from empty results`() = runBlocking {
        server.enqueue(json("{}", 401))
        assertEquals(TorrentSearchError.Unauthorized(401), expectError { provider().search(query) })
        server.enqueue(json("{}", 403))
        assertEquals(TorrentSearchError.Unauthorized(403), expectError { provider().search(query) })
    }

    @Test
    fun `rate limit and server errors`() = runBlocking {
        server.enqueue(MockResponse.Builder().code(429).headers(Headers.headersOf("Retry-After", "30")).build())
        assertEquals(TorrentSearchError.RateLimited(30), expectError { provider().search(query) })
        server.enqueue(json("oops", 502))
        assertEquals(TorrentSearchError.HttpError(502), expectError { provider().search(query) })
    }

    @Test
    fun `html page and broken json are invalid responses`() = runBlocking {
        server.enqueue(MockResponse.Builder().addHeader("Content-Type", "text/html").body("<html>login</html>").build())
        assertTrue(expectError { provider().search(query) } is TorrentSearchError.InvalidResponse)
        server.enqueue(json("""{"Results":[{"Title":"x","""))
        assertTrue(expectError { provider().search(query) } is TorrentSearchError.InvalidResponse)
    }

    @Test
    fun `slow response times out`() = runBlocking {
        server.enqueue(json(fixture("jacred/v2-empty.json")).newBuilder().headersDelay(3, TimeUnit.SECONDS).build())
        assertEquals(TorrentSearchError.Timeout, expectError { provider().search(query) })
    }

    @Test
    fun `unreachable host`() = runBlocking {
        val url = server.url("/")
        server.close()
        val p = JackettJsonSearchProvider(SearchEndpointConfig(ProviderId("p"), url), client, PeersAreLeechers)
        assertEquals(TorrentSearchError.Unreachable, expectError { p.search(query) })
    }

    @Test
    fun `cancellation cancels the call and is not reported as an error`() = runBlocking {
        val slow = OkHttpClient.Builder().readTimeout(30, TimeUnit.SECONDS).build()
        val p = JackettJsonSearchProvider(SearchEndpointConfig(ProviderId("p"), server.url("/")), slow, PeersAreLeechers)
        server.enqueue(json(fixture("jacred/v2-empty.json")).newBuilder().headersDelay(20, TimeUnit.SECONDS).build())
        val started = System.nanoTime()
        val job = async(Dispatchers.IO) { p.search(query) }
        delay(300)
        job.cancel()
        try {
            job.await()
            fail("expected cancellation")
        } catch (_: CancellationException) {
        }
        assertTrue("cancel took too long", System.nanoTime() - started < TimeUnit.SECONDS.toNanos(5))
        withTimeout(5_000) { while (slow.dispatcher.runningCallsCount() > 0) delay(20) }
    }

    @Test
    fun `probe reports Jackett version and indexer count when supplied`() = runBlocking {
        server.enqueue(json("""{"Results":[{"Title":"fixture"}],"Indexers":[{"ID":"first"},{"ID":"second"}]}"""))
        server.enqueue(json("""{"app_version":"0.22.0"}"""))
        val result = provider(StandardJackettDialect, apiKey = "0000", prefix = "/jackett/").probe() as SearchProbeResult.Ok
        assertEquals(SearchProbeDetails("0.22.0", 2), result.details)
        assertEquals("/jackett/api/v2.0/indexers/all/results", server.takeRequest().url.encodedPath)
        val metadata = server.takeRequest().url
        assertEquals("/jackett/api/v2.0/server/config", metadata.encodedPath)
        assertNull(metadata.queryParameter("apikey"))
    }

    @Test
    fun `Jackett results still pass if optional config is closed`() = runBlocking {
        server.enqueue(json("""{"Results":[],"Indexers":[]}"""))
        server.enqueue(json("{}", 403))
        val result = provider(StandardJackettDialect).probe() as SearchProbeResult.Ok
        assertEquals(SearchProbeDetails(indexerCount = 0), result.details)
    }

    @Test
    fun `probe reports wrong key for 401 and 403`() = runBlocking {
        for (code in listOf(401, 403)) {
            server.enqueue(json("{}", code))
            assertEquals(SearchProbeResult.WrongKey, provider().probe())
        }
    }

    @Test
    fun `probe reports rate limit with seconds date or absent retry header`() = runBlocking {
        val p = JackettJsonSearchProvider(SearchEndpointConfig(ProviderId("p"), server.url("/")),
            client, PeersAreLeechers, clock = { Instant.parse("2026-11-26T12:00:00Z") })
        for ((header, expected) in listOf("360" to 360L, "Thu, 26 Nov 2026 12:10:00 GMT" to 600L, null to null)) {
            server.enqueue(MockResponse.Builder().code(429).apply {
                if (header != null) addHeader("Retry-After", header)
            }.build())
            assertEquals(SearchProbeResult.RateLimited(expected), p.probe())
        }
    }

    @Test
    fun `probe requires a valid JSON results list`() = runBlocking {
        for (body in listOf("{}", """{"Results":null}""", """{"Results":{}}""", """{"Results":["bad"]}""", """{"Results":[{""")) {
            server.enqueue(json(body))
            assertEquals(SearchProbeResult.BadFormat, provider().probe())
        }
    }

    @Test
    fun `probe reports OkHttp call deadline as timeout`() = runBlocking {
        val deadline = client.newBuilder().callTimeout(200, TimeUnit.MILLISECONDS).build()
        val p = JackettJsonSearchProvider(SearchEndpointConfig(ProviderId("p"), server.url("/")), deadline, PeersAreLeechers)
        server.enqueue(json("""{"Results":[]}""").newBuilder().headersDelay(2, TimeUnit.SECONDS).build())
        assertEquals(SearchProbeResult.Timeout, p.probe())
    }

    @Test
    fun `probe reports network error when the server is unreachable`() = runBlocking {
        val p = provider()
        server.close()
        assertEquals(SearchProbeResult.NetworkError, p.probe())
    }

    @Test
    fun `probe reports other HTTP error codes`() = runBlocking {
        for (code in listOf(404, 502)) {
            server.enqueue(json("{}", code))
            assertEquals(SearchProbeResult.HttpError(code), provider().probe())
        }
    }

    @Test
    fun `config toString hides api key`() {
        val config = SearchEndpointConfig(ProviderId("p"), "https://u:pw@example.invalid/x/?apikey=K".toHttpUrl(), "SECRET")
        assertFalse(config.toString().contains("SECRET"))
        assertFalse(config.toString().contains("apikey=K"))
        assertFalse(config.toString().contains("pw"))
    }
}
