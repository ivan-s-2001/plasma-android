package app.plasmatv.providers.sync.objectstore

import app.plasmatv.core.sync.*
import java.nio.file.Files
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * SYNC-B2-COLD-CACHE: замер холодного обмена B2 (число запросов LIST/GET и время)
 * на подменном хранилище с реалистичной цепочкой (seed + 3 ТВ: полный снимок + дельты, 24 публикации)
 * и фиксированной задержкой 25 мс на сетевой запрос.
 */
class B2ColdExchangeMeasurementTest {
    private class LatencyCloud(private val latencyMs: Long = 25L) {
        private val buckets = mutableMapOf<String, LinkedHashMap<String, Pair<String, ByteArray>>>()
        val listCalls = AtomicInteger(0)
        val getCalls = AtomicInteger(0)
        val putCalls = AtomicInteger(0)
        private val seq = AtomicInteger(0)

        fun resetCounters() {
            listCalls.set(0)
            getCalls.set(0)
            putCalls.set(0)
        }

        fun storage(namespace: String): ObjectStorage = object : ObjectStorage {
            private fun bucket() = synchronized(buckets) {
                buckets.getOrPut(namespace) { linkedMapOf() }
            }

            override suspend fun list(): List<String> {
                delay(latencyMs)
                listCalls.incrementAndGet()
                return synchronized(buckets) { bucket().keys.toList() }
            }

            override suspend fun listNamed(): List<StoredObject> {
                delay(latencyMs)
                listCalls.incrementAndGet()
                return synchronized(buckets) {
                    bucket().map { (id, entry) -> StoredObject(id, entry.first) }
                }
            }

            override suspend fun get(id: String): ByteArray {
                delay(latencyMs)
                getCalls.incrementAndGet()
                return synchronized(buckets) { bucket()[id]?.second }
                    ?: throw SyncFailure(SyncError.BOOTSTRAP_REQUIRED)
            }

            override suspend fun put(name: String, bytes: ByteArray): String {
                putCalls.incrementAndGet()
                val id = "obj-${seq.incrementAndGet()}"
                synchronized(buckets) { bucket()[id] = name to bytes }
                return id
            }

            override suspend fun delete(id: String) {
                synchronized(buckets) { bucket().remove(id) }
            }
        }
    }

    private fun register(device: String, key: String, time: Long): CloudRegister {
        val address = Address("favorites", key)
        val stamp = Stamp(time, device)
        val event = Event("$device-$time", "", address, Stamp(Long.MIN_VALUE, ""), stamp, value = JsonPrimitive(key))
        return CloudRegister(address, event.sectionVersion, stamp, event)
    }

    private fun newDestination(
        cloud: LatencyCloud,
        cache: B2ObjectCache = B2ObjectCache.Disabled,
    ): CloudFolderDestination {
        return CloudFolderDestination(cloud::storage, prepare = {}, cache = cache)
    }

    private suspend fun seedRealisticGroup(cloud: LatencyCloud, group: String) {
        val seedEvent = register("seed", "seed-item", 1L).event!!
        val state = SyncState(group, "seed-tv", "gen-1", records = mutableListOf(seedEvent))
        val core = SyncCore(
            store = object : SyncStore {
                override suspend fun <T> transaction(block: (SyncState) -> T) = block(state)
            },
            schema = Schema { true },
        )
        runBlocking {
            val runtime = SyncRuntime(this, core, object : SyncRuntimeStore {
                override val revisions = emptyFlow<Pair<Long, Long>>()
                override suspend fun loadStatus() = emptyMap<String, ProviderStatus>()
                override suspend fun saveStatus(state: Map<String, ProviderStatus>) = Unit
            }).apply { onNetworkChanged(false) }
            try {
                val links = mutableMapOf<String, String>()
                val connections = SyncConnections(runtime, object : ProviderLinkStore {
                    override suspend fun read(providerId: String) = links[providerId]
                    override suspend fun write(providerId: String, value: String) { links[providerId] = value }
                    override suspend fun transaction(block: suspend () -> Unit) = block()
                }, mapOf("file" to { newDestination(cloud) }))
                assertNull(connections.open("file", "google", "cred-1").connect())
            } finally {
                runtime.close()
            }
        }

        val groupStorage = cloud.storage("b2-$group")
        // 3 TVs: tv-a (1 full + 8 deltas = 9), tv-b (1 full + 8 deltas = 9), tv-c (1 full + 4 deltas = 5)
        // Plus seed (1 full) = 24 publications total in the group.
        val layout = listOf("tv-a" to 8, "tv-b" to 8, "tv-c" to 4)
        var t = 10L
        for ((dev, deltas) in layout) {
            CloudFileWire.write(groupStorage, CloudPublication(group, dev, 1, false, listOf(register(dev, "$dev-full", t++))))
            for (d in 1..deltas) {
                CloudFileWire.write(groupStorage, CloudPublication(group, dev, 1L + d, true, listOf(register(dev, "$dev-d$d", t++))))
            }
        }
    }

