package app.plasmatv.providers.sync.objectstore

import app.plasmatv.core.sync.*
import java.io.File
import java.nio.file.Files
import java.util.Base64
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.*
import org.junit.Test
import kotlin.random.Random

class B2PublicationCacheAndParallelTest {
    private class CountingCloud(
        private val delayForId: suspend (String) -> Unit = {},
    ) : ObjectStorage {
        val files = linkedMapOf<String, Pair<String, ByteArray>>()
        val getCalls = AtomicInteger(0)
        val activeGets = AtomicInteger(0)
        val peakGets = AtomicInteger(0)
        private val seq = AtomicInteger(0)

        override suspend fun list() = listNamed().map { it.id }

        override suspend fun listNamed(): List<StoredObject> = synchronized(files) {
            files.map { (id, entry) -> StoredObject(id, entry.first) }
        }

        override suspend fun get(id: String): ByteArray {
            val current = activeGets.incrementAndGet()
            peakGets.accumulateAndGet(current, ::maxOf)
            try {
                delayForId(id)
                getCalls.incrementAndGet()
                return synchronized(files) { files[id]?.second }
                    ?: throw SyncFailure(SyncError.BOOTSTRAP_REQUIRED)
            } finally {
                activeGets.decrementAndGet()
            }
        }

        override suspend fun put(name: String, bytes: ByteArray): String {
            val id = "file-${seq.incrementAndGet()}"
            synchronized(files) { files[id] = name to bytes }
            return id
        }

        override suspend fun delete(id: String) {
            synchronized(files) { files.remove(id) }
        }
    }

    private class MemoryDisk : CloudRegisterPort {
        val values = linkedMapOf<CloudRegisterKey, CloudRegister>()
        var state = CloudWriterState()

        override suspend fun merge(records: Collection<CloudRegister>) {
            records.forEach { record ->
                if (values[record.key]?.let { it.version >= record.version } != true) {
                    values[record.key] = record
                }
            }
        }

        override suspend fun records(visible: Map<CloudRegisterKey, CloudRegister>) = values.values.toList()
        override suspend fun writer() = state
        override suspend fun reserve(expected: CloudWriterState, visibleNumber: Long): Long {
            state = state.copy(reserved = maxOf(state.reserved, visibleNumber) + 1)
            return state.reserved
        }

        override suspend fun verify(expectedNumber: Long, state: CloudWriterState) {
            this.state = state
        }

        suspend fun edit(device: String, key: String, time: Long, value: String = key) {
            val address = Address("favorites", key)
            val stamp = Stamp(time, device)
            val event = Event("$device-$key-$time", "", address, Stamp(Long.MIN_VALUE, ""), stamp, value = JsonPrimitive(value))
            merge(listOf(CloudRegister(address, event.sectionVersion, stamp, event)))
        }
    }

    private fun withTempDir(block: suspend (File) -> Unit) = runBlocking(Dispatchers.Default) {
        val dir = Files.createTempDirectory("b2-cache-test").toFile()
        try {
            block(dir)
        } finally {
            dir.deleteRecursively()
        }
    }

    private fun allBinFiles(dir: File): List<File> =
        dir.walkTopDown().filter { it.isFile && it.name.endsWith(".bin") }.toList()

    @Test
    fun cacheHitAvoidsNetworkGetAcrossProcessRestarts() = withTempDir { dir ->
        val cloud = CountingCloud()
        val writerDisk = MemoryDisk()
        val writer = CloudPublications("group-1", "tv-a", cloud, writerDisk)
        for (i in 1L..5) {
            writerDisk.edit("tv-a", "item-$i", i)
            writer.exchange()
        }

        // First cold reader populates the persistent disk cache.
        cloud.getCalls.set(0)
        val cache1 = B2CacheStore(dir).forCredential("google", "cred-1")
        val reader1Disk = MemoryDisk()
        val r1 = CloudPublications("group-1", "tv-b", cloud, reader1Disk, diskCache = cache1)
            .exchange(readOnly = true)
        assertTrue(r1.incomplete.isEmpty())
        assertEquals(5, cloud.getCalls.get())
        assertEquals(writerDisk.values, reader1Disk.values)
        assertEquals(5, allBinFiles(dir).size)

        // Second cold reader (new B2CacheStore + new CloudPublications) hits disk cache: 0 GETs!
        cloud.getCalls.set(0)
        val cache2 = B2CacheStore(dir).forCredential("google", "cred-1")
        val reader2Disk = MemoryDisk()
        val r2 = CloudPublications("group-1", "tv-b", cloud, reader2Disk, diskCache = cache2)
            .exchange(readOnly = true)
        assertTrue(r2.incomplete.isEmpty())
        assertEquals(0, cloud.getCalls.get())
        assertEquals(writerDisk.values, reader2Disk.values)
    }

