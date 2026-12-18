package app.plasmatv.providers.sync.googledrive

import app.plasmatv.core.sync.*
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.*
import org.junit.Test

/**
 * SYNC-MULTI шаг 2 (BUG-CLOUD-HANG-2): владелец выбрал данные Google — у OneDrive и Яндекса тоже
 * появился выбор данных, а ответ на него запускал вторую замену истории. Причина: после
 * `switchGroup` воркеры других маршрутов продолжали обмениваться со старой группой и получали
 * [SyncError.INITIAL_CHOICE_REQUIRED] в `SyncRoutePort.reconcile`, пока фоновый перевод до них
 * не дошёл. Маршруты, набор и хранение — настоящие (`SyncRuntime`, `SyncScheduler`,
 * `RouteConnection`, B2); перевод удерживается шлюзом теста.
 */
class DatasetSwitchTest {
    /** stage() waits until the test releases it; every call is counted. */
    private class PausedStage(private val inner: SyncDestination) : SyncDestination by inner {
        var entered = CompletableDeferred<Unit>()
            private set
        private var release: CompletableDeferred<Unit>? = null
        var stages = 0
            private set

        /** The next stage() call waits for [releaseStage] and reports through [entered]. */
        fun arm() {
            entered = CompletableDeferred()
            release = CompletableDeferred()
        }

        fun releaseStage() { release?.complete(Unit) }

        override suspend fun stage(publication: Publication, progress: suspend (Int, Int?) -> Unit): String {
            stages++
            val gate = release
            if (gate != null) {
                entered.complete(Unit)
                gate.await()
            }
            return inner.stage(publication, progress)
        }
    }

    /** One TV: the local set, the runtime and the shared link store survive a simulated restart. */
    private class Tv(scope: CoroutineScope) {
        val core = SyncCore(object : SyncStore {
            val state = SyncState("tv-home", "sim-tv", "generation-tv-home")
            override suspend fun <T> transaction(block: (SyncState) -> T) = synchronized(state) { block(state) }
        })
        val links = mutableMapOf<String, String>()
        val linkStore = object : ProviderLinkStore {
            override suspend fun read(providerId: String) = links[providerId]
            override suspend fun write(providerId: String, value: String) { links[providerId] = value }
            override suspend fun transaction(block: suspend () -> Unit) = block()
        }
        fun newRuntime(scope: CoroutineScope) = SyncRuntime(scope, core, object : SyncRuntimeStore {
            override val revisions = kotlinx.coroutines.flow.emptyFlow<Pair<Long, Long>>()
            override suspend fun loadStatus() = emptyMap<String, ProviderStatus>()
            override suspend fun saveStatus(state: Map<String, ProviderStatus>) = Unit
        })
    }

    private class RuntimeStore(scope: CoroutineScope, val tv: Tv) {
        val runtime = tv.newRuntime(scope)
        fun route(id: String, destination: SyncDestination): RouteConnection =
            SyncConnections(runtime, tv.linkStore, mapOf(id to { _: String -> destination })).open(id, id, "fixture-credential")
    }

    /** A second TV whose set is published into the google storage before the switch. */
    private class Seed(scope: CoroutineScope, destination: SyncDestination) {
        val core = SyncCore(object : SyncStore {
            val state = SyncState("cloud-home", "sim-cloud", "generation-cloud-home")
            override suspend fun <T> transaction(block: (SyncState) -> T) = synchronized(state) { block(state) }
        })
        private val runtime = SyncRuntime(scope, core, object : SyncRuntimeStore {
            override val revisions = kotlinx.coroutines.flow.emptyFlow<Pair<Long, Long>>()
            override suspend fun loadStatus() = emptyMap<String, ProviderStatus>()
            override suspend fun saveStatus(state: Map<String, ProviderStatus>) = Unit
        })
        val route = SyncConnections(runtime, object : ProviderLinkStore {
            val links = mutableMapOf<String, String>()
            override suspend fun read(providerId: String) = links[providerId]
            override suspend fun write(providerId: String, value: String) { links[providerId] = value }
            override suspend fun transaction(block: suspend () -> Unit) = block()
        }, mapOf("google-drive" to { _: String -> destination })).open("google-drive", "google", "fixture-credential")
        suspend fun shutdown() { runtime.shutdown() }
    }

    private val forbidden = setOf(SyncError.INITIAL_CHOICE_REQUIRED, SyncError.GENERATION_CONFLICT, SyncError.BOOTSTRAP_REQUIRED)

