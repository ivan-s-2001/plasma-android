package app.plasmatv.tv.data.sync

import app.plasmatv.core.sync.*
import app.plasmatv.providers.sync.googledrive.GoogleDriveProvider
import app.plasmatv.providers.sync.onedrive.OneDriveProvider
import app.plasmatv.providers.sync.plasmasync.PlasmaSyncGrant
import app.plasmatv.providers.sync.plasmasync.PlasmaSyncProvider
import app.plasmatv.providers.sync.plasmasync.PlasmaSyncTokenVault
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import okhttp3.OkHttpClient
import org.junit.Assert.*
import org.junit.Test

/**
 * SYNC-MULTI Шаг 2 (BUG-CLOUD-HANG-2): состояние перевода данных набора.visible приложению —
 * PENDING, пока другой набор переносится в это хранилище, FAILED при сбое (старое облако целое,
 * вопрос о данных не показывается) и null после явного повтора «Синхронизировать сейчас».
 * Настоящие SyncRuntime/SyncConnections/CloudSyncController; хранилище — граница теста.
 */
class DatasetMigrationTest {
    private class MemoryStore(group: String) : SyncStore {
        private val state = SyncState(group, "fixture-device", "fixture-generation-$group")
        override suspend fun <T> transaction(block: (SyncState) -> T): T = synchronized(state) { block(state) }
    }

    /** Cloud storage with an inspect gate and a commit-failure switch. Every stage gets a unique
     *  publication descriptor: the ambiguous-commit check compares the visible head's descriptor
     *  with the one this call staged, a shared descriptor would make any old head look like a
     *  landed commit. */
    private class Storage : SyncDestination {
        private val permits = kotlinx.coroutines.channels.Channel<Unit>(kotlinx.coroutines.channels.Channel.UNLIMITED)
        @Volatile private var open = false
        var cut: RemoteCut? = null
        private var blocks = listOf<ByteArray>()
        private var staged: Pair<RemoteCut, List<ByteArray>>? = null
        private var stages = 0
        @Volatile var failCommit: SyncError? = null
        /** REV-SYNC P1-4а: the next inspect() throws — a migration whose FIRST inspect fails. */
        @Volatile var failInspect: SyncError? = null
        /** The next stage() waits for this gate (one-shot). */
        var stageGate: CompletableDeferred<Unit>? = null

        fun release() { open = true }

        suspend fun serve(snapshot: Snapshot, version: String = "fixture-version") {
            blocks = SnapshotBlocks.write(snapshot) { it }
            cut = RemoteCut(snapshot.group, snapshot.generation, snapshot.parent, blocks.size,
                emptySet(), version, "fixture-publication")
        }

