package app.plasmatv.tv.data.sync

import app.plasmatv.core.sync.*
import app.plasmatv.providers.sync.plasmasync.*
import app.plasmatv.tv.ui.sync.pending
import java.net.InetAddress
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.serialization.json.JsonPrimitive
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okhttp3.OkHttpClient
import org.junit.Assert.*
import org.junit.Test

/**
 * Real controller, provider (against a local HTTP server) and route enrollment; the data set of the server
 * is an in-memory destination. The password below is a fixture of this test.
 */
class PlasmaSyncControllerTest {
    private class MemoryStore(group: String) : SyncStore {
        private val state = SyncState(group, "fixture-device", "fixture-generation-$group")
        override suspend fun <T> transaction(block: (SyncState) -> T): T = synchronized(state) { block(state) }
    }

    private class Server : Dispatcher() {
        var loginStatus = 200
        /** The server no longer accepts the token (the device was revoked). */
        var revokedToken = false
        /** When set, the next device list reports its arrival and answers only after the test releases it. */
        @Volatile var devicesArrived: java.util.concurrent.CountDownLatch? = null
        @Volatile var devicesRelease: java.util.concurrent.CountDownLatch? = null
        var retryAfter: String? = null
        var revoked = mutableListOf<String>()
        @Volatile var logins = 0

        /** A60-6 (пункт 2, замер): how many times the device list endpoint was reached. */
        @Volatile var deviceReads = 0

        /** True for the held request: it was sent with the token of the previous sign-in, now refused. */
        private fun held(): Boolean {
            val release = devicesRelease ?: return false
            devicesRelease = null
            devicesArrived?.countDown()
            release.await(10, java.util.concurrent.TimeUnit.SECONDS)
            return true
        }

        private fun json(body: String, code: Int = 200) = MockResponse.Builder().code(code)
            .addHeader("Content-Type", "application/json").body(body).build()

        override fun dispatch(request: RecordedRequest): MockResponse {
            if (request.url.encodedPath == "/v1/devices") deviceReads++
            return when {
            request.url.encodedPath == "/v1/info" ->
                json("""{"server":"plasma-sync","version":"1.0.0","protocols":[1],"serverId":"srv","limits":{}}""")
            request.url.encodedPath == "/v1/login" -> {
                logins++
                if (loginStatus == 200) json("""{"token":"pss_fixture","deviceId":"tv","serverId":"srv"}""")
                else MockResponse.Builder().code(loginStatus).apply { retryAfter?.let { addHeader("Retry-After", it) } }
                    .body("""{"code":"unauthorized"}""").build()
            }
            request.url.encodedPath == "/v1/devices" && held() -> json("""{"code":"unauthorized"}""", 401)
            request.url.encodedPath == "/v1/devices" && revokedToken -> json("""{"code":"unauthorized"}""", 401)
            request.url.encodedPath == "/v1/devices" -> json("""[
                {"id":"tv","name":"Гостиная","createdAt":1,"lastSeenAt":5,"revokedAt":null,"current":true},
                {"id":"old","name":"Старый","createdAt":1,"lastSeenAt":2,"revokedAt":3,"current":false},
                {"id":"bed","name":"Спальня","createdAt":2,"lastSeenAt":null,"revokedAt":null,"current":false}]""")
            request.url.encodedPath.startsWith("/v1/devices/") -> {
                revoked += request.url.encodedPath.substringAfterLast('/')
                MockResponse.Builder().code(204).build()
            }
            else -> json("""{"code":"not_found"}""", 404)
            }
        }
    }

    private class Fixture(localData: Boolean, remoteData: Boolean, private val sharedDir: MutableMap<String, String> = mutableMapOf()) {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val server = Server()
        val web = MockWebServer().apply { dispatcher = server; start(InetAddress.getByName("127.0.0.1"), 0) }
        val address get() = web.url("/").toString()
        val events = mutableListOf<String>()
        var inspectError: SyncError? = null
        private val core = SyncCore(MemoryStore("fixture-local"), clock = { 100 })
        private val runtime = SyncRuntime(scope, core, object : SyncRuntimeStore {
            override val revisions = emptyFlow<Pair<Long, Long>>()
            override suspend fun loadStatus() = emptyMap<String, ProviderStatus>()
            override suspend fun saveStatus(state: Map<String, ProviderStatus>) = Unit
        })
        private var cut: RemoteCut? = null
        private var blocks = listOf<ByteArray>()
        private var staged: Pair<RemoteCut, List<ByteArray>>? = null
        private var secret: String? = null
        private val local = localData
        private val remote = remoteData

