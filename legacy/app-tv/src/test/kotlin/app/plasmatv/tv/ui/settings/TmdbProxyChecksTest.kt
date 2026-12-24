package app.plasmatv.tv.ui.settings

import app.plasmatv.core.model.source.ServerStatus
import app.plasmatv.tv.data.services.TmdbProxyChecks
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.runBlocking
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The «Прокси TMDB» probe maps HTTP answers to the JacRed screen's status vocabulary. */
class TmdbProxyChecksTest {
    private val base = "https://host.example/3/".toHttpUrl()

    @Test fun `a 200 answer is Ok with its duration`() = runBlocking {
        val server = MockWebServer()
        server.enqueue(MockResponse.Builder().code(200).body("""{"images":{"base_url":"https://images.example/t/p/"}}""").build())
        server.start()
        try {
            val status = TmdbProxyChecks.probe(OkHttpClient(), server.url("/3/"), "key")
            assertTrue(status is ServerStatus.Ok)
            val request = checkNotNull(server.takeRequest(5, TimeUnit.SECONDS))
            assertEquals("key", request.url.queryParameter("api_key"))
            assertTrue(request.url.encodedPath.endsWith("/3/configuration"))
        } finally { server.close() }
    }

    @Test fun `an HTML answer with status 200 is Down`() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            server.enqueue(MockResponse.Builder().code(200).body("<html>Unavailable</html>").build())
            assertEquals(ServerStatus.Down, TmdbProxyChecks.probe(OkHttpClient(), server.url("/3/"), "key"))
        }
    }

    @Test fun `a 401 answer is WrongKey`() = runBlocking {
        val server = MockWebServer()
        server.enqueue(MockResponse.Builder().code(401).build())
        server.start()
        try {
            assertEquals(ServerStatus.WrongKey, TmdbProxyChecks.probe(OkHttpClient(), server.url("/3/"), "key"))
        } finally { server.close() }
    }

    @Test fun `a 429 answer carries Retry-After and a missing one defaults`() = runBlocking {
        val server = MockWebServer()
        server.enqueue(MockResponse.Builder().code(429).addHeader("Retry-After", "120").build())
        server.enqueue(MockResponse.Builder().code(429).build())
        server.start()
        try {
            val limited = TmdbProxyChecks.probe(OkHttpClient(), server.url("/3/"), "key")
            assertTrue(limited is ServerStatus.RateLimited)
            assertTrue((limited as ServerStatus.RateLimited).untilMs > System.currentTimeMillis())
            val plain = TmdbProxyChecks.probe(OkHttpClient(), server.url("/3/"), "key")
            assertTrue(plain is ServerStatus.RateLimited)
        } finally { server.close() }
    }

    @Test fun `a refused connection is Down`() = runBlocking {
        val status = TmdbProxyChecks.probe(OkHttpClient(), "https://127.0.0.1:1/3/".toHttpUrl(), "key")
        assertEquals(ServerStatus.Down, status)
    }

    @Test fun `a blank credential sends no key`() = runBlocking {
        val server = MockWebServer()
        server.enqueue(MockResponse.Builder().code(200).body("""{"images":{"base_url":"https://images.example/t/p/"}}""").build())
        server.start()
        try {
            TmdbProxyChecks.probe(OkHttpClient(), server.url("/3/"), "")
            val request = checkNotNull(server.takeRequest(5, TimeUnit.SECONDS))
            assertTrue(request.url.queryParameter("api_key") == null)
        } finally { server.close() }
    }

    @Test fun `the base path suffix is not doubled`() = runBlocking {
        val server = MockWebServer()
        server.enqueue(MockResponse.Builder().code(200).body("""{"images":{"base_url":"https://images.example/t/p/"}}""").build())
        server.start()
        try {
            TmdbProxyChecks.probe(OkHttpClient(), server.url("/3"), "key") // no trailing slash
            val request = checkNotNull(server.takeRequest(5, TimeUnit.SECONDS))
            assertEquals("/3/configuration", request.url.encodedPath)
        } finally { server.close() }
    }
    @Test fun `image probe sends no key and refuses redirects`() = runBlocking {
        MockWebServer().use { image ->
            MockWebServer().use { redirected ->
                image.start()
                redirected.start()
                image.enqueue(MockResponse.Builder().code(302).addHeader("Location", redirected.url("/")).build())
                image.enqueue(MockResponse.Builder().code(200).addHeader("Content-Type", "image/jpeg").build())
                val client = OkHttpClient()
                assertEquals(ServerStatus.Down, TmdbProxyChecks.probeImage(client, image.url("/t/p/")))
                assertTrue(TmdbProxyChecks.probeImage(client, image.url("/t/p/")) is ServerStatus.Ok)
                repeat(2) {
                    val request = checkNotNull(image.takeRequest(5, TimeUnit.SECONDS))
                    assertEquals("HEAD", request.method)
                    assertNull(request.url.query)
                    assertNull(request.headers["Authorization"])
                }
                assertEquals(0, redirected.requestCount)
            }
        }
    }

}
