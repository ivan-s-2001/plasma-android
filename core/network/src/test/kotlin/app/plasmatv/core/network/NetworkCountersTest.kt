package app.plasmatv.core.network

import app.plasmatv.core.network.NetworkCounters.Operation
import app.plasmatv.core.network.NetworkCounters.Outcome
import java.io.IOException
import java.io.InterruptedIOException
import java.nio.file.Files
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.SocketEffect
import okhttp3.Cache
import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class NetworkCountersTest {
    @Test fun `measure distinguishes cancellation from errors and propagates both`() {
        val counters = NetworkCounters()
        val canceled = CancellationException("fixture cancellation")
        val failed = IOException("fixture error")

        assertSame(canceled, assertThrows(CancellationException::class.java) {
            runBlocking { counters.measure(Operation.TORRENT_SEARCH) { throw canceled } }
        })
        assertSame(failed, assertThrows(IOException::class.java) {
            runBlocking { counters.measure(Operation.TORRENT_SEARCH) { throw failed } }
        })
        assertEquals(mapOf(Outcome.CANCEL to 1L, Outcome.ERROR to 1L), counts(counters, Operation.TORRENT_SEARCH))
    }

    @Test fun `HTTP reports network cache and error without logging request data`() {
        val logs = mutableListOf<String>()
        val counters = NetworkCounters { logs.add(it) }
        val credential = "fixture-credential"
        val query = "fixture private search"
        val directory = Files.createTempDirectory("network-counters-cache").toFile()
        try {
            Cache(directory, 1024 * 1024).use { cache ->
                MockWebServer().use { server ->
                    server.start()
                    server.enqueue(MockResponse.Builder().addHeader("Cache-Control", "max-age=3600").body("OK").build())
                    server.enqueue(MockResponse.Builder().code(503).build())
                    val client = OkHttpClient.Builder().cache(cache).eventListenerFactory(counters.httpEvents).build()
                    val request = Request.Builder()
                        .url(server.url("/search").newBuilder().addQueryParameter("q", query).build())
                        .header("Authorization", "Bearer $credential").build()

                    repeat(2) {
                        client.newCall(request).execute().use { response -> assertEquals("OK", response.body.string()) }
                    }
                    val failure = request.newBuilder().url(server.url("/unavailable")).build()
                    client.newCall(failure).execute().use { assertEquals(503, it.code) }
                    val sent = checkNotNull(server.takeRequest(5, TimeUnit.SECONDS))
                    assertEquals(query, sent.url.queryParameter("q"))
                    assertEquals("Bearer $credential", sent.headers["Authorization"])
                    assertEquals(2, server.requestCount)
                }
            }
        } finally {
            directory.deleteRecursively()
        }

        assertEquals(mapOf(Outcome.MISS to 1L, Outcome.HIT to 1L, Outcome.ERROR to 1L), counts(counters, Operation.HTTP))
        assertEquals(listOf("http miss", "http hit", "http error"), logs.map { it.substringBeforeLast(' ') })
        assertTrue(logs.all { it.matches(Regex("http (miss|hit|error) [0-9]+ms")) })
    }

    @Test fun `HTTP records user cancellation and timeout separately`() {
        val counters = NetworkCounters()
        MockWebServer().use { server ->
            server.start()
            repeat(2) { server.enqueue(MockResponse.Builder().onResponseStart(SocketEffect.Stall).build()) }
            val client = OkHttpClient.Builder().eventListenerFactory(counters.httpEvents).build()
            val request = Request.Builder().url(server.url("/slow")).build()
            val call = client.newCall(request)
            val canceled = CompletableFuture.runAsync {
                assertThrows(IOException::class.java) { call.execute().close() }
            }
            try {
                assertNotNull(server.takeRequest(5, TimeUnit.SECONDS))
            } finally {
                call.cancel()
            }
            canceled.get(5, TimeUnit.SECONDS)
            assertEquals(mapOf(Outcome.CANCEL to 1L), counts(counters, Operation.HTTP))

            val shortClient = client.newBuilder().callTimeout(1, TimeUnit.SECONDS).build()
            assertThrows(InterruptedIOException::class.java) { shortClient.newCall(request).execute().close() }
            assertEquals(mapOf(Outcome.CANCEL to 1L, Outcome.ERROR to 1L), counts(counters, Operation.HTTP))
        }
    }

    private fun counts(counters: NetworkCounters, operation: Operation): Map<Outcome, Long> =
        counters.snapshot().filterKeys { it.operation == operation }
            .mapKeys { (label, _) -> label.outcome }.mapValues { (_, total) -> total.count }
}
