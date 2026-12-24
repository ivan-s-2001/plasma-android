package app.plasmatv.providers.sync.plasmasync

import app.plasmatv.core.sync.SyncError
import app.plasmatv.core.sync.SyncFailure
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketAddress
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import javax.net.SocketFactory
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.OkHttpClient
import okhttp3.tls.HandshakeCertificates
import okhttp3.tls.HeldCertificate
import org.junit.Assert.*
import org.junit.Test

class PlasmaSyncHttpTest {
    @Test fun httpRejectsNonPrivateLiteralsBeforeOpeningSocket() = runBlocking {
        val hosts = listOf("203.0.113.9", "2001:db8::9", "::ffff:203.0.113.9",
            "3405803785", "0313.0.0161.011", "0xcb.0.0x71.0x9", "203.0.113.9.",
            "100.63.255.255", "100.128.0.0", "fec0::1", "0.0.0.0", "::")
        MockWebServer().use { server ->
            server.start(loopback, 0)
            server.reply("{}")
            val http = OkHttpClient.Builder().socketFactory(loopbackSockets)
                .dns { error("The HTTP literal must be checked without DNS") }.build()
            for (host in hosts) {
                val url = server.url("/").newBuilder().host(host).build().toString()
                expectFailure(SyncError.HTTPS_REQUIRED) {
                    PlasmaSyncClient(http, url).request("info", authenticated = false)
                }
                assertEquals(host, 0, server.requestCount)
            }
        }
    }

    @Test fun httpAllowsPrivateLiteralsAndUsesTheCheckedAddress() = runBlocking {
        val hosts = listOf("10.0.0.1", "172.31.0.1", "192.168.0.1", "169.254.1.1", "127.0.0.1",
            "::1", "fc00::1", "fd00::1", "fe80::1", "febf::1",
            "::ffff:192.168.0.1", "2130706433", "0177.0.0.1", "0x7f000001")
        MockWebServer().use { server ->
            server.start(loopback, 0)
            val http = OkHttpClient.Builder().socketFactory(loopbackSockets)
                .dns { error("A private literal must be canonicalized before routing") }.build()
            for (host in hosts) {
                server.reply("{}")
                val url = server.url("/").newBuilder().host(host).build().toString()
                PlasmaSyncClient(http, url).request("info", authenticated = false)
                assertEquals("/v1/info", server.takeRequest().url.encodedPath)
            }
            assertEquals("127.0.0.1", PlasmaSyncClient.httpConnectionUrl(
                server.url("/").newBuilder().host("0177.0.0.1").build()).host)
            assertEquals(hosts.size, server.requestCount)
        }
    }

    @Test fun httpsAllowsPublicLiteralsWithCertificateValidation() = runBlocking {
        val hosts = listOf("203.0.113.9", "2001:db8::9")
        val certificate = HeldCertificate.Builder().apply { hosts.forEach { addSubjectAlternativeName(it) } }.build()
        val serverTls = HandshakeCertificates.Builder().heldCertificate(certificate).build()
        val clientTls = HandshakeCertificates.Builder().addTrustedCertificate(certificate.certificate).build()
        MockWebServer().use { server ->
            server.useHttps(serverTls.sslSocketFactory())
            server.start(loopback, 0)
            val http = OkHttpClient.Builder().socketFactory(loopbackSockets)
                .sslSocketFactory(clientTls.sslSocketFactory(), clientTls.trustManager).build()
            for (host in hosts) {
                server.reply("{}")
                val url = server.url("/").newBuilder().host(host).build().toString()
                PlasmaSyncClient(http, url).request("info", authenticated = false)
            }
            assertEquals(hosts.size, server.requestCount)
        }
    }

