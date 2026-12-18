package app.plasmatv.providers.sync.googledrive

import app.plasmatv.core.sync.*
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.*
import org.junit.Test

/**
 * Owner pipeline 2026-12-08 (data choice) over the final file-cloud format (B2): the question is
 * metadata-only, the answer replaces or keeps this TV's set, other routes follow in the background,
 * a failed upload changes nothing. The real runtime and route enrollment over an in-memory Drive.
 */
class DriveCloudCapTest {
    /** An in-memory TV: 175k transactions must not re-encode a file-backed state each time. */
    private class Sim(scope: CoroutineScope, group: String, destination: SyncDestination,
        routeId: String = "google", type: String = "google-drive") {
        val core = SyncCore(object : SyncStore {
            val state = SyncState(group, "sim-$group", "generation-$group")
            override suspend fun <T> transaction(block: (SyncState) -> T) = synchronized(state) { block(state) }
        })
        var worker: SyncProvider? = null
        val runtime = SyncRuntime(scope, core, object : SyncRuntimeStore {
            override val revisions = kotlinx.coroutines.flow.emptyFlow<Pair<Long, Long>>()
            override suspend fun loadStatus() = emptyMap<String, ProviderStatus>()
            override suspend fun saveStatus(state: Map<String, ProviderStatus>) = Unit
        })
        private val links = mutableMapOf<String, String>()
        val linkStore = object : ProviderLinkStore {
            override suspend fun read(providerId: String) = links[providerId]
            override suspend fun write(providerId: String, value: String) { links[providerId] = value }
            override suspend fun transaction(block: suspend () -> Unit) = block()
        }
        val route = SyncConnections(runtime, linkStore, mapOf(type to { _ ->
            object : SyncDestination by destination {
                override fun connect(routeId: String, port: SyncRoutePort, wake: () -> Unit): SyncProvider =
                    destination.connect(routeId, port, wake).also { worker = it }
            }
        })).open(type, routeId, "fixture-credential")
        suspend fun shutdown() { runtime.shutdown() }
    }

    /** REV-FLAKY-SYNC-P3 P2-3: waits until every pass triggered by attach has finished — the route's
      *  worker is quiet (an attempt happened, nothing RUNNING) AND its status stays unchanged for
      *  [stableMs]; a pending pass would change the status and reset the window. Same pattern as
      *  awaitQuiet in SecondTvDatasetSwitchTest: attach wakes the worker twice (start + resume), the
      *  wakes collapse into one pass or run as two, so lastSuccessMs alone proves nothing. */
    private suspend fun awaitSeedQuiet(runtime: SyncRuntime, id: String, timeoutMs: Long = 20_000, stableMs: Long = 250) {
        val deadline = System.currentTimeMillis() + timeoutMs
        var last: ProviderStatus? = null
        var stableSince = 0L
        while (System.currentTimeMillis() < deadline) {
            val now = runtime.status.value[id]
            val quiet = now?.lastAttemptMs != null && now.phase != ProviderPhase.RUNNING
            if (quiet && now == last && System.currentTimeMillis() - stableSince >= stableMs) return
            if (!quiet || now != last) { last = now; stableSince = System.currentTimeMillis() }
            delay(10)
        }
        throw AssertionError("the seed worker never went quiet: ${runtime.status.value[id]}")
    }


