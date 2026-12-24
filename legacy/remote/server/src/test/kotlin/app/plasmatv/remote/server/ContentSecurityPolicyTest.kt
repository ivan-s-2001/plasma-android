package app.plasmatv.remote.server

import org.junit.Test
import org.junit.Assert.assertEquals
import kotlinx.coroutines.*
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse

class ContentSecurityPolicyTest {
    @Test fun settingsAreReadOnEveryResponse() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        var proxy = "http://proxy.test:8080/tmdb"
        val server = RemoteServer(FakeBackend(), Sessions(MemoryStore()), AssetSource { "page".toByteArray() },
            { setOf("127.0.0.1") }, true, scope, tmdbProxyUrl = { proxy })
        try {
            val port = server.start(0..0)
            val request = HttpRequest.newBuilder(URI("http://127.0.0.1:$port/")).build()
            val client = HttpClient.newHttpClient()
            fun policy() = client.send(request, HttpResponse.BodyHandlers.discarding()).headers().firstValue("Content-Security-Policy").get()
            assertEquals(remoteContentSecurityPolicy(proxy), policy())
            proxy = "http://other.test/images"
            assertEquals(remoteContentSecurityPolicy(proxy), policy())
            proxy = ""
            assertEquals(remoteContentSecurityPolicy(""), policy())
        } finally { server.stop(); scope.cancel() }
    }
    @Test fun proxyAddsOnlyItsOrigin() {
        assertEquals("default-src 'self'; img-src 'self' https: http://proxy.test:8080; connect-src 'self'",
            remoteContentSecurityPolicy("http://proxy.test:8080/tmdb/"))
        val baseline = remoteContentSecurityPolicy("")
        for (invalid in listOf("http://proxy.test; script-src *", "http://*.proxy.test", "http://proxy.test\"", "http://proxy.test\r\nInjected: yes", "data:image/png", "http://user:password@proxy.test"))
            assertEquals(baseline, remoteContentSecurityPolicy(invalid))
        assertEquals("default-src 'self'; img-src 'self' https: http://other.test; connect-src 'self'",
            remoteContentSecurityPolicy("http://other.test/new"))
    }
}
