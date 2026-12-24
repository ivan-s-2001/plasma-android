package app.plasmatv.tv.data.sync

import app.plasmatv.core.sync.*
import app.plasmatv.providers.sync.googledrive.*
import app.plasmatv.providers.sync.objectstore.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.serialization.json.JsonPrimitive
import okhttp3.OkHttpClient
import org.junit.Assert.*
import org.junit.Test

/** Real controller, route enrollment and snapshot decoding; no Google HTTP or Android storage. */
class CloudSyncControllerConflictTest {
    private class MemoryStore(group: String) : SyncStore {
        private val state = SyncState(group, "fixture-device", "fixture-generation-$group")
        override suspend fun <T> transaction(block: (SyncState) -> T): T = synchronized(state) { block(state) }
    }

    private class Fixture(private val pause: SyncError?) {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val core = SyncCore(MemoryStore("fixture-local"), clock = { 100 })
        private val http = OkHttpClient()
        var inspections = 0
        private val routeStatus = ProviderStatus("google", DeliveryScope.STORAGE,
            phase = if (pause != null) ProviderPhase.PAUSED else ProviderPhase.IDLE, error = pause, paused = pause != null)
        val runtime = SyncRuntime(scope, core, object : SyncRuntimeStore {
            override val revisions = emptyFlow<Pair<Long, Long>>()
            override suspend fun loadStatus() = mapOf("google" to routeStatus)
            override suspend fun saveStatus(state: Map<String, ProviderStatus>) = Unit
        })
        lateinit var controller: CloudSyncController

        suspend fun open() {
            core.change(Address("favorites", "fixture-local-title"), JsonPrimitive(true))
            val remote = SyncCore(MemoryStore("fixture-cloud"), clock = { 200 })
            remote.change(Address("favorites", "fixture-cloud-title"), JsonPrimitive(true))
            val snapshot = remote.snapshot()
            val blocks = SnapshotBlocks.write(snapshot) { it }
            val cut = RemoteCut(snapshot.group, snapshot.generation, snapshot.parent, blocks.size,
                emptySet(), "fixture-version", "fixture-publication", packedAtMs = 200)
            val destination = object : SyncDestination {
                override suspend fun inspect(): RemoteCut { inspections++; return cut }
                override suspend fun block(cut: RemoteCut, index: Int) = blocks[index]
                override suspend fun readPackets(cut: RemoteCut, progress: suspend (Int, Int?) -> Unit, receive: suspend (ByteArray) -> Unit) = Unit
                override suspend fun stage(publication: Publication, progress: suspend (Int, Int?) -> Unit): String = error("Must wait for explicit data choice")
                override suspend fun commit(expectedVersion: String?, staged: String) = error("Must wait for explicit data choice")
                override fun connect(routeId: String, port: SyncRoutePort, wake: () -> Unit) = object : SyncProvider {
                    override val id = routeId
                    override suspend fun exchange() = ExchangeResult(id, DeliveryScope.STORAGE, 0, 0)
                }
            }
            val links = object : ProviderLinkStore {
                private var value = """{"credential":"fixture-credential","group":"fixture-local","enabled":true}"""
                override suspend fun read(providerId: String) = value
                override suspend fun write(providerId: String, value: String) { this.value = value }
                override suspend fun transaction(block: suspend () -> Unit) = block()
            }
            val vault = object : TokenVault {
                override suspend fun load() = OAuthGrant("fixture-client", "fixture-credential", "fictional-access", "fictional-refresh", Long.MAX_VALUE)
                override suspend fun save(grant: OAuthGrant) = error("No authorization or token refresh expected")
                override suspend fun clear() = error("No sign-out expected")
            }
            val provider = GoogleDriveProvider(http, "fixture-client", "fictional-client-secret", vault)
            controller = CloudSyncController(scope, SyncConnections(runtime, links,
                mapOf("google-drive" to { _: String -> destination })), provider)
            controller.start()
            withTimeout(5000) {
                controller.enabled.first { it }
                controller.status.first { it["google"]?.phase == routeStatus.phase }
            }
        }

        suspend fun close() {
            if (::controller.isInitialized) controller.close()
            runtime.shutdown()
            scope.cancel()
            http.connectionPool.evictAll()
            http.dispatcher.executorService.shutdown()
        }
    }

    @Test fun `explicit connect offers data choice after generation or bootstrap pause`() = runBlocking {
        for (reason in listOf(SyncError.GENERATION_CONFLICT, SyncError.BOOTSTRAP_REQUIRED)) {
            val fixture = Fixture(reason)
            try {
                fixture.open()
                assertTrue(fixture.controller.enabled.value)
                assertEquals(reason, fixture.controller.status.value["google"]?.error)
                val choice = withTimeout(5000) { fixture.controller.connect() }
                assertNotNull("Paused route must inspect both datasets and return a choice", choice)
                assertTrue(choice!!.cloudExists)
                assertEquals(100L, choice.localDateMs)
                assertEquals(200L, choice.cloudDateMs)
                assertTrue(fixture.inspections > 0)
                assertEquals("fixture-local", fixture.core.snapshot().group) // No data replaced before confirmation.
            } finally { fixture.close() }
        }
    }

    @Test fun `automatic connect does not skip a route paused by a generation or bootstrap conflict`() = runBlocking {
        for (reason in listOf(SyncError.GENERATION_CONFLICT, SyncError.BOOTSTRAP_REQUIRED)) {
            val fixture = Fixture(reason)
            try {
                fixture.open()
                val choice = withTimeout(5000) { fixture.controller.connectAutomatically() }
                assertNotNull(choice)
                assertTrue(fixture.inspections > 0)
                assertEquals("fixture-local", fixture.core.snapshot().group)
            } finally { fixture.close() }
        }
    }

    @Test fun `automatic connect avoids redundant comparison of an active route`() = runBlocking {
        val fixture = Fixture(null)
        try {
            fixture.open()
            assertNull(withTimeout(5000) { fixture.controller.connectAutomatically() })
            assertEquals(0, fixture.inspections)
        } finally { fixture.close() }
    }
}
