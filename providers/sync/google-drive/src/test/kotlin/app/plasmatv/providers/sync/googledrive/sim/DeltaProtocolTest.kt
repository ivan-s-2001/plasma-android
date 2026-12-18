package app.plasmatv.providers.sync.googledrive.sim

import app.plasmatv.core.sync.SyncError
import app.plasmatv.core.sync.SyncFailure
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.fail
import org.junit.Test

class DeltaProtocolTest {
    @Test fun `retirement retains an uncovered delta even after its covered base was collected`() = runBlocking {
        var step = 0
        var fault: PutFault = PutFault.None
        val cloud = FakeCloud({ step }, { fault })
        val old = SnapshotDevice("old", b2 = true)
        old.edit(Edit("base", "keep"))
        old.exchange("drive", cloud)
        old.edit(Edit("late", "keep too"))
        fault = PutFault.Hidden(3)
        old.exchange("drive", cloud)

        fault = PutFault.None
        val live = SnapshotDevice("live", b2 = true)
        live.edit(Edit("witness", "present"))
        live.exchange("drive", cloud)
        assertEquals(1, live.collectRetired("drive", cloud, setOf("old")))
        step = 3
        assertEquals(0, live.collectRetired("drive", cloud, setOf("old")))
        val fresh = SnapshotDevice("fresh", b2 = true)
        assertEquals(setOf("old"), fresh.readOnly("drive", cloud))
        assertEquals(old.records()["late"], fresh.records().getValue("late"))
        assertEquals(old.records()["base"], fresh.records().getValue("base"))
    }

    @Test fun `only deltas may replace a GET with verified size and SHA-256 in the PUT reply`() = runBlocking {
        val traffic = FakeCloud.Traffic()
        val cloud = FakeCloud(traffic = traffic, integrity = { FakeCloud.Integrity.of(it) })
        val writer = SnapshotDevice("writer", b2 = true)
        writer.edit(Edit("progress", "full"))
        writer.exchange("drive", cloud)
        assertEquals(1, traffic.calls[Operation.GET])
        traffic.reset()

        writer.edit(Edit("progress", "delta"))
        writer.exchange("drive", cloud)
        assertEquals(1, traffic.calls[Operation.PUT])
        assertEquals(0, traffic.calls.getOrDefault(Operation.GET, 0))
        assertEquals(2, cloud.size)
    }

    @Test fun `a mismatched PUT receipt rejects a delta and an absent receipt falls back to GET`() = runBlocking {
        for (wrongSize in listOf(true, false)) {
            val cloud = FakeCloud(integrity = { bytes ->
                val valid = FakeCloud.Integrity.of(bytes)
                if (wrongSize) valid.copy(size = valid.size + 1) else valid.copy(sha256 = "wrong")
            })
            val writer = SnapshotDevice("writer", b2 = true)
            writer.edit(Edit("progress", "full"))
            writer.exchange("drive", cloud)
            writer.edit(Edit("progress", "delta"))
            try {
                writer.exchange("drive", cloud)
                fail("expected invalid size or checksum")
            } catch (error: SyncFailure) {
                assertEquals(SyncError.INVALID_DATA, error.reason)
            }
        }

        val traffic = FakeCloud.Traffic()
        val cloud = FakeCloud(traffic = traffic)
        val writer = SnapshotDevice("writer", b2 = true)
        writer.edit(Edit("progress", "full"))
        writer.exchange("drive", cloud)
        traffic.reset()
        writer.edit(Edit("progress", "delta"))
        writer.exchange("drive", cloud)
        assertEquals(1, traffic.calls[Operation.GET])
    }

    @Test fun `hidden compaction leaves the older chain readable and interrupted numbers are skipped`() = runBlocking {
        var step = 0
        var fault: PutFault = PutFault.None
        val cloud = FakeCloud({ step }, { fault })
        val disk = SnapshotDevice.Disk()
        var writer = SnapshotDevice("writer", disk, b2 = true, maxDeltas = 1)
        writer.edit(Edit("base", "keep"))
        writer.exchange("drive", cloud)
        writer.edit(Edit("progress", "before"))
        writer.exchange("drive", cloud)
        writer.edit(Edit("progress", "hidden"))
        fault = PutFault.Hidden(3)
        writer.exchange("drive", cloud)

        val viewer = SnapshotDevice("viewer", b2 = true)
        assertEquals(emptySet<String>(), viewer.readOnly("drive", cloud))
        assertEquals(JsonPrimitive("before"), viewer.records()["progress"]?.value)
        step = 3
        viewer.readOnly("drive", cloud)
        assertEquals(writer.records(), viewer.records())

        writer.edit(Edit("progress", null))
        fault = PutFault.Interrupted
        try {
            writer.exchange("drive", cloud)
            fail("expected interruption")
        } catch (error: SyncFailure) {
            assertEquals(SyncError.OFFLINE, error.reason)
        }
        fault = PutFault.None
        writer = SnapshotDevice("writer", disk, b2 = true, maxDeltas = 1)
        writer.exchange("drive", cloud)
        assertEquals(listOf("tv-writer-3.json", "tv-writer-5.json"), cloud.listFiles().map { it.name })
        assertEquals(emptySet<String>(), viewer.readOnly("drive", cloud))
        assertEquals(writer.records(), viewer.records())
    }