    @Test
    fun deletedCloudFileIsPurgedFromCache() = withTempDir { dir ->
        val cloud = CountingCloud()
        val writerDisk = MemoryDisk()
        val writer = CloudPublications("group-1", "tv-a", cloud, writerDisk)
        writerDisk.edit("tv-a", "item-1", 1)
        writer.exchange()
        writerDisk.edit("tv-a", "item-2", 2)
        writer.exchange()

        val cache = B2CacheStore(dir).forCredential("onedrive", "cred-1")
        val readerDisk = MemoryDisk()
        CloudPublications("group-1", "tv-b", cloud, readerDisk, diskCache = cache).exchange(readOnly = true)
        assertEquals(2, allBinFiles(dir).size)

        // Remove the delta file from cloud; next exchange must purge it from disk cache via retain().
        val deltaId = cloud.files.entries.first { it.value.first.endsWith("-2-delta") }.key
        cloud.delete(deltaId)
        CloudPublications("group-1", "tv-b", cloud, MemoryDisk(), diskCache = cache).exchange(readOnly = true)
        assertEquals(1, allBinFiles(dir).size)
        assertNull(cache.get("b2-group-1", deltaId))
    }

    @Test
    fun corruptedCacheEntryIsDeletedAndRedownloaded() = withTempDir { dir ->
        val cloud = CountingCloud()
        val writerDisk = MemoryDisk()
        val writer = CloudPublications("group-1", "tv-a", cloud, writerDisk)
        writerDisk.edit("tv-a", "item-1", 1)
        writer.exchange()
        writerDisk.edit("tv-a", "item-2", 2)
        writer.exchange()

        val store = B2CacheStore(dir)
        val cache = store.forCredential("yandex", "cred-1")
        CloudPublications("group-1", "tv-b", cloud, MemoryDisk(), diskCache = cache).exchange(readOnly = true)
        val cachedFiles = allBinFiles(dir)
        assertEquals(2, cachedFiles.size)

        // Case 1: Bit-flip one cached file (breaks SHA-256 check directly at cache.get()).
        val firstFile = cachedFiles[0]
        val flipped = firstFile.readBytes().also { it[it.lastIndex] = (it[it.lastIndex].toInt() xor 0xFF).toByte() }
        firstFile.writeBytes(flipped)
        val probeCache = B2CacheStore(dir).forCredential("yandex", "cred-1")
        for (id in cloud.files.keys) {
            // None of the corrupted files may be returned by B2ObjectCache.get() itself.
            if (firstFile.name.startsWith(id)) assertNull(probeCache.get("b2-group-1", id))
        }
        // Also test SHA-256 rejection directly on a raw cache entry (no gzip CRC fallback).
        probeCache.put("b2-raw", "raw-1", "hello-world".encodeToByteArray())
        val rawFile = dir.walkTopDown().single { it.isFile && it.name.endsWith(".bin") && it.readBytes().decodeToString().contains("hello-world") }
        rawFile.writeBytes(rawFile.readBytes().also { it[it.lastIndex] = (it[it.lastIndex].toInt() xor 0x01).toByte() })
        assertNull("B2ObjectCache.get must reject SHA-256 mismatch directly", probeCache.get("b2-raw", "raw-1"))
        assertFalse("corrupted cache file must be deleted on mismatch", rawFile.exists())

        // Case 2: Truncate the second cached file.
        val secondFile = cachedFiles[1]
        secondFile.writeBytes(secondFile.readBytes().copyOf(10))

        cloud.getCalls.set(0)
        val freshDisk = MemoryDisk()
        val res = CloudPublications("group-1", "tv-b", cloud, freshDisk, diskCache = B2CacheStore(dir).forCredential("yandex", "cred-1"))
            .exchange(readOnly = true)
        assertTrue(res.incomplete.isEmpty())
        assertEquals(2, cloud.getCalls.get())
        assertEquals(writerDisk.values, freshDisk.values)

        // Case 3: Valid SHA-256 cache wrapper, but invalid publication payload (fails CloudFileWire.decodeGzipped).
        val fullId = cloud.files.entries.first { it.value.first.endsWith("-1-full") }.key
        cache.put("b2-group-1", fullId, byteArrayOf(1, 2, 3, 4))
        cloud.getCalls.set(0)
        val freshDisk2 = MemoryDisk()
        val res2 = CloudPublications("group-1", "tv-b", cloud, freshDisk2, diskCache = B2CacheStore(dir).forCredential("yandex", "cred-1"))
            .exchange(readOnly = true)
        assertTrue(res2.incomplete.isEmpty())
        assertEquals(1, cloud.getCalls.get())
        assertEquals(writerDisk.values, freshDisk2.values)
    }

