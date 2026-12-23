package app.plasmatv.providers.sync.googledrive.sim

import app.plasmatv.core.sync.SyncError
import app.plasmatv.core.sync.SyncFailure
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class SimulationTest {
    @Test fun `cloud distinguishes committed writes from absent files and hides only listing`() = runBlocking {
        var step = 0
        val faults = ArrayDeque(listOf(PutFault.Denied, PutFault.Interrupted, PutFault.LostReply,
            PutFault.Hidden(3), PutFault.Duplicate))
        val cloud = FakeCloud({ step }, { faults.removeFirst() })
        val old = byteArrayOf(1)
        val new = byteArrayOf(2)
        suspend fun failingPut(expected: SyncError) {
            try {
                cloud.put("snapshot", old)
                fail("expected $expected")
            } catch (e: SyncFailure) {
                assertEquals(expected, e.reason)
            }
        }
        failingPut(SyncError.QUOTA)
        failingPut(SyncError.OFFLINE)
        assertTrue(cloud.list().isEmpty())
        failingPut(SyncError.TIMEOUT)
        val lostReply = cloud.list().single()
        assertArrayEquals(old, cloud.get(lostReply))
        val hidden = cloud.put("snapshot", new)
        assertEquals(listOf(lostReply), cloud.list())
        assertArrayEquals(new, cloud.get(hidden))
        step = 2
        assertEquals(listOf(lostReply), cloud.list())
        step = 3
        assertEquals(listOf(lostReply, hidden), cloud.list())
        cloud.put("snapshot", new)
        assertEquals(List(4) { "snapshot" }, cloud.listFiles().map { it.name })
        cloud.delete(lostReply)
        cloud.delete(lostReply)
        assertEquals(3, cloud.size)
    }

    @Test fun `oracle keeps deletions and sent edits across reinstall and allows loss only before first send`() {
        val oracle = Oracle()
        val original = SavedEdit(Edit("a", "one"), Version(1, "first"))
        val deletion = SavedEdit(Edit("a", null), Version(2, "second"))
        val offline = SavedEdit(Edit("b", "unsent"), Version(3, "second"))
        val replacement = SavedEdit(Edit("c", "again"), Version(1, "third"))
        for (edit in listOf(original, deletion, offline, replacement)) oracle.save(edit)
        oracle.sent(deletion.version)
        oracle.erase("second")
        assertEquals(mapOf("a" to deletion, "c" to replacement), oracle.expected())
        assertEquals(1, oracle.permittedLosses())
        val restored = SavedEdit(Edit("a", "two"), Version(3, "first"))
        oracle.save(restored)
        assertEquals(restored, oracle.expected()["a"])
    }

    @Test fun `the workload replays and covers clock reversal partition and put after delete`() = runBlocking {
        suspend fun replay(seed: Int): List<String> {
            val simulation = Simulation(seed)
            val steps = mutableListOf<String>()
            simulation.run(object : Simulation.System {
                override suspend fun edit(tv: Simulation.Tv, edit: Edit) {
                    steps += "edit ${tv.id} ${simulation.clock(tv)} $edit"
                }
                override suspend fun exchange(tv: Simulation.Tv, cloud: String) {
                    steps += "exchange ${tv.id} $cloud"
                }
                override suspend fun restart(tv: Simulation.Tv, reinstall: Boolean) {
                    steps += "restart ${tv.id} $reinstall"
                }
            })
            return steps
        }

        val first = replay(7)
        assertEquals(first, replay(7))
        assertNotEquals(first, replay(8))
        assertTrue(first.any { "restart" in it })
        assertTrue(first.windowed(2).any { (edit, next) -> edit.startsWith("edit") && next.startsWith("edit") })
        val edits = first.filter { it.startsWith("edit") }
        assertTrue(edits.groupBy { it.split(' ')[1] }.values.any { tv ->
            tv.map { it.split(' ')[2].toLong() }.zipWithNext().any { (a, b) -> b < a }
        })
        assertTrue(edits.groupBy { it.substringAfter("key=").substringBefore(",") }.values.any { key ->
            key.dropWhile { "value=null" !in it }.any { "value=value-" in it }
        })
    }
}