    @Test fun httpRejectsMixedPrivateAndPublicDnsAnswersBeforeSendingRequest() = runBlocking {
        val local = InetAddress.getByName("127.0.0.1")
        MockWebServer().use { server ->
            server.start(local, 0)
            val address = server.url("/").newBuilder().host("sync.example").build().toString()
            val public = InetAddress.getByName("8.8.8.8")
            val http = OkHttpClient.Builder().dns { listOf(local, public) }.build()
            server.reply("""{"protocols":[1]}""") // DNS gate removal would allow the loopback request.
            expectFailure(SyncError.HTTPS_REQUIRED) {
                PlasmaSyncClient(http, address).request("info", authenticated = false)
            }
            assertEquals(0, server.requestCount)

            val privateOnly = OkHttpClient.Builder().dns { listOf(local) }.build()
            PlasmaSyncClient(privateOnly, address).request("info", authenticated = false)
            server.reply("{}")
            // A 32-character hex label is also a valid DNS name.
            val hexHostname = server.url("/").newBuilder().host("aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa").build().toString()
            PlasmaSyncClient(privateOnly, hexHostname).request("info", authenticated = false)
            assertEquals(2, server.requestCount)
        }
    }

    @Test fun loginRechecksDnsAfterCheckingTheServer() = runBlocking {
        MockWebServer().use { server ->
            server.start(loopback, 0)
            server.reply("""{"server":"plasma-sync","serverId":"fixture","version":"1","protocols":[1]}""")
            server.reply("{}")
            val address = server.url("/").newBuilder().host("sync.example").build().toString()
            val lookups = AtomicInteger()
            val http = OkHttpClient.Builder().dns {
                if (lookups.getAndIncrement() == 0) listOf(loopback) else listOf(InetAddress.getByName("203.0.113.9"))
            }.socketFactory(loopbackSockets).build()
            val provider = PlasmaSyncProvider(http, PlasmaSyncTokenVault(MemoryPlasmaCredentialFile()))
            expectFailure(SyncError.HTTPS_REQUIRED) {
                provider.login(address, UUID.randomUUID().toString(), "TV")
            }
            assertEquals(2, lookups.get())
            assertEquals(1, server.requestCount)
            assertEquals("/v1/info", server.takeRequest().url.encodedPath)
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test fun quotaWithRetryAfterWaitsAndRetriesOnlyOnce() = runTest {
        MockWebServer().use { server ->
            server.start()
            server.reply("""{"protocols":[1]}""")
            server.quota()
            server.reply("""{"result":"stored"}""")
            server.quota()
            server.quota()
            server.reply("""{"result":"unexpected third attempt"}""")
            val client = syncClient(server)
            val bytes = """{"value":"example"}""".toByteArray()
            assertEquals("""{"result":"stored"}""", client.request("test", "POST", bytes).decodeToString())
            assertEquals(2_000L, testScheduler.currentTime)
            assertEquals("/v1/info", server.takeRequest().url.encodedPath)
            val first = server.takeRequest()
            val retry = server.takeRequest()
            assertEquals("/v1/test", retry.url.encodedPath)
            assertEquals(first.method, retry.method)
            assertEquals(first.body, retry.body)
            assertEquals(first.headers["Content-Digest"], retry.headers["Content-Digest"])
            expectFailure(SyncError.QUOTA) { client.request("test", "POST", bytes) }
            assertEquals(4_000L, testScheduler.currentTime)
            assertEquals(5, server.requestCount)
        }
    }

    @Test fun loginReturnsRetryAfterFromEitherEndpointWithoutRetrying() = runTest {
        for (rateLimitedEndpoint in listOf("info", "login")) {
            MockWebServer().use { server ->
                server.start(loopback, 0)
                if (rateLimitedEndpoint == "login") {
                    server.reply("""{"server":"plasma-sync","serverId":"fixture","version":"1","protocols":[1]}""")
                }
                server.quota()
                server.reply("{}") // An unexpected retry must fail the test instead of hanging.
                val file = MemoryPlasmaCredentialFile()
                val provider = PlasmaSyncProvider(OkHttpClient(), PlasmaSyncTokenVault(file))
                val result = runCatching {
                    provider.login(server.url("/").toString(), UUID.randomUUID().toString(), "TV")
                }.exceptionOrNull()
                assertTrue(result is PlasmaSyncRateLimitFailure)
                val failure = result as PlasmaSyncRateLimitFailure
                assertEquals(SyncError.QUOTA, failure.reason)
                assertEquals(2L, failure.retryAfterSeconds)
                if (rateLimitedEndpoint == "login") assertEquals("/v1/info", server.takeRequest().url.encodedPath)
                assertEquals("/v1/$rateLimitedEndpoint", server.takeRequest().url.encodedPath)
                assertEquals(if (rateLimitedEndpoint == "login") 2 else 1, server.requestCount)
                assertNull(file.value)
            }
        }
    }

    @Test fun mismatchedInfoInvalidatesGrantBeforeAuthenticatedRequest() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            server.reply("""{"serverId":"other","protocols":[1]}""")
            server.reply("""{"serverId":"other","revision":0,"head":null}""")
            var invalidated = false
            val client = PlasmaSyncClient(OkHttpClient(), server.url("/").toString(),
                { UUID.randomUUID().toString() }, { invalidated = true }, expectedServerId = "expected")
            expectFailure(SyncError.AUTHORIZATION) { client.request("dataset") }
            assertTrue(invalidated)
            assertEquals(1, server.requestCount)
            assertNull(server.takeRequest().headers["Authorization"])
        }
    }

