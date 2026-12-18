package app.plasmatv.providers.sync.googledrive

import app.plasmatv.core.sync.*
import app.plasmatv.providers.sync.objectstore.CloudFolderDestination
import app.plasmatv.providers.sync.objectstore.ObjectStorage
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.*
import org.junit.Test

/**
 * SYNC-MULTI шаг 1 (BUG-CLOUD-HANG-2): фоновая миграция чужого маршрута (`SyncRuntime.republishOthers`)
 * переносит облако второго маршрута на новую группу. Перенос не должен уничтожать прежний набор при
 * отказе и не должен затирать конкурентную запись другого ТВ между inspect и commit: порядок —
 * inspect → stage → commit с версией из inspect; при отказе staging отбрасывается,
 * прежний набор остаётся целым.
 */
class DriveRepublishMigrationTest {

    /** One device: SyncCore + SyncRuntime + link store + route factory (как Sim в DriveCloudCapTest). */
    private class Rig(scope: CoroutineScope, group: String) {
        val core = SyncCore(object : SyncStore {
            val state = SyncState(group, "sim-$group", "generation-$group")
            override suspend fun <T> transaction(block: (SyncState) -> T) = synchronized(state) { block(state) }
        })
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
        fun route(id: String, destination: SyncDestination) = SyncConnections(runtime, linkStore,
            mapOf(id to { _: String -> destination })).open(id, id, "fixture-credential")
        suspend fun shutdown() = runtime.shutdown()
    }

    private fun dataset(drive: B2Drive) = drive.destination()

    /** Тест A: сбой commit при фоновом переносе облака второго маршрута оставляет прежний набор целым
     *  и читаемым — перенос не smатывает старую цепочку до коммита нового манифеста, а при отказе
     *  отбрасывает staging. */
    @Test fun `a failed migration commit leaves the previous cloud set intact`() = runBlocking {
        val cloudDrive = B2Drive()
        val tvDrive = B2Drive()
        val scope = CoroutineScope(Dispatchers.Default)
        val seed = Rig(scope, "cloud-home")
        val tv = Rig(scope, "tv-home")
        val events = CopyOnWriteArrayList<String>()
        SyncTrace.sink = { events += it }
        val inner = dataset(tvDrive)
        var failCommit = false
        val follower = object : SyncDestination by inner {
            override suspend fun commit(expectedVersion: String?, staged: String) {
                if (failCommit) throw SyncFailure(SyncError.OFFLINE)
                inner.commit(expectedVersion, staged)
            }
        }
        try {
            seed.core.change(Address("favorites", "cloud-title"), JsonPrimitive(true))
            assertNull(seed.route("google", dataset(cloudDrive)).connect()) // облачный набор в cloudDrive

            tv.core.change(Address("favorites", "tv-title"), JsonPrimitive(true))
            val followerRoute = tv.route("onedrive", follower)
            assertNull(followerRoute.connect()) // прежнее облако второго маршрута опубликовано
            val originalCut = requireNotNull(inner.inspect())
            val originalBlocks = (0 until originalCut.blockCount).map { inner.block(originalCut, it) }

            failCommit = true // cloud commit of the migration will fail
            val googleRoute = tv.route("google", dataset(cloudDrive))
            val choice = requireNotNull(googleRoute.connect())
            googleRoute.confirm(choice, useRemote = true) // triggers the background migration of onedrive

            withTimeout(20_000) {
                while (events.none { it.startsWith("republish(onedrive): skipped") }) delay(10)
            }
            assertEquals("the previous cloud set survived the failed migration",
                originalCut.group, inner.inspect()?.group)
            assertEquals(originalCut.generation, inner.inspect()?.generation)
            val afterCut = requireNotNull(inner.inspect())
            assertEquals("the previous snapshot is still readable", originalBlocks.map { it.toList() },
                (0 until afterCut.blockCount).map { inner.block(afterCut, it).toList() })
            assertEquals("the visible head is the previous one", originalCut.publication, inner.inspect()?.publication)
        } finally {
            SyncTrace.sink = null
            seed.shutdown(); tv.shutdown(); scope.cancel()
        }
    }

