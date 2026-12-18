package app.plasmatv.tv.data.sync

import app.plasmatv.core.sync.*
import app.plasmatv.providers.sync.plasmasync.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.first
import kotlinx.serialization.json.JsonPrimitive
import okhttp3.OkHttpClient
import org.junit.Assert.*
import org.junit.Test

/**
 * Решение владельца 2026-12-10 (8b): обязательное окно покрывает ЛЮБОГО подключённого провайдера,
 * а не только облака-хранилища — включая Plasma Sync. [SwitchWatcher] собирает вопрос с любого
 * [DatasetSwitchController] (раньше AcceptForeignGroupIfProven/waitingQuestion были только у
 * CloudSyncController, и Plasma Sync в окно не попадал). Здесь реальный контроллер Plasma Sync
 * (фейковое хранилище в памяти и заполненное хранилище ключей, без живого сервера) подключён к
 * watcher'у: ждущий сервер — вопрос собран с группой головы, набор не заменён до ответа.
 */
class PlasmaSyncSwitchWindowTest {
    private class MemoryStore(group: String, generation: String) : SyncStore {
        private val state = SyncState(group, "fixture-device", generation)
        override suspend fun <T> transaction(block: (SyncState) -> T): T = synchronized(state) { block(state) }
    }

    private class Fixture {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val localGeneration = "fixture-generation-fixture-local"
        val core = SyncCore(MemoryStore("fixture-local", localGeneration), clock = { 100 })
        private val runtime = SyncRuntime(scope, core, object : SyncRuntimeStore {
            override val revisions = emptyFlow<Pair<Long, Long>>()
            override suspend fun loadStatus() = emptyMap<String, ProviderStatus>()
            override suspend fun saveStatus(state: Map<String, ProviderStatus>) = Unit
        })
        private var cut: RemoteCut? = null
        private var blocks = listOf<ByteArray>()

        /** REV-FLAKY-SYNC-P3 P2-1: следующий inspect ждёт этих ворот — сравнение висит в полёте;
          *  [inspectStarted] сигнал, что оно началось. */
        @Volatile var inspectGate: CompletableDeferred<Unit>? = null
        @Volatile var inspectStarted: CompletableDeferred<Unit>? = null

        // Хранилище в памяти: набор «сервера» — фейковый, маршрут не выходит в сеть.
        private val destination = object : SyncDestination {
            override suspend fun inspect(): RemoteCut? {
                val gate = inspectGate
                if (gate != null) { inspectStarted?.complete(Unit); gate.await() }
                return cut
            }
            override suspend fun block(cut: RemoteCut, index: Int) = blocks[index]
            override suspend fun readPackets(cut: RemoteCut, progress: suspend (Int, Int?) -> Unit, receive: suspend (ByteArray) -> Unit) = Unit
            override suspend fun stage(publication: Publication, progress: suspend (Int, Int?) -> Unit): String {
                val written = mutableListOf<ByteArray>()
                publication.writeBlocks { written += it }
                blocks = written
                cut = RemoteCut(publication.group, publication.generation, publication.parent, written.size,
                    emptySet(), "next", "staged")
                return "staged"
            }
            override suspend fun commit(expectedVersion: String?, staged: String) = Unit
            override fun connect(routeId: String, port: SyncRoutePort, wake: () -> Unit) = object : SyncProvider {
                override val id = routeId
                override suspend fun exchange() = ExchangeResult(id, DeliveryScope.STORAGE, 0, 0)
            }
        }
        private val links = object : ProviderLinkStore {
            override suspend fun read(providerId: String) = null
            override suspend fun write(providerId: String, value: String) = Unit
            override suspend fun transaction(block: suspend () -> Unit) = block()
        }

        // Ключница с готовым грантом: провайдер вошёл без живого сервера (адрес не используется —
        // хранилище фейковое). Пароль ниже — фикстура этого теста.
        private val grant = PlasmaSyncGrant("http://127.0.0.1:8080/", "srv", "tv", "fixture-token")
        private val file = object : PrivateCredentialFile {
            override suspend fun read() = syncJson.encodeToString(PlasmaSyncGrant.serializer(), grant)
            override suspend fun write(value: String) = Unit
            override suspend fun clear() = Unit
        }
        val provider = PlasmaSyncProvider(OkHttpClient(), PlasmaSyncTokenVault(file))
        val controller = PlasmaSyncController(scope, SyncConnections(runtime, links,
            mapOf("plasma-sync" to { _: String -> destination })), provider)
        lateinit var watcher: SwitchWatcher

