package app.plasmatv.core.sync

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class DeviceSpeedSyncTest {
    private class MemoryStore(device: String, group: String = "group-1", generation: String = "gen-0") : SyncStore {
        var state = SyncState(group, device, generation)
        override suspend fun <T> transaction(block: (SyncState) -> T): T {
            val copy = syncJson.decodeFromString(
                SyncState.serializer(),
                syncJson.encodeToString(SyncState.serializer(), state),
            )
            val result = block(copy)
            state = copy
            return result
        }
    }

    private fun speedPayload(vararg samples: Pair<Double, String>) = buildJsonObject {
        put("v", 1)
        putJsonArray("samples") {
            for ((mbps, net) in samples) {
                addJsonObject {
                    put("mbps", mbps)
                    put("net", net)
                }
            }
        }
    }

    private val tv1Key = "0123456789abcdef0123456789abcdef"
    private val tv2Key = "fedcba9876543210fedcba9876543210"

    @Test fun sharedSchemaValidatesDeviceSpeedRegisterStrictly() {
        fun ev(entity: String, action: String = "put", field: String = "", source: String = "") =
            Event("e1", "g0", Address(DEVICE_SPEED_SECTION, entity, field, source), Stamp(0, ""), Stamp(1, "d"), action)

        assertTrue(SharedSchema.supports(ev(tv1Key, "put")))
        assertTrue(SharedSchema.supports(ev(tv1Key, "delete")))
        assertFalse("clear must not wipe all TVs", SharedSchema.supports(ev(tv1Key, "clear")))
        assertFalse("plaintext device name must be rejected", SharedSchema.supports(ev("Living Room TV")))
        assertFalse("uppercase hex rejected", SharedSchema.supports(ev(tv1Key.uppercase())))
        assertFalse("short key rejected", SharedSchema.supports(ev("0123456789abcdef")))
        assertFalse("non-empty field rejected", SharedSchema.supports(ev(tv1Key, field = "wifi")))
        assertFalse("non-empty source rejected", SharedSchema.supports(ev(tv1Key, source = "eth")))
    }

    @Test fun mergeFollowsTimestampAndDeviceIdAndKeepsOtherTvsSeparate() = runBlocking {
        val a = MemoryStore("tv-a")
        val b = MemoryStore("tv-b")
        val ca = SyncCore(a, clock = { 100L })
        val cb = SyncCore(b, clock = { 100L })

        val addr1 = Address(DEVICE_SPEED_SECTION, tv1Key)
        val addr2 = Address(DEVICE_SPEED_SECTION, tv2Key)
        val v1Old = speedPayload(25.0 to "wifi", 30.0 to "wifi")
        val v1New = speedPayload(40.0 to "wifi", 45.0 to "wifi")
        val v2 = speedPayload(90.0 to "ethernet", 95.0 to "ethernet")

        // Same timestamp: device "tv-b" > "tv-a" lexicographically wins on addr1.
        ca.change(addr1, v1Old)
        cb.change(addr1, v1New)
        cb.change(addr2, v2)

        val pA = ca.packet("sync")
        val pB = cb.packet("sync")
        ca.receive(pB)
        cb.receive(pA)

        val recA = a.state.records.associate { it.address to it.value }
        val recB = b.state.records.associate { it.address to it.value }
        assertEquals(recA, recB)
        assertEquals(v1New, recA[addr1])
        assertEquals(v2, recA[addr2])

        // Newer timestamp from tv-a overrides tv-b.
        val v1Latest = speedPayload(55.0 to "wifi", 60.0 to "wifi")
        SyncCore(a, clock = { 200L }).change(addr1, v1Latest)
        cb.receive(ca.packet("sync-2"))
        assertEquals(v1Latest, b.state.records.first { it.address == addr1 }.value)
    }

    @Test fun oldClientHoldsUnknownDeviceSpeedInPendingThenReplaysAfterUpgrade() = runBlocking {
        val oldSchema = Schema { event ->
            event.address.section != DEVICE_SPEED_SECTION && SharedSchema.supports(event)
        }
        val senderStore = MemoryStore("tv-new")
        val oldStore = MemoryStore("tv-old")
        val sender = SyncCore(senderStore, SharedSchema, clock = { 10L })
        val oldClient = SyncCore(oldStore, oldSchema, clock = { 20L })

        val speedAddr = Address(DEVICE_SPEED_SECTION, tv1Key)
        val favAddr = Address("favorites", "tmdb:movie:42")
        val payload = speedPayload(32.5 to "wifi", 35.0 to "wifi")

        val speedEvent = sender.change(speedAddr, payload)
        val favEvent = sender.change(favAddr, JsonPrimitive(true))

        val packet = sender.packet("cloud")
        val receipt = oldClient.receive(packet)

        // Old client receives both, applies favorite, keeps device-speed opaque in pending.
        assertEquals(setOf(speedEvent.id, favEvent.id), receipt.received)
        assertEquals(setOf(favEvent.id), receipt.applied)
        assertEquals(1, oldStore.state.records.size)
        assertEquals(favAddr, oldStore.state.records.single().address)
        assertEquals(setOf(speedEvent.id), oldStore.state.pending.keys)
        assertEquals(1, oldClient.snapshot().unapplied.size)

        // Snapshot with device-speed in records requires update on old client per contract.
        val newSnap = sender.snapshot()
        try {
            oldClient.replaceLocal(newSnap, oldClient.snapshot())
            fail("Expected UPDATE_REQUIRED for unknown record in snapshot")
        } catch (e: SyncFailure) {
            assertEquals(SyncError.UPDATE_REQUIRED, e.reason)
        }

        // After upgrading to SharedSchema, replayUnknown applies the pending device-speed event.
        val upgraded = SyncCore(oldStore, SharedSchema, clock = { 30L })
        assertEquals(1, upgraded.replayUnknown())
        assertTrue(oldStore.state.pending.isEmpty())
        assertEquals(payload, oldStore.state.records.first { it.address == speedAddr }.value)
    }

    @Test fun factoryResetWithNewDeviceIdRecoversOwnSummaryByFingerprint() = runBlocking {
        val beforeReset = MemoryStore("device-uuid-before-reset")
        val afterReset = MemoryStore("device-uuid-after-reset", group = "fresh-group", generation = "fresh-gen")
        val addr = Address(DEVICE_SPEED_SECTION, tv1Key)
        val saved = speedPayload(44.0 to "ethernet", 48.5 to "ethernet", 46.0 to "ethernet")

        val coreBefore = SyncCore(beforeReset, clock = { 500L })
        coreBefore.change(addr, saved)
        val cloudSnapshot = coreBefore.snapshot()

        // After factory reset, TV has a brand new deviceId and joins the cloud group.
        val coreAfter = SyncCore(afterReset, clock = { 600L })
        coreAfter.joinRemoteGroup(cloudSnapshot, coreAfter.snapshot())

        assertEquals("device-uuid-after-reset", afterReset.state.device)
        assertEquals(saved, coreAfter.nonProgressRecords().first { it.address == addr }.value)

        // Subsequent session update from the reset TV advances version and syncs cleanly.
        val updated = speedPayload(44.0 to "ethernet", 48.5 to "ethernet", 46.0 to "ethernet", 52.0 to "ethernet")
        val nextEvent = coreAfter.change(addr, updated)
        assertTrue(nextEvent.changed.timeMs > 500L)
        assertEquals("device-uuid-after-reset", nextEvent.changed.device)
    }

    @Test fun b2CloudRegistersKeepUnknownDeviceSpeedOpaqueOnOldClientUntilUpgrade() = runBlocking {
        val oldSchema = Schema { event ->
            event.address.section != DEVICE_SPEED_SECTION && SharedSchema.supports(event)
        }
        val senderStore = MemoryStore("tv-new")
        val oldStore = MemoryStore("tv-old")
        val sender = SyncCore(senderStore, SharedSchema, clock = { 100L })
        val oldClient = SyncCore(oldStore, oldSchema, clock = { 200L })

        val addr = Address(DEVICE_SPEED_SECTION, tv1Key)
        val payload = speedPayload(38.0 to "wifi", 41.0 to "wifi")
        sender.change(addr, payload)

        val exported = sender.cloudPort("drive").records(emptyMap())
        oldClient.cloudPort("drive").merge(exported)

        assertTrue("old client must not apply unknown device-speed", oldStore.state.records.isEmpty())
        assertEquals("old client holds device-speed in pending", 1, oldStore.state.pending.size)

        val upgraded = SyncCore(oldStore, SharedSchema, clock = { 300L })
        assertEquals(1, upgraded.replayUnknown())
        assertEquals(payload, oldStore.state.records.first { it.address == addr }.value)
    }
}
