package app.plasmatv.tv.data.sync

import app.plasmatv.core.sync.*
import app.plasmatv.providers.sync.googledrive.*
import app.plasmatv.providers.sync.objectstore.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.serialization.json.JsonPrimitive
import app.plasmatv.tv.ui.settings.cloudNeedsSignIn
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import java.util.UUID
import org.junit.Assert.*
import org.junit.Test

/**
 * Решение владельца 2026-12-10 (8b и вариант C): [SwitchWatcher] — драйвер обязательного вопроса.
 * Облако ждёт (чужая группа) — watcher собирает вопрос с группой; доказанный потомок без
 * неотправленных — тихое принятие без вопроса; появление во время работы — воркер встаёт в PAUSED,
 * вопрос появляется без перезапуска. Реальный контроллер, маршрут и воркер (reconcile), фейковое
 * хранилище.
 */
class SwitchWatcherTest {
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
        @Volatile var inspectError: SyncError? = null
        @Volatile var workerError: SyncError? = null
        @Volatile var refreshOnInspect = false
        @Volatile var allowSignIn = false
        private lateinit var google: GoogleDriveProvider
        var grant: OAuthGrant? = null
            private set
        private var cut: RemoteCut? = null
        private var blocks = listOf<ByteArray>()
        private var staged: Pair<RemoteCut, List<ByteArray>>? = null

        private val destination = object : SyncDestination {
            override suspend fun inspect(): RemoteCut? {
                inspectError?.let { throw SyncFailure(it) }
                if (refreshOnInspect) google.destination("fixture-credential").inspect()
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
                val value = requireNotNull(this@Fixture.staged)
                cut = value.first
                blocks = value.second
            }
            // Realistic worker: the exchange reconciles the head, so a foreign group pauses the route
            // with INITIAL_CHOICE_REQUIRED — exactly what the root modal must observe.
            override fun connect(routeId: String, port: SyncRoutePort, wake: () -> Unit) = object : SyncProvider {
                override val id = routeId
                override suspend fun exchange(): ExchangeResult {
                    workerError?.let { throw SyncFailure(it) }
                    val head = this@Fixture.cut
                    if (head != null) port.reconcile(head)
                    return ExchangeResult(id, DeliveryScope.STORAGE, 0, 0)
                }
            }
        }
        lateinit var controller: CloudSyncController
        lateinit var watcher: SwitchWatcher

        suspend fun seedCloud(group: String, generation: String, ancestors: Set<String>, title: String = "cloud-title") {
            val remote = SyncCore(FixedStore(group, generation), clock = { 200 })
            remote.change(Address("favorites", title), JsonPrimitive(true))
            val snapshot = remote.snapshot()
            blocks = SnapshotBlocks.write(snapshot) { it }
            cut = RemoteCut(snapshot.group, snapshot.generation, snapshot.parent, blocks.size, ancestors, "v1", "published")
        }

        suspend fun open(startWatcher: Boolean = true) {
            core.change(Address("favorites", "tv-title"), JsonPrimitive(true))
            val links = object : ProviderLinkStore {
                private var value: String? = null
                override suspend fun read(providerId: String) = value
                override suspend fun write(providerId: String, value: String) { this.value = value }
                override suspend fun transaction(block: suspend () -> Unit) = block()
            }
            grant = OAuthGrant("fixture-client", "fixture-credential", UUID.randomUUID().toString(),
                UUID.randomUUID().toString(), if (refreshOnInspect) 0 else Long.MAX_VALUE)
            val vault = object : TokenVault {
                override suspend fun load() = grant
                override suspend fun save(grant: OAuthGrant) { this@Fixture.grant = grant }
                override suspend fun clear() { grant = null }
            }
            val client = OkHttpClient.Builder().addInterceptor { chain ->
                val request = chain.request()
                check(request.url.host == "oauth2.googleapis.com")
                val (code, body) = when (request.url.encodedPath) {
                    "/device/code" -> {
                        check(allowSignIn)
                        200 to """{"device_code":"${UUID.randomUUID()}","user_code":"TEST","verification_url":"https://www.google.com/device","expires_in":60,"interval":1}"""
                    }
                    "/token" -> if (allowSignIn) {
                        200 to """{"access_token":"${UUID.randomUUID()}","refresh_token":"${UUID.randomUUID()}","expires_in":3600}"""
                    } else 400 to """{"error":"invalid_grant"}"""
                    else -> error("Unexpected OAuth request")
                }
                Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(code)
                    .message("Fixture").body(body.toResponseBody()).build()
            }.build()
            google = GoogleDriveProvider(client, "fixture-client", UUID.randomUUID().toString(), vault)
            controller = CloudSyncController(scope, SyncConnections(runtime, links,
                mapOf("google-drive" to { _: String -> destination })), google)
            watcher = SwitchWatcher(scope, listOf(SwitchWatcher.Cloud("google", "Google Диск", controller)))
            if (startWatcher) watcher.start()
        }

