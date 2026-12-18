package app.plasmatv.providers.sync.googledrive.sim

import app.plasmatv.core.sync.*
import app.plasmatv.providers.sync.objectstore.*
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.*
import org.junit.Test

class ProductB2TrafficTest {
    private class Cloud {
        val traffic = FakeCloud.Traffic()
        val spaces = mutableMapOf<String, FakeCloud>()
        var interruptHeadWrites = false
        var hideSwitchHint = false
        var storageTime = 0
        private fun space(namespace: String) = spaces.getOrPut(namespace) {
            var writingHint = false
            FakeCloud(now = { storageTime }, traffic = traffic,
                before = { op, name -> writingHint = op == Operation.PUT && name.startsWith("b2-switch-") },
                fault = {
                    when {
                        writingHint && hideSwitchHint -> PutFault.Hidden(1)
                        namespace == "b2-heads" && interruptHeadWrites -> PutFault.Interrupted
                        else -> PutFault.None
                    }
                })
        }
        fun destination(): CloudFolderDestination {
            return CloudFolderDestination(::space, {})
        }
    }

    private class Tv(scope: CoroutineScope, id: String, fixture: List<Event>) : AutoCloseable {
        private val state = SyncState("group", id, "generation", records = fixture.toMutableList())
        private var nextId = 0
        val core = SyncCore(object : SyncStore {
            override suspend fun <T> transaction(block: (SyncState) -> T) = block(state)
        }, schema = Schema { true }, clock = { 100_000L }, newId = { "$id-event-${++nextId}" })
        private val runtime = SyncRuntime(scope, core, object : SyncRuntimeStore {
            override val revisions = emptyFlow<Pair<Long, Long>>()
            override suspend fun loadStatus() = emptyMap<String, ProviderStatus>()
            override suspend fun saveStatus(state: Map<String, ProviderStatus>) = Unit
        }).apply { onNetworkChanged(false) }

        suspend fun connect(route: String, destination: CloudFolderDestination): SyncProvider {
            lateinit var provider: SyncProvider
            val observed = object : SyncDestination by destination {
                override fun connect(routeId: String, port: SyncRoutePort, wake: () -> Unit): SyncProvider =
                    destination.connect(routeId, port, wake).also { provider = it }
            }
            assertNull(route(route, observed).connect())
            return provider
        }

        fun route(id: String, destination: SyncDestination): RouteConnection {
            val links = mutableMapOf<String, String>()
            val connections = SyncConnections(runtime, object : ProviderLinkStore {
                override suspend fun read(providerId: String) = links[providerId]
                override suspend fun write(providerId: String, value: String) { links[providerId] = value }
                override suspend fun transaction(block: suspend () -> Unit) = block()
            }, mapOf("file" to { destination }))
            return connections.open("file", id, "credential")
        }

        override fun close() = runtime.close()
    }

    @Test fun `three TVs match B2 request counts on two clouds after warmup`() = runBlocking {
        val fixture = SnapshotSizeTest().library().mapIndexed { index, record ->
            val parts = record.key.split("/")
            val address = if (parts.first() == "p") Address(parts.take(3).joinToString("/"),
                parts[3], source = parts.getOrElse(4) { "" }) else Address(parts[0], parts[1])
            val value = (record.value as? JsonObject)?.let { JsonObject(it - setOf("title", "magnet")) } ?: record.value
            Event("library-$index", "generation", address, Stamp(Long.MIN_VALUE, ""),
                Stamp(record.version.counter, record.version.device), if (value == null) "delete" else "put", value)
        }
        assertEquals(3831, fixture.size)
        val progress = fixture.first { it.address.section.endsWith("/progress") }
        val tvs = (0..2).map { Tv(this, "tv-$it", fixture) }
        val clouds = List(2) { Cloud() }
        try {
            val routes = clouds.mapIndexed { index, cloud ->
                tvs.map { it.connect("cloud-$index", cloud.destination()) }
            }
            suspend fun round(index: Int, edit: Boolean): List<Pair<Map<Operation, Int>, Long>> {
                val author = index % tvs.size
                if (edit) tvs[author].core.change(progress.address,
                    JsonObject((progress.value as JsonObject) + ("positionMs" to JsonPrimitive(310_000 + index * 1000L))))
                clouds.forEach { it.traffic.reset() }
                for (providers in routes) for (offset in tvs.indices) {
                    val result = providers[(author + offset) % tvs.size].exchange()
                    assertNull(result.error)
                    assertFalse(result.morePending)
                }
                return clouds.map { it.traffic.calls.toMap() to it.traffic.totalBytes }
            }

            repeat(54) { round(it, edit = true) }
            val measured = (54 until 105).map { round(it, edit = true) }
            val idle = round(0, edit = false)
            val readWrite = mapOf(Operation.LIST to 3, Operation.PUT to 1, Operation.GET to 3)
            for (index in clouds.indices) {
                val (full, delta) = measured.map { it[index] }.partition { Operation.DELETE in it.first }
                assertEquals(3, full.size)
                assertEquals(48, delta.size)
                assertTrue(delta.all { it.first == readWrite })
                assertTrue(full.all { it.first == readWrite + (Operation.DELETE to 17) })
                assertEquals(mapOf(Operation.LIST to 3), idle[index].first)
                println("Product B2 traffic cloud=$index idle=${idle[index].second} " +
                    "delta=${delta.minOf { it.second }}..${delta.maxOf { it.second }} " +
                    "full=${full.minOf { it.second }}..${full.maxOf { it.second }}")
            }
        } finally {
            tvs.forEach(Tv::close)
        }
    }

