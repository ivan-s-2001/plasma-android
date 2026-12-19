package app.plasmatv.tv.data.services

import java.util.concurrent.TimeUnit
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TmdbImageFailoverTest {
    @Test fun `failed artwork uses the next image route with its original size and filename`() {
        MockWebServer().use { first ->
            MockWebServer().use { second ->
                first.start()
                second.start()
                first.enqueue(MockResponse.Builder().code(503).build())
                repeat(2) { second.enqueue(MockResponse.Builder().code(200).body("image").build()) }
                val fetch = TmdbImageFailover(OkHttpClient()) { listOf(first.url("/t/p/"), second.url("/mirror/t/p/")) }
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
}
