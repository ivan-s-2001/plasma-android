package app.plasmatv.providers.sync.googledrive.sim

import app.plasmatv.core.sync.SyncError
import app.plasmatv.core.sync.SyncFailure
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.*
import org.junit.Test

class SnapshotProtocolTest {
    @Test fun `the highest valid file per TV wins including tombstones and later puts`() = runBlocking {
        val wire = SnapshotWire()
        val cloud = FakeCloud()
        val old = Register("show", JsonPrimitive("old"), Version(4, "old"))
        val deleted = Register("show", null, Version(4, "writer"))
        suspend fun store(file: DeviceSnapshot) = cloud.put(file.name, wire.encode(file))
        store(DeviceSnapshot("old", 1, listOf(old)))
        store(DeviceSnapshot("writer", 1, listOf(old)))
        val winner = DeviceSnapshot("writer", 2, listOf(deleted))
        store(winner)
        store(winner)
        val corrupt = wire.encode(DeviceSnapshot("writer", 3, listOf(old)))
            .decodeToString().replace("\"old\"", "\"bad\"").encodeToByteArray()
        cloud.put("tv-writer-3.json", corrupt)

        val device = SnapshotDevice("viewer")
        device.exchange("drive", cloud)
        assertEquals(deleted, device.records().getValue("show"))
        device.edit(Edit("show", "again"))
        val added = Register("show", JsonPrimitive("again"), Version(5, "viewer"))
        assertEquals(added, device.records().getValue("show"))
        device.exchange("drive", cloud)
        val newcomer = SnapshotDevice("new")
        newcomer.exchange("drive", cloud)
        assertEquals(added, newcomer.records().getValue("show"))
    }

    @Test fun `a failed readback and a lost reply leave old files and cannot reuse numbers after restart`() = runBlocking {
        var failGet = false
        var fault: PutFault = PutFault.None
        val cloud = FakeCloud(fault = { fault }, after = { op, id ->
            if (op == Operation.GET && id == "file-3" && failGet) throw SyncFailure(SyncError.TIMEOUT)
        })
        val disk = SnapshotDevice.Disk()
        var device = SnapshotDevice("writer", disk)
        device.edit(Edit("show", "a"))
        device.exchange("drive", cloud)
        device.edit(Edit("show", "b"))
        device.exchange("drive", cloud)
        device.edit(Edit("show", null))
        failGet = true
        expectTimeout { device.exchange("drive", cloud) }
        assertEquals(3, cloud.size)

        failGet = false
        fault = PutFault.LostReply
        device = SnapshotDevice("writer", disk)
        expectTimeout { device.exchange("drive", cloud) }
        assertEquals(4, cloud.size)

        fault = PutFault.None
        device = SnapshotDevice("writer", disk)
        device.exchange("drive", cloud)
        assertEquals(listOf("tv-writer-4.json", "tv-writer-5.json"), cloud.listFiles().map { it.name })
        val newcomer = SnapshotDevice("new")
        newcomer.exchange("drive", cloud)
        assertEquals(Version(3, "writer"), newcomer.records().getValue("show").version)
        assertNull(newcomer.records().getValue("show").value)
    }

    private suspend fun expectTimeout(block: suspend () -> Unit) {
        try {
            block()
            fail("expected timeout")
        } catch (e: SyncFailure) {
            assertEquals(SyncError.TIMEOUT, e.reason)
        }
    }

    @Test fun `retirement requires a verified covering snapshot on each cloud`() = runBlocking {
        val drive = FakeCloud()
        val secondCloud = FakeCloud()
        val old = SnapshotDevice("old")
        val replacement = SnapshotDevice("new")
        old.edit(Edit("show", "a"))
        old.exchange("drive", drive)
        old.edit(Edit("show", null))
        old.exchange("drive", drive)
        old.exchange("onedrive", secondCloud)

        replacement.collectRetired("drive", drive, setOf("old"))
        assertEquals(2, drive.size)
        replacement.exchange("drive", drive)
        replacement.collectRetired("drive", drive, emptySet()) // Offline without retirement.
        assertEquals(3, drive.size)
        replacement.collectRetired("drive", drive, setOf("old"))
        assertTrue(drive.listFiles().all { it.name.startsWith("tv-new-") })
        assertEquals(1, drive.size)
        replacement.collectRetired("onedrive", secondCloud, setOf("old"))
        assertTrue(secondCloud.listFiles().single().name.startsWith("tv-old-"))
        replacement.exchange("onedrive", secondCloud)
        replacement.collectRetired("onedrive", secondCloud, setOf("old"))
        assertTrue(secondCloud.listFiles().single().name.startsWith("tv-new-"))

        val fresh = SnapshotDevice("fresh")
        fresh.exchange("onedrive", secondCloud)
        assertNull(fresh.records().getValue("show").value)
        assertEquals(Version(2, "old"), fresh.records().getValue("show").version)
    }

    @Test fun `a late visible orphan file is retained until its versions are covered`() = runBlocking {
        var step = 0
        var fault: PutFault = PutFault.None
        val cloud = FakeCloud({ step }, { fault })
        val old = SnapshotDevice("old")
        val replacement = SnapshotDevice("new")
        old.edit(Edit("show", "a"))
        old.exchange("drive", cloud)
        old.edit(Edit("show", null))
        fault = PutFault.Hidden(3)
        old.exchange("drive", cloud)

        fault = PutFault.None
        replacement.exchange("drive", cloud)
        val retired = setOf("old")
        assertEquals(1, replacement.collectRetired("drive", cloud, retired))
        step = 3
        assertEquals(0, replacement.collectRetired("drive", cloud, retired))
        assertTrue(cloud.listFiles().any { it.name == "tv-old-2.json" })
        replacement.exchange("drive", cloud)
        assertEquals(1, replacement.collectRetired("drive", cloud, retired))
        assertNull(replacement.records().getValue("show").value)
    }
}
