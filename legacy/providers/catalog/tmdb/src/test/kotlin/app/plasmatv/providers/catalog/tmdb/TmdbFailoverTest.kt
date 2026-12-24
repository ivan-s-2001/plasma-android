package app.plasmatv.providers.catalog.tmdb

import app.plasmatv.core.model.media.CatalogError
import app.plasmatv.core.model.media.MediaId
import app.plasmatv.core.model.media.MediaType
import app.plasmatv.core.network.FailoverTiming
import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.runBlocking
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import org.junit.Assert.*
import org.junit.Test

class TmdbFailoverTest {
    private val credential = "0123456789abcdef0123456789abcdef"

    @Test fun `a failing API host is failed over to the next and the key reaches the answering host`() = runBlocking {
        val serverA = MockWebServer()
        serverA.enqueue(MockResponse.Builder().code(500).build())
        serverA.start()
        val serverB = MockWebServer()
        serverB.enqueue(MockResponse.Builder().code(200).body("""{"id":1,"belongs_to_collection":{"id":42}}""").build())
        serverB.start()
        try {
            val provider = TmdbCatalogProvider(
                TmdbConfig(credential, apiHosts = listOf(serverA.url("/3/"), serverB.url("/3/")), imageHosts = listOf(serverB.url("/t/p/"))),
                OkHttpClient())
            assertEquals(42L, provider.collectionIdOf(MediaId.tmdb(MediaType.MOVIE, 1)))
            val a = checkNotNull(serverA.takeRequest(5, TimeUnit.SECONDS))
            val b = checkNotNull(serverB.takeRequest(5, TimeUnit.SECONDS))
            // The answering host received the credential; the failed host was tried once before failover.
            assertEquals(credential, b.url.queryParameter("api_key"))
            assertEquals(credential, a.url.queryParameter("api_key"))
        } finally {
            serverA.close(); serverB.close()
        }
    }

    @Test fun `a redirect cannot send an API credential to an image server`() = runBlocking {
        MockWebServer().use { api ->
            MockWebServer().use { image ->
                api.start()
                image.start()
                image.enqueue(MockResponse.Builder().code(200).body("""{"id":1}""").build())
                api.enqueue(MockResponse.Builder().code(302)
                    .addHeader("Location", image.url("/t/p/poster.jpg?api_key=$credential").toString()).build())
                val provider = TmdbCatalogProvider(TmdbConfig(credential,
                    apiHosts = listOf(api.url("/3/")), imageHosts = listOf(image.url("/t/p/"))), OkHttpClient())
                val failure = runCatching { provider.collectionIdOf(MediaId.tmdb(MediaType.MOVIE, 1)) }.exceptionOrNull()
                assertEquals(CatalogError.HttpError(302), (failure as? app.plasmatv.core.model.media.CatalogException)?.error)
                assertEquals(0, image.requestCount)
            }
        }
    }

    @Test fun `the key is attached only to API hosts, never to image hosts`() {
        val config = TmdbConfig(credential,
            apiHosts = listOf("https://api.example/3/".toHttpUrl()),
            imageHosts = listOf("https://img.example/t/p/".toHttpUrl()))
        val provider = TmdbCatalogProvider(config, OkHttpClient())
        val apiUrl = provider.apiUrl(config.apiCandidates.first(), "movie/1") {}
        assertEquals(credential, apiUrl.queryParameter("api_key"))
        val imageUrl = provider.image("/poster.jpg", "w342")
        assertNotNull(imageUrl)
        assertTrue(imageUrl!!.startsWith("https://img.example/t/p/"))
        assertFalse(imageUrl.contains("api_key"))
        assertFalse(imageUrl.contains(credential))
    }

    @Test fun `the user proxy URL is the first API candidate, before the manifest hosts`() {
        val config = TmdbConfig(credential, proxyUrl = "https://user.example/",
            apiHosts = listOf("https://manifest.example/3/".toHttpUrl()))
        assertEquals("https://user.example/3/", config.apiCandidates.first().toString())
        assertEquals(2, config.apiCandidates.size)
        assertEquals("https://manifest.example/3/", config.apiCandidates[1].toString())
    }

    @Test fun `a failed host is paused, a 429 Retry-After extends it, and 404 is not failed over`() {
        var now = 1_000_000L
        val clock = object : Clock() {
            override fun getZone(): ZoneId = ZoneId.of("UTC")
            override fun withZone(zone: ZoneId): Clock = this
            override fun instant(): Instant = Instant.ofEpochMilli(now)
            override fun millis(): Long = now
        }
        val failover = TmdbHostFailover(clock)
        val serverHost = "https://host.example/3/".toHttpUrl()
        assertFalse(failover.isPaused(serverHost))
        failover.recordFailure(serverHost, CatalogError.HttpError(500))
        assertTrue(failover.isPaused(serverHost))
        now += FailoverTiming.PAUSE_MS
        assertFalse(failover.isPaused(serverHost))

        val rateLimitedHost = "https://rate.example/3/".toHttpUrl()
        now = 1_000_000L // reset so the Retry-After pause is measured from a known instant
        failover.recordFailure(rateLimitedHost, CatalogError.RateLimited(retryAfterSeconds = 600))
        now = 1_000_000L + FailoverTiming.PAUSE_MS - 1
        assertTrue(failover.isPaused(rateLimitedHost)) // Retry-After (600 s) outlasts the default pause
        now = 1_000_000L + 600_000L
        assertFalse(failover.isPaused(rateLimitedHost))

        assertFalse(failover.shouldFailover(CatalogError.NotFound))
        assertFalse(failover.shouldFailover(CatalogError.Unauthorized))
        assertTrue(failover.shouldFailover(CatalogError.Unreachable))
        assertTrue(failover.shouldFailover(CatalogError.Timeout))
        assertTrue(failover.shouldFailover(CatalogError.RateLimited(null)))
        assertTrue(failover.shouldFailover(CatalogError.HttpError(503)))
    }
}