    @Test
    fun sizeLimitEvictsOldestEntriesAndSkipsOversized() = withTempDir { dir ->
        val store = B2CacheStore(dir, maxBytes = 600L)
        val cache = store.forCredential("google", "cred-1")

        val payload = ByteArray(150) { it.toByte() }
        cache.put("b2-g", "id-1", payload)
        delay(20)
        cache.put("b2-g", "id-2", payload)
        delay(20)
        cache.put("b2-g", "id-3", payload)
        delay(20)
        cache.put("b2-g", "id-4", payload)

        val totalSize = allBinFiles(dir).sumOf { it.length() }
        assertTrue("total cache size $totalSize must stay <= 600", totalSize <= 600L)
        // Oldest entry (id-1) should have been evicted, newest (id-4) must remain.
        assertNull(cache.get("b2-g", "id-1"))
        assertNotNull(cache.get("b2-g", "id-4"))

        // Entry larger than maxBytes is skipped without failing or wiping existing entries.
        cache.put("b2-g", "too-big", ByteArray(1000))
        assertNull(cache.get("b2-g", "too-big"))
        assertNotNull(cache.get("b2-g", "id-4"))
    }

    @Test
    fun groupSwitchAndAccountSignOutIsolateCache() = withTempDir { dir ->
        val store = B2CacheStore(dir)
        // Two groups that reuse the exact same fileId ("same-id") must never mix.
        val cloudA = CountingCloud()
        val diskA = MemoryDisk().apply { edit("tv-a", "only-in-a", 1) }
        val pubA = CloudPublication("group-a", "tv-a", 1, false, diskA.values.values.toList())
        val bytesA = CloudFileWire.writeWithBytes(cloudA, pubA).second
        cloudA.files.clear()
        cloudA.files["same-id"] = pubA.name to bytesA

        val cloudB = CountingCloud()
        val diskB = MemoryDisk().apply { edit("tv-a", "only-in-b", 2) }
        val pubB = CloudPublication("group-b", "tv-a", 1, false, diskB.values.values.toList())
        val bytesB = CloudFileWire.writeWithBytes(cloudB, pubB).second
        cloudB.files.clear()
        cloudB.files["same-id"] = pubB.name to bytesB

        val account1 = store.forCredential("google", "cred-1")
        val readA = MemoryDisk()
        CloudPublications("group-a", "tv-b", cloudA, readA, diskCache = account1, cacheNamespace = "b2-group-a")
            .exchange(readOnly = true)
        assertEquals(setOf("only-in-a"), readA.values.values.map { it.address.entity }.toSet())

        val readB = MemoryDisk()
        CloudPublications("group-b", "tv-b", cloudB, readB, diskCache = account1, cacheNamespace = "b2-group-b")
            .exchange(readOnly = true)
        assertEquals(setOf("only-in-b"), readB.values.values.map { it.address.entity }.toSet())

        // Different account (cred-2) on the same provider must NOT see cred-1's cache.
        val account2 = store.forCredential("google", "cred-2")
        assertNull(account2.get("b2-group-a", "same-id"))

        // Another provider (onedrive) keeps its cache when google signs out.
        val oneDriveCache = store.forCredential("onedrive", "od-cred-1")
        oneDriveCache.put("b2-group-a", "od-file", byteArrayOf(7, 8, 9))
        store.clearProvider("google")
        assertNull(account1.get("b2-group-a", "same-id"))
        assertNull(account1.get("b2-group-b", "same-id"))
        assertArrayEquals(byteArrayOf(7, 8, 9), oneDriveCache.get("b2-group-a", "od-file"))
    }