    /** The three storages of one TV: google answers the question, onedrive/yandex must follow silently. */
    private class Fixture(scope: CoroutineScope) {
        val tv = Tv(scope)
        val googleDrive = B2Drive()
        val onedriveDrive = B2Drive()
        val yandexDrive = B2Drive()
        fun dataset(drive: B2Drive) = drive.destination()
        val seed = Seed(scope, dataset(googleDrive))
        val runtime1 = RuntimeStore(scope, tv)
        val googleStorage = PausedStage(dataset(googleDrive))
        val onedriveStorage = PausedStage(dataset(onedriveDrive))
        val onedrive = runtime1.route("onedrive", onedriveStorage)
        val yandex = runtime1.route("yandex-disk", dataset(yandexDrive))
        val google = runtime1.route("google-drive", googleStorage)
        suspend fun shutdown() { runtime1.runtime.shutdown(); seed.shutdown() }
    }

    /** Ситуация владельца: три подключённых маршрута, подтверждение одного не показывает другим
     *  вопрос и не запускает вторую замену истории. */
    @Test fun `confirming one route never makes the others ask a question`() = runBlocking {
        val scope = CoroutineScope(Dispatchers.Default)
        val fixture = Fixture(scope)
        try {
            withTimeout(60_000) {
                fixture.seed.core.change(Address("favorites", "cloud-title"), JsonPrimitive(true))
                assertNull(fixture.seed.route.connect()) // the cloud set appears in google's storage
                fixture.tv.core.change(Address("favorites", "tv-title"), JsonPrimitive(true))

                assertNull(fixture.onedrive.connect()) // the empty cloud takes the local set silently
                assertNull(fixture.yandex.connect())   // the replica join keeps the set
                val choice = requireNotNull(fixture.google.connect()) // google asks: cloud vs local

                fixture.onedriveStorage.arm()
                val before = fixture.tv.core.datasetIdentity()
                fixture.google.confirm(choice, useRemote = true)
                val switched = fixture.tv.core.datasetIdentity()
                assertNotEquals("the switch happened", before, switched)

                // The workers are woken exactly as the revision flow wakes them in production.
                val seen = mutableListOf<SyncError>()
                val collecting = launch {
                    fixture.runtime1.runtime.status.collect { state ->
                        state.forEach { (id, s) -> if (id != "google-drive") s.error?.let { if (it in forbidden) seen += it } }
                    }
                }
                fixture.runtime1.runtime.syncNow()
                kotlinx.coroutines.delay(1000) // the other workers either ask (defect) or stay held
                collecting.cancel()
                val statuses = fixture.runtime1.runtime.status.value
                for (id in listOf("onedrive", "yandex-disk")) {
                    val error = statuses[id]?.error
                    assertNull("$id never shows a question: $error", error?.takeIf { it in forbidden })
                }

                fixture.onedriveStorage.releaseStage()
                withTimeout(20_000) {
                    while (fixture.dataset(fixture.onedriveDrive).inspect()?.group != "cloud-home" ||
                        fixture.dataset(fixture.yandexDrive).inspect()?.group != "cloud-home") kotlinx.coroutines.delay(10)
                }
                assertEquals("the history changed exactly once", switched, fixture.tv.core.datasetIdentity())
                assertTrue(fixture.tv.core.snapshot().records.any { it.address.entity == "cloud-title" })
                assertFalse(fixture.tv.core.snapshot().records.any { it.address.entity == "tv-title" })
                assertTrue(fixture.tv.links.getValue("onedrive").contains("cloud-home"))
                assertTrue(fixture.tv.links.getValue("yandex-disk").contains("cloud-home"))
                assertTrue("no question error was published: $seen", seen.isEmpty())
            }
        } finally { fixture.shutdown(); scope.cancel() }
    }