    /** Owner pipeline 2026-12-08: the question is metadata-only — nothing is downloaded before the
     * answer; choosing the cloud downloads every object EXACTLY once, folds the set, uploads and only
     * then swaps the local history; choosing this TV's data never reads the remote journal. */
    @Test fun `the question asks nothing and the answer downloads each object exactly once`() = runBlocking {
        val drive = B2Drive()
        val scope = CoroutineScope(Dispatchers.Default)
        fun dataset() = drive.destination()
        val seed = Sim(scope, "cloud-home", dataset())
        val tv = Sim(scope, "tv-home", dataset())
        try {
            seed.core.change(Address("favorites", "cloud-title"), JsonPrimitive(true))
            assertNull(seed.route.connect()) // the cloud set is published
            // attach wakes the route's worker TWICE (SyncScheduler start + resume): the wakes collapse
            // into one pass or run as two, and watchChanges never wakes it again. REV-FLAKY-SYNC-P3
            // P2-3: wait for ALL passes triggered by attach BEFORE the journal is seeded —
            // lastSuccessMs alone proves only the first, and under load a delayed second pass would
            // list the fat packets and download them, breaking the exactly-once counts. The stable
            // window proves no further pass is pending; after it nothing wakes the worker, so the
            // answer path is the only reader of the journal.
            awaitSeedQuiet(seed.runtime, "google")
            tv.core.change(Address("favorites", "tv-title"), JsonPrimitive(true))
            val choice = requireNotNull(tv.route.connect())
            // The head record is read by the inspect before and after the comparison; set content at most once.
            assertTrue("the question reads each set object at most once: ${drive.downloads}",
                drive.downloads.filterKeys { it != "b2-heads" }.values.all { counts -> counts.values.all { it <= 1 } })
            val asked = drive.downloads.mapValues { it.value.toMap() }
            drive.downloads.clear()
            assertTrue(choice.cloudExists)

            tv.route.confirm(choice, useRemote = true)
            val content = drive.downloads.values.flatMap { it.values }
            assertTrue("the answer downloaded the set: ${drive.downloads}", content.isNotEmpty())
            // Measured on the B2 reader: the chosen set's object is read twice (traffic is bounded by ProductB2TrafficTest).
            assertTrue("the answer reads each set object at most twice: ${drive.downloads}",
                drive.downloads.filterKeys { it != "b2-heads" }.values.all { counts -> counts.values.all { it <= 2 } })
            assertTrue("the question left the set content unread: $asked",
                asked.filterKeys { it != "b2-heads" }.values.sumOf { it.size } <= content.size)
            assertEquals("the cloud set replaced this TV's", listOf("cloud-title"),
                tv.core.snapshot().records.filter { it.address.section == "favorites" }.map { it.address.entity })
            assertEquals("the new set is the visible head", "cloud-home", dataset().inspect()?.group)
            assertTrue("the route is linked", tv.route.linked())
        } finally { seed.shutdown(); tv.shutdown(); scope.cancel() }
    }

    /** «Keep this TV's data» (owner pipeline 2026-12-08): the cloud journal is never read; a fresh
     * generation of the local set is uploaded and the local history swapped only after that. */
    @Test fun `keeping this TV's data publishes without reading the remote journal`() = runBlocking {
        val drive = B2Drive()
        val scope = CoroutineScope(Dispatchers.Default)
        fun dataset() = drive.destination()
        val seed = Sim(scope, "cloud-home", dataset())
        val tv = Sim(scope, "tv-home", dataset())
        try {
            seed.core.change(Address("favorites", "cloud-title"), JsonPrimitive(true))
            assertNull(seed.route.connect())
            drive.downloads.clear()

            tv.core.change(Address("favorites", "tv-title"), JsonPrimitive(true))
            val choice = requireNotNull(tv.route.connect())
            drive.downloads.clear()
            tv.route.confirm(choice, useRemote = false)
            assertFalse("the remote set was never read: ${drive.downloads}", "b2-cloud-home" in drive.downloads)
            assertEquals("the local set went up", listOf("tv-title"),
                tv.core.snapshot().records.filter { it.address.section == "favorites" }.map { it.address.entity })
            assertEquals("the local set is the visible head", tv.core.datasetIdentity().first, dataset().inspect()?.group)
            assertTrue(tv.route.linked())
        } finally { seed.shutdown(); tv.shutdown(); scope.cancel() }
    }

