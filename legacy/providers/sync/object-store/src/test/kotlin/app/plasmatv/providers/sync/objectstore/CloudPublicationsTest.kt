package app.plasmatv.providers.sync.objectstore

import app.plasmatv.core.sync.*
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.*
import org.junit.Test
import java.util.Base64
import kotlin.random.Random

class CloudPublicationsTest {
    private class Cloud : ObjectStorage {
        val files = linkedMapOf<String, Pair<String, ByteArray>>()
        val hidden = mutableSetOf<String>()
        var loseResponse = false
        var conflicts = 0
        val attempts = mutableListOf<String>()
        private var sequence = 0
        override suspend fun list() = listNamed().map { it.id }
        override suspend fun listNamed() = files.filterKeys { it !in hidden }.map { (id, file) -> StoredObject(id, file.first) }
        override suspend fun get(id: String) = files[id]?.second ?: throw SyncFailure(SyncError.BOOTSTRAP_REQUIRED)
        override suspend fun put(name: String, bytes: ByteArray): String {
            attempts += name
            if (conflicts > 0) {
                conflicts--
                // The reserved name exists, but its data differs from the intended publication.
                files["file${++sequence}"] = name to byteArrayOf(8)
                throw ObjectWriteConflict()
            }
            val id = "file${++sequence}"
            files[id] = name to bytes
            if (loseResponse) {
                loseResponse = false
                throw SyncFailure(SyncError.OFFLINE)
            }
            return id
        }
        override suspend fun delete(id: String) { files.remove(id) }
        fun id(name: String) = files.entries.single { it.value.first == name }.key
    }

    private class Disk : CloudRegisterPort {
        val values = mutableMapOf<CloudRegisterKey, CloudRegister>()
        var state = CloudWriterState()
        var interrupt = false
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
            if (interrupt) {
                interrupt = false
                throw SyncFailure(SyncError.OFFLINE)
            }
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
    }

    @Test fun `a visible suffix merges but never conceals a hidden delta`() = runTest {
        val cloud = Cloud()
        val local = Disk()
        val writer = CloudPublications("group", "a", cloud, local)
        for (i in 1L..3) {
            local.edit("$i", i)
            assertEquals(1, writer.exchange().uploaded)
        }
        val hidden = cloud.id("tv-a-2-delta")
        cloud.hidden += hidden
        val fresh = Disk()
        val reader = CloudPublications("group", "b", cloud, fresh)
        assertEquals(setOf("a"), reader.exchange(readOnly = true).incomplete)
        assertEquals(setOf("1", "3"), fresh.values.values.map { it.address.entity }.toSet())
        cloud.hidden.clear()
        assertTrue(reader.exchange(readOnly = true).incomplete.isEmpty())
        assertEquals(local.values, fresh.values)
    }

    @Test fun `damaged delta is repaired by a new full publication`() = runTest {
        val cloud = Cloud()
        val local = Disk()
        val writer = CloudPublications("group", "a", cloud, local)
        local.edit("1", 1); writer.exchange()
        local.edit("2", 2); writer.exchange()
        val damage = cloud.id("tv-a-2-delta")
        cloud.files[damage] = "tv-a-2-delta" to byteArrayOf(1, 2, 3)
        val fresh = Disk()
        val reader = CloudPublications("group", "b", cloud, fresh)
        assertEquals(setOf("a"), reader.exchange(readOnly = true).incomplete)
        CloudPublications("group", "a", cloud, local).exchange()
        cloud.id("tv-a-3-full")
        assertTrue(reader.exchange(readOnly = true).incomplete.isEmpty())
        assertEquals(local.values, fresh.values)
    }

    @Test fun `interruption after reserving leaves a durable gap and forces a full publication`() = runTest {
        val cloud = Cloud()
        val local = Disk()
        val writer = CloudPublications("group", "a", cloud, local)
        local.edit("1", 1); writer.exchange()
        local.edit("2", 2); local.interrupt = true
        offline { writer.exchange() }
        assertEquals(2L, local.state.reserved)
        assertEquals(1L, local.state.verified)
        CloudPublications("group", "a", cloud, local).exchange()
        cloud.id("tv-a-3-full")
    }

    @Test fun `lost PUT response is never confirmed and reinstall recovers from verified files`() = runTest {
        val cloud = Cloud()
        val local = Disk()
        val writer = CloudPublications("group", "a", cloud, local)
        local.edit("1", 1); writer.exchange()
        local.edit("2", 2); cloud.loseResponse = true
        offline { writer.exchange() }
        assertEquals(1L, local.state.verified)
        local.edit("3", 3)
        CloudPublications("group", "a", cloud, local).exchange()
        cloud.id("tv-a-3-full")
        val fresh = Disk()
        assertEquals(0, CloudPublications("group", "new-device", cloud, fresh).exchange().uploaded)
        assertEquals(local.values, fresh.values)
    }

    @Test fun `a fresh reader can recover the reserved full snapshot while the latest is hidden`() = runTest {
        val cloud = Cloud()
        val local = Disk()
        val writer = CloudPublications("group", "a", cloud, local, maxDeltas = 1)
        for (i in 1L..5) {
            local.edit("$i", i)
            writer.exchange()
        }
        assertFalse(cloud.files.values.any { it.first == "tv-a-1-full" })
        cloud.hidden += cloud.id("tv-a-5-full")
        val reader = Disk()
        val result = CloudPublications("group", "b", cloud, reader).exchange(readOnly = true)
        assertTrue(result.incomplete.isEmpty())
        assertEquals(setOf("1", "2", "3", "4"), reader.values.values.map { it.address.entity }.toSet())
    }