    /** Один общий замок на смену набора: второй confirm во время чужой смены отклоняется понятной
     *  ошибкой и не трогает историю; обычное подключение (preview) при этом работает. */
    @Test fun `a second confirm during a switch is refused without touching the history`() = runBlocking {
        val scope = CoroutineScope(Dispatchers.Default)
        val fixture = Fixture(scope)
        try {
            withTimeout(60_000) {
                fixture.seed.core.change(Address("favorites", "cloud-title"), JsonPrimitive(true))
                assertNull(fixture.seed.route.connect())
                fixture.tv.core.change(Address("favorites", "tv-title"), JsonPrimitive(true))
                assertNull(fixture.onedrive.connect())
                assertNull(fixture.yandex.connect())
                val choice = requireNotNull(fixture.google.connect())

                fixture.googleStorage.arm() // the switch of google is in flight (mid-fold)
                val before = fixture.tv.core.datasetIdentity()
                val googleConfirm = async { runCatching { fixture.google.confirm(choice, useRemote = false) } }
                withTimeout(10_000) { fixture.googleStorage.entered.await() }

                // A comparison of another route still works; its answer must be refused.
                val otherChoice = requireNotNull(fixture.onedrive.preview())
                val stagesBefore = fixture.onedriveStorage.stages
                val refusal = withTimeout(10_000) { runCatching { fixture.onedrive.confirm(otherChoice, useRemote = true) } }
                assertEquals(SyncError.STALE_CHOICE, (refusal.exceptionOrNull() as? SyncFailure)?.reason)
                assertEquals("the refusal staged nothing", stagesBefore, fixture.onedriveStorage.stages)
                assertEquals("the history is untouched", before, fixture.tv.core.datasetIdentity())

                fixture.googleStorage.releaseStage()
                val googleResult = withTimeout(20_000) { googleConfirm.await() }
                assertTrue("the first switch completed: ${googleResult.exceptionOrNull()}", googleResult.isSuccess)
                val after = fixture.tv.core.datasetIdentity()
                assertNotEquals("the first switch moved this TV to a new group", before.first, after.first)
                assertEquals("the second confirm changed nothing", after, fixture.tv.core.datasetIdentity())
            }
        } finally { fixture.shutdown(); scope.cancel() }
    }

    /** Отметка «перевод ожидает» (SYNC-MULTI шаг 2): смена набора записана в той же транзакции,
     *  что и switchGroup; после перезапуска приложения перевод продолжается сам, без вопроса. */
    @Test fun `after a restart the pending migration continues by itself`() = runBlocking {
        val scope = CoroutineScope(Dispatchers.Default)
        val fixture = Fixture(scope)
        try {
            withTimeout(60_000) {
                fixture.seed.core.change(Address("favorites", "cloud-title"), JsonPrimitive(true))
                assertNull(fixture.seed.route.connect())
                fixture.tv.core.change(Address("favorites", "tv-title"), JsonPrimitive(true))
                assertNull(fixture.onedrive.connect())
                assertNull(fixture.yandex.connect())
                val choice = requireNotNull(fixture.google.connect())
                fixture.onedriveStorage.arm()
                fixture.google.confirm(choice, useRemote = true) // the switch happens; onedrive's migration is in flight
                withTimeout(10_000) { fixture.onedriveStorage.entered.await() }

                // The process is killed and restarted: the local state and the links survive.
                fixture.runtime1.runtime.shutdown()
                val runtime2 = RuntimeStore(scope, fixture.tv)
                val onedrive2 = runtime2.route("onedrive", fixture.onedriveStorage)
                val yandex2 = runtime2.route("yandex-disk", fixture.dataset(fixture.yandexDrive))
                val google2 = runtime2.route("google-drive", fixture.dataset(fixture.googleDrive))
                val restore = async { onedrive2.restore() } // its migration waits at the stage gate
                fixture.onedriveStorage.releaseStage()
                val restored = withTimeout(20_000) {
                    listOf(restore.await(), yandex2.restore(), google2.restore())
                }
                assertTrue("the routes restore", restored.all { it })
                assertEquals("onedrive's storage serves the new set", "cloud-home",
                    fixture.dataset(fixture.onedriveDrive).inspect()?.group)
                assertEquals("yandex's storage serves the new set", "cloud-home",
                    fixture.dataset(fixture.yandexDrive).inspect()?.group)
                assertTrue(fixture.tv.links.getValue("onedrive").contains("cloud-home"))
                assertTrue(fixture.tv.links.getValue("yandex-disk").contains("cloud-home"))

                // After the restart no route asks a question.
                runtime2.runtime.syncNow()
                kotlinx.coroutines.delay(1000)
                for (id in listOf("google-drive", "onedrive", "yandex-disk")) {
                    val error = runtime2.runtime.status.value[id]?.error
                    assertNull("$id never asks after the restart: $error", error?.takeIf { it in forbidden })
                }
                runtime2.runtime.shutdown()
            }
        } finally { fixture.shutdown(); scope.cancel() }
    }
}