    @Test
    fun parallelReadBoundsConcurrencyAndPreservesChainOrder() = withTempDir { dir ->
        val delays = mutableMapOf<String, Long>()
        val cloud = CountingCloud(delayForId = { id -> delay(delays[id] ?: 20L) })

        // 3 TVs, each with 1 full + 10 deltas. Later deltas have SHORTER delays so they finish first.
        val expected = linkedMapOf<String, String>()
        for (tv in listOf("tv-a", "tv-b", "tv-c")) {
            val disk = MemoryDisk()
            val writer = CloudPublications("group-p", tv, cloud, disk, maxDeltas = 16)
            for (n in 1L..11L) {
                val time = n * 10L
                val key = "$tv-shared-key"
                val value = "$tv-v$n"
                disk.edit(tv, key, time, value)
                writer.exchange()
                expected[key] = value
            }
        }
        // Assign inverted delays: higher numbers finish faster to stress deterministic ordering.
        for ((id, entry) in cloud.files) {
            val num = Regex("-(\\d+)-").find(entry.first)?.groupValues?.get(1)?.toLong() ?: 1L
            delays[id] = maxOf(5L, (15L - num) * 4L)
        }

        cloud.getCalls.set(0)
        cloud.peakGets.set(0)
        val readerDisk = MemoryDisk()
        val cache = B2CacheStore(dir).forCredential("google", "cred-p")
        val res = CloudPublications("group-p", "tv-reader", cloud, readerDisk, diskCache = cache)
            .exchange(readOnly = true)

        assertTrue(res.incomplete.isEmpty())
        assertEquals(33, res.downloaded)
        assertTrue("expected parallel reads (>1), got peak=${cloud.peakGets.get()}", cloud.peakGets.get() > 1)
        assertTrue(
            "concurrency must be bounded by TRANSFER_PARALLELISM ($TRANSFER_PARALLELISM), got ${cloud.peakGets.get()}",
            cloud.peakGets.get() <= TRANSFER_PARALLELISM,
        )
        // Every TV's key must hold the final version (v11), proving chain order was preserved.
        for ((key, value) in expected) {
            val actual = (readerDisk.values.values.single { it.address.entity == key }.event?.value as? JsonPrimitive)?.content
            assertEquals(value, actual)
        }

        // Verify multipart publication also caches cleanly and reloads from disk without GET.
        val mpCloud = CountingCloud()
        val largeAddr = Address("favorites", "large-mp")
        val stamp = Stamp(100, "tv-m")
        val largeVal = JsonPrimitive(Base64.getEncoder().encodeToString(Random(42).nextBytes(1_200_000)))
        val largeEvent = Event("mp-1", "", largeAddr, Stamp(Long.MIN_VALUE, ""), stamp, value = largeVal)
        val mpPub = CloudPublication("group-mp", "tv-m", 1, false, listOf(CloudRegister(largeAddr, largeEvent.sectionVersion, stamp, largeEvent)))
        CloudFileWire.write(mpCloud, mpPub)
        assertTrue(mpCloud.files.size >= 3)

        val mpCache = B2CacheStore(dir).forCredential("google", "cred-mp")
        mpCloud.getCalls.set(0)
        val mpDisk1 = MemoryDisk()
        assertTrue(CloudPublications("group-mp", "tv-r", mpCloud, mpDisk1, diskCache = mpCache).exchange(readOnly = true).incomplete.isEmpty())
        assertTrue(mpCloud.getCalls.get() >= 3)

        mpCloud.getCalls.set(0)
        val mpDisk2 = MemoryDisk()
        assertTrue(CloudPublications("group-mp", "tv-r", mpCloud, mpDisk2, diskCache = B2CacheStore(dir).forCredential("google", "cred-mp")).exchange(readOnly = true).incomplete.isEmpty())
        assertEquals(0, mpCloud.getCalls.get())
        assertEquals(mpDisk1.values, mpDisk2.values)
    }

