package app.plasmatv.core.sync

import app.plasmatv.sync.testing.TestDevice
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.*
import org.junit.Test
import kotlin.io.path.createTempDirectory

/**
 * REV-SWITCH-PROMPT reviewer probe: «keep this TV's data» on Plasma Sync with a connected neighbor,
 * the process dies at the server commit (the intent with deferred neighbors is already durable),
 * the app restarts and the neighbor restores BEFORE Plasma Sync. Real SyncCore, RouteConnection,
 * SyncRuntime and file store (TestDevice.reopen); storages are in memory.
 */
class ReviewSwitchRestartProbeTest {
    private class Memory : SyncDestination {
        var cut: RemoteCut? = null
        private var blocks = listOf<ByteArray>()
        private val staged = mutableMapOf<String, Pair<RemoteCut, List<ByteArray>>>()
        private var stages = 0
        @Volatile var failCommit: SyncError? = null
        var commits = 0

        suspend fun serve(snapshot: Snapshot) {
            blocks = SnapshotBlocks.write(snapshot) { it }
            cut = RemoteCut(snapshot.group, snapshot.generation, snapshot.parent, blocks.size, emptySet(), "v0", "seed")
        }
        override suspend fun inspect() = cut
        override suspend fun block(cut: RemoteCut, index: Int) = blocks[index]
        override suspend fun readPackets(cut: RemoteCut, progress: suspend (Int, Int?) -> Unit, receive: suspend (ByteArray) -> Unit) = Unit
        override suspend fun stage(publication: Publication, progress: suspend (Int, Int?) -> Unit): String {
            val written = mutableListOf<ByteArray>()
            publication.writeBlocks { written += it }
            val id = "staged-${++stages}"
            staged[id] = RemoteCut(publication.group, publication.generation, publication.parent, written.size,
                emptySet(), "v$stages", id) to written
            return id
        }
        override suspend fun commit(expectedVersion: String?, staged: String) {
            commits++
            failCommit?.let { throw SyncFailure(it) }
            val (head, written) = this.staged.getValue(staged)
            cut = head; blocks = written
        }
        override fun connect(routeId: String, port: SyncRoutePort, wake: () -> Unit) = object : SyncProvider {
            override val id = routeId
            override suspend fun exchange() = ExchangeResult(id, DeliveryScope.STORAGE, 0, 0)
        }
    }

    private class Seed : SyncStore {
        private val state = SyncState("server-home", "server-device", "server-gen")
        override suspend fun <T> transaction(block: (SyncState) -> T): T = synchronized(state) { block(state) }
    }

    @Test fun `probe a kill at the plasma commit finishes the switch and migrates a restored neighbor`() = runBlocking {
        val directory = createTempDirectory("rev-switch").toFile()
        val oneDrive = Memory()
        val plasma = Memory()
        val firstScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val first = TestDevice(firstScope, directory, "tv-home")
        first.core.change(Address("favorites", "local-title"), JsonPrimitive(true))
        assertNull("an empty neighbor links silently", first.open("onedrive", "od", oneDrive).connect())
        val seed = SyncCore(Seed(), clock = { 50 })
        seed.change(Address("favorites", "server-title"), JsonPrimitive(true))
        plasma.serve(seed.snapshot())
        val route = first.open("plasma-sync", "ps", plasma)
        val choice = requireNotNull(route.connect())
        plasma.failCommit = SyncError.OFFLINE // the process dies at the server commit
        val failure = runCatching { route.confirm(choice, useRemote = false) }.exceptionOrNull()
        val beforeKill = first.runtime.migration.value
        first.runtime.shutdown(); firstScope.cancel()

        val secondScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val second = first.reopen(secondScope)
        try {
            assertTrue(second.open("onedrive", "od", oneDrive).restore())
            plasma.failCommit = null
            val restored = second.open("plasma-sync", "ps", plasma)
            val restoredLinked = restored.restore()
            val settled = withTimeoutOrNull(10_000) {
                while (second.runtime.migration.value.isNotEmpty() ||
                    oneDrive.cut?.generation != second.core.datasetIdentity().second) delay(20)
                true
            } ?: false
            val titles = second.core.snapshot().records.map { it.address.entity }
            println("PROBE kill failure=${(failure as? SyncFailure)?.reason} beforeKill=$beforeKill restored=$restoredLinked" +
                " migration=${second.runtime.migration.value} settled=$settled local=${second.core.datasetIdentity()}" +
                " plasma=${plasma.cut?.group}/${plasma.cut?.generation} onedrive=${oneDrive.cut?.group}/${oneDrive.cut?.generation}" +
                " titles=$titles commits=${plasma.commits}")
            assertEquals("the first commit was interrupted", SyncError.OFFLINE, (failure as? SyncFailure)?.reason)
            assertEquals("the neighbor is not held before the commit", emptyMap<String, MigrationState>(), beforeKill)
            assertTrue("Plasma Sync restores the link", restoredLinked)
            assertTrue("the neighbor reaches the new set after the restart", settled)
            val (group, generation) = second.core.datasetIdentity()
            assertEquals(group, plasma.cut?.group)
            assertEquals(generation, plasma.cut?.generation)
            assertEquals(group, oneDrive.cut?.group)
            assertEquals("the interrupted commit is retried once", 2, plasma.commits)
            assertTrue("local data survives", "local-title" in titles)
        } finally {
            second.runtime.shutdown(); secondScope.cancel()
            directory.deleteRecursively()
        }
    }
}
