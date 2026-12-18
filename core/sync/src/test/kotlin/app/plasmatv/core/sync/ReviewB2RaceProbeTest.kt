package app.plasmatv.core.sync

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.*
import org.junit.Test

/** REV-SYNC-B2-2 reviewer probe: a local edit between the last read of a cloud merge and its write. */
class ReviewB2RaceProbeTest {
    private class Store(device: String) : SyncStore {
        var state = SyncState("group", device, "g0")
        var inspections = 0
        var afterInspection: Pair<Int, suspend () -> Unit>? = null
        override suspend fun <T> inspect(block: (SyncState) -> T): T = block(state).also {
            inspections++
            val (at, action) = afterInspection ?: return@also
            if (at == inspections) { afterInspection = null; action() }
        }
        override suspend fun <T> transaction(block: (SyncState) -> T): T {
            val copy = syncJson.decodeFromString(SyncState.serializer(), syncJson.encodeToString(SyncState.serializer(), state))
            val result = block(copy); state = copy; return result
        }
    }

    @Test fun `probe a local edit after the second merge read survives the merge write`() = runBlocking {
        val store = Store("tv")
        val core = SyncCore(store, clock = { 100 })
        val local = Address("favorites", "tmdb:movie:local")
        val remote = Event("remote", "", Address("favorites", "tmdb:movie:remote"), Stamp(Long.MIN_VALUE, ""),
            Stamp(99, "other"), value = JsonPrimitive(true))
        // Inspection 1 copies the state, inspection 2 filters known events; the edit lands before the write.
        store.afterInspection = 2 to { core.change(local, JsonPrimitive(true)) }
        core.mergeCloudRegisters(listOf(cloudRecord(remote)))
        val entities = store.state.records.map { it.address.entity }.toSet()
        assertEquals(setOf("tmdb:movie:local", "tmdb:movie:remote"), entities)
    }
}
