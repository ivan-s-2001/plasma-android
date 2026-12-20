package app.plasmatv.tv.data.services

import java.util.concurrent.TimeUnit
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import java.io.IOException
import org.junit.Test

class TmdbImageFailoverTest {
    private fun routing(candidates: List<okhttp3.HttpUrl>, known: List<okhttp3.HttpUrl>, failover: Boolean) =
        TmdbImageRouting(candidates, known, failover)

    @Test fun `failed artwork uses the next image route with its original size and filename`() {
        MockWebServer().use { first ->
            MockWebServer().use { second ->
                first.start()
                second.start()
                first.enqueue(MockResponse.Builder().code(503).build())
                repeat(2) { second.enqueue(MockResponse.Builder().code(200).body("image").build()) }
                val bases = listOf(first.url("/t/p/"), second.url("/mirror/t/p/"))
                val fetch = TmdbImageFailover(OkHttpClient()) { routing(bases, bases, true) }
                val request = Request.Builder().url(first.url("/t/p/w342/poster.jpg"))
                    .header("Authorization", "Bearer fixture").build()
                repeat(2) {
                    fetch.newCall(request).execute().use { assertEquals("image", it.body.string()) }
                }
                assertEquals(1, first.requestCount)
                assertEquals(2, second.requestCount)
                val actual = checkNotNull(second.takeRequest(5, TimeUnit.SECONDS))
                assertEquals("/mirror/t/p/w342/poster.jpg", actual.url.encodedPath)
                assertNull(actual.url.query)
                assertNull(actual.headers["Authorization"])
            }
        }
    }

    @Test fun `direct mode never fails over to a mirror`() {
        MockWebServer().use { direct ->
            MockWebServer().use { mirror ->
                direct.start(); mirror.start()
                direct.enqueue(MockResponse.Builder().code(500).build())
                val bases = listOf(direct.url("/t/p/"))
                val fetch = TmdbImageFailover(OkHttpClient()) { routing(bases, bases + mirror.url("/t/p/"), false) }
                val request = Request.Builder().url(direct.url("/t/p/w342/poster.jpg")).build()
                // The error is shown as-is: no mirror request is ever made.
                fetch.newCall(request).execute().use { assertEquals(500, it.code) }
                assertEquals(1, direct.requestCount)
                assertEquals(0, mirror.requestCount)
            }
        }
    }

    @Test fun `chosen mode rewrites a stale mirror URL to its single host`() {
        MockWebServer().use { chosen ->
            MockWebServer().use { stale ->
                chosen.start(); stale.start()
                chosen.enqueue(MockResponse.Builder().code(200).body("image").build())
                val bases = listOf(chosen.url("/t/p/"))
                val known = bases + stale.url("/t/p/")
                val fetch = TmdbImageFailover(OkHttpClient()) { routing(bases, known, false) }
                val request = Request.Builder().url(stale.url("/t/p/w342/poster.jpg")).build()
                fetch.newCall(request).execute().use { assertEquals("image", it.body.string()) }
                assertEquals(0, stale.requestCount)
                val actual = checkNotNull(chosen.takeRequest(5, TimeUnit.SECONDS))
                assertEquals("/t/p/w342/poster.jpg", actual.url.encodedPath)
            }
        }
    }

    @Test fun `invalid choice cannot fetch a retired mirror through the generic client`() {
        MockWebServer().use { retired ->
            retired.start()
            val fetch = TmdbImageFailover(OkHttpClient()) { routing(emptyList(), emptyList(), false) }
            val request = Request.Builder().url(retired.url("/legacy/t/p/w342/poster.jpg")).build()
            assertThrows(IOException::class.java) { fetch.newCall(request).execute().close() }
            assertEquals(0, retired.requestCount)
        }
    }

    @Test fun `strict artwork does not follow redirects or carry credentials`() {
        MockWebServer().use { chosen ->
            MockWebServer().use { mirror ->
                chosen.start()
                mirror.start()
                chosen.enqueue(MockResponse.Builder().code(302)
                    .addHeader("Location", mirror.url("/t/p/w342/poster.jpg").toString()).build())
                val base = chosen.url("/custom/")
                val fetch = TmdbImageFailover(OkHttpClient()) { routing(listOf(base), listOf(base), false) }
                val request = Request.Builder().url(chosen.url("/custom/w342/poster.jpg?api_key=fixture"))
                    .header("Authorization", "Bearer fixture").header("Cookie", "test=fixture").build()
                fetch.newCall(request).execute().use { assertEquals(302, it.code) }
                val actual = checkNotNull(chosen.takeRequest(5, TimeUnit.SECONDS))
                assertNull(actual.url.query)
                assertNull(actual.headers["Authorization"])
                assertNull(actual.headers["Cookie"])
                assertEquals(0, mirror.requestCount)
            }
        }
    }

    @Test fun `auto mode puts the custom URL first and still fails over`() {
        MockWebServer().use { custom ->
            MockWebServer().use { manifestHost ->
                custom.start(); manifestHost.start()
                custom.enqueue(MockResponse.Builder().code(503).build())
                manifestHost.enqueue(MockResponse.Builder().code(200).body("image").build())
                val bases = listOf(custom.url("/t/p/"), manifestHost.url("/t/p/"))
                val fetch = TmdbImageFailover(OkHttpClient()) { routing(bases, bases, true) }
                val request = Request.Builder().url(custom.url("/t/p/w342/poster.jpg")).build()
                fetch.newCall(request).execute().use { assertEquals("image", it.body.string()) }
                assertEquals(1, custom.requestCount)
                assertEquals(1, manifestHost.requestCount)
            }
        }
    }
}