    /** The same server comes back speaking only a newer protocol: no connection to it may carry the token. */
    @Test fun incompatibleServerAfterReconnectNeverReceivesBearer() = runBlocking {
        val seen = java.util.concurrent.CopyOnWriteArrayList<Pair<String, String?>>()
        val second = MockWebServer()
        second.dispatcher = object : mockwebserver3.Dispatcher() {
            override fun dispatch(request: mockwebserver3.RecordedRequest): MockResponse {
                seen += request.url.encodedPath to request.headers["Authorization"]
                return if (request.url.encodedPath == "/v1/info")
                    MockResponse.Builder().body("""{"serverId":"own","protocols":[2]}""").build()
                else MockResponse.Builder().code(400).body("""{"code":"protocol_unsupported"}""").build()
            }
        }
        MockWebServer().use { first ->
            first.start(loopback, 0)
            val port = first.port
            first.reply("""{"serverId":"own","protocols":[1]}""")
            first.enqueue(MockResponse.Builder().addHeader("Connection", "close")
                .body("""{"serverId":"own","revision":0,"head":null}""").build())
            val client = PlasmaSyncClient(OkHttpClient(), first.url("/").toString(),
                { UUID.randomUUID().toString() }, { fail("The same server keeps its token") }, expectedServerId = "own")
            client.request("dataset")
            first.close()
            second.use {
                it.start(loopback, port)
                repeat(3) { expectFailure(SyncError.UPDATE_REQUIRED) { client.request("dataset") } }
            }
        }
        assertEquals("the replacement received the bearer", List(3) { "/v1/info" to null }, seen.toList())
    }

    private fun MockWebServer.quota() = enqueue(MockResponse.Builder().code(429)
        .addHeader("Retry-After", "2").body("""{"code":"rate_limited"}""").build())

    private val loopback = InetAddress.getByName("127.0.0.1")

    // Preserve the literal in the URL and TLS identity while keeping every test connection local.
    private val loopbackSockets = object : SocketFactory() {
        override fun createSocket(): Socket = object : Socket() {
            override fun connect(endpoint: SocketAddress, timeout: Int) {
                super.connect(InetSocketAddress(loopback, (endpoint as InetSocketAddress).port), timeout)
            }
        }
        override fun createSocket(host: String, port: Int): Socket = error("Expected an unconnected socket")
        override fun createSocket(host: InetAddress, port: Int): Socket = error("Expected an unconnected socket")
        override fun createSocket(host: String, port: Int, local: InetAddress, localPort: Int): Socket =
            error("Expected an unconnected socket")
        override fun createSocket(host: InetAddress, port: Int, local: InetAddress, localPort: Int): Socket =
            error("Expected an unconnected socket")
    }
}

internal fun MockWebServer.reply(body: String) = enqueue(MockResponse.Builder().body(body).build())

internal fun syncClient(server: MockWebServer) =
    PlasmaSyncClient(OkHttpClient(), server.url("/").toString(), { UUID.randomUUID().toString() })

internal suspend fun expectFailure(reason: SyncError, action: suspend () -> Unit) {
    try {
        action()
        fail("Expected SyncFailure($reason)")
    } catch (e: SyncFailure) {
        assertEquals(reason, e.reason)
    }
}
