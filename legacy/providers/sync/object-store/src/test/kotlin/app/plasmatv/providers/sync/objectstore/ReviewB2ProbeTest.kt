package app.plasmatv.providers.sync.objectstore

import app.plasmatv.core.sync.*
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.*
import org.junit.Test

class ReviewB2ProbeTest {
    private class Cloud : ObjectStorage {
        val files = linkedMapOf<String, Pair<String, ByteArray>>()
        val calls = mutableMapOf<String, Int>()
        private var sequence = 0
        private fun count(call: String) { calls[call] = (calls[call] ?: 0) + 1 }
        override suspend fun list() = listNamed().map { it.id }
        override suspend fun listNamed(): List<StoredObject> {
            count("LIST")
            return files.map { (id, file) -> StoredObject(id, file.first) }
        }
        override suspend fun get(id: String): ByteArray {
            count("GET")
            return files[id]?.second ?: throw SyncFailure(SyncError.BOOTSTRAP_REQUIRED)
        }
        override suspend fun put(name: String, bytes: ByteArray): String {
            count("PUT")
            return "file${++sequence}".also { files[it] = name to bytes }
        }
        override suspend fun delete(id: String) { count("DELETE"); files.remove(id) }
    }

    private class Disk : CloudRegisterPort {
        val values = mutableMapOf<CloudRegisterKey, CloudRegister>()
        var state = CloudWriterState()
        override suspend fun merge(records: Collection<CloudRegister>) {
            records.forEach { record ->
                if (values[record.key]?.let { it.version >= record.version } != true) values[record.key] = record
            }
        }
        override suspend fun records(visible: Map<CloudRegisterKey, CloudRegister>) = values.values.toList()
        override suspend fun writer() = state
        override suspend fun reserve(expected: CloudWriterState, visibleNumber: Long): Long {
            check(state == expected)
            state = state.copy(reserved = maxOf(state.reserved, visibleNumber) + 1)
            return state.reserved
        }
        override suspend fun verify(expectedNumber: Long, state: CloudWriterState) {
            check(this.state.reserved == expectedNumber)
            this.state = state
        }
        suspend fun edit(key: String, time: Long) {
            val address = Address("favorites", key)
            val stamp = Stamp(time, "a")
            val event = Event("a-$time", "", address, Stamp(Long.MIN_VALUE, ""), stamp, value = JsonPrimitive(key))
            merge(listOf(CloudRegister(address, event.sectionVersion, stamp, event)))
        }
        fun keys() = values.values.map { it.address.entity }.toSet()
    }

    @Test fun `a writer with unknown local state recovers above its visible chain`() = runTest {
        val cloud = Cloud()
        val local = Disk()
        val writer = CloudPublications("group", "a", cloud, local, maxDeltas = 2)
        for (i in 1L..7) {
            local.edit("$i", i)
            assertEquals(1, writer.exchange().uploaded)
        }
        // Same device ID and registers, writer state of a new route key (new OAuth credentialId).
        local.state = CloudWriterState()
        val relogged = CloudPublications("group", "a", cloud, local, maxDeltas = 2)
        local.edit("x", 100)
        assertEquals(1, relogged.exchange().uploaded)
        assertEquals(8L, local.state.verified)
        val reader = Disk()
        val seen = CloudPublications("group", "b", cloud, reader).exchange(readOnly = true)
        assertTrue(seen.incomplete.isEmpty())
        assertTrue("x" in reader.keys())
        repeat(3) { assertEquals(0, relogged.exchange().uploaded) }
    }

    @Test fun `rotation deletes retired files without downloading them`() = runTest {
        val cloud = Cloud()
        val local = Disk()
        val writer = CloudPublications("group", "a", cloud, local)
        for (i in 1L..34) {
            local.edit("$i", i)
            assertEquals(1, writer.exchange().uploaded)
        }
        cloud.calls.clear()
        local.edit("35", 35)
        assertEquals(1, writer.exchange().uploaded)
        assertEquals(35L, local.state.full)
        assertEquals(mapOf("LIST" to 1, "GET" to 1, "PUT" to 1, "DELETE" to 17), cloud.calls.toMap())
        assertEquals(listOf(0x1f, 0x8b), cloud.files.values.last().second.take(2).map { it.toInt() and 0xff })
    }
}
