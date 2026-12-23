package app.plasmatv.tv.data.sync

import java.io.IOException
import java.net.InetAddress
import kotlinx.coroutines.runBlocking
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.Assert.*
import org.junit.Test

/** One sanitized line per sync HTTP call: method, host, result, duration — never paths or queries. */
class SyncHttpLoggingTest {
    @Test fun `a call logs method host code and duration without path or query`() {
        val web = MockWebServer().apply { start(InetAddress.getByName("127.0.0.1"), 0) }
        try {
            web.enqueue(MockResponse.Builder().code(200).body("fixture").build())
            val lines = mutableListOf<String>()
            val client = OkHttpClient.Builder().addInterceptor(SyncHttpLogging { lines += it }).build()
            client.newCall(Request.Builder().url(web.url("/fixture-path?fixture-key=fixture-value")).build())
                .execute().use { assertEquals(200, it.code) }
            assertEquals(1, lines.size)
            val line = lines.single()
            assertTrue(line, line.startsWith("http: GET ${web.url("/").host} → 200 in "))
            assertTrue(line, line.endsWith(" ms"))
            assertFalse("path leaked", line.contains("fixture-path"))
            assertFalse("query leaked", line.contains("fixture-key"))
        } finally { web.close() }
    }

    @Test fun `a failed call logs the exception class and rethrows`() {
        val web = MockWebServer().apply { start(InetAddress.getByName("127.0.0.1"), 0) }
        val url = web.url("/").toUrl()
        web.close() // nothing listens anymore: the call fails fast
        val lines = mutableListOf<String>()
        val client = OkHttpClient.Builder().addInterceptor(SyncHttpLogging { lines += it }).build()
        try {
            client.newCall(Request.Builder().url(url).build()).execute()
            fail("Expected IOException")
        } catch (_: IOException) { }
        val line = lines.single()
        assertTrue(line, line.startsWith("http: GET ${url.toURI().host} → "))
        assertTrue(line, line.contains(" in ") && line.endsWith(" ms"))
        assertFalse("exception message leaked", line.contains("Failed to connect"))
    }
}