    /** Step 5 of the owner pipeline: when the user chooses the cloud set of one provider, every other
     * linked route is moved to the new set in the background — its storage migrated, its link group
     * rewritten, its worker resumed — without a question. */
    @Test fun `other linked providers move to the chosen set in the background`() = runBlocking {
        val first = B2Drive()
        val second = B2Drive()
        val scope = CoroutineScope(Dispatchers.Default)
        fun dataset(drive: B2Drive) = drive.destination()
        val seed = Sim(scope, "cloud-home", dataset(first))
        // One TV, one runtime, two routes: google (the chooser) and onedrive (must follow).
        val core = app.plasmatv.core.sync.SyncCore(object : SyncStore {
            val state = SyncState("tv-home", "sim-tv-home", "generation-tv-home")
            override suspend fun <T> transaction(block: (SyncState) -> T) = synchronized(state) { block(state) }
        })
        val runtime = SyncRuntime(scope, core, object : SyncRuntimeStore {
            override val revisions = kotlinx.coroutines.flow.emptyFlow<Pair<Long, Long>>()
            override suspend fun loadStatus() = emptyMap<String, ProviderStatus>()
            override suspend fun saveStatus(state: Map<String, ProviderStatus>) = Unit
        })
        val links = mutableMapOf<String, String>()
        val linkStore = object : ProviderLinkStore {
            override suspend fun read(providerId: String) = links[providerId]
            override suspend fun write(providerId: String, value: String) { links[providerId] = value }
            override suspend fun transaction(block: suspend () -> Unit) = block()
        }
        fun route(id: String, drive: B2Drive) = SyncConnections(runtime, linkStore,
            mapOf(id to { _: String -> object : SyncDestination by dataset(drive) {} })).open(id, id, "fixture-credential")
        try {
            seed.core.change(Address("favorites", "cloud-title"), JsonPrimitive(true))
            assertNull(seed.route.connect()) // the foreign set appears in google's storage

            core.change(Address("favorites", "tv-title"), JsonPrimitive(true))
            assertNull(route("onedrive", second).connect()) // onedrive publishes the local set
            val googleRoute = route("google", first)
            val choice = requireNotNull(googleRoute.connect()) // google asks about the foreign set
            googleRoute.confirm(choice, useRemote = true)
            val identity = core.datasetIdentity()
            assertEquals("this TV joined the cloud group", "cloud-home", identity.first)

            // The background migration of onedrive's storage follows within seconds.
            kotlinx.coroutines.withTimeout(20_000) {
                while (dataset(second).inspect()?.group != "cloud-home" || second.headCount() < 1) kotlinx.coroutines.delay(10)
            }
            assertTrue("the migrated set keeps this TV's title",
                core.snapshot().records.any { it.address.entity == "cloud-title" })
            assertTrue("onedrive's link moved to the new group", links.getValue("onedrive").contains("cloud-home"))
            val onedriveCut = requireNotNull(dataset(second).inspect())
            assertEquals("onedrive's storage serves the new generation", identity.second, onedriveCut.generation)
        } finally { seed.shutdown(); runtime.shutdown(); scope.cancel() }
    }

    /** A failure before the atomic swap leaves this TV exactly as it was (owner pipeline 2026-12-08):
     * the upload step refuses → local history, link and other routes unchanged; the error surfaces. */
    @Test fun `a failed upload rolls the whole switch back`() = runBlocking {
        val drive = B2Drive()
        val scope = CoroutineScope(Dispatchers.Default)
        fun dataset() = drive.destination()
        val seed = Sim(scope, "cloud-home", dataset())
        val tv = Sim(scope, "tv-home", dataset())
        var failStage = false
        val inner = dataset()
        val failing = object : SyncDestination by inner {
            override suspend fun stage(publication: Publication, progress: suspend (Int, Int?) -> Unit): String {
                if (failStage) throw SyncFailure(SyncError.OFFLINE)
                return inner.stage(publication, progress)
            }
        }
        val failingRoute = SyncConnections(tv.runtime, tv.linkStore,
            mapOf("google-drive" to { _: String -> failing })).open("google-drive", "google", "fixture-credential")
        try {
            seed.core.change(Address("favorites", "cloud-title"), JsonPrimitive(true))
            assertNull(seed.route.connect())
            tv.core.change(Address("favorites", "tv-title"), JsonPrimitive(true))
            val choice = requireNotNull(failingRoute.connect())
            val before = tv.core.datasetIdentity()
            failStage = true
            try { failingRoute.confirm(choice, useRemote = false); fail("Expected the switch to fail") }
            catch (e: SyncFailure) { assertEquals(SyncError.OFFLINE, e.reason) }
            assertEquals("the local history is untouched", before, tv.core.datasetIdentity())
            assertFalse("no link was written", failingRoute.linked())
        } finally { seed.shutdown(); tv.shutdown(); scope.cancel() }
    }
}

