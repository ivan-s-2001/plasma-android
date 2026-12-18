package app.plasmatv.providers.sync.googledrive.sim

import app.plasmatv.core.sync.*
import app.plasmatv.providers.sync.objectstore.*
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.*
import org.junit.Test

/** REV-SYNC-B2-2 reviewer probes: production SyncCore + CloudFolderDestination, re-login of the same TV. */
class ReviewB2RelogProbeTest {
    private class Cloud {
        val spaces = mutableMapOf<String, FakeCloud>()
        private fun space(namespace: String) = spaces.getOrPut(namespace) { FakeCloud() }
        fun destination() = CloudFolderDestination(::space, {})
        fun names() = spaces.filterKeys { it.startsWith("b2-") && it !in setOf("b2-heads", "b2-staged") }
            .values.flatMap { cloud -> runBlocking { cloud.listNamed() }.map { ObjectFiles.logicalName(it.name) } }
    }

    private class Tv(scope: CoroutineScope, id: String, private val links: MutableMap<String, String> = mutableMapOf(),
        group: String = "group",
        startMs: Long = 1_000_000L) : AutoCloseable {
        val state = SyncState(group, id, "generation")
        private var nextId = 0
        private var now = startMs
        val core = SyncCore(object : SyncStore {
            override suspend fun <T> transaction(block: (SyncState) -> T) = block(state)
        }, schema = Schema { true }, clock = { now++ }, newId = { "$id-event-${++nextId}" })
        private val runtime = SyncRuntime(scope, core, object : SyncRuntimeStore {
            override val revisions = emptyFlow<Pair<Long, Long>>()
            override suspend fun loadStatus() = emptyMap<String, ProviderStatus>()
            override suspend fun saveStatus(state: Map<String, ProviderStatus>) = Unit
        }).apply { onNetworkChanged(false) }

        suspend fun connect(route: String, credential: String, destination: SyncDestination, restore: Boolean = false): SyncProvider {
            lateinit var provider: SyncProvider
            val observed = object : SyncDestination by destination {
                override fun connect(routeId: String, port: SyncRoutePort, wake: () -> Unit): SyncProvider =
                    destination.connect(routeId, port, wake).also { provider = it }
            }
            val connections = SyncConnections(runtime, object : ProviderLinkStore {
                override suspend fun read(providerId: String) = links[providerId]
                override suspend fun write(providerId: String, value: String) { links[providerId] = value }
                override suspend fun transaction(block: suspend () -> Unit) = block()
            }, mapOf("file" to { observed }))
            val connection = connections.open("file", route, credential)
            if (restore) assertTrue(connection.restore()) else assertNull(connection.connect())
            return provider
        }

        suspend fun awaitStatus(route: String, vararg phases: ProviderPhase): ProviderStatus =
            withTimeout(5_000) {
                runtime.status.first { it[route]?.phase in phases }.getValue(route)
            }

        suspend fun resumeNetworkAndAwaitExchange(route: String, expectedError: SyncError? = null) {
            runtime.onNetworkChanged(true)
            val result = awaitStatus(route, ProviderPhase.IDLE, ProviderPhase.PAUSED)
            assertEquals("the route reports the result of a fresh exchange", expectedError, result.error)
            assertEquals(if (expectedError == null) ProviderPhase.IDLE else ProviderPhase.PAUSED, result.phase)
        }

        suspend fun favorite(entity: String) = core.change(Address("favorites", entity), JsonPrimitive(true))
        fun favorites() = state.records.filter { it.address.section == "favorites" }.map { it.address.entity }.toSet()
        override fun close() = runtime.close()
    }

    private suspend fun Tv.publishSeveral(provider: SyncProvider) {
        for (i in 1..6) {
            favorite("before-$i")
            assertEquals(1, provider.exchange().uploaded)
        }
    }

    @Test fun `resuming a B2 route asks before touching a foreign group`() = runBlocking {
        val links = mutableMapOf<String, String>()
        Tv(this, "tv-local", links).use { old ->
            old.connect("google", "credential", Cloud().destination())
        }
        val cloud = Cloud()
        Tv(this, "tv-foreign", group = "foreign").use { foreign ->
            val provider = foreign.connect("google", "credential", cloud.destination())
            foreign.favorite("foreign-only")
            assertEquals(1, provider.exchange().uploaded)
        }
        val destination = cloud.destination()
        val cloudBefore = destination.inspect()
        assertEquals("foreign", cloudBefore?.group)
        Tv(this, "tv-local", links).use { restarted ->
            restarted.favorite("local-only")
            val localBefore = restarted.core.snapshot()
            restarted.connect("google", "credential", destination, restore = true)
            restarted.awaitStatus("google", ProviderPhase.WAITING_NETWORK)
            restarted.resumeNetworkAndAwaitExchange("google", SyncError.INITIAL_CHOICE_REQUIRED)
            val localAfter = restarted.core.snapshot()
            assertEquals(localBefore.group, localAfter.group)
            assertEquals(localBefore.generation, localAfter.generation)
            assertEquals(localBefore.records, localAfter.records)
            assertEquals(cloudBefore, destination.inspect())
        }
    }

    @Test fun `probe re-login with a new credential continues numbering and the edit is visible after one exchange`() = runBlocking {
        val cloud = Cloud()
        val a = Tv(this, "tv-a")
        val b = Tv(this, "tv-b")
        try {
            val first = a.connect("google", "credential-1", cloud.destination())
            a.publishSeveral(first)
            val before = cloud.names().filter { it.startsWith("tv-tv-a-") }.maxOf { it.split("-")[3].toLong() }
            // Re-login: same TV, same account, new random credentialId, new destination object.
            val second = a.connect("google", "credential-2", cloud.destination())
            a.favorite("after-relogin")
            assertEquals(1, second.exchange().uploaded)
            val numbers = cloud.names().filter { it.startsWith("tv-tv-a-") }.map { it.split("-")[3].toLong() }
            assertTrue("new number above $before: $numbers", numbers.max() > before)
            repeat(3) { assertEquals(0, second.exchange().uploaded) }
            val reader = b.connect("google", "credential-b", cloud.destination())
            reader.exchange()
            assertTrue(b.favorites().containsAll(setOf("before-6", "after-relogin")))
        } finally {
            a.close(); b.close()
        }
    }

    @Test fun `probe lost writer state of the production port publishes above the visible own chain`() = runBlocking {
        val cloud = Cloud()
        val a = Tv(this, "tv-a")
        val b = Tv(this, "tv-b")
        try {
            val provider = a.connect("google", "credential-1", cloud.destination())
            a.publishSeveral(provider)
            // Unknown local state (e.g. restored sync state without the B2 writer entry).
            a.state.cloudWriters.clear()
            a.favorite("after-reset")
            assertEquals(1, provider.exchange().uploaded)
            repeat(3) { assertEquals(0, provider.exchange().uploaded) }
            val reader = b.connect("google", "credential-b", cloud.destination())
            reader.exchange()
            assertTrue(b.favorites().contains("after-reset"))
        } finally {
            a.close(); b.close()
        }
    }
}
