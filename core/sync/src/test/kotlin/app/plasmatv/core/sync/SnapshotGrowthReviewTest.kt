package app.plasmatv.core.sync

import java.util.UUID
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.*
import org.junit.Test

/**
 * REV-sync-state (2026-12-06): characterization, not a product requirement.
 * Snapshot.coveredIds lists EVERY event ID ever seen. Nothing in production compacts the log
 * (prepareCompaction/commitReplacement are called only from tests), so the snapshot that a new device or a
 * provider switch must publish grows linearly with watched time until SnapshotBlocks.write throws QUOTA (32 MiB).
 */
class SnapshotGrowthReviewTest {
    private fun snapshot(ids: Int, records: Int): Snapshot {
        val stamp = Stamp(1_700_000_000_000, "11111111-2222-4333-8444-555555555555")
        val section = profileSection(LEGACY_PROFILE_ID, "progress")
        val events = (0 until records).map { i ->
            Event(UUID.randomUUID().toString(), "g", Address(section, "tmdb:movie:$i", source = "btih:0123456789abcdef0123456789abcdef01234567/1"),
                Stamp(Long.MIN_VALUE, ""), stamp, value = JsonPrimitive("x".repeat(120)))
        }
        val covered = LinkedHashSet<String>(ids * 2)
        events.forEach { covered += it.id }
        var n = 0
        while (covered.size < ids) covered += UUID(n.toLong(), 0x4000_0000_0000_0000L or (n++).toLong()).toString()
        return Snapshot(group = "grp", generation = "g", parent = null, packedAtMs = 1, sections = emptyMap(),
            records = events, unapplied = emptyList(), coveredIds = covered)
    }

    @Test fun snapshotCostsAboutThirtyNineBytesPerEverSeenEventAndHitsQuota() = runBlocking {
        val small = syncJson.encodeToString(Snapshot.serializer(), snapshot(ids = 4_000, records = 4_000)).length
        val large = syncJson.encodeToString(Snapshot.serializer(), snapshot(ids = 104_000, records = 4_000)).length
        val perId = (large - small) / 100_000.0
        assertEquals(39.0, perId, 0.5)
        // Events a snapshot can cover before QUOTA, with 4 000 progress records: ≈ (32 MiB − records) / 39 B.
        val limit = ((MAX_SNAPSHOT_BYTES - small + 4_000 * 39) / perId).toInt()
        println("REVIEW snapshot: perId=$perId B, limit≈$limit events (≈${limit / 175_000.0} yr at 175k/yr, ${limit / 350_400.0} yr at 350 400/yr)")
        assertTrue(limit in 700_000..900_000)
        val over = snapshot(ids = limit + 20_000, records = 4_000)
        try {
            SnapshotBlocks.write(over) { }
            fail("expected QUOTA")
        } catch (e: SyncFailure) {
            assertEquals(SyncError.QUOTA, e.reason)
        }
    }
}