    @Test
    fun cancellationStopsParallelReadWithoutSwallowing() = runTest {
        val started = CompletableDeferred<Unit>()
        val gate = CompletableDeferred<Unit>()
        var blockGets = false
        val cloud = CountingCloud(delayForId = {
            if (blockGets) {
                started.complete(Unit)
                gate.await()
            }
        })
        val disk = MemoryDisk().apply { edit("tv-a", "k1", 1) }
        val pub = CloudPublication("group-c", "tv-a", 1, false, disk.values.values.toList())
        CloudFileWire.write(cloud, pub)
        blockGets = true

        val job = async {
            CloudPublications("group-c", "tv-b", cloud, MemoryDisk()).exchange(readOnly = true)
        }
        started.await()
        job.cancel()
        try {
            job.await()
            fail("expected CancellationException")
        } catch (_: CancellationException) {
            // Expected: cancellation propagates cleanly without hanging.
        }
    }

    @Test
    fun destinationCachesHeadsAndRecoversFromCorruptedHeadCache() = withTempDir { dir ->
        val buckets = mutableMapOf<String, CountingCloud>()
        fun bucket(ns: String) = buckets.getOrPut(ns) { CountingCloud() }
        fun newDest(cache: B2ObjectCache): CloudFolderDestination {
            return CloudFolderDestination(::bucket, prepare = {}, cache = cache)
        }

        // Publish one head into b2-heads via stage + commit through SyncConnections.
        val group = "grp-heads"
        val seedAddr = Address("favorites", "seed-1")
        val seedStamp = Stamp(1L, "tv-a")
        val seedEvent = Event("e1", "", seedAddr, Stamp(Long.MIN_VALUE, ""), seedStamp, value = JsonPrimitive("seed-1"))
        val state = SyncState(group, "tv-a", "gen-1", records = mutableListOf(seedEvent))
        val core = SyncCore(
            store = object : SyncStore { override suspend fun <T> transaction(block: (SyncState) -> T) = block(state) },
            schema = Schema { true },
        )
        runBlocking {
            val runtime = SyncRuntime(this, core, object : SyncRuntimeStore {
                override val revisions = kotlinx.coroutines.flow.emptyFlow<Pair<Long, Long>>()
                override suspend fun loadStatus() = emptyMap<String, ProviderStatus>()
                override suspend fun saveStatus(state: Map<String, ProviderStatus>) = Unit
            }).apply { onNetworkChanged(false) }
            try {
                val links = mutableMapOf<String, String>()
                val connections = SyncConnections(runtime, object : ProviderLinkStore {
                    override suspend fun read(providerId: String) = links[providerId]
                    override suspend fun write(providerId: String, value: String) { links[providerId] = value }
                    override suspend fun transaction(block: suspend () -> Unit) = block()
                }, mapOf("file" to { newDest(B2ObjectCache.Disabled) }))
                assertNull(connections.open("file", "google", "cred-1").connect())
            } finally {
                runtime.close()
            }
        }

        val headsBucket = bucket("b2-heads")
        assertEquals(1, headsBucket.files.size)
        val headId = headsBucket.files.keys.single()

        // First inspect with empty cache downloads head once and caches it.
        headsBucket.getCalls.set(0)
        val cut1 = newDest(B2CacheStore(dir).forCredential("google", "cred-1")).inspect()
        assertNotNull(cut1)
        assertEquals(1, headsBucket.getCalls.get())

        // Second inspect after restart hits disk cache: 0 GETs on b2-heads!
        headsBucket.getCalls.set(0)
        val cut2 = newDest(B2CacheStore(dir).forCredential("google", "cred-1")).inspect()
        assertEquals(cut1, cut2)
        assertEquals(0, headsBucket.getCalls.get())

        // Corrupt the cached head payload with valid SHA-256 wrapper -> decode fails -> deleted & re-downloaded.
        B2CacheStore(dir).forCredential("google", "cred-1").put("b2-heads", headId, "not-json".encodeToByteArray())
        headsBucket.getCalls.set(0)
        val cut3 = newDest(B2CacheStore(dir).forCredential("google", "cred-1")).inspect()
        assertEquals(cut1, cut3)
        assertEquals(1, headsBucket.getCalls.get())
    }
}
