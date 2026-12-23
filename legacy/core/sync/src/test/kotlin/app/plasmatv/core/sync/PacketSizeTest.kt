package app.plasmatv.core.sync

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.*
import org.junit.Test

class PacketSizeTest {
    @Test fun utf8ByteLimitSplitsPacketsWithoutDroppingAnySparseId() = runBlocking {
        val state = SyncState("g", "self", "generation")
        val store = object : SyncStore { override suspend fun <T> transaction(block: (SyncState) -> T): T = block(state) }
        val core = SyncCore(store)
        val events = (1..30).map { i -> Event("origin-${i * 11}", "generation", Address("future", "entity-$i"),
            Stamp(Long.MIN_VALUE, ""), Stamp(1, "origin"), value = JsonPrimitive("я".repeat(20_000))) }
        for (batch in events.chunked(10)) core.receive(Packet(group = "g", generation = "generation", events = batch))
        val delivered = mutableListOf<String>()
        var rounds = 0
        while (true) {
            val packet = core.packet("other-provider")
            if (packet.events.isEmpty()) break
            assertTrue(syncJson.encodeToString(Packet.serializer(), packet).toByteArray().size <= MAX_PACKET_BYTES)
            delivered += packet.events.map { it.id }
            core.acknowledge("other-provider", "generation", Receipt(packet.events.map { it.id }.toSet()))
            rounds++
        }
        assertTrue(rounds > 1)
        assertEquals(events.map { it.id }, delivered)
        assertEquals(events.size, core.snapshot().unapplied.size)
    }
}
