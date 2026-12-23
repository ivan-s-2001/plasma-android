package app.plasmatv.core.sync

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.*
import org.junit.Test

class ReviewB2ProbeTest {
    private class Store(device: String) : SyncStore {
        var writes = 0
        var state = SyncState("group", device, "g0")
        var afterInspect: (suspend () -> Unit)? = null
        override suspend fun <T> inspect(block: (SyncState) -> T): T = block(state).also {
            val action = afterInspect
            afterInspect = null
            action?.invoke()
        }
        override suspend fun <T> transaction(block: (SyncState) -> T): T {
            writes++
            val copy = syncJson.decodeFromString(SyncState.serializer(), syncJson.encodeToString(SyncState.serializer(), state))
            val result = block(copy); state = copy; return result
        }
    }

    private val progress = Address("progress", "tmdb:movie:1", source = "btih:hash/1")

    @Test fun `a new credential keeps the same device publication chain`() = runBlocking {
        val store = Store("tv")
        val core = SyncCore(store, clock = { 100 })
        core.recordDestination("google", "credential-1", "group")
        val first = core.cloudPort("google/out", "same-folder")
        repeat(3) {
            val number = first.reserve(first.writer())
            first.verify(number, CloudWriterState(number, number, 1, "full-id"))
        }
        assertEquals(3L, first.writer().verified)
        // Re-login: DeviceAuthSession stores a new random credentialId, the device ID is kept.
        core.recordDestination("google", "credential-2", "group")
        val second = core.cloudPort("google/out", "same-folder")
        assertEquals(3L, second.writer().verified)
        assertEquals(4L, second.reserve(second.writer()))
        assertEquals(CloudWriterState(), core.cloudPort("google/out", "different-folder").writer())
        assertEquals("tv", store.state.device)
    }

    @Test fun `only full snapshots in both clouds allow journal pruning`() = runBlocking {
        val store = Store("tv")
        val core = SyncCore(store, clock = { 100 })
        val google = core.bind("google", "google-credential", "group", file = true).cloudPort("google/out", "google-folder")
        val oneDrive = core.bind("onedrive", "drive-credential", "group", file = true).cloudPort("onedrive/out", "onedrive-folder")
        suspend fun publishFull(cloud: CloudRegisterPort) {
            val coverage = cloud.records().map { CloudRegisterCoverage(it.key, it.version) }
            val number = cloud.reserve(cloud.writer())
            cloud.verify(number, CloudWriterState(number, number, number, "full-id", coverage))
        }
        for (i in 1..600) {
            val event = Event("remote-$i", "", progress, Stamp(Long.MIN_VALUE, ""), Stamp(1_000L + i, "other"),
                value = JsonPrimitive(i))
            google.merge(listOf(cloudRecord(event)))
            if (i % 256 == 0) {
                assertTrue(google.needsSnapshot(google.records()))
                assertTrue(oneDrive.needsSnapshot(oneDrive.records()))
                publishFull(google)
                assertTrue(store.state.journal.isNotEmpty())
                publishFull(oneDrive)
                assertTrue(store.state.journal.isEmpty())
                assertFalse(google.needsSnapshot(google.records()))
            }
        }
        assertEquals(1, store.state.records.size)
        assertEquals(88, store.state.journal.size)
    }

    @Test fun `replaying unchanged cloud coverage requires no write transaction`() = runBlocking {
        val store = Store("tv")
        val core = SyncCore(store)
        val event = Event("remote", "", progress, Stamp(Long.MIN_VALUE, ""), Stamp(1_000, "other"),
            value = JsonPrimitive(1))
        val registers = listOf(cloudRecord(event))
        core.mergeCloudRegisters(registers)
        val writes = store.writes
        core.mergeCloudRegisters(registers)
        assertEquals(writes, store.writes)
    }

    @Test fun `the merge retries if a local edit lands after the read`() = runBlocking {
        val store = Store("tv")
        val core = SyncCore(store, clock = { 100 })
        val favorite = Address("favorites", "tmdb:movie:1")
        val remote = Event("remote", "", favorite, Stamp(Long.MIN_VALUE, ""), Stamp(99, "other"),
            value = JsonPrimitive(false))
        store.afterInspect = { core.change(favorite, JsonPrimitive(true)) }
        core.mergeCloudRegisters(listOf(cloudRecord(remote)))
        assertEquals(JsonPrimitive(true), store.state.records.single().value)
        assertFalse("remote" in store.state.journal)
    }

    @Test fun `file clouds hold progress until three minutes or a flush`() = runBlocking {
        val store = Store("tv")
        var now = 100L
        val core = SyncCore(store, clock = { now })
        core.recordDestination("google", "credential", "group")
        val event = Event("checkpoint", "g0", progress, Stamp(Long.MIN_VALUE, ""), Stamp(100, "tv"), value = JsonPrimitive(1))
        core.captureLocalProgress(event)
        assertTrue(core.packet("plasma/out").events.isEmpty())
        val cloud = core.cloudPort("google/out")
        for (tick in 1..11) {
            now = 100 + tick * 15_000L
            core.captureLocalProgress(event.copy(id = "tick-$tick", changed = Stamp(now, "tv")))
            assertTrue(cloud.records().isEmpty())
        }
        now = 180_100
        assertEquals("tick-11", cloud.records().single().event?.id)
        now += 15_000
        core.captureLocalProgress(event.copy(id = "pause", changed = Stamp(now, "tv")))
        assertTrue(cloud.records().isEmpty())
        store.transaction { it.removeProgressHold("pause") }
        assertEquals("pause", cloud.records().single().event?.id)
    }
}