    @Test fun `coverage from a second cloud cannot suppress a publication to the first`() = runTest {
        val first = Cloud()
        val second = Cloud()
        val local = Disk()
        local.edit("1", 1)
        val replica = Disk()
        CloudPublications("group", "a", second, local).exchange()
        assertEquals(0, CloudPublications("group", "b", second, replica).exchange().uploaded)
        val firstWriter = replica.forRoute()
        assertEquals(1, CloudPublications("group", "b", first, firstWriter).exchange().uploaded)
        assertEquals(local.values, replica.values)
        first.id("tv-b-1-full")
    }

    @Test fun `multipart publication can be read and a missing part leaves a partial chain`() = runTest {
        val cloud = Cloud()
        val address = Address("favorites", "large")
        val stamp = Stamp(1, "a")
        val value = JsonPrimitive(Base64.getEncoder().encodeToString(Random(17).nextBytes(1_200_000)))
        val event = Event("large", "", address, Stamp(Long.MIN_VALUE, ""), stamp, value = value)
        val register = CloudRegister(address, event.sectionVersion, stamp, event)
        val publication = CloudPublication("group", "a", 1, false, listOf(register))
        val id = CloudFileWire.write(cloud, publication)
        assertEquals(3, cloud.files.size)
        assertEquals(publication, CloudFileWire.read(cloud, id))
        cloud.delete(cloud.files.entries.first { it.value.first == "tv-a-1-full-part" }.key)
        val reader = Disk()
        assertEquals(setOf("a"), CloudPublications("group", "b", cloud, reader).exchange(readOnly = true).incomplete)
        assertTrue(reader.values.isEmpty())
    }

    @Test fun `a mismatched conflict advances to a new full publication`() = runTest {
        val cloud = Cloud()
        val local = Disk()
        val writer = CloudPublications("group", "a", cloud, local)
        local.edit("1", 1)
        writer.exchange()
        local.edit("2", 2)
        cloud.conflicts = 1
        assertEquals(1, writer.exchange().uploaded)
        assertEquals(listOf("tv-a-1-full", "tv-a-2-delta", "tv-a-3-full"), cloud.attempts)
        assertEquals(3L, local.state.verified)
        val fresh = Disk()
        assertTrue(CloudPublications("group", "b", cloud, fresh).exchange(readOnly = true).incomplete.isEmpty())
        assertEquals(local.values, fresh.values)
    }

    @Test fun `persistent conflicts stop after one new number`() = runTest {
        val cloud = Cloud()
        val local = Disk()
        local.edit("1", 1)
        cloud.conflicts = 3
        try {
            CloudPublications("group", "a", cloud, local).exchange()
            fail("expected a bounded conflict")
        } catch (failure: SyncFailure) {
            assertEquals(SyncError.INVALID_DATA, failure.reason)
        }
        assertEquals(listOf("tv-a-1-full", "tv-a-2-full"), cloud.attempts)
        assertEquals(0L, local.state.verified)
    }

    @Test fun `Drive duplicates converge across list orders and are removed only by their owner`() = runTest {
        val cloud = Cloud()
        val local = Disk()
        val writer = CloudPublications("group", "a", cloud, local, maxDeltas = 1)
        local.edit("base", 1)
        writer.exchange()
        val full = cloud.id("tv-a-1-full")
        local.edit("delta", 2)
        writer.exchange()
        val delta = cloud.id("tv-a-2-delta")

        val other = Disk().also { it.edit("other-copy", 3) }
        val altFull = CloudFileWire.write(cloud, CloudPublication("group", "a", 1, false, other.values.values.toList()))
        val altDelta = CloudFileWire.write(cloud, CloudPublication("group", "a", 2, true, other.values.values.toList()))
        val corrupt = "0-corrupt"
        cloud.files[corrupt] = "tv-a-1-full" to byteArrayOf(8)
        val foreign = CloudPublication("group", "b", 1, false, emptyList())
        val foreignCopies = List(2) { CloudFileWire.write(cloud, foreign) }

        val listed = cloud.listNamed()
        for (order in listOf(listed, listed.reversed())) {
            val reader = Disk()
            val result = CloudPublications("group", "reader", cloud, reader).exchange(readOnly = true, listing = order)
            assertTrue(result.incomplete.isEmpty())
            assertEquals(3, result.downloaded)
            assertEquals(local.values, reader.values)
        }

        local.edit("next-full", 4)
        assertEquals(1, writer.exchange().uploaded)
        assertEquals((listOf(full, delta, cloud.id("tv-a-3-full")) + foreignCopies).toSet(), cloud.files.keys)
        assertTrue(listOf(altFull, altDelta, corrupt).none { it in cloud.files })

        // The selected copies remain a readable fallback while the latest full snapshot is hidden.
        cloud.hidden += cloud.id("tv-a-3-full")
        val fallback = Disk()
        assertTrue(CloudPublications("group", "reader", cloud, fallback).exchange(readOnly = true).incomplete.isEmpty())
        assertEquals(setOf("base", "delta"), fallback.values.values.map { it.address.entity }.toSet())
    }

    private fun Disk.forRoute(): CloudRegisterPort {
        val registers = this
        val writer = Disk()
        return object : CloudRegisterPort by writer {
            override suspend fun records(visible: Map<CloudRegisterKey, CloudRegister>) = registers.records(visible)
            override suspend fun merge(records: Collection<CloudRegister>) = registers.merge(records)
        }
    }

    private suspend fun offline(block: suspend () -> Unit) {
        try {
            block()
            fail("expected an interrupted write")
        } catch (failure: SyncFailure) {
            assertEquals(SyncError.OFFLINE, failure.reason)
        }
    }
}
