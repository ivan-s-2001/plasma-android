package app.plasmatv.tv.data.sync

import app.plasmatv.core.sync.*
import app.plasmatv.providers.sync.googledrive.GoogleDriveProvider
import app.plasmatv.providers.sync.onedrive.OneDriveProvider
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.first
import okhttp3.OkHttpClient
import org.junit.Assert.*
import org.junit.Test

/**
 * BUG-CLOUD-HANG-2: a storage that stopped answering (the owner's Drive) must never queue another
 * provider's enrollment, a stuck route must turn into TIMEOUT instead of blocking silently, a long
 * counted download must show progress instead of a silent stall, and a fat packet journal must be
 * folded by a generation switch once the route links. Real runtime, route enrollment and providers;
 * storage I/O is faked at the destination boundary with a gate the test opens and closes.
 */
class CloudEnrollmentHangTest {
    private class MemoryStore(group: String) : SyncStore {
        private val state = SyncState(group, "fixture-device", "fixture-generation-$group")
        override suspend fun <T> transaction(block: (SyncState) -> T): T = synchronized(state) { block(state) }
    }

    /** Cloud storage whose inspect() waits until the test releases it and records what was linked. */
    private class ControlledStorage : SyncDestination {
        val entered = Channel<Unit>(Channel.UNLIMITED)
        private val permits = Channel<Unit>(Channel.UNLIMITED)
        @Volatile private var open = false
        var cut: RemoteCut? = null
        var packetBodies = listOf<ByteArray>()
        var packetDelayMs = 0L
        var parkDownload: kotlinx.coroutines.CompletableDeferred<Unit>? = null
        var parkReached: kotlinx.coroutines.CompletableDeferred<Unit>? = null
        var stagedCount = 0
        var committedVersions = mutableListOf<String?>()
        private var blocks = listOf<ByteArray>()
        private var staged: Pair<RemoteCut, List<ByteArray>>? = null

        /** Every current and future inspect() returns immediately. */
        fun release() { open = true }

        /** Hosts a snapshot as the visible cut with the given journal estimate. */
        suspend fun serve(snapshot: Snapshot, packetCount: Int, version: String = "fixture-version") {
            blocks = SnapshotBlocks.write(snapshot) { it }
            cut = RemoteCut(snapshot.group, snapshot.generation, snapshot.parent, blocks.size,
                emptySet(), version, "fixture-publication", packetCount)
        }

        override suspend fun inspect(): RemoteCut? {
            entered.trySend(Unit)
            if (!open) permits.receive()
            return cut
        }
        override suspend fun block(cut: RemoteCut, index: Int) = blocks[index]
        override suspend fun readPackets(cut: RemoteCut, progress: suspend (Int, Int?) -> Unit,
            receive: suspend (ByteArray) -> Unit) {
            parkDownload?.let { parkReached?.complete(Unit); it.await() }
            packetBodies.forEachIndexed { index, bytes ->
                receive(bytes); progress(index + 1, packetBodies.size)
                if (packetDelayMs > 0) kotlinx.coroutines.delay(packetDelayMs)
            }
        }
        override suspend fun stage(publication: Publication, progress: suspend (Int, Int?) -> Unit): String {
            stagedCount++
            val written = mutableListOf<ByteArray>()
            publication.writeBlocks { written += it; progress(written.size, null) }
            staged = RemoteCut(publication.group, publication.generation, publication.parent, written.size,
                emptySet(), "fixture-version", "staged-fixture") to written
            return "staged-fixture"
        }
        override suspend fun commit(expectedVersion: String?, staged: String) {
            committedVersions += expectedVersion
            val value = requireNotNull(this.staged)
            cut = value.first; blocks = value.second
        }
        override fun connect(routeId: String, port: SyncRoutePort, wake: () -> Unit) = object : SyncProvider {
            override val id = routeId
            override val requiresNetwork = false
            override suspend fun exchange() = ExchangeResult(id, DeliveryScope.STORAGE, 0, 0)
        }
    }

