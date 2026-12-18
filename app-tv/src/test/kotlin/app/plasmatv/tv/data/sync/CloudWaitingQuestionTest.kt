package app.plasmatv.tv.data.sync

import app.plasmatv.core.sync.*
import app.plasmatv.providers.sync.googledrive.*
import app.plasmatv.providers.sync.objectstore.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.serialization.json.JsonPrimitive
import okhttp3.OkHttpClient
import org.junit.Assert.*
import org.junit.Test

/**
 * Решение владельца 2026-12-10 (вариант C и 8b): состояние «ждёт решения» у облачного контроллера.
 * Чужая группа с неотправленными изменениями — вопрос и группа для окно; доказанный потомок без
 * неотправленных — тихое принятие; своя группа — не смена набора. Реальный контроллер и маршрут,
 * фейковое хранилище (как [app.plasmatv.tv.ui.sync.GoogleDataChoiceTest]).
 */
class CloudWaitingQuestionTest {
    private class FixedStore(group: String, generation: String) : SyncStore {
        private val state = SyncState(group, "fixture-device", generation)
        override suspend fun <T> transaction(block: (SyncState) -> T): T = synchronized(state) { block(state) }
    }

    private class Fixture {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val localGeneration = "fixture-generation-fixture-local"
        val core = SyncCore(FixedStore("fixture-local", localGeneration), clock = { 100 })
        private val runtime = SyncRuntime(scope, core, object : SyncRuntimeStore {
            override val revisions = emptyFlow<Pair<Long, Long>>()
            override suspend fun loadStatus() = emptyMap<String, ProviderStatus>()
            override suspend fun saveStatus(state: Map<String, ProviderStatus>) = Unit
        })
        private var cut: RemoteCut? = null
        private var blocks = listOf<ByteArray>()
        private var staged: Pair<RemoteCut, List<ByteArray>>? = null
        /** REV-SYNC P1-2a: the next commit fails with this error — as a file cloud does when the
          *  network drops or the server refuses the switch. */
        @Volatile var commitError: SyncError? = null
        /** REV-SYNC P1-6: the next commit waits for this gate — the transfer hangs mid-way;
          *  [commitStarted] signals that the commit has begun. */
        @Volatile var commitGate: CompletableDeferred<Unit>? = null
        @Volatile var commitStarted: CompletableDeferred<Unit>? = null
        /** REV-TV-BUG-1-2 P3-1: the next inspect waits for this gate — a comparison hangs mid-flight;
          *  [inspectStarted] signals it began, [inspectCount] counts every inspection. */
        @Volatile var inspectGate: CompletableDeferred<Unit>? = null
        @Volatile var inspectStarted: CompletableDeferred<Unit>? = null
        val inspectCount = java.util.concurrent.atomic.AtomicInteger(0)

        private val destination = object : SyncDestination {
            override suspend fun inspect(): RemoteCut? {
                inspectCount.incrementAndGet()
                val gate = inspectGate
                if (gate != null) { inspectStarted?.complete(Unit); gate.await() }
                return cut
            }
            override suspend fun block(cut: RemoteCut, index: Int) = blocks[index]
            override suspend fun readPackets(cut: RemoteCut, progress: suspend (Int, Int?) -> Unit, receive: suspend (ByteArray) -> Unit) = Unit
            override suspend fun stage(publication: Publication, progress: suspend (Int, Int?) -> Unit): String {
                val written = mutableListOf<ByteArray>()
                publication.writeBlocks { written += it }
                staged = RemoteCut(publication.group, publication.generation, publication.parent, written.size,
                    emptySet(), "next", "staged") to written
                return "staged"
            }
            override suspend fun commit(expectedVersion: String?, staged: String) {
                commitError?.let { throw SyncFailure(it) }
                val gate = commitGate
                if (gate != null) { commitStarted?.complete(Unit); gate.await() }
                val value = requireNotNull(this@Fixture.staged)
                cut = value.first
                blocks = value.second
            }
            override fun connect(routeId: String, port: SyncRoutePort, wake: () -> Unit) = object : SyncProvider {
                override val id = routeId
                override suspend fun exchange() = ExchangeResult(id, DeliveryScope.STORAGE, 0, 0)
            }
        }
        lateinit var controller: CloudSyncController