        private val destination = object : SyncDestination {
            override suspend fun inspect(): RemoteCut? {
                events += "inspect"
                inspectError?.let { throw SyncFailure(it) }
                return cut
            }
            override suspend fun block(cut: RemoteCut, index: Int) = blocks[index]
            override suspend fun readPackets(cut: RemoteCut, progress: suspend (Int, Int?) -> Unit, receive: suspend (ByteArray) -> Unit) = Unit
            override suspend fun stage(publication: Publication, progress: suspend (Int, Int?) -> Unit): String {
                events += "stage"
                val written = mutableListOf<ByteArray>()
                publication.writeBlocks { written += it }
                staged = RemoteCut(publication.group, publication.generation, publication.parent, written.size,
                    emptySet(), "next", "staged") to written
                return "staged"
            }
            override suspend fun commit(expectedVersion: String?, staged: String) {
                events += "commit"
                val value = requireNotNull(this@Fixture.staged)
                cut = value.first
                blocks = value.second
            }
            override fun connect(routeId: String, port: SyncRoutePort, wake: () -> Unit) = object : SyncProvider {
                override val id = routeId
                override val requiresNetwork = false
                override suspend fun exchange() = ExchangeResult(id, DeliveryScope.STORAGE, 0, 0)
            }
        }
        private val links = object : ProviderLinkStore {
            override suspend fun read(providerId: String) = sharedDir[providerId]
            override suspend fun write(providerId: String, value: String) { sharedDir[providerId] = value }
            override suspend fun transaction(block: suspend () -> Unit) = block()
        }
        private val file = object : PrivateCredentialFile {
            override suspend fun read() = secret
            override suspend fun write(value: String) {
                if (writeFails) throw java.io.IOException("Credential storage")
                secret = value
            }
            override suspend fun clear() { secret = null }
        }
        private val http = OkHttpClient()
        private val connections = SyncConnections(runtime, links, mapOf("plasma-sync" to { _: String -> destination }))
        /** The keystore refuses to write, as it may on a damaged device. */
        var writeFails = false
        val stored get() = secret
        val provider = PlasmaSyncProvider(http, PlasmaSyncTokenVault(file))
        val controller = PlasmaSyncController(scope, connections, provider)

        /** A new process: the stored grant and route links, none of the state kept in memory. */
        fun restarted() = PlasmaSyncController(scope, connections, PlasmaSyncProvider(http, PlasmaSyncTokenVault(file)))

        suspend fun open() {
            if (local) core.change(Address("favorites", "fixture-local-title"), JsonPrimitive(true))
            if (remote) {
                val other = SyncCore(MemoryStore("fixture-server"), clock = { 200 })
                other.change(Address("favorites", "fixture-server-title"), JsonPrimitive(true))
                val snapshot = other.snapshot()
                blocks = SnapshotBlocks.write(snapshot) { it }
                cut = RemoteCut(snapshot.group, snapshot.generation, snapshot.parent, blocks.size, emptySet(), "v1", "published")
            }
        }

        suspend fun login(password: String = "fixture-password") =
            controller.login(address, password, "ТВ") { events += "signedIn" }

        suspend fun close() {
            runtime.shutdown()
            scope.cancel()
            web.close()
        }
    }

    private fun scenario(local: Boolean = false, remote: Boolean = false, block: suspend Fixture.() -> Unit) = runBlocking {
        val fixture = Fixture(local, remote)
        try {
            fixture.open()
            withTimeout(20_000) { fixture.block() }
        } finally {
            fixture.close()
        }
    }

    private suspend fun failure(block: suspend () -> Unit): SyncFailure = try {
        block()
        throw AssertionError("Expected SyncFailure")
    } catch (e: SyncFailure) { e }

    @Test fun `an empty server takes this TV's data without a question`() = scenario(local = true) {
        assertNull(login())
        assertTrue(controller.enabled.value)
        assertNull(controller.error.value)
        // The address is saved before the sets are compared, or the choice would be stale at once.
        assertEquals("signedIn", events.first())
        assertTrue(events.containsAll(listOf("stage", "commit")))
    }

    @Test fun `data on both sides is not touched until confirmed`() = scenario(local = true, remote = true) {
        val choice = requireNotNull(login())
        assertFalse(controller.enabled.value)
        assertEquals(SyncError.INITIAL_CHOICE_REQUIRED, controller.error.value)
        assertFalse("commit" in events)
        controller.confirm(choice, useServer = true)
        assertTrue(controller.enabled.value)
        assertNull(controller.error.value)
        // The chosen set is folded into a fresh generation and uploaded before the local swap.
        assertTrue(events.containsAll(listOf("stage", "commit")))
    }

