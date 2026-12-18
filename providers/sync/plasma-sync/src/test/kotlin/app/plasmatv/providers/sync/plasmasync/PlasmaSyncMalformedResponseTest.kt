package app.plasmatv.providers.sync.plasmasync

import app.plasmatv.core.sync.*
import java.util.UUID
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.fail
import org.junit.Test

/**
 * REV-PS-T1 review proof (red by design, separate commit): a spec-shaped but structurally
 * malformed 200 response (Head without the required `ancestors` field) must map to
 * SyncFailure(INVALID_DATA) per docs/research/plasma-sync-server.md §3.3, as every other
 * malformed field in this module does. Instead `head.jsonObject.getValue("ancestors")`
 * throws NoSuchElementException, which exchangeError rethrows ("programmer errors") and no
 * handler catches: the SyncScheduler worker dies on appScope (no CoroutineExceptionHandler).
 * This test fails until the provider validates the field; see docs/agents/reviews/REV-PS-T1.md.
 */
class PlasmaSyncMalformedResponseTest {
    @Test fun headWithoutAncestorsFailsAsInvalidData() = runBlocking {
        MockWebServer().use { server ->
            server.start()
            server.enqueue(MockResponse.Builder().body(
                """{"server":"plasma-sync","version":"1","protocols":[1],"serverId":"s","limits":{}}""").build())
            server.enqueue(MockResponse.Builder().body(
                """{"serverId":"s","revision":"3","head":{"group":"g","generation":"gen1","parent":null,"staging":"st","blockCount":2}}""").build())
            val dataset = PlasmaSyncDataset(
                PlasmaSyncClient(OkHttpClient(), server.url("/").toString(), { UUID.randomUUID().toString() }),
                "s", MemoryPacketCursorStore())
            try {
                dataset.inspect()
                fail("expected SyncFailure(INVALID_DATA) for a Head without ancestors")
            } catch (e: SyncFailure) {
                assertEquals(SyncError.INVALID_DATA, e.reason)
            }
        }
    }
}