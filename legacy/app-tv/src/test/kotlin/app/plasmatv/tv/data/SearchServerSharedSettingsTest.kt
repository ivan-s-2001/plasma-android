package app.plasmatv.tv.data

import app.plasmatv.core.model.source.SearchMode
import app.plasmatv.core.model.source.SearchServerId
import app.plasmatv.core.model.source.SearchServerType.JACKETT
import app.plasmatv.core.sync.Event
import app.plasmatv.core.sync.Packet
import app.plasmatv.core.sync.Schema
import app.plasmatv.core.sync.SharedSchema
import app.plasmatv.core.sync.Stamp
import app.plasmatv.core.sync.SyncCore
import app.plasmatv.core.sync.SyncState
import app.plasmatv.core.sync.SyncStore
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SearchServerSharedSettingsTest {
    private val defaults = SearchServerSettings()

    @Test fun `shared record round trips order disabled and pinned without endpoint secrets`() {
        val own = ownServer(SearchServerId.own(), "https://user:0000@jackett.local:9117/?apikey=0000", JACKETT, "Own")
        val merged = defaults.prepend(listOf(own)).let { config ->
            config.copy(mode = SearchMode.Pinned(own.id),
                servers = config.servers.map { if (it.position == 1) it.copy(enabled = false) else it })
        }
        val wire = merged.toSharedValue()
        val ownRecord = wire.jsonObject.getValue("own").jsonArray.single().jsonObject
        assertEquals(setOf("id", "name", "url", "type"), ownRecord.keys)
        assertEquals(JsonPrimitive("https://jackett.local:9117"), ownRecord["url"])
        assertFalse(wire.toString().contains("0000@"))
        val decoded = sharedSearchServers(wire)
        assertEquals(merged.mode, decoded.mode)
        assertEquals(merged.servers.map { it.id to it.enabled }, decoded.servers.map { it.id to it.enabled })
    }

    @Test fun `old client retains search servers event opaque and replays it after upgrade`() = runTest {
        val state = SyncState(group = "group", device = "old", generation = "generation")
        val store = object : SyncStore {
            override suspend fun <T> transaction(block: (SyncState) -> T): T = block(state)
        }
        val event = Event("new-tv-event", state.generation, SEARCH_SERVERS_ADDRESS,
            Stamp(Long.MIN_VALUE, ""), Stamp(1, "new"), value = defaults.toSharedValue())
        val oldCore = SyncCore(store, Schema { it.address != SEARCH_SERVERS_ADDRESS && SharedSchema.supports(it) })
        val receipt = oldCore.receive(Packet(group = state.group, generation = state.generation, events = listOf(event)))
        assertEquals(setOf(event.id), receipt.received)
        assertTrue(receipt.applied.isEmpty())
        assertEquals(listOf(event), oldCore.snapshot().unapplied)
        val updated = SyncCore(store)
        assertEquals(1, updated.replayUnknown())
        assertEquals(listOf(event), updated.snapshot().records)
        assertTrue(updated.snapshot().unapplied.isEmpty())
    }
}