    private fun coldExchange(
        cloud: LatencyCloud,
        state: SyncState,
        links: MutableMap<String, String>,
        cache: B2ObjectCache,
    ): ExchangeResult = runBlocking(Dispatchers.Default) {
        val core = SyncCore(
            store = object : SyncStore {
                override suspend fun <T> transaction(block: (SyncState) -> T) = block(state)
            },
            schema = Schema { true },
        )
        val runtime = SyncRuntime(this, core, object : SyncRuntimeStore {
            override val revisions = emptyFlow<Pair<Long, Long>>()
            override suspend fun loadStatus() = emptyMap<String, ProviderStatus>()
            override suspend fun saveStatus(state: Map<String, ProviderStatus>) = Unit
        }).apply { onNetworkChanged(false) }
        try {
            lateinit var provider: SyncProvider
            val destination = newDestination(cloud, cache)
            val observed = object : SyncDestination by destination {
                override fun connect(routeId: String, port: SyncRoutePort, wake: () -> Unit): SyncProvider =
                    destination.connect(routeId, port, wake).also { provider = it }
            }
            val connections = SyncConnections(runtime, object : ProviderLinkStore {
                override suspend fun read(providerId: String) = links[providerId]
                override suspend fun write(providerId: String, value: String) { links[providerId] = value }
                override suspend fun transaction(block: suspend () -> Unit) = block()
            }, mapOf("file" to { observed }))
            val route = connections.open("file", "google", "cred-1")
            if (links["google"] == null) assertNull(route.connect()) else route.restore()
            provider.exchange()
        } finally {
            runtime.close()
        }
    }

    @Test
    fun measureColdExchangeScenarios() = runBlocking(Dispatchers.Default) {
        val cacheDir = Files.createTempDirectory("b2-measure-cache").toFile()
        try {
            val group = "grp-measure"
            val cloud = LatencyCloud(latencyMs = 25L)
            seedRealisticGroup(cloud, group)
            val links = mutableMapOf<String, String>()
            // Persistent Room state of this TV (tv-d) across process restarts.
            val tvState = SyncState(group, "tv-d", "gen-1")
            // Initial link setup (simulates already-connected TV before restart, cache still empty).
            coldExchange(cloud, tvState, links, B2ObjectCache.Disabled)

            // Scenario 1: First cold exchange (empty persistent cache, parallel reads bounded by TRANSFER_PARALLELISM)
            val cacheStore = B2CacheStore(cacheDir)
            cloud.resetCounters()
            val t1Start = System.nanoTime()
            val r1 = coldExchange(cloud, tvState, links, cacheStore.forCredential("google", "cred-1"))
            val t1Ms = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - t1Start)
            assertNull(r1.error)
            val s1List = cloud.listCalls.get()
            val s1Get = cloud.getCalls.get()
            println("SYNC-B2-MEASURE [empty-cache] LIST=$s1List GET=$s1Get PUT=${cloud.putCalls.get()} total=${s1List + s1Get} timeMs=$t1Ms downloaded=${r1.downloaded} uploaded=${r1.uploaded}")

            // Scenario 2: Cold restart (new destination / process + new B2CacheStore on same dir), no new cloud changes
            cloud.resetCounters()
            val t2Start = System.nanoTime()
            val r2 = coldExchange(cloud, tvState, links, B2CacheStore(cacheDir).forCredential("google", "cred-1"))
            val t2Ms = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - t2Start)
            assertNull(r2.error)
            val s2List = cloud.listCalls.get()
            val s2Get = cloud.getCalls.get()
            println("SYNC-B2-MEASURE [cold-restart-no-changes] LIST=$s2List GET=$s2Get total=${s2List + s2Get} timeMs=$t2Ms downloaded=${r2.downloaded}")

            // Scenario 3: Cold restart with 2 new deltas from tv-b
            val groupStorage = cloud.storage("b2-$group")
            CloudFileWire.write(groupStorage, CloudPublication(group, "tv-b", 10, true, listOf(register("tv-b", "tv-b-d9", 1000L))))
            CloudFileWire.write(groupStorage, CloudPublication(group, "tv-b", 11, true, listOf(register("tv-b", "tv-b-d10", 1001L))))

            cloud.resetCounters()
            val t3Start = System.nanoTime()
            val r3 = coldExchange(cloud, tvState, links, B2CacheStore(cacheDir).forCredential("google", "cred-1"))
            val t3Ms = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - t3Start)
            assertNull(r3.error)
            val s3List = cloud.listCalls.get()
            val s3Get = cloud.getCalls.get()
            println("SYNC-B2-MEASURE [cold-restart-2-new-deltas] LIST=$s3List GET=$s3Get PUT=${cloud.putCalls.get()} total=${s3List + s3Get} timeMs=$t3Ms downloaded=${r3.downloaded} uploaded=${r3.uploaded}")

            // After assertions:
            // Empty cache: still downloads all publications, but in parallel (much faster than sequential 28 * 25ms = 700ms).
            assertEquals(2, s1List)
            assertTrue("parallel empty-cache exchange should be faster than sequential (~700ms): ${t1Ms}ms", t1Ms < 400)
            // Warm disk cache after process restart, no changes: 2 LISTs, 0 GETs!
            assertEquals(2, s2List)
            assertEquals(0, s2Get)
            assertEquals(r1.downloaded, r2.downloaded)
            // Warm disk cache after process restart + 2 new deltas: 2 LISTs, 3 GETs (2 new deltas + 1 putChecked GET)!
            assertEquals(2, s3List)
            assertEquals(3, s3Get)
            assertEquals(r1.downloaded + 2, r3.downloaded)
        } finally {
            cacheDir.deleteRecursively()
        }
    }
}