        override suspend fun inspect(): RemoteCut? {
            failInspect?.let { throw SyncFailure(it) }
            if (!open) permits.receive()
            return cut
        }
        override suspend fun block(cut: RemoteCut, index: Int) = blocks[index]
        override suspend fun readPackets(cut: RemoteCut, progress: suspend (Int, Int?) -> Unit,
            receive: suspend (ByteArray) -> Unit) = Unit
        override suspend fun stage(publication: Publication, progress: suspend (Int, Int?) -> Unit): String {
            val gate = stageGate
            if (gate != null) { stageGate = null; gate.await() }
            val descriptor = "staged-fixture-${++stages}"
            val written = mutableListOf<ByteArray>()
            publication.writeBlocks { written += it; progress(written.size, null) }
            staged = RemoteCut(publication.group, publication.generation, publication.parent, written.size,
                emptySet(), "fixture-version", descriptor) to written
            return descriptor
        }
        override suspend fun commit(expectedVersion: String?, staged: String) {
            failCommit?.let { throw SyncFailure(it) }
            val value = requireNotNull(this.staged)
            require(value.first.publication == staged) { "committing a different staging" }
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
        val googleStorage = Storage()
        val onedriveStorage = Storage().apply { release() }
        /** REV-SYNC P1-4б: the Plasma Sync route's storage — the migrating route of the retry test. */
        val plasmaStorage = Storage().apply { release() }
        private val links = mutableMapOf<String, String>()
        private val http = OkHttpClient()
        private val connections = SyncConnections(runtime, object : ProviderLinkStore {
            override suspend fun read(providerId: String) = links[providerId]
            override suspend fun write(providerId: String, value: String) { links[providerId] = value }
            override suspend fun transaction(block: suspend () -> Unit) = block()
        }, mapOf(
            "google-drive" to { _: String -> googleStorage },
            "onedrive" to { _: String -> onedriveStorage },
            "plasma-sync" to { _: String -> plasmaStorage },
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

        /** REV-SYNC P1-4б: the Plasma Sync route — ключница с готовым грантом, хранилище в памяти,
          *  живого сервера нет (адрес не используется). Пароль/токен — фикстура этого теста. */
        private val plasmaFile = object : PrivateCredentialFile {
            override suspend fun read() = syncJson.encodeToString(PlasmaSyncGrant.serializer(),
                PlasmaSyncGrant("http://127.0.0.1:8080/", "srv", "tv", "fixture-token"))
            override suspend fun write(value: String) = Unit
            override suspend fun clear() = Unit
        }
        val plasma = PlasmaSyncController(scope, connections,
            PlasmaSyncProvider(http, PlasmaSyncTokenVault(plasmaFile)))

        fun migrations() = runtime.migration.value
        fun hasPlasmaLink() = links.containsKey("plasma-sync")

        suspend fun close() {
            google.close(); oneDrive.close()
            runtime.shutdown(); scope.cancel()
            http.connectionPool.evictAll()
            http.dispatcher.executorService.shutdown()
        }
    }

    /** Сбой перевода виден приложению как FAILED (не вопрос о данных), старое облако целое,
     *  «Синхронизировать сейчас» повторяет перевод и состояние очищается. */
    @Test fun `a failed dataset migration is visible, safe and retried by sync now`() = runBlocking {
        val fixture = Fixture(stallMs = 60_000)
        try {
            withTimeout(60_000) {
                fixture.googleStorage.release()
                // A second device published its set into the Google storage before the switch.
                val seed = SyncCore(MemoryStore("cloud-fixture"))
                seed.change(Address("favorites", "cloud-title"), kotlinx.serialization.json.JsonPrimitive(true))
                fixture.googleStorage.serve(seed.snapshot())

                // OneDrive links silently to the (still empty) local set; the TV then has user data.
                withTimeout(10_000) { assertNull(fixture.oneDrive.connect()) }
                fixture.core.change(Address("favorites", "local-title"), kotlinx.serialization.json.JsonPrimitive(true))
                val oldHead = requireNotNull(fixture.onedriveStorage.cut)
                assertEquals("fixture-local", oldHead.group)

                // Google asks; the answer switches the set. OneDrive's transfer waits at its stage gate.
                val choice = requireNotNull(withTimeout(10_000) { fixture.google.connect() })
                val gate = CompletableDeferred<Unit>()
                fixture.onedriveStorage.stageGate = gate
                withTimeout(20_000) { fixture.google.confirm(useCloud = true, choice) }
                assertEquals("the transfer is announced while it runs", MigrationState.PENDING,
                    withTimeout(10_000) { fixture.oneDrive.migration.first { it == MigrationState.PENDING } })

                // The transfer fails: the old cloud head survives and no question is published.
                fixture.onedriveStorage.failCommit = SyncError.OFFLINE
                gate.complete(Unit)
                assertEquals(MigrationState.FAILED,
                    withTimeout(20_000) { fixture.oneDrive.migration.first { it == MigrationState.FAILED } })
                assertEquals("the old cloud head survived the failed migration", oldHead.group,
                    fixture.onedriveStorage.cut?.group)
                assertEquals(oldHead.generation, fixture.onedriveStorage.cut?.generation)
                val status = fixture.oneDrive.status.value[fixture.oneDrive.providerId]
                assertNull("no question was published: $status", status?.error?.takeIf {
                    it == SyncError.INITIAL_CHOICE_REQUIRED || it == SyncError.GENERATION_CONFLICT ||
                        it == SyncError.BOOTSTRAP_REQUIRED
                })

                // «Синхронизировать сейчас» retries: the transfer lands and the state clears.
                fixture.onedriveStorage.failCommit = null
                fixture.oneDrive.syncNow()
                assertNull(withTimeout(20_000) { fixture.oneDrive.migration.first { it == null } })
                assertEquals("the storage now serves the chosen set", fixture.core.datasetIdentity().first,
                    fixture.onedriveStorage.cut?.group)
                assertEquals(fixture.core.datasetIdentity().second, fixture.onedriveStorage.cut?.generation)
            }
        } finally { fixture.close() }
    }

    /** REV-SYNC P1-4а: сбой ПЕРВОГО inspect перевода (он стоит до обработчика) должен давать FAILED
      *  с доступным повтором, а не застревать в PENDING, который holdOthers уже выставил до migrateRoute. */
    @Test fun `an inspect failure during migration lands FAILED not pending`() = runBlocking {
        val fixture = Fixture(stallMs = 60_000)
        try {
            withTimeout(60_000) {
                fixture.googleStorage.release()
                val seed = SyncCore(MemoryStore("cloud-fixture"))
                seed.change(Address("favorites", "cloud-title"), kotlinx.serialization.json.JsonPrimitive(true))
                fixture.googleStorage.serve(seed.snapshot())

                withTimeout(10_000) { assertNull(fixture.oneDrive.connect()) }
                fixture.core.change(Address("favorites", "local-title"), kotlinx.serialization.json.JsonPrimitive(true))

                val choice = requireNotNull(withTimeout(10_000) { fixture.google.connect() })
                // Первый inspect перевода OneDrive падает до начала переноса.
                fixture.onedriveStorage.failInspect = SyncError.OFFLINE
                withTimeout(20_000) { fixture.google.confirm(useCloud = true, choice) }
                // Состояние перевода — FAILED (повтор доступен), а не вечный PENDING.
                assertEquals(MigrationState.FAILED,
                    withTimeout(20_000) { fixture.oneDrive.migration.first { it == MigrationState.FAILED } })
            }
        } finally { fixture.close() }
    }

    /** REV-SYNC P1-4б: «Синхронизировать сейчас» для Plasma Sync повторяет FAILED-миграцию. Раньше
      *  syncNow звал только resumeRoute, который блокирует любой маршрут в карте миграций, — перевод
      *  оставался FAILED навсегда. Теперь повтор выполняет миграцию и состояние очищается. */
    @Test fun `sync now retries a failed plasma migration`() = runBlocking {
        val fixture = Fixture(stallMs = 60_000)
        try {
            withTimeout(60_000) {
                fixture.googleStorage.release()
                val seed = SyncCore(MemoryStore("cloud-fixture"))
                seed.change(Address("favorites", "cloud-title"), kotlinx.serialization.json.JsonPrimitive(true))
                fixture.googleStorage.serve(seed.snapshot())

                // Plasma Sync тихо подключается к пустому локальному набору (живой сервер не нужен).
                withTimeout(10_000) { fixture.plasma.restore() }
                fixture.core.change(Address("favorites", "local-title"), kotlinx.serialization.json.JsonPrimitive(true))

                val choice = requireNotNull(withTimeout(10_000) { fixture.google.connect() })
                // Перевод Plasma Sync падает на commit — состояние FAILED.
                fixture.plasmaStorage.failCommit = SyncError.OFFLINE
                withTimeout(20_000) { fixture.google.confirm(useCloud = true, choice) }
                assertEquals(MigrationState.FAILED,
                    withTimeout(20_000) { fixture.plasma.migration.first { it == MigrationState.FAILED } })

                // «Синхронизировать сейчас» повторяет перевод: набор заменяется, состояние очищается.
                fixture.plasmaStorage.failCommit = null
                fixture.plasma.syncNow()
                assertNull(withTimeout(20_000) { fixture.plasma.migration.first { it == null } })
                assertEquals("the storage now serves the chosen set", fixture.core.datasetIdentity().first,
                    fixture.plasmaStorage.cut?.group)
            }
        } finally { fixture.close() }
    }

    /** REV-SYNC P1-4: после 409 старого Plasma Sync успешный повтор доводит перенос соседнего
      *  маршрута в текущем процессе. Раньше connect завершал сохранённый намеренный перевод, но
      *  продолжение фоновых миграций осталось в ветви confirmLocked — соседний маршрут застревал
      *  в PENDING до перезапуска (проба ревью: other=PENDING, otherGenerationMatches=false). */
    @Test fun `a successful retry after the old server conflict completes the neighbor migration`() = runBlocking {
        val fixture = Fixture(stallMs = 60_000)
        try {
            withTimeout(60_000) {
                // OneDrive — единственный подключённый маршрут (тихий перевод в пустой набор).
                withTimeout(10_000) { assertNull(fixture.oneDrive.connect()) }
                fixture.core.change(Address("favorites", "local-title"), kotlinx.serialization.json.JsonPrimitive(true))

                // Хранилище Plasma Sync получает чужой непустой набор; restore загружает грант
                // и ставит вопрос о данных (маршрут Plasma ещё не подключён).
                val seed = SyncCore(MemoryStore("cloud-fixture"))
                seed.change(Address("favorites", "cloud-title"), kotlinx.serialization.json.JsonPrimitive(true))
                fixture.plasmaStorage.serve(seed.snapshot())
                withTimeout(10_000) { fixture.plasma.restore() }

                val choice = requireNotNull(withTimeout(10_000) { fixture.plasma.connect() })
                // Старый сервер отклоняет commit — 409 (GENERATION_CONFLICT).
                fixture.plasmaStorage.failCommit = SyncError.GENERATION_CONFLICT
                val failure = runCatching {
                    withTimeout(20_000) { fixture.plasma.confirm(choice, useServer = false) }
                }.exceptionOrNull()
                assertTrue("отказ GENERATION_CONFLICT дошёл до вызывающего",
                    failure is SyncFailure && (failure as SyncFailure).reason == SyncError.GENERATION_CONFLICT)
                assertEquals("the neighbor stays usable while the switch is rejected", emptyMap<String, MigrationState>(),
                    fixture.migrations())
                assertTrue(fixture.hasPlasmaLink())
                assertTrue(fixture.core.snapshot().records.any { it.address.entity == "local-title" })
                assertEquals(seed.snapshot().group, fixture.plasmaStorage.cut?.group)

                // Повтор: 409 снят, connect завершает сохранённый намеренный перевод.
                fixture.plasmaStorage.failCommit = null
                assertNull(withTimeout(20_000) { fixture.plasma.connect() })
                // Успешный повтор доводит перенос соседнего маршрута в текущем процессе:
                // состояние очищено, хранилище OneDrive обслуживает новый набор.
                assertNull(withTimeout(20_000) { fixture.oneDrive.migration.first { it == null } })
                assertEquals(fixture.core.datasetIdentity().first, fixture.onedriveStorage.cut?.group)
                assertEquals(fixture.core.datasetIdentity().second, fixture.onedriveStorage.cut?.generation)
            }
        } finally { fixture.close() }
    }
}