        /** Все события журнала получены маршрутом этого облака: неотправленных изменений нет. */
        suspend fun sendEverything() {
            val route = "${controller.providerId}/out"
            val packet = core.packet(route)
            core.acknowledge(route, packet.generation, Receipt(packet.events.map { it.id }.toSet()))
        }

        // Маршрут идентифицируется id провайдера («google»), тип («google-drive») — фабрика хранилища.
        fun status() = runtime.status.value[controller.providerId]

        suspend fun awaitWaiting(): DatasetSwitchPrompt.Waiting =
            withTimeout(20_000) { watcher.waiting.first { it.isNotEmpty() } }.first()

        suspend fun close() {
            controller.close()
            runtime.shutdown()
            scope.cancel()
        }
    }

    private fun scenario(startWatcher: Boolean = true, block: suspend Fixture.() -> Unit) = runBlocking {
        val fixture = Fixture()
        try {
            fixture.open(startWatcher)
            withTimeout(20_000) { fixture.block() }
        } finally {
            fixture.close()
        }
    }

    /** Запуск с ожидающим выбором: чужая группа с неотправленными изменениями — вопрос собран,
      *  группа названа (один ответ на группу), тихое принятие невозможно. */
    @Test fun `a waiting cloud is collected with its group`() = scenario {
        seedCloud("tv1-home", "cloud-gen", emptySet())
        controller.start()
        val waiting = awaitWaiting()
        assertEquals("google", waiting.key)
        assertEquals("tv1-home", waiting.group)
        assertEquals(listOf("tv-title"), core.snapshot().records.filter { it.address.section == "favorites" }.map { it.address.entity })
    }

    /** Доказанный потомок без неотправленных: тихое принятие, вопроса нет, набор приходит. */
    @Test fun `a proven descendant is accepted without a question`() = scenario {
        seedCloud("tv1-home", "cloud-gen", setOf(localGeneration))
        sendEverything()
        controller.start()
        // Тихое принятие: набор приходит (группа меняется — иначе нечем).
        withTimeout(20_000) {
            while (core.datasetIdentity().first != "tv1-home") delay(10)
        }
        assertTrue("the set arrived", core.snapshot().records.any { it.address.section == "favorites" && it.address.entity == "cloud-title" })
        // Вопрос не задаётся: ошибка снята, ожидание пусто — принятие прошло, вопроса не будет.
        withTimeout(20_000) {
            while (controller.error.value == SyncError.INITIAL_CHOICE_REQUIRED) delay(10)
        }
        assertTrue("no question was asked", watcher.waiting.value.isEmpty())
    }

    @Test fun `Google invalid grant at startup is visible in settings and the recovery window`() = runBlocking {
        val fixture = Fixture()
        try {
            fixture.refreshOnInspect = true
            fixture.seedCloud("fixture-local", fixture.localGeneration, emptySet())
            fixture.open()
            fixture.controller.start()
            val waiting = fixture.awaitWaiting()
            val prompt = DatasetSwitchPrompt()
            prompt.update(listOf(waiting), suppressed = false, networkAvailable = true)
            assertTrue(prompt.state.value.needsSignIn)
            assertEquals(ProviderAuthPhase.REAUTH_REQUIRED, fixture.controller.authState.value.phase)
            assertTrue(cloudNeedsSignIn(fixture.controller.authState.value.phase, fixture.controller.error.value, fixture.status()))
            assertTrue(fixture.grant?.reauthRequired == true)
            assertEquals("fixture-local", fixture.core.datasetIdentity().first)
        } finally {
            fixture.close()
        }
    }

    @Test fun `signing in again resumes the same cloud group without accepting a data choice`() = runBlocking {
        val fixture = Fixture()
        try {
            fixture.refreshOnInspect = true
            fixture.seedCloud("fixture-local", fixture.localGeneration, emptySet())
            fixture.open()
            fixture.controller.start()
            assertEquals(SyncError.AUTHORIZATION, fixture.awaitWaiting().initialError)

            fixture.refreshOnInspect = false
            fixture.allowSignIn = true
            fixture.controller.beginReauthentication()
            withTimeout(10_000) {
                fixture.controller.enabled.first { it }
                fixture.watcher.waiting.first { it.isEmpty() }
            }
            assertEquals(ProviderAuthPhase.AUTHORIZED, fixture.controller.authState.value.phase)
            assertEquals("fixture-local", fixture.core.datasetIdentity().first)
            assertTrue(fixture.core.snapshot().records.any { it.address.entity == "tv-title" })
        } finally {
            fixture.close()
        }
    }

    @Test fun `settings ask about the foreign group after re-login from a worker authorization pause`() = scenario {
        val previousCredential = pauseWorkerForAuthorization()
        seedCloud("tv1-home", "cloud-gen", emptySet())
        allowSignIn = true
        controller.beginReauthentication()
        withTimeout(5_000) { controller.error.first { it == SyncError.INITIAL_CHOICE_REQUIRED } }
        val auth = controller.authState.value
        assertEquals(ProviderAuthPhase.AUTHORIZED, auth.phase)
        assertNotEquals(previousCredential, auth.credentialId)
        assertFalse(cloudNeedsSignIn(auth.phase, controller.error.value, status()))
        assertEquals("tv1-home", withTimeout(5_000) {
            watcher.waiting.first { it.singleOrNull()?.group != null }.single().group
        })
        assertEquals("fixture-local", core.datasetIdentity().first)
    }

    @Test fun `relogin keeps the mandatory window visible while watcher refreshes the group`() = scenario {
        pauseWorkerForAuthorization()
        seedCloud("tv1-home", "cloud-gen", emptySet())
        val prompt = DatasetSwitchPrompt()
        prompt.update(watcher.waiting.value, suppressed = false, networkAvailable = true)
        prompt.beginLoading(requireNotNull(prompt.state.value.question))
        val phases = java.util.Collections.synchronizedList(mutableListOf(prompt.state.value.phase))
        val observe = CoroutineScope(currentCoroutineContext()).launch(Dispatchers.Unconfined) {
            watcher.waiting.collect { waiting ->
                prompt.update(waiting, suppressed = false, networkAvailable = true)
                phases += prompt.state.value.phase
            }
        }
        allowSignIn = true
        controller.beginReauthentication()
        val refreshed = withTimeout(5_000) { watcher.waiting.first { it.singleOrNull()?.group != null } }
        assertEquals("tv1-home", refreshed.single().group)
        assertFalse("refresh must not publish an empty window between login and group question: $phases",
            phases.contains(DatasetSwitchPrompt.Phase.HIDDEN))
        observe.cancelAndJoin()
    }

    @Test fun `a post-login timeout keeps recovery open with retry and continue offline until resolved`() = scenario {
        val previousCredential = pauseWorkerForAuthorization()
        val prompt = DatasetSwitchPrompt()
        prompt.update(watcher.waiting.value, suppressed = false, networkAvailable = true)
        val question = requireNotNull(prompt.state.value.question)
        val uiScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val observe = uiScope.launch(Dispatchers.Unconfined) {
            watcher.waiting.collect { waiting ->
                prompt.update(waiting, suppressed = false, networkAvailable = true)
            }
        }
        try {
            inspectError = SyncError.TIMEOUT
            allowSignIn = true
            controller.beginReauthentication()
            withTimeout(5_000) { controller.error.first { it == SyncError.TIMEOUT } }
            val auth = controller.authState.value
            assertEquals(ProviderAuthPhase.AUTHORIZED, auth.phase)
            assertNotEquals(previousCredential, auth.credentialId)
            val recovery = app.plasmatv.tv.ui.sync.switchRecoveryDataChoice(uiScope, prompt, question, controller)
            recovery.compare()
            withTimeout(5_000) { recovery.state.first { !it.busy && it.error == SyncError.TIMEOUT } }
            assertFalse("watcher keeps recovery waiting on post-login timeout", watcher.waiting.value.isEmpty())
            assertEquals(DatasetSwitchPrompt.Phase.FAILED, prompt.state.value.phase)
            val sheet = requireNotNull(app.plasmatv.tv.ui.sync.switchModalSheetModel(
                prompt.state.value, recovery.state.value, controller.downloadProgress.value))
            assertFalse(sheet.busy)
            assertEquals(SyncError.TIMEOUT, sheet.error)
            assertTrue(sheet.focusRetry)
            assertTrue(sheet.showContinueOffline)
            assertEquals("fixture-local", core.datasetIdentity().first)

            // Retry after network recovers links silently and closes the mandatory window.
            workerError = null
            inspectError = null
            recovery.compare()
            withTimeout(5_000) { watcher.waiting.first { it.isEmpty() } }
            assertEquals(DatasetSwitchPrompt.Phase.HIDDEN, prompt.state.value.phase)
        } finally {
            observe.cancelAndJoin()
            uiScope.cancel()
        }
    }

    @Test fun `repeat authorization error after new grant settles to FAILED without sticking in WORKING`() = scenario {
        pauseWorkerForAuthorization()
        val prompt = DatasetSwitchPrompt()
        prompt.update(watcher.waiting.value, suppressed = false, networkAvailable = true)
        val question = requireNotNull(prompt.state.value.question)
        val uiScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val observe = uiScope.launch(Dispatchers.Unconfined) {
            watcher.waiting.collect { waiting ->
                prompt.update(waiting, suppressed = false, networkAvailable = true)
            }
        }
        try {
            inspectError = SyncError.AUTHORIZATION
            allowSignIn = true
            controller.beginReauthentication()
            withTimeout(5_000) { controller.authState.first { it.phase == ProviderAuthPhase.AUTHORIZED } }
            val recovery = app.plasmatv.tv.ui.sync.switchRecoveryDataChoice(uiScope, prompt, question, controller)
            recovery.compare()
            withTimeout(5_000) { recovery.state.first { !it.busy && it.error == SyncError.AUTHORIZATION } }
            assertEquals("WORKING must settle to FAILED on repeat AUTHORIZATION",
                DatasetSwitchPrompt.Phase.FAILED, prompt.state.value.phase)
            val sheet = requireNotNull(app.plasmatv.tv.ui.sync.switchModalSheetModel(
                prompt.state.value, recovery.state.value, controller.downloadProgress.value))
            assertFalse(sheet.busy)
            assertEquals(SyncError.AUTHORIZATION, sheet.error)
            assertTrue(sheet.focusRetry)
            assertTrue("after repeat AUTHORIZATION the modal must offer Continue without syncing", sheet.showContinueOffline)
            // Continue without syncing closes the current question while preserving local data.
            prompt.dispatch(DatasetSwitchPrompt.Action.ContinueOffline(requireNotNull(prompt.state.value.question)))
            assertEquals(DatasetSwitchPrompt.Phase.HIDDEN, prompt.state.value.phase)
            assertEquals("fixture-local", core.datasetIdentity().first)
            controller.signOut()
            withTimeout(5_000) { watcher.waiting.first { it.isEmpty() } }
        } finally {
            observe.cancelAndJoin()
            uiScope.cancel()
        }
    }

    @Test fun `timeout then retry returning authorization keeps auth error and continue offline across waiting replacement`() = scenario {
        pauseWorkerForAuthorization()
        val prompt = DatasetSwitchPrompt()
        prompt.update(watcher.waiting.value, suppressed = false, networkAvailable = true)
        val firstQuestion = requireNotNull(prompt.state.value.question)
        val uiScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val observe = uiScope.launch(Dispatchers.Unconfined) {
            watcher.waiting.collect { waiting ->
                prompt.update(waiting, suppressed = false, networkAvailable = true)
            }
        }
        try {
            inspectError = SyncError.TIMEOUT
            allowSignIn = true
            controller.beginReauthentication()
            withTimeout(5_000) { controller.error.first { it == SyncError.TIMEOUT } }
            val firstRecovery = app.plasmatv.tv.ui.sync.switchRecoveryDataChoice(uiScope, prompt, firstQuestion, controller)
            firstRecovery.compare()
            withTimeout(5_000) { firstRecovery.state.first { !it.busy && it.error == SyncError.TIMEOUT } }
            assertEquals(SyncError.TIMEOUT, prompt.state.value.recoveryError)

            // Retry gets AUTHORIZATION: watcher transitions REFRESHING -> SIGN_IN with a brand new Waiting/QuestionId.
            inspectError = SyncError.AUTHORIZATION
            firstRecovery.compare()
            withTimeout(5_000) { firstRecovery.state.first { !it.busy && it.error == SyncError.AUTHORIZATION } }
            withTimeout(5_000) {
                prompt.state.first { it.question != null && it.question != firstQuestion }
            }
            val replacedState = prompt.state.value
            val replacedQuestion = requireNotNull(replacedState.question)
            assertNotEquals(firstQuestion, replacedQuestion)
            assertEquals(DatasetSwitchPrompt.Phase.FAILED, replacedState.phase)
            assertTrue(replacedState.needsSignIn)
            assertEquals("auth error must survive Waiting replacement on the same route",
                SyncError.AUTHORIZATION, replacedState.recoveryError)
            // Fresh DataChoiceState keyed by the new QuestionId (as in Compose remember(question, cloud))
            // yields null sheet model -> shows DatasetSignInRecovery with recoveryError and ContinueOffline.
            val freshRecovery = app.plasmatv.tv.ui.sync.switchRecoveryDataChoice(uiScope, prompt, replacedQuestion, controller)
            assertNull(app.plasmatv.tv.ui.sync.switchModalSheetModel(
                replacedState, freshRecovery.state.value, controller.downloadProgress.value))
            prompt.dispatch(DatasetSwitchPrompt.Action.ContinueOffline(replacedQuestion))
            assertEquals(DatasetSwitchPrompt.Phase.HIDDEN, prompt.state.value.phase)
            assertEquals("fixture-local", core.datasetIdentity().first)
        } finally {
            observe.cancelAndJoin()
            uiScope.cancel()
        }
    }

    @Test fun `silent relogin drops recovery modal when first sync enters retry on network failure`() = scenario {
        pauseWorkerForAuthorization()
        workerError = SyncError.TIMEOUT
        allowSignIn = true
        controller.beginReauthentication()
        withTimeout(5_000) {
            controller.status.first { it[controller.providerId]?.phase == ProviderPhase.WAITING_RETRY }
            controller.enabled.first { it }
        }
        assertTrue(controller.enabled.value)
        assertEquals(ProviderAuthPhase.AUTHORIZED, controller.authState.value.phase)
        withTimeout(3_000) { watcher.waiting.first { it.isEmpty() } }
    }

    private suspend fun Fixture.pauseWorkerForAuthorization(): String {
        workerError = SyncError.AUTHORIZATION
        controller.start()
        assertEquals(SyncError.AUTHORIZATION, awaitWaiting().initialError)
        assertEquals(ProviderPhase.PAUSED, status()?.phase)
        assertEquals(SyncError.AUTHORIZATION, status()?.error)
        // Worker can pause on AUTHORIZATION before connect() returns to set mutableEnabled = true.
        withTimeout(5_000) { controller.enabled.first { it } }
        assertTrue(controller.enabled.value)
        return requireNotNull(controller.authState.value.credentialId)
    }

    @Test fun `authorization failure during an answer allows disconnect without replacing data`() = scenario {
        seedCloud("tv1-home", "cloud-gen", emptySet())
        val first = awaitChoiceAfterStart()
        // The group has already been captured. Access goes away before the user confirms.
        inspectError = SyncError.AUTHORIZATION
        val prompt = DatasetSwitchPrompt()
        prompt.update(listOf(first), suppressed = false, networkAvailable = true)
        prompt.answerShown(useCloud = true)
        assertEquals(SyncError.AUTHORIZATION, prompt.state.value.error)
        assertEquals("fixture-local", core.datasetIdentity().first)

        val recovery = watcher.waiting.first { it.singleOrNull()?.group == null }.single()
        prompt.update(listOf(recovery), suppressed = false, networkAvailable = true)
        assertEquals(SyncError.AUTHORIZATION, prompt.state.value.error)
        controller.signOut()
        watcher.waiting.first { it.isEmpty() }
        assertEquals("fixture-local", core.datasetIdentity().first)
        assertTrue(core.snapshot().records.any { it.address.entity == "tv-title" })
    }

    @Test fun `a failed comparison reports a retryable error without asking about an unknown group`() = scenario(startWatcher = false) {
        seedCloud("tv1-home", "cloud-gen", emptySet())
        controller.start()
        withTimeout(5_000) { controller.error.first { it == SyncError.INITIAL_CHOICE_REQUIRED } }
        inspectError = SyncError.TIMEOUT
        // REV-TV-BUG-1-2 P2-1: the error reaches TIMEOUT before the episode finishes, and a waiting
        // question emitted by a regression is replaced by a drop moments later — a StateFlow collector
        // on a busy dispatcher can conflate the brief emission away. An unconfined collector handles
        // every emission synchronously on the emitting thread, so it cannot be missed; poll a bounded
        // window (the episode's replace happens without suspension right after the error is set) so
        // the check does not depend on thread scheduling.
        val collected = java.util.concurrent.CopyOnWriteArrayList<DatasetSwitchPrompt.Waiting>()
        val observer = scope.launch(Dispatchers.Unconfined) {
            watcher.waiting.collect { list -> collected.addAll(list) }
        }
        watcher.start()
        withTimeout(5_000) { controller.error.first { it == SyncError.TIMEOUT } }
        val deadline = System.nanoTime() + 2_000_000_000L
        while (collected.none { it.group == null } && System.nanoTime() < deadline) delay(50)
        observer.cancelAndJoin()
        assertTrue("a failed comparison must not ask about an unknown group", collected.none { it.group == null })
        assertTrue("the failed comparison asks nothing", collected.isEmpty())
        inspectError = null
        val choice = requireNotNull(controller.connectAutomatically())
        assertTrue(choice.cloudExists)
        assertEquals("tv1-home", awaitWaiting().group)
        assertEquals("fixture-local", core.datasetIdentity().first)
    }

    private suspend fun Fixture.awaitChoiceAfterStart(): DatasetSwitchPrompt.Waiting {
        controller.start()
        return awaitWaiting()
    }

    /** Появление во время работы: маршрут связан и работает, облако уходит в чужую группу —
      *  воркер встаёт в PAUSED с INITIAL_CHOICE_REQUIRED, вопрос появляется без перезапуска. */
    @Test fun `a question appearing at runtime is collected`() = scenario {
        // Пустое облако: локальный набор связан молча, воркер начинает работать.
        controller.start()
        withTimeout(20_000) {
            while (status()?.phase == null || status()!!.phase == ProviderPhase.RUNNING) delay(10)
            controller.enabled.first { it }
        }
        assertEquals("the route is attached", true, controller.enabled.value)
        // Другой телевизор сменил набор: голова облака — чужая группа.
        seedCloud("tv1-home", "cloud-gen", emptySet())
        controller.syncNow()
        val waiting = awaitWaiting()
        assertEquals("tv1-home", waiting.group)
        assertEquals(ProviderPhase.PAUSED, status()?.phase)
    }
}