    private class Fixture(private val stallMs: Long) {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val core = SyncCore(MemoryStore("fixture-local"))
        val runtime = SyncRuntime(scope, core, object : SyncRuntimeStore {
            override val revisions = kotlinx.coroutines.flow.emptyFlow<Pair<Long, Long>>()
            override suspend fun loadStatus() = emptyMap<String, ProviderStatus>()
            override suspend fun saveStatus(state: Map<String, ProviderStatus>) = Unit
        })
        val drive = ControlledStorage()
        val oneDriveStorage = ControlledStorage().apply { release() }
        private val links = mutableMapOf<String, String>()
        private val http = OkHttpClient()
        private val connections = SyncConnections(runtime, object : ProviderLinkStore {
            override suspend fun read(providerId: String) = links[providerId]
            override suspend fun write(providerId: String, value: String) { links[providerId] = value }
            override suspend fun transaction(block: suspend () -> Unit) = block()
        }, mapOf(
            "google-drive" to { _: String -> drive },
            "onedrive" to { _: String -> oneDriveStorage },
        ), enrollmentStallMs = stallMs)

        private fun vault() = object : app.plasmatv.providers.sync.objectstore.TokenVault {
            override suspend fun load() = app.plasmatv.providers.sync.objectstore.OAuthGrant(
                "fixture-client", "fixture-credential", "fictional-access", "fictional-refresh", Long.MAX_VALUE)
            override suspend fun save(grant: app.plasmatv.providers.sync.objectstore.OAuthGrant) = error("No authorization expected")
            override suspend fun clear() = error("No sign-out expected")
        }
        val google = CloudSyncController(scope, connections,
            GoogleDriveProvider(http, "fixture-client", "fictional-client-secret", vault()))
        val oneDrive = CloudSyncController(scope, connections, OneDriveProvider(http, "fixture-client", vault()))

        /** Direct route access for lock-behavior tests, without the controllers. */
        fun route(id: String, type: String) = connections.open(type, id, "fixture-credential")

        suspend fun close() {
            google.close(); oneDrive.close()
            runtime.shutdown(); scope.cancel()
            http.connectionPool.evictAll()
            http.dispatcher.executorService.shutdown()
        }
    }

    /** The reported failure: restore(google) wedges inside its own enrollment, and the OneDrive
     * connect started after it must link anyway, not queue behind the wedged provider. The stuck
     * provider's stall limit is longer than this whole test, so passing requires independent gates. */
    @Test fun `a hung provider does not queue another provider's connect`() = runBlocking {
        val fixture = Fixture(stallMs = 60_000)
        try {
            fixture.google.start()
            withTimeout(5000) { fixture.drive.entered.receive() } // google is wedged in its own gate

            withTimeout(5000) { assertNull(fixture.oneDrive.connect()) } // must not wait for google
            assertTrue(fixture.oneDrive.enabled.value)
            assertNull(fixture.oneDrive.error.value)
            // Google is still wedged (its stall limit has not fired): it linked nothing.
            assertFalse(fixture.google.enabled.value)
        } finally { fixture.close() }
    }

    /** A stuck restore ends as a visible TIMEOUT instead of an eternal «begin», and the released
     * gate lets the next attempt link once the storage answers. */
    @Test fun `a stuck restore turns into TIMEOUT and recovers on the next attempt`() = runBlocking {
        val fixture = Fixture(stallMs = 500)
        try {
            fixture.google.start()
            withTimeout(5000) { fixture.drive.entered.receive() }
            withTimeout(5000) { assertEquals(SyncError.TIMEOUT, fixture.google.error.first { it != null }) }
            assertFalse(fixture.google.enabled.value)

            fixture.drive.release()
            withTimeout(5000) { assertNull(fixture.google.connect()) }
            assertTrue(fixture.google.enabled.value)
            assertNull(withTimeout(5000) { fixture.google.error.first { it == null } })
        } finally { fixture.close() }
    }

