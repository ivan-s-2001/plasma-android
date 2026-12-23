package app.plasmatv.tv.ui.sync

import app.plasmatv.core.sync.*
import app.plasmatv.providers.sync.googledrive.*
import app.plasmatv.providers.sync.objectstore.*
import app.plasmatv.tv.data.sync.CloudSyncController
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.first
import kotlinx.serialization.json.JsonPrimitive
import okhttp3.OkHttpClient
import org.junit.Assert.*
import org.junit.Test

/**
 * The choice of Settings and onboarding with the real Google controller and route enrollment: which data set
 * survives each answer. No Google HTTP or Android storage.
 */
class GoogleDataChoiceTest {
    private class MemoryStore(group: String) : SyncStore {
        private val state = SyncState(group, "fixture-device", "fixture-generation-$group")
        override suspend fun <T> transaction(block: (SyncState) -> T): T = synchronized(state) { block(state) }
    }

    private class Fixture {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        private val core = SyncCore(MemoryStore("fixture-local"), clock = { 100 })
        private val runtime = SyncRuntime(scope, core, object : SyncRuntimeStore {
            override val revisions = emptyFlow<Pair<Long, Long>>()
            override suspend fun loadStatus() = emptyMap<String, ProviderStatus>()
            override suspend fun saveStatus(state: Map<String, ProviderStatus>) = Unit
        })
        private var cut: RemoteCut? = null
        private var blocks = listOf<ByteArray>()
        private var staged: Pair<RemoteCut, List<ByteArray>>? = null
        var published = 0
        var linked = 0

        private val destination = object : SyncDestination {
            override suspend fun inspect() = cut
            override suspend fun block(cut: RemoteCut, index: Int) = blocks[index]
            override suspend fun readPackets(cut: RemoteCut, progress: suspend (Int, Int?) -> Unit, receive: suspend (ByteArray) -> Unit) = Unit
            override suspend fun stage(publication: Publication, progress: suspend (Int, Int?) -> Unit): String {
                val written = mutableListOf<ByteArray>()
                publication.writeBlocks { written += it }
                staged = RemoteCut(publication.group, publication.generation, publication.parent, written.size,
                    emptySet(), "next", "staged") to written
                return "staged"
            }
            override suspend fun commit(expectedVersion: String?, staged: String) {
                val value = requireNotNull(this@Fixture.staged)
                cut = value.first
                blocks = value.second
                published++
            }
            override fun connect(routeId: String, port: SyncRoutePort, wake: () -> Unit) = object : SyncProvider {
                override val id = routeId
                override suspend fun exchange() = ExchangeResult(id, DeliveryScope.STORAGE, 0, 0)
            }
        }
        private lateinit var controller: CloudSyncController
        lateinit var data: DataChoiceState

        suspend fun open() {
            core.change(Address("favorites", "fixture-local-title"), JsonPrimitive(true))
            val remote = SyncCore(MemoryStore("fixture-cloud"), clock = { 200 })
            remote.change(Address("favorites", "fixture-cloud-title"), JsonPrimitive(true))
            val snapshot = remote.snapshot()
            blocks = SnapshotBlocks.write(snapshot) { it }
            cut = RemoteCut(snapshot.group, snapshot.generation, snapshot.parent, blocks.size, emptySet(), "v1", "published")
            val links = object : ProviderLinkStore {
                private var value: String? = null
                override suspend fun read(providerId: String) = value
                override suspend fun write(providerId: String, value: String) { this.value = value }
                override suspend fun transaction(block: suspend () -> Unit) = block()
            }
            val vault = object : TokenVault {
                override suspend fun load(): OAuthGrant? = OAuthGrant("fixture-client", "fixture-credential",
                    "fictional-access", "fictional-refresh", Long.MAX_VALUE)
                override suspend fun save(grant: OAuthGrant) = error("No authorization or token refresh expected")
                override suspend fun clear() = error("No sign-out expected")
            }
            controller = CloudSyncController(scope, SyncConnections(runtime, links,
                mapOf("google-drive" to { _: String -> destination })),
                GoogleDriveProvider(OkHttpClient(), "fixture-client", "fictional-client-secret", vault))
            data = cloudDataChoice(scope, controller) { linked++ }
        }

        suspend fun ask() {
            data.compare()
            data.state.first { !it.busy }
        }

        suspend fun answer(useCloud: Boolean) {
            data.choose(useCloud)
            data.state.first { !it.busy }
        }

        suspend fun localTitles() = core.snapshot().records.filter { it.address.section == "favorites" }.map { it.address.entity }

        suspend fun close() {
            controller.close()
            runtime.shutdown()
            scope.cancel()
        }
    }

    private fun scenario(block: suspend Fixture.() -> Unit) = runBlocking {
        val fixture = Fixture()
        try {
            fixture.open()
            withTimeout(20_000) { fixture.ask(); fixture.block() }
        } finally {
            fixture.close()
        }
    }

    @Test fun `data from Drive replaces this TV with one folded publication`() = scenario {
        assertNotNull(data.state.value.choice)
        answer(useCloud = true)
        assertNull(data.state.value.error)
        assertEquals(listOf("fixture-cloud-title"), localTitles())
        assertEquals("the chosen set is folded and uploaded once", 1, published)
        assertEquals(1, linked)
    }

    @Test fun `data of this TV replaces Drive and stays here`() = scenario {
        answer(useCloud = false)
        assertNull(data.state.value.error)
        assertEquals(listOf("fixture-local-title"), localTitles())
        assertEquals(1, published)
        assertEquals(1, linked)
    }

    @Test fun `leaving the sheet changes neither side`() = scenario {
        data.cancel()
        assertNull(data.state.value.choice)
        assertEquals(listOf("fixture-local-title"), localTitles())
        assertEquals(0, published)
        assertEquals(0, linked)
    }
}