    @Test fun `only changed registers are appended and compaction retains one fallback chain`() = runBlocking {
        val wire = SnapshotWire()
        val drive = FakeCloud()
        val second = FakeCloud()
        val disk = SnapshotDevice.Disk()
        var writer = SnapshotDevice("writer", disk, wire, b2 = true, maxDeltas = 2)
        writer.edit(Edit("unchanged", "keep"))
        for (number in 1..7) {
            if (number == 3) writer = SnapshotDevice("writer", disk, wire, b2 = true, maxDeltas = 2)
            writer.edit(Edit("progress", if (number == 2) null else "$number"))
            writer.exchange("drive", drive)
            writer.exchange("second", second)
            val full = number % 3 == 1
            val current = drive.listFiles().last()
            assertEquals("tv-writer-$number" + if (full) ".json" else ".delta.json", current.name)
            val records = checkNotNull(wire.decode(drive.get(current.id))).records
            assertEquals(if (full) setOf("progress", "unchanged") else setOf("progress"), records.map { it.key }.toSet())
            assertEquals(drive.listFiles().map { it.name }, second.listFiles().map { it.name })
        }
        assertEquals(listOf("tv-writer-4.json", "tv-writer-5.delta.json", "tv-writer-6.delta.json",
            "tv-writer-7.json"), drive.listFiles().map { it.name })
        val fresh = SnapshotDevice("fresh", b2 = true)
        assertEquals(emptySet<String>(), fresh.readOnly("drive", drive))
        assertEquals(writer.records(), fresh.records())
    }

    @Test fun `a hidden or corrupt delta leaves a partial chain and later versions still merge`() = runBlocking {
        var step = 0
        var fault: PutFault = PutFault.None
        val cloud = FakeCloud({ step }, { fault })
        val wire = SnapshotWire()
        val base = Register("base", JsonPrimitive("keep"), Version(1, "writer"))
        val hidden = Register("hidden", JsonPrimitive("late"), Version(2, "writer"))
        val deleted = Register("deleted", null, Version(3, "writer"))
        val missing = Register("missing", JsonPrimitive("repair"), Version(4, "writer"))
        val late = Register("late", JsonPrimitive("last"), Version(5, "writer"))
        suspend fun store(number: Long, vararg records: Register, delta: Boolean = true) {
            val file = DeviceSnapshot("writer", number, records.toList(), delta)
            cloud.put(file.name, wire.encode(file))
        }
        store(1, base, delta = false)
        fault = PutFault.Hidden(3)
        store(2, hidden)
        fault = PutFault.None
        store(3, deleted)
        val viewer = SnapshotDevice("viewer", b2 = true)
        assertEquals(setOf("writer"), viewer.readOnly("drive", cloud))
        assertEquals(mapOf("base" to base, "deleted" to deleted), viewer.records())
        step = 3
        assertEquals(emptySet<String>(), viewer.readOnly("drive", cloud))
        assertEquals(hidden, viewer.records()["hidden"])

        val damaged = DeviceSnapshot("writer", 4, listOf(missing), delta = true)
        cloud.put(damaged.name, wire.encode(damaged).decodeToString().replace("repair", "broken").encodeToByteArray())
        store(5, late)
        val fresh = SnapshotDevice("fresh", b2 = true)
        assertEquals(setOf("writer"), fresh.readOnly("drive", cloud))
        assertEquals(late, fresh.records()["late"])
        assertNull(fresh.records().getValue("deleted").value)
        assertNull(fresh.records()["missing"])
        store(6, base, hidden, deleted, missing, late, delta = false)
        assertEquals(emptySet<String>(), fresh.readOnly("drive", cloud))
        assertEquals(listOf(base, hidden, deleted, missing, late).associateBy { it.key }, fresh.records())
    }

    @Test fun `coverage suppresses receiver writes and is checked per key and cloud`() = runBlocking {
        val drive = FakeCloud()
        val second = FakeCloud()
        val writer = SnapshotDevice("writer", b2 = true)
        val viewer = SnapshotDevice("viewer", b2 = true)
        writer.edit(Edit("show", "watched"))
        writer.exchange("drive", drive)
        viewer.exchange("drive", drive)
        assertEquals(writer.records(), viewer.records())
        assertEquals(listOf("tv-writer-1.json"), drive.listFiles().map { it.name })

        viewer.exchange("second", second)
        assertEquals(1, second.size)
        val independent = SnapshotDevice("independent", b2 = true)
        independent.edit(Edit("other", null))
        independent.exchange("drive", drive)
        viewer.exchange("drive", drive)
        assertEquals(2, drive.size)
        viewer.exchange("second", second)
        val fresh = SnapshotDevice("fresh", b2 = true)
        fresh.readOnly("second", second)
        assertEquals(viewer.records(), fresh.records())
        assertEquals(setOf("show", "other"), fresh.records().keys)
    }
}