    @Test fun `keeping this TV's data publishes it`() = scenario(local = true, remote = true) {
        val choice = requireNotNull(login())
        controller.confirm(choice, useServer = false)
        assertTrue(controller.enabled.value)
        assertTrue(events.containsAll(listOf("stage", "commit")))
    }

    @Test fun `wrong password saves nothing`() = scenario {
        server.loginStatus = 401
        assertEquals(SyncError.AUTHORIZATION, failure { login() }.reason)
        assertEquals(PlasmaSyncAuthState.DISCONNECTED, controller.authState.value)
        assertFalse("signedIn" in events)
        assertFalse(controller.enabled.value)
    }

    @Test fun `rate limit reports Retry-After without retrying`() = scenario {
        server.loginStatus = 429
        server.retryAfter = "272"
        val error = failure { login() } as PlasmaSyncRateLimitFailure
        assertEquals(272L, error.retryAfterSeconds)
        assertEquals(1, server.logins)
    }

    @Test fun `a rejected second sign-in leaves the working route on`() = scenario {
        assertNull(login())
        server.loginStatus = 401
        failure { login("another-fixture") }
        assertTrue(controller.enabled.value)
        assertEquals(PlasmaSyncAuthState.AUTHORIZED, controller.authState.value)
    }

    @Test fun `an unreachable data set is reported and retried`() = scenario {
        inspectError = SyncError.OFFLINE
        assertEquals(SyncError.OFFLINE, failure { login() }.reason)
        assertEquals(SyncError.OFFLINE, controller.error.value)
        assertEquals(PlasmaSyncAuthState.AUTHORIZED, controller.authState.value)
        inspectError = null
        assertNull(controller.connect())
        assertTrue(controller.enabled.value)
    }

    @Test fun `a choice left open is offered again after a restart`() = scenario(local = true, remote = true) {
        requireNotNull(login())
        val next = restarted()
        assertNull(next.error.value)
        next.restore()
        assertEquals(SyncError.INITIAL_CHOICE_REQUIRED, next.error.value)
        assertFalse(next.enabled.value)
        assertFalse("commit" in events)
        next.confirm(requireNotNull(next.connect()), useServer = true)
        assertTrue(next.enabled.value)
    }

    @Test fun `a sign-in that never linked is completed after a restart`() = scenario(local = true) {
        inspectError = SyncError.OFFLINE
        failure { login() }
        inspectError = null
        val next = restarted()
        next.restore()
        assertTrue(next.enabled.value)
        assertNull(next.error.value)
    }

    @Test fun `the answer of the shared sheet keeps the side it names`() = scenario(local = true, remote = true) {
        requireNotNull(login()).pending(controller).confirm(true)
        // The server's records stay as they were; the storage is folded into a fresh generation.
        assertTrue(events.containsAll(listOf("stage", "commit")))
        assertTrue(controller.enabled.value)
    }

    @Test fun `the answer for this TV publishes it`() = scenario(local = true, remote = true) {
        requireNotNull(login()).pending(controller).confirm(false)
        assertTrue(events.containsAll(listOf("stage", "commit")))
    }

    @Test fun `a paused route stays paused after a restart`() = scenario {
        assertNull(login())
        controller.pause()
        controller.restore()
        assertFalse(controller.enabled.value)
        assertNull(controller.error.value)
    }

    @Test fun `sign out drops the grant`() = scenario {
        assertNull(login())
        controller.signOut()
        assertEquals(PlasmaSyncAuthState.DISCONNECTED, controller.authState.value)
        assertFalse(controller.enabled.value)
    }

    @Test fun `revoked devices are not listed and another one can be revoked`() = scenario {
        assertNull(login())
        val devices = controller.devices()
        assertEquals(listOf("tv", "bed"), devices.map { it.id })
        assertNull(devices.last().lastSeenMs)
        assertTrue(devices.first().current)
        controller.revoke("bed")
        assertEquals(listOf("bed"), server.revoked)
        assertEquals(PlasmaSyncAuthState.AUTHORIZED, controller.authState.value)
    }

    // --- A60-6 (пункт 2): кеш короткой свежести списка устройств. ---

    @Test fun `back-to-back device listings read once`() = scenario {
        assertNull(login())
        controller.devices()
        val afterFirst = server.deviceReads
        assertEquals("the first listing must reach the server", 1, afterFirst)
        // The second listing is back-to-back, inside the freshness window: the cache answers it.
        controller.devices()
        assertEquals("the cached listing must not reach the server", afterFirst, server.deviceReads)
    }