    @Test fun `a completed transition removes the hint and an old reader still sees the switch`() = runBlocking {
        val cloud = Cloud()
        val writer = cloud.destination()
        Tv(this, "reader", emptyList()).use { tv ->
            val reader = tv.connect("drive", cloud.destination())
            val initial = requireNotNull(writer.inspect())
            assertNull(reader.exchange().error)
            val group = cloud.spaces.getValue("b2-group")
            val hint = "b2-switch-${initial.version}"
            Tv(this, "writer", emptyList()).use { author ->
                val route = author.route("drive", writer)
                interruptTransition(route, cloud)
                assertTrue(group.listNamed().any { ObjectFiles.logicalName(it.name) == hint })
                cloud.interruptHeadWrites = false
                assertNull(route.connect())
                val head = requireNotNull(writer.inspect())
                assertNotEquals(initial.group, head.group)
                assertEquals(author.core.datasetIdentity().first, head.group)
                assertTrue("the transient hint was deleted", group.listNamed().none { ObjectFiles.logicalName(it.name) == hint })
            }
            assertEquals(SyncError.INITIAL_CHOICE_REQUIRED, reader.exchange().error)
            assertEquals("group", tv.core.datasetIdentity().first)
        }
    }

    @Test fun `an interrupted transition does not cause a pointer listing on every ordinary exchange`() = runBlocking {
        val cloud = Cloud()
        val writer = cloud.destination()
        Tv(this, "reader", emptyList()).use { tv ->
            val reader = tv.connect("drive", cloud.destination())
            Tv(this, "writer", emptyList()).use { author -> interruptTransition(author.route("drive", writer), cloud) }
            assertNull(reader.exchange().error) // sees the hint and verifies the current pointer
            cloud.traffic.reset()
            assertNull(reader.exchange().error)
            assertEquals(1, cloud.traffic.calls[Operation.LIST])
        }
    }

    @Test fun `cleanup deletes a confirmed hint even before it appears in LIST`() = runBlocking {
        val cloud = Cloud()
        val writer = cloud.destination()
        Tv(this, "reader", emptyList()).use { tv ->
            val reader = tv.connect("drive", cloud.destination())
            val initial = requireNotNull(writer.inspect())
            Tv(this, "writer", emptyList()).use { author ->
                val route = author.route("drive", writer)
                val choice = route.preview()
                cloud.hideSwitchHint = true
                route.confirm(choice, useRemote = false)
            }
            cloud.storageTime = 1
            val hint = "b2-switch-${initial.version}"
            assertTrue(cloud.spaces.getValue("b2-group").listNamed().none { ObjectFiles.logicalName(it.name) == hint })
            assertEquals(SyncError.INITIAL_CHOICE_REQUIRED, reader.exchange().error)
        }
    }

    private suspend fun interruptTransition(route: RouteConnection, cloud: Cloud) {
        val choice = route.preview()
        cloud.interruptHeadWrites = true
        val failure = runCatching { route.confirm(choice, useRemote = false) }.exceptionOrNull()
        assertEquals(SyncError.OFFLINE, (failure as? SyncFailure)?.reason)
    }
}