        /** Другой телевизор сменил набор: голова «сервера» — чужая группа, происхождение не доказано. */
        suspend fun seedForeignCloud(group: String, generation: String) {
            val remote = SyncCore(MemoryStore(group, generation), clock = { 200 })
            remote.change(Address("favorites", "cloud-title"), JsonPrimitive(true))
            val snapshot = remote.snapshot()
            blocks = SnapshotBlocks.write(snapshot) { it }
            cut = RemoteCut(snapshot.group, snapshot.generation, snapshot.parent, blocks.size, emptySet(), "v1", "published")
        }

        /** [withWatcher] — запустить SwitchWatcher. Тесты, которые сами вызывают waitingQuestion и
          *  вешают inspect на ворота, обязаны отключать watcher: его episode() звал бы
          *  acceptForeignGroupIfProven/waitingQuestion в фоне и занял бы ворота и lock контроллера. */
        suspend fun open(withWatcher: Boolean = true) {
            core.change(Address("favorites", "tv-title"), JsonPrimitive(true))
            if (withWatcher) {
                watcher = SwitchWatcher(scope, listOf(SwitchWatcher.Cloud("plasma-sync", "Plasma Sync", controller)))
                watcher.start()
            }
        }

        suspend fun awaitWaiting(): DatasetSwitchPrompt.Waiting =
            withTimeout(20_000) { watcher.waiting.first { it.isNotEmpty() } }.first()

        suspend fun close() {
            runtime.shutdown()
            scope.cancel()
        }
    }

    private fun scenario(withWatcher: Boolean = true, block: suspend Fixture.() -> Unit) = runBlocking {
        val fixture = Fixture()
        try {
            fixture.open(withWatcher)
            withTimeout(20_000) { fixture.block() }
        } finally {
            fixture.close()
        }
    }

    /** Plasma Sync собран в окно как облако: сервер ждёт (чужая группа, происхождение не доказано,
      *  есть неотправленные изменения) — вопрос собран с группой головы; тихое принятие невозможно,
      *  набор не заменён до ответа. */
    @Test fun `plasma sync is collected into the window like a cloud`() = scenario {
        seedForeignCloud("tv1-home", "cloud-gen")
        controller.restore() // вошёл, выбор ожидается — маршрут ждёт (INITIAL_CHOICE_REQUIRED)
        val waiting = awaitWaiting()
        assertEquals("plasma-sync", waiting.key)
        assertEquals("tv1-home", waiting.group)
        // Набор не заменён: вопрос ждёт ответа, локальные данные на месте.
        assertEquals(listOf("tv-title"),
            core.snapshot().records.filter { it.address.section == "favorites" }.map { it.address.entity })
    }

    /** REV-FLAKY-SYNC-P3 P2-1: отмена сравнения в полёте — не сбой обмена. CancellationException
      *  пробрасывается вызывающему, controller.error сохраняет состояние ожидания
      *  (INITIAL_CHOICE_REQUIRED), набор не заменяется. Watcher отключён: его episode() звал бы
      *  inspect в фоне и занял бы ворота и lock контроллера до вызова теста. */
    @Test fun `a cancelled comparison keeps the waiting state`() = scenario(withWatcher = false) {
        seedForeignCloud("tv1-home", "cloud-gen")
        controller.restore() // grant загружен, маршрут ждёт (INITIAL_CHOICE_REQUIRED)
        val first = requireNotNull(controller.waitingQuestion())
        assertEquals("tv1-home", first.group)
        assertEquals(SyncError.INITIAL_CHOICE_REQUIRED, controller.error.value)
        // Gate the next inspect so the second comparison hangs mid-flight, then cancel it.
        val started = CompletableDeferred<Unit>()
        inspectGate = CompletableDeferred<Unit>()
        inspectStarted = started
        coroutineScope {
            val second = launch { controller.waitingQuestion() }
            started.await()
            second.cancelAndJoin()
            assertTrue("the cancellation propagates", second.isCancelled)
        }
        assertEquals("cancellation is not a failed comparison", SyncError.INITIAL_CHOICE_REQUIRED,
            controller.error.value)
        assertEquals("the set is not replaced", listOf("tv-title"),
            core.snapshot().records.filter { it.address.section == "favorites" }.map { it.address.entity })
    }
}