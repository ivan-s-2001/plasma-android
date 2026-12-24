package app.plasmatv.providers.sync.plasmasync

import app.plasmatv.core.sync.*
import app.plasmatv.sync.testing.TestDevice
import java.net.InetAddress
import java.net.ServerSocket
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.*
import kotlinx.coroutines.selects.select
import kotlinx.serialization.json.*
import okhttp3.OkHttpClient
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

internal class MemoryPlasmaCredentialFile : PrivateCredentialFile {
    var value: String? = null
    override suspend fun read() = value
    override suspend fun write(value: String) { this.value = value }
    override suspend fun clear() { value = null }
}

class PlasmaSyncTest {
    @get:Rule val temp = TemporaryFolder()
    // TestDevice disables its network gate; control exchange steps explicitly in this black box.
    private fun controlled(destination: SyncDestination) = object : SyncDestination by destination {
        override fun connect(routeId: String, port: SyncRoutePort, wake: () -> Unit): SyncProvider {
            val worker = destination.connect(routeId, port, wake)
            assertFalse(worker.requiresNetwork) // LAN operation must not require validated Internet.
            return object : SyncProvider by worker { override val requiresNetwork = true }
        }
    }
    @Test fun protocolUnknownFieldsDigestErrorsAndCancellation() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            val client = PlasmaSyncClient(OkHttpClient(), server.url("/").toString(), { UUID.randomUUID().toString() })
            server.enqueue(MockResponse.Builder().body("{\"protocols\":[1],\"limits\":{}}").build())
            server.enqueue(MockResponse.Builder().body("{\"serverId\":\"s\",\"revision\":0,\"head\":null,\"future\":true}").build())
            assertNull(PlasmaSyncDataset(client, "s", MemoryPacketCursorStore()).inspect())
            assertEquals("1", server.takeRequest().headers["Plasma-Sync-Protocol"])
            server.takeRequest()
            for ((status, code, expected) in listOf(
                Triple(401, "revoked", SyncError.AUTHORIZATION), Triple(400, "protocol_unsupported", SyncError.UPDATE_REQUIRED),
                Triple(409, "bootstrap_required", SyncError.BOOTSTRAP_REQUIRED), Triple(409, "generation_conflict", SyncError.GENERATION_CONFLICT),
                Triple(412, "revision_mismatch", SyncError.STALE_CHOICE), Triple(404, "staging_expired", SyncError.STALE_CHOICE),
                Triple(413, "too_large", SyncError.INVALID_DATA), Triple(429, "rate_limited", SyncError.QUOTA),
                Triple(507, "storage_full", SyncError.QUOTA), Triple(504, "", SyncError.TIMEOUT), Triple(503, "", SyncError.OFFLINE))) {
                server.enqueue(MockResponse.Builder().code(status).body("{\"code\":\"$code\"}").build())
                try { client.request("dataset"); fail() } catch (e: SyncFailure) { assertEquals(expected, e.reason) }
                server.takeRequest()
            }
            val bytes = "opaque bytes".toByteArray()
            server.enqueue(MockResponse.Builder().body("{}").build())
            client.request("stagings/s/blocks/0", "PUT", bytes, binary = true)
            assertNotNull(server.takeRequest().headers["Content-Digest"])
            server.enqueue(MockResponse.Builder().headersDelay(30, TimeUnit.SECONDS).body("{}").build())
            val pending = async { client.request("dataset/changes?since=0&timeout=25") }
            withContext(Dispatchers.IO) { assertNotNull(server.takeRequest(3, TimeUnit.SECONDS)) }
            pending.cancelAndJoin()
            assertTrue(pending.isCancelled)
        }
    }
    @Test fun addressPolicyAndIdentityMismatch() = runBlocking {
        for (address in listOf("https://user:password@example.org", "https://example.org/?secret=x", "https://example.org/#x")) {
            try { PlasmaSyncClient.cleanAddress(address); fail() } catch (e: SyncFailure) { assertEquals(SyncError.INVALID_DATA, e.reason) }
        }
        for (ip in listOf("10.0.0.1", "172.16.0.1", "192.168.0.1", "169.254.1.2", "fc00::1", "127.0.0.1"))
            assertTrue(PlasmaSyncClient.privateAddress(InetAddress.getByName(ip)))
        for (ip in listOf("8.8.8.8", "172.15.0.1", "192.0.0.1", "2001:4860::1"))
            assertFalse(PlasmaSyncClient.privateAddress(InetAddress.getByName(ip)))
        MockWebServer().use { server ->
            server.start()
            server.enqueue(MockResponse.Builder().body("{\"protocols\":[1],\"limits\":{}}").build())
            server.enqueue(MockResponse.Builder().body("{\"serverId\":\"other\",\"revision\":0,\"head\":null}").build())
            var invalidated = false
            val dataset = PlasmaSyncDataset(syncClient(server), "expected", MemoryPacketCursorStore()) { invalidated = true }
            try { dataset.inspect(); fail() } catch (e: SyncFailure) { assertEquals(SyncError.AUTHORIZATION, e.reason) }
            assertTrue(invalidated)
        }
    }

    @Test fun quietLongPollKeepsWatching() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            server.enqueue(MockResponse.Builder().body("{\"protocols\":[1],\"limits\":{}}").build())
            server.enqueue(MockResponse.Builder().body("{\"serverId\":\"s\",\"revision\":0,\"head\":null}").build())
            server.enqueue(MockResponse.Builder().code(204).build())
            server.enqueue(MockResponse.Builder().body("{\"serverId\":\"s\",\"revision\":1}").build())
            // The next poll has no queued answer and stays open until cancellation.
            val dataset = PlasmaSyncDataset(PlasmaSyncClient(OkHttpClient(), server.url("/").toString(), { "token" }),
                "s", MemoryPacketCursorStore())
            supervisorScope {
                val wake = CompletableDeferred<Unit>()
                val watched = async { dataset.watchChanges { wake.complete(Unit) } }
                withTimeout(5_000) {
                    select<Unit> {
                        wake.onAwait { }
                        watched.onAwait { fail("watcher stopped") }
                    }
                }
                assertTrue(watched.isActive)
                watched.cancelAndJoin()
            }
        }
    }

    /** Opt-in black box: compiled upstream binary, isolated DB, random password, loopback only. */
    @Test fun realServerExchangeRestartLongPollAndRevocation() = runBlocking {
        val binary = System.getenv("PLASMA_SYNC_TEST_BINARY")
        assumeTrue("PLASMA_SYNC_TEST_BINARY required", binary != null)
        val port = ServerSocket(0, 0, InetAddress.getLoopbackAddress()).use { it.localPort }
        val password = UUID.randomUUID().toString()
        val process = ProcessBuilder(binary!!).apply {
            environment()["PLASMA_SYNC_ADDR"] = "127.0.0.1:$port"
            environment()["PLASMA_SYNC_DATA_DIR"] = temp.newFolder().absolutePath
            environment()["PLASMA_SYNC_PASSWORD"] = password
            environment()["PLASMA_SYNC_MDNS"] = "false"
            redirectOutput(ProcessBuilder.Redirect.DISCARD); redirectError(ProcessBuilder.Redirect.DISCARD)
        }.start()
        val http = OkHttpClient()
        val vaultA = MemoryPlasmaCredentialFile(); val vaultB = MemoryPlasmaCredentialFile()
        val aProvider = PlasmaSyncProvider(http, PlasmaSyncTokenVault(vaultA))
        var interruptSave = false
        val storedCursor = MemoryPacketCursorStore()
        val bProvider = PlasmaSyncProvider(http, PlasmaSyncTokenVault(vaultB), object : PacketCursorStore {
            override suspend fun load(serverId: String) = storedCursor.load(serverId)
            override suspend fun save(serverId: String, cursor: PacketCursor) {
                if (interruptSave) throw java.io.IOException()
                storedCursor.save(serverId, cursor)
            }
        })
        val address = "http://127.0.0.1:$port/"
        var a: TestDevice? = null; var b: TestDevice? = null
        try {
            withTimeout(15_000) {
                while (true) {
                    try { aProvider.check(address); break } catch (_: SyncFailure) { delay(100) }
                }
            }
            aProvider.login(address, password, "TV A")
            // Both emulated TVs share a source IP. Model the caller retrying after the server's cooldown.
            withTimeout(5_000) {
                try {
                    bProvider.login(address, password, "TV B")
                } catch (failure: PlasmaSyncRateLimitFailure) {
                    val seconds = checkNotNull(failure.retryAfterSeconds)
                    assertTrue(seconds in 1..4)
                    delay(seconds * 1_000)
                    bProvider.login(address, password, "TV B")
                }
            }
            val id = aProvider.serverId()!!
            val da = aProvider.destination(id); val db = bProvider.destination(id)
            a = TestDevice(this, temp.newFolder(), "a")
            b = TestDevice(this, temp.newFolder(), "b")
            assertNull(a.open("plasma-sync", id, controlled(da)).connect())
            val published = da.inspect()!!
            da.commit(null, published.publication) // Lost commit response: exact descriptor is idempotent.
            assertEquals(published, da.inspect())
            assertNull(b.open("plasma-sync", id, controlled(db)).connect())
            val event = a.core.change(Address("favorites", "movie"), JsonPrimitive(true))
            assertNull(exchangeOne(a.workers.getValue("plasma-sync")).error)
            interruptSave = true
            assertEquals(SyncError.OFFLINE, exchangeOne(b.workers.getValue("plasma-sync")).error)
            assertNull(storedCursor.load(id))
            interruptSave = false
            assertNull(exchangeOne(b.workers.getValue("plasma-sync")).error)
            assertEquals(1, b.core.snapshot().records.count { it.id == event.id })
            a.runtime.shutdown()
            a = a.reopen(this)
            val restored = PlasmaSyncProvider(http, PlasmaSyncTokenVault(vaultA))
            restored.restore()
            assertTrue(a.open("plasma-sync", id, controlled(restored.destination(id))).restore())
            assertNull(exchangeOne(a.workers.getValue("plasma-sync")).error)
            val runningA = requireNotNull(a)
            supervisorScope {
            val wake = CompletableDeferred<Unit>()
            val watched = async { db.watchChanges { wake.complete(Unit) } }
            delay(200)
            runningA.core.change(Address("favorites", "wake"), JsonPrimitive(true))
            assertNull(exchangeOne(runningA.workers.getValue("plasma-sync")).error)
            withTimeout(5_000) { wake.await() }
            val device = bProvider.devices().first { it.jsonObject.getValue("current").jsonPrimitive.boolean }.text("id")
            restored.revoke(device)
            try { withTimeout(5_000) { watched.await() }; fail() }
            catch (e: SyncFailure) { assertEquals(SyncError.AUTHORIZATION, e.reason) }
            assertEquals(PlasmaSyncAuthState.REAUTH_REQUIRED, bProvider.state.value)
            assertEquals("sign-in-required", vaultB.value)
            }
            process.destroy(); process.waitFor(5, TimeUnit.SECONDS)
            a.core.change(Address("favorites", "offline"), JsonPrimitive(true))
            assertEquals(SyncError.OFFLINE, exchangeOne(a.workers.getValue("plasma-sync")).error)
            assertNotNull(a.ports.getValue("plasma-sync").nextBatch())
        } finally {
            a?.runtime?.shutdown(); b?.runtime?.shutdown()
            process.destroy(); if (!process.waitFor(5, TimeUnit.SECONDS)) process.destroyForcibly()
        }
    }
}