        /** Облако: чужая группа, [ancestors] — цепочка для «доказанный потомок». */
        suspend fun seedCloud(group: String, generation: String, ancestors: Set<String>, title: String = "cloud-title") {
            val remote = SyncCore(FixedStore(group, generation), clock = { 200 })
            remote.change(Address("favorites", title), JsonPrimitive(true))
            val snapshot = remote.snapshot()
            blocks = SnapshotBlocks.write(snapshot) { it }
            cut = RemoteCut(snapshot.group, snapshot.generation, snapshot.parent, blocks.size, ancestors, "v1", "published")
        }

        suspend fun open() {
            core.change(Address("favorites", "tv-title"), JsonPrimitive(true))
            val links = object : ProviderLinkStore {
                private var value: String? = null
                override suspend fun read(providerId: String) = value
                override suspend fun write(providerId: String, value: String) { this.value = value }
                override suspend fun transaction(block: suspend () -> Unit) = block()
            }
            val vault = object : TokenVault {
                override suspend fun load(): OAuthGrant = OAuthGrant("fixture-client", "fixture-credential",
                    "fictional-access", "fictional-refresh", Long.MAX_VALUE)
                override suspend fun save(grant: OAuthGrant) = error("No authorization or token refresh expected")
                override suspend fun clear() = error("No sign-out expected")
            }
            // Не запускать здесь: контроллер стартует внутри operation, когда облако уже Seeded —
            // иначе restoreConnection успевает соединиться до seeding и тест гонится сам с собой.
            controller = CloudSyncController(scope, SyncConnections(runtime, links,
                mapOf("google-drive" to { _: String -> destination })),
                GoogleDriveProvider(OkHttpClient(), "fixture-client", "fictional-client-secret", vault))
        }

        /** Все события журнала получены маршрутом этого облака: неотправленных изменений нет.
          *  Маршрут — «$providerId/out» (та же строка, что проверяет тихое принятие). */
        suspend fun sendEverything() {
            val route = "${controller.providerId}/out"
            val packet = core.packet(route)
            core.acknowledge(route, packet.generation, Receipt(packet.events.map { it.id }.toSet()))
        }

        suspend fun localTitles() = core.snapshot().records.filter { it.address.section == "favorites" }.map { it.address.entity }

        suspend fun close() {
            controller.close()
            runtime.shutdown()
            scope.cancel()
        }
    }

    private fun scenario(block: suspend Fixture.() -> Unit) = runBlocking {
        val fixture = Fixture()
        try {
            fixture.open()
            withTimeout(20_000) { fixture.block() }
        } finally {
            fixture.close()
        }
    }

    /** Чужая группа с неотправленными изменениями: вопрос есть, тихое принятие невозможно,
      *  контроллер называет группу нового набора — окно задаёт один вопрос на группу. */
    @Test fun `a foreign head with unsent changes waits for the answer`() = scenario {
        seedCloud("tv1-home", "cloud-gen", emptySet())
        val question = controller.waitingQuestion()
        assertNotNull("the cloud waits", question)
        assertEquals("tv1-home", question!!.group)
        assertFalse("unsent changes forbid the silent acceptance", controller.acceptForeignGroupIfProven())
        assertEquals("the replacement is not applied", listOf("tv-title"), localTitles())
        assertEquals("fixture-local", core.datasetIdentity().first)
    }

    /** Доказанный потомок без неотправленных изменений: новое поколение принимается молча,
      *  вопрос не задаётся, набор приходит. */
    @Test fun `a proven descendant with nothing unsent is accepted silently`() = scenario {
        seedCloud("tv1-home", "cloud-gen", setOf(localGeneration))
        sendEverything()
        assertTrue("the silent acceptance runs", controller.acceptForeignGroupIfProven())
        assertEquals("tv1-home", core.datasetIdentity().first)
        assertEquals("the chosen set arrived", listOf("cloud-title"), localTitles())
    }

    /** Своя группа — не смена набора: тихого принятия нет, набор тот же. */
    @Test fun `the same group is not a set change`() = scenario {
        seedCloud("fixture-local", "cloud-gen", emptySet())
        assertFalse("nothing is foreign", controller.acceptForeignGroupIfProven())
        assertEquals(listOf("tv-title"), localTitles())
    }