    /** Same route, second caller: the waiter gets TIMEOUT instead of queueing forever. */
    @Test fun `a waiter of a stuck route times out instead of queueing forever`() = runBlocking {
        val fixture = Fixture(stallMs = 400)
        try {
            val route = fixture.route("google", "google-drive")
            val stuck = async { runCatching { route.connect() } }
            withTimeout(5000) { fixture.drive.entered.receive() }
            val waiter = async { runCatching { route.connect() } }
            val result = withTimeout(5000) { waiter.await() }
            assertEquals(SyncError.TIMEOUT, (result.exceptionOrNull() as SyncFailure).reason)
            assertEquals(SyncError.TIMEOUT, ((withTimeout(5000) { stuck.await() }).exceptionOrNull() as SyncFailure).reason)
        } finally { fixture.close() }
    }

    /** Cancelling a hung enrollment (screen closed, controller gone) frees the route gate. */
    @Test fun `cancelling a hung enrollment releases the route gate`() = runBlocking {
        val fixture = Fixture(stallMs = 60_000)
        try {
            val route = fixture.route("google", "google-drive")
            val hung = launch { route.connect() }
            withTimeout(5000) { fixture.drive.entered.receive() }
            hung.cancelAndJoin()
            val next = launch { route.connect() }
            withTimeout(5000) { fixture.drive.entered.receive() } // reached the storage again
            next.cancelAndJoin()
        } finally { fixture.close() }
    }

    /** Gate diagnostics reach the application's PlasmaSync log: acquire, wait, release. */
    @Test fun `enrollment reports gate acquire and release`() = runBlocking {
        val fixture = Fixture(stallMs = 60_000)
        val events = mutableListOf<String>()
        app.plasmatv.core.sync.SyncTrace.sink = { events += it }
        try {
            val route = fixture.route("onedrive", "onedrive")
            withTimeout(5000) { assertNull(route.connect()) }
            assertTrue(events.any { it.startsWith("enroll(onedrive/connect): gate acquired after") })
            assertTrue(events.any { it.startsWith("enroll(onedrive/connect): gate released, held") })
        } finally {
            app.plasmatv.core.sync.SyncTrace.sink = null
            fixture.close()
        }
    }

    /** BUG-CLOUD-HANG-2 follow-up: the counted work of a long journal read is visible on the route
     * (packets as done of total) — the read happens when the cloud set is actually taken (the empty
     * TV joins, or the user answers «cloud data»), not while the question is being asked. */
    @Test fun `a large journal read reports counted progress`() = runBlocking {
        val fixture = Fixture(stallMs = 60_000)
        try {
            fixture.drive.release()
            val snapshot = fixture.core.snapshot()
            val cloud = snapshot.copy(generation = "cloud-generation-fixture")
            fixture.drive.serve(cloud, packetCount = 5000)
            val empty = syncJson.encodeToString(Packet.serializer(),
                Packet(group = cloud.group, generation = cloud.generation, events = emptyList())).toByteArray()
            fixture.drive.packetBodies = List(200) { empty }
            fixture.drive.packetDelayMs = 1

            val route = fixture.route("google", "google-drive")
            val seen = mutableListOf<TransferProgress>()
            val collecting = launch { route.downloads.collect { if (it != null) seen += it } }
            withTimeout(20_000) { assertNull(route.connect()) }
            withTimeout(5000) { while (seen.none { it.total == 200 && it.done == 200 }) delay(10) }
            collecting.cancel()
            val packets = seen.filter { it.total == 200 }
            assertTrue("progress arrived", packets.isNotEmpty())
            assertEquals(200, packets.map { it.done }.maxOrNull())
            assertTrue("arrived in order", packets.map { it.done }.sorted() == packets.map { it.done })
            assertTrue("never overshot", packets.all { it.done in 1..200 })
        } finally { fixture.close() }
    }