    /** SYNC-MULTI шаг 1б, пункт 1: неоднозначный commit — манифест сохранился в облаке, а ответ
     *  потерялся (или active() упал после put). Commit считается успешным, когда манифест виден с
     *  той же публикацией; очистка вызывающей стороны не удаляет блоки уже живого манифеста. */
    @Test fun `an ambiguous commit that landed keeps the live manifest readable`() = runBlocking {
        val cloudDrive = B2Drive()
        val tvDrive = B2Drive()
        val scope = CoroutineScope(Dispatchers.Default)
        val seed = Rig(scope, "cloud-home")
        val tv = Rig(scope, "tv-home")
        val events = CopyOnWriteArrayList<String>()
        SyncTrace.sink = { events += it }
        // Хранилище манифестов теряет ответ ПОСЛЕ того, как put лёг: об ошибке ничего не известно.
        val realHeads = tvDrive.space("b2-heads")
        var loseResponse = false
        val flakyHeads = object : ObjectStorage {
            override suspend fun list() = realHeads.list()
            override suspend fun get(id: String) = realHeads.get(id)
            override suspend fun put(name: String, bytes: ByteArray): String {
                val id = realHeads.put(name, bytes)
                if (loseResponse) { loseResponse = false; throw SyncFailure(SyncError.OFFLINE) }
                return id
            }
            override suspend fun delete(id: String) = realHeads.delete(id)
        }
        val inner = CloudFolderDestination({ ns -> if (ns == "b2-heads") flakyHeads else tvDrive.space(ns) }, {})
        try {
            seed.core.change(Address("favorites", "cloud-title"), JsonPrimitive(true))
            assertNull(seed.route("google", dataset(cloudDrive)).connect())

            tv.core.change(Address("favorites", "tv-title"), JsonPrimitive(true))
            val followerRoute = tv.route("onedrive", inner)
            assertNull(followerRoute.connect()) // прежний набор опубликован до того, как хранилище стало капризным

            loseResponse = true // put миграционного манифеста ложится, ответ теряется
            val googleRoute = tv.route("google", dataset(cloudDrive))
            val choice = requireNotNull(googleRoute.connect())
            googleRoute.confirm(choice, useRemote = true)

            withTimeout(20_000) {
                while (events.none { it.startsWith("republish(onedrive): skipped") ||
                    it.startsWith("republish(onedrive): storage migrated") }) delay(10)
            }
            val cut = requireNotNull(inner.inspect())
            assertEquals("the migration manifest became the visible head", "cloud-home", cut.group)
            assertTrue("the commit was not reported as skipped",
                events.none { it.startsWith("republish(onedrive): skipped") })
            val blocks = (0 until cut.blockCount).map { inner.block(cut, it) }
            assertTrue("the live manifest stays readable", blocks.all { it.isNotEmpty() })
        } finally {
            SyncTrace.sink = null
            seed.shutdown(); tv.shutdown(); scope.cancel()
        }
    }

    /** SYNC-MULTI шаг 1б, пункт 3: republishOthers не ловит CancellationException как обычную ошибку:
     *  при отмене нет очистки staging, нет лога «skipped» и нет перехода к следующему маршруту. */
    @Test fun `a cancelled migration neither cleans up nor continues with the next route`() = runBlocking {
        val cloudDrive = B2Drive()
        val driveA = B2Drive()
        val driveB = B2Drive()
        val scope = CoroutineScope(Dispatchers.Default)
        val seed = Rig(scope, "cloud-home")
        val tv = Rig(scope, "tv-home")
        val events = CopyOnWriteArrayList<String>()
        SyncTrace.sink = { events += it }
        val innerA = dataset(driveA)
        val innerB = dataset(driveB)
        var cancelArmed = false
        var discardCalls = 0
        val routeA = object : SyncDestination by innerA {
            override suspend fun commit(expectedVersion: String?, staged: String) {
                if (cancelArmed) throw CancellationException("migration cancelled")
                innerA.commit(expectedVersion, staged)
            }
            override suspend fun discardStaged(staged: String) {
                discardCalls++
                innerA.discardStaged(staged)
            }
        }
        try {
            seed.core.change(Address("favorites", "cloud-title"), JsonPrimitive(true))
            assertNull(seed.route("google", dataset(cloudDrive)).connect())

            tv.core.change(Address("favorites", "tv-title"), JsonPrimitive(true))
            assertNull(tv.route("onedrive-a", routeA).connect()) // маршрут a опубликовал старый набор
            assertNull(tv.route("onedrive-b", innerB).connect()) // маршрут b опубликовал старый набор
            val oldA = requireNotNull(innerA.inspect())
            val oldGroupB = requireNotNull(innerB.inspect()).group

            cancelArmed = true
            val googleRoute = tv.route("google", dataset(cloudDrive))
            val choice = requireNotNull(googleRoute.connect())
            googleRoute.confirm(choice, useRemote = true)

            // Неисправное поведение быстро даёт skip/migrate-события; исправленное не даёт ничего.
            withTimeoutOrNull(3_000) {
                while (events.none { it.startsWith("republish(") }) delay(10)
            }
            assertTrue("cancellation produced no republish events",
                events.none { it.startsWith("republish(") })
            assertEquals("no staging cleanup on cancellation", 0, discardCalls)
            assertEquals("route a stayed on its old generation", oldA.generation, innerA.inspect()?.generation)
            assertEquals("route b was not migrated after the cancellation", oldGroupB, innerB.inspect()?.group)
        } finally {
            SyncTrace.sink = null
            seed.shutdown(); tv.shutdown(); scope.cancel()
        }
    }
}