    @Test fun `a failed cloud answer keeps the mandatory window open`() = scenario {
        seedCloud("new-group", "cloud-gen", emptySet())
        val question = requireNotNull(controller.waitingQuestion())
        val prompt = DatasetSwitchPrompt()
        prompt.update(listOf(DatasetSwitchPrompt.Waiting("google", "Google Drive", question.group, question.confirm)),
            suppressed = false, networkAvailable = true)

        commitError = SyncError.OFFLINE
        prompt.answerShown(useCloud = false)
        assertEquals(DatasetSwitchPrompt.Phase.FAILED, prompt.state.value.phase)
        assertEquals(SyncError.OFFLINE, prompt.state.value.error)
        assertEquals(listOf("tv-title"), localTitles())
    }

    /** Решение владельца 2026-12-10 (8b, пер-маршрут): событие, подтверждённое только ДРУГИМ
      *  облаком, для маршрута этого облака неотправлено — тихое принятие невозможно, вопрос
      *  задаётся. Глобальная проверка Such событие не видит (другой маршрут его получил) и
      *  молча приняла бы чужую группу, потеряв событие у этого облака; пер-маршрутная видит. */
    @Test fun `an event confirmed only by another cloud is unsent for this route`() = scenario {
        seedCloud("tv1-home", "cloud-gen", setOf(localGeneration))
        // Изменение подтверждено другим маршрутом (другим облаком), но не маршрутом этого облака.
        val packet = core.packet("${controller.providerId}/out")
        core.acknowledge("another-cloud/out", packet.generation, Receipt(packet.events.map { it.id }.toSet()))
        assertFalse("unsent for this route forbids the silent acceptance", controller.acceptForeignGroupIfProven())
        assertEquals("the replacement is not applied", listOf("tv-title"), localTitles())
        assertEquals("fixture-local", core.datasetIdentity().first)
    }

    /** REV-SYNC P1-2а: ошибка при ответе в обязательном окне не закрывает окно — облако отвечает
      *  OFFLINE (сбой переноса): ошибка видна в окне, «Повторить» доступен и выполняет перенос;
      *  без сети остаётся «Продолжить без синхронизации». Ответ не считается данным, пока
      *  перенос не завершился (контроллер не глотает сбой confirm). */
    @Test fun `a failed answer keeps the window open with retry`() = scenario {
        seedCloud("tv1-home", "cloud-gen", emptySet())
        val question = requireNotNull(controller.waitingQuestion())
        commitError = SyncError.OFFLINE
        val prompt = DatasetSwitchPrompt()
        prompt.update(
            listOf(DatasetSwitchPrompt.Waiting(controller.providerId, "Google Диск", question.group, question.confirm)),
            suppressed = false, networkAvailable = true)
        prompt.answerShown(useCloud = true)
        val failed = prompt.state.value
        assertEquals(DatasetSwitchPrompt.Phase.FAILED, failed.phase)
        assertEquals(SyncError.OFFLINE, failed.error)
        assertTrue("offline allows «Продолжить без синхронизации»", failed.offline)
        assertEquals("набор не заменён: перенос не завершился", listOf("tv-title"), localTitles())
        assertEquals("fixture-local", core.datasetIdentity().first)
        // «Повторить» повторяет перенос: набор заменяется, окно закрывается.
        commitError = null
        prompt.retryShown()
        assertEquals(DatasetSwitchPrompt.Phase.HIDDEN, prompt.state.value.phase)
        assertEquals("tv1-home", core.datasetIdentity().first)
        assertEquals("the chosen set arrived", listOf("cloud-title"), localTitles())
    }

