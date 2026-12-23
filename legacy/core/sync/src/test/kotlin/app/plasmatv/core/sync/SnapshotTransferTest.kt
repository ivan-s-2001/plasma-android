package app.plasmatv.core.sync

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.*
import org.junit.Test

class SnapshotTransferTest {
    private class Store : SyncStore {
        val state = SyncState("group", "device", "g0")
        override suspend fun <T> transaction(block: (SyncState) -> T): T = block(state)
    }
    @Test fun multiBlockPreviewIsCompleteAndDoesNotApplyUntilChosen() = runBlocking {
        val a = Store(); val b = Store()
        val ca = SyncCore(a, clock = { 100 }); val cb = SyncCore(b)
        val events = (1..600).map { i -> Event("id-$i", "g0", Address("favorites", "item-$i"), Stamp(Long.MIN_VALUE, ""),
            Stamp(123, "device"), value = JsonPrimitive("x".repeat(700))) }
        for (batch in events.chunked(MAX_BATCH)) ca.receive(Packet(group = "group", generation = "g0", events = batch))
        val sender = SnapshotBlocks
        val receiver = SnapshotBlocks
        val blocks = sender.write(ca.snapshot()) { it }
        assertTrue(blocks.size > 1)
        val remote = receiver.preview(blocks.size) { blocks[it] }
        assertEquals(600, remote.records.size)
        assertEquals(123, remote.records.first().changed.timeMs)
        assertTrue(cb.snapshot().records.isEmpty())
        suspend fun invalid(bytes: List<ByteArray>) {
            try { receiver.preview(bytes.size) { bytes[it] }; fail("Incomplete snapshot accepted") } catch (e: SyncFailure) { assertEquals(SyncError.INVALID_DATA, e.reason) }
        }
        invalid(blocks.dropLast(1)); invalid(blocks.reversed()); invalid(blocks + blocks.first())
        assertTrue(cb.snapshot().records.isEmpty())
        cb.replaceLocal(remote, cb.snapshot())
        assertEquals(ca.snapshot().records, cb.snapshot().records)
        assertTrue(cb.packet("storage").events.isEmpty())
    }
}
