package app.plasmatv.providers.sync.plasmasync

import app.plasmatv.core.sync.SyncError
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketAddress
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import javax.net.SocketFactory
import kotlinx.coroutines.runBlocking
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okhttp3.OkHttpClient
import org.junit.Assert.*
import org.junit.Test

/**
 * A client outlives its TCP connections. Another server may answer the same address later (a DHCP lease that
 * moved), so the token travels only over a connection that has itself named the expected `serverId`.
 */
class PlasmaSyncIdentityTest {
    private val loopback = InetAddress.getByName("127.0.0.1")
    private val token = "pss_" + UUID.randomUUID()

    private data class Seen(val path: String, val authorization: String?)

    private inner class Node(private val serverId: String, private val closeAfterData: Boolean = false) : Dispatcher() {
        val seen = CopyOnWriteArrayList<Seen>()
        val web = MockWebServer().also { it.dispatcher = this }
        override fun dispatch(request: RecordedRequest): MockResponse {
            val path = request.url.encodedPath
            seen += Seen(path, request.headers["Authorization"])
            val reply = MockResponse.Builder()
            if (path == "/v1/info") return reply.body("""{"serverId":"$serverId","protocols":[1]}""").build()
            if (closeAfterData) reply.addHeader("Connection", "close")
            return reply.body("""{"serverId":"$serverId","revision":0,"head":null}""").build()
        }
    }

    private var invalidated = 0

    /** The server that currently owns the address: new connections to it land on this port. */
    @Volatile private var owner = 0

    private val http = OkHttpClient.Builder().socketFactory(object : SocketFactory() {
        override fun createSocket(): Socket = object : Socket() {
            override fun connect(endpoint: SocketAddress, timeout: Int) {
                super.connect(InetSocketAddress(loopback, owner), timeout)
            }
        }
        override fun createSocket(host: String, port: Int): Socket = error("Expected an unconnected socket")
        override fun createSocket(host: InetAddress, port: Int): Socket = error("Expected an unconnected socket")
        override fun createSocket(host: String, port: Int, local: InetAddress, localPort: Int): Socket =
            error("Expected an unconnected socket")
        override fun createSocket(host: InetAddress, port: Int, local: InetAddress, localPort: Int): Socket =
            error("Expected an unconnected socket")
    }).build()

    private fun client(address: String) = PlasmaSyncClient(http, address, { token }, { invalidated++ },
        expectedServerId = "own")

    /** [second] takes over the address of [first], whose connections close, and the same client asks again. */
    private fun replaced(first: Node, second: Node, again: suspend (PlasmaSyncClient) -> Unit) = runBlocking {
        first.web.start(loopback, 0)
        second.web.start(loopback, 0)
        owner = first.web.port
        val client = client(first.web.url("/").toString())
        try {
            client.request("dataset")
            owner = second.web.port
            first.web.close()
            again(client)
        } finally {
            first.web.close()
            second.web.close()
        }
    }

    private fun assertNothingAuthorized(node: Node) {
        assertEquals("another server saw the token", emptyList<Seen>(), node.seen.filter { it.authorization != null })
    }

    @Test fun anotherServerOnANewConnectionNeverSeesTheToken() {
        val other = Node("another")
        replaced(Node("own", closeAfterData = true), other) { client ->
            expectFailure(SyncError.AUTHORIZATION) { client.request("dataset") }
            // The client stays refused, whatever it is asked next.
            expectFailure(SyncError.AUTHORIZATION) { client.request("devices") }
        }
        assertNothingAuthorized(other)
        assertEquals(listOf("/v1/info"), other.seen.map { it.path })
        assertTrue(invalidated > 0)
    }

    /** The pooled connection dies with the first server and OkHttp retries on a new one by itself. */
    @Test fun theNetworkRetryOfADeadPooledConnectionDoesNotCarryTheToken() {
        val other = Node("another")
        replaced(Node("own"), other) { client ->
            expectFailure(SyncError.AUTHORIZATION) { client.request("dataset") }
        }
        assertNothingAuthorized(other)
        assertTrue(invalidated > 0)
    }