    /** BUG-CLOUD-HANG-2 follow-up: after linking to a fat journal (thousands of packet files), the
     * route folds it into a fresh generation once (prepareCompaction/commitReplacement) — the Drive
     * set stops growing and the next connect finds an empty packet namespace. */
    @Test fun `a fat journal is folded into a new generation after linking`() = runBlocking {
        val fixture = Fixture(stallMs = 60_000)
        try {
            fixture.drive.release()
            fixture.core.change(Address("favorites", "fixture-title"), kotlinx.serialization.json.JsonPrimitive(true))
            val before = fixture.core.snapshot()
            fixture.drive.serve(before, packetCount = 5000)
            val empty = syncJson.encodeToString(Packet.serializer(),
                Packet(group = before.group, generation = before.generation, events = emptyList())).toByteArray()
            fixture.drive.packetBodies = List(3) { empty }

            val route = fixture.route("google", "google-drive")
            withTimeout(20_000) { assertNull(route.connect()) } // same dataset: silent resume
            assertTrue(route.linked())
            assertEquals("only the compaction published", 1, fixture.drive.stagedCount)
            assertEquals("compaction committed against the seen version", listOf("fixture-version"), fixture.drive.committedVersions)
            val after = fixture.core.datasetIdentity()
            assertEquals("generation advanced within the group", before.group, after.first)
            assertNotEquals(before.generation, after.second)
        } finally { fixture.close() }
    }

    /** BUG-CLOUD-HANG-2 part 4 (owner pipeline 2026-12-08): cancelling the AWAITING coroutine — the
     * sheet leaving composition, the profile switch recreating the UI — must not kill the running
     * switch; it lives in the controller's scope and finishes on its own. */
    @Test fun `the data pipeline survives recreation of the UI mid-confirm`() = runBlocking {
        val fixture = Fixture(stallMs = 60_000)
        try {
            fixture.drive.release()
            fixture.core.change(Address("favorites", "local-title"), kotlinx.serialization.json.JsonPrimitive(true))
            val snapshot = fixture.core.snapshot()
            val cloudGeneration = "cloud-generation-fixture"
            val cloud = snapshot.copy(generation = cloudGeneration, parent = null,
                records = snapshot.records.map { it.copy(generation = cloudGeneration) },
                unapplied = snapshot.unapplied.map { it.copy(generation = cloudGeneration) })
            fixture.drive.serve(cloud, packetCount = 5000)
            val empty = syncJson.encodeToString(Packet.serializer(),
                Packet(group = cloud.group, generation = cloud.generation, events = emptyList())).toByteArray()
            fixture.drive.packetBodies = List(50) { empty }
            fixture.drive.parkDownload = kotlinx.coroutines.CompletableDeferred()
            fixture.drive.parkReached = kotlinx.coroutines.CompletableDeferred()

            val choice = requireNotNull(withTimeout(10_000) { fixture.google.connect() })
            val awaiting = launch { fixture.google.confirm(useCloud = true, choice) }
            withTimeout(10_000) { fixture.drive.parkReached!!.await() } // mid-download
            awaiting.cancelAndJoin() // the composition is gone
            fixture.drive.parkDownload!!.complete(Unit) // the network answers

            withTimeout(20_000) { fixture.google.enabled.first { it } }
            assertNull(withTimeout(5_000) { fixture.google.error.first { it == null } })
            // Q-FLAKE 2026-12-10: the flag is cleared in the pipeline's finally, after enabled/error —
            // wait for it instead of reading mid-flight (the immediate read raced under load).
            withTimeout(5_000) { fixture.google.switching.first { !it } }
            assertFalse("the pipeline is not running any more", fixture.google.switching.value)
            assertEquals("the chosen set was folded and uploaded once", 1, fixture.drive.stagedCount)
        } finally { fixture.close() }
    }
}