    @Test fun `revoking a device invalidates the cached listing`() = scenario {
        assertNull(login())
        controller.devices()
        val afterFirst = server.deviceReads
        controller.revoke("bed")
        // The revoke changed the list: the next listing reads it again.
        controller.devices()
        assertEquals("the invalidated listing must be read again", afterFirst + 1, server.deviceReads)
    }

    @Test fun `a new sign-in drops the cached listing`() = scenario {
        assertNull(login())
        controller.devices()
        val afterFirst = server.deviceReads
        // Sign in again (a new account): the cached list is dropped, the next listing reads fresh.
        assertNull(login())
        controller.devices()
        assertEquals("a new sign-in must force a fresh listing", afterFirst + 1, server.deviceReads)
    }

    /** The same server by another name, as a second TV may reach it. */
    private fun Fixture.alias(): String {
        val url = web.url("/")
        val other = url.newBuilder().host(if (url.host == "localhost") "127.0.0.1" else "localhost").build().toString()
        assertNotEquals(address, other)
        return other
    }

    @Test fun `a token the server refuses signs this TV out`() = scenario {
        assertNull(login())
        server.revokedToken = true
        assertEquals(SyncError.AUTHORIZATION, failure { controller.devices() }.reason)
        assertEquals(PlasmaSyncAuthState.REAUTH_REQUIRED, controller.authState.value)
        assertNull(provider.authenticatedAddress())
    }

    private suspend fun Fixture.revokedThenRestarted(): PlasmaSyncController {
        assertNull(login())
        server.revokedToken = true
        failure { controller.devices() }
        return restarted().also { it.restore() }
    }

    @Test fun `a revoked TV still asks for a sign-in after restarts`() = scenario {
        val next = revokedThenRestarted()
        assertEquals(PlasmaSyncAuthState.REAUTH_REQUIRED, next.authState.value)
        assertFalse(next.enabled.value)
        assertNull(next.provider.authenticatedAddress())
        assertFalse("the rejected token stayed on the device", "pss_fixture" in stored.orEmpty())
        val third = restarted().also { it.restore() }
        assertEquals(PlasmaSyncAuthState.REAUTH_REQUIRED, third.authState.value)
    }

    @Test fun `a new sign-in ends the request for one`() = scenario {
        val next = revokedThenRestarted()
        server.revokedToken = false
        assertNull(next.login(address, "fixture-password", "ТВ"))
        val third = restarted().also { it.restore() }
        assertEquals(PlasmaSyncAuthState.AUTHORIZED, third.authState.value)
        assertTrue(third.enabled.value)
    }

    @Test fun `signing out of a revoked TV ends the request for a sign-in`() = scenario {
        val next = revokedThenRestarted()
        next.signOut()
        assertEquals(PlasmaSyncAuthState.DISCONNECTED, next.authState.value)
        val third = restarted().also { it.restore() }
        assertEquals(PlasmaSyncAuthState.DISCONNECTED, third.authState.value)
    }

    @Test fun `a rejected token goes even when the mark cannot be written`() = scenario {
        assertNull(login())
        server.revokedToken = true
        writeFails = true
        runCatching { controller.devices() }
        assertNull(stored)
        assertEquals(PlasmaSyncAuthState.REAUTH_REQUIRED, controller.authState.value)
    }

    @Test fun `a late refusal of the previous token does not undo a newer sign-in`() = scenario {
        assertNull(login())
        val arrived = java.util.concurrent.CountDownLatch(1)
        val release = java.util.concurrent.CountDownLatch(1)
        server.devicesArrived = arrived
        server.devicesRelease = release
        try {
            coroutineScope {
                val old = async(Dispatchers.IO) { runCatching { controller.devices() } }
                withContext(Dispatchers.IO) { assertTrue(arrived.await(10, java.util.concurrent.TimeUnit.SECONDS)) }
                val newer = alias()
                assertNull(controller.login(newer, "fixture-password", "ТВ"))
                release.countDown()
                assertEquals(SyncError.AUTHORIZATION, (old.await().exceptionOrNull() as SyncFailure).reason)
                assertEquals("late refusal invalidated the new sign-in", newer, provider.authenticatedAddress())
            }
            assertEquals(PlasmaSyncAuthState.AUTHORIZED, controller.authState.value)
            assertTrue(controller.enabled.value)
        } finally {
            release.countDown()
        }
    }
}