    @Test fun aWriteIsNotSentToAnotherServerEither() {
        val other = Node("another")
        replaced(Node("own", closeAfterData = true), other) { client ->
            expectFailure(SyncError.AUTHORIZATION) {
                client.request("stagings/s/blocks/0", "PUT", ByteArray(32), binary = true)
            }
        }
        assertEquals(listOf("/v1/info"), other.seen.map { it.path })
        assertNothingAuthorized(other)
    }

    @Test fun theSameServerRestartedIsIdentifiedAgainBeforeTheToken() {
        val again = Node("own")
        replaced(Node("own", closeAfterData = true), again) { client -> client.request("dataset") }
        assertEquals(listOf("/v1/info" to null, "/v1/dataset" to "Bearer $token"), again.seen.map { it.path to it.authorization })
        assertEquals(0, invalidated)
    }

    @Test fun aKeptConnectionIsIdentifiedOnce() = runBlocking {
        val node = Node("own")
        node.web.start(loopback, 0)
        owner = node.web.port
        try {
            val client = client(node.web.url("/").toString())
            repeat(3) { client.request("dataset") }
        } finally {
            node.web.close()
        }
        assertEquals(1, node.seen.count { it.path == "/v1/info" })
        assertEquals(3, node.seen.count { it.path == "/v1/dataset" })
    }

    /** Nothing can be verified on a server that closes after every answer: it gets no token at all. */
    @Test fun aServerThatClosesAfterInfoNeverGetsTheToken() = runBlocking {
        val seen = CopyOnWriteArrayList<Seen>()
        val web = MockWebServer()
        web.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                seen += Seen(request.url.encodedPath, request.headers["Authorization"])
                return MockResponse.Builder().addHeader("Connection", "close")
                    .body("""{"serverId":"own","protocols":[1]}""").build()
            }
        }
        web.start(loopback, 0)
        owner = web.port
        try {
            expectFailure(SyncError.OFFLINE) { client(web.url("/").toString()).request("dataset") }
        } finally {
            web.close()
        }
        assertTrue(seen.all { it.path == "/v1/info" && it.authorization == null })
        assertEquals(0, invalidated)
    }

    /** The grant of the provider goes with it: «нужен вход», no secret left on the device. */
    @Test fun theProviderForgetsTheTokenAndAsksForASignIn() = runBlocking {
        val own = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = MockResponse.Builder().apply {
                if (request.url.encodedPath != "/v1/info") addHeader("Connection", "close")
                body(when (request.url.encodedPath) {
                    "/v1/info" -> """{"server":"plasma-sync","version":"1","serverId":"own","protocols":[1]}"""
                    "/v1/login" -> """{"token":"$token","deviceId":"tv","serverId":"own"}"""
                    else -> """{"serverId":"own","revision":0,"head":null}"""
                })
            }.build()
        }
        val first = MockWebServer().also { it.dispatcher = own; it.start(loopback, 0) }
        val other = Node("another").also { it.web.start(loopback, 0) }
        owner = first.port
        val file = MemoryPlasmaCredentialFile()
        val provider = PlasmaSyncProvider(http, PlasmaSyncTokenVault(file))
        try {
            provider.login(first.url("/").toString(), "fixture-password", "TV")
            val route = provider.destination("own")
            assertNull(route.inspect())
            owner = other.web.port
            first.close()
            expectFailure(SyncError.AUTHORIZATION) { route.inspect() }
        } finally {
            first.close()
            other.web.close()
        }
        assertNothingAuthorized(other)
        assertEquals(PlasmaSyncAuthState.REAUTH_REQUIRED, provider.state.value)
        assertEquals("sign-in-required", file.value)
        assertNull(provider.authenticatedAddress())
        val restarted = PlasmaSyncProvider(http, PlasmaSyncTokenVault(file))
        restarted.restore()
        assertEquals(PlasmaSyncAuthState.REAUTH_REQUIRED, restarted.state.value)
        assertNull(restarted.serverId())
        assertNull(restarted.authenticatedAddress())
        restarted.signOut()
        assertNull(file.value)
        restarted.restore()
        assertEquals(PlasmaSyncAuthState.DISCONNECTED, restarted.state.value)
    }
}