    /** REV-SYNC P1-6: отмена вызывающего во время ответа — не успешный ответ. confirm пробрасывает
      *  отмену (не глотает её), окно остаётся согласованным с ожиданием; сам перенос продолжается
      *  в собственном scope контроллера (выход с экрана не прерывает его). */
    @Test fun `a cancelled answer is not counted as successful`() = scenario {
        seedCloud("tv1-home", "cloud-gen", emptySet())
        val question = requireNotNull(controller.waitingQuestion())
        val gate = CompletableDeferred<Unit>()
        val started = CompletableDeferred<Unit>()
        commitGate = gate
        commitStarted = started
        val prompt = DatasetSwitchPrompt()
        prompt.update(
            listOf(DatasetSwitchPrompt.Waiting(controller.providerId, "Google Диск", question.group, question.confirm)),
            suppressed = false, networkAvailable = true)
        coroutineScope {
            val answer = launch { prompt.answerShown(useCloud = true) }
            started.await() // перенос завис на commit; вызывающий ждёт результата
            answer.cancelAndJoin()
        }
        // Отмена — не успешный ответ: окно согласовано с текущим ожиданием, набор не заменён.
        assertEquals(DatasetSwitchPrompt.Phase.ASKING, prompt.state.value.phase)
        assertEquals("набор не заменён: перенос не завершился", listOf("tv-title"), localTitles())
        assertEquals("fixture-local", core.datasetIdentity().first)
        // Перенос продолжается в собственном scope контроллера: снятие ворот завершает его.
        gate.complete(Unit)
    }

    /** REV-TV-BUG-1-2 P3-1: отмена сравнения в момент сетевого запроса не снимает вопрос.
      *  waitingQuestion() пробрасывает CancellationException до записи mutableError и очистки
      *  pendingQuestion; авто-подключение сообщает сохранённый вопрос без повторного сравнения
      *  (иначе второй preview обнулил бы ответ в полёте — STALE_CHOICE). */
    @Test fun `a cancelled comparison keeps the pending question`() = scenario {
        seedCloud("tv1-home", "cloud-gen", emptySet())
        val first = requireNotNull(controller.waitingQuestion())
        assertEquals("tv1-home", first.group)
        // Gate the next inspect so the second comparison hangs mid-flight, then cancel it.
        val started = CompletableDeferred<Unit>()
        inspectGate = CompletableDeferred<Unit>()
        inspectStarted = started
        coroutineScope {
            val second = launch { controller.waitingQuestion() }
            started.await()
            second.cancelAndJoin()
        }
        val before = inspectCount.get()
        inspectGate = null
        val reported = controller.connectAutomatically()
        assertNotNull("the pending question survives cancellation", reported)
        assertEquals("no re-compare over the pending question", before, inspectCount.get())
    }

    @Test fun `an alternative in an auto answer error cannot replace a different remote dataset`() = scenario {
        seedCloud("foreign", "cloud-gen", emptySet(), title = "foreign-title")
        val foreign = requireNotNull(controller.waitingQuestion())
        val prompt = DatasetSwitchPrompt()
        val initial = DatasetSwitchPrompt.Waiting("google", "Google", "shown") {}
        prompt.update(listOf(initial), false, true)
        prompt.answerShown(useCloud = false)
        val unrelated = DatasetSwitchPrompt.Waiting(controller.providerId, "Drive", foreign.group, foreign.confirm)
        val lateCalls = mutableListOf<Boolean>()
        val late = DatasetSwitchPrompt.Waiting("onedrive", "OneDrive", "shown") {
            lateCalls += it
            if (lateCalls.size == 1) throw SyncFailure(SyncError.STORAGE)
        }
        prompt.update(listOf(initial, unrelated, late), false, true)
        assertEquals("shown", prompt.state.value.group)
        prompt.answerShown(useCloud = true)
        assertEquals(listOf("tv-title"), localTitles())
        assertEquals("fixture-local", core.datasetIdentity().first)
        assertEquals(listOf(false, true), lateCalls)
        assertEquals("foreign", prompt.state.value.group)
    }

    @Test fun `a route whose head changed cannot apply the earlier cloud answer`() = scenario {
        seedCloud("shown", "shown-gen", emptySet())
        val question = requireNotNull(controller.waitingQuestion())
        seedCloud("foreign", "foreign-gen", emptySet(), title = "foreign-title")
        val result = runCatching { question.confirm(true) }
        assertEquals(SyncError.STALE_CHOICE, (result.exceptionOrNull() as? SyncFailure)?.reason)
        assertEquals("fixture-local", core.datasetIdentity().first)
        assertEquals(listOf("tv-title"), localTitles())
    }
}
