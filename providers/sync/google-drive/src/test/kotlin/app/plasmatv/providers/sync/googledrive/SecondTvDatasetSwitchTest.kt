package app.plasmatv.providers.sync.googledrive

import app.plasmatv.core.sync.*
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * SYNC-MULTI шаг 3 (BUG-CLOUD-HANG-2) + решение владельца 2026-12-10 (SYNC-DECISIONS): ТВ1 и ТВ2
 * связаны с одними облаками. На ТВ1 выбирают набор Google — остальные облака уезжают на новую
 * группу ([SyncRuntime.republishOthers]). Что видит ТВ2 у каждого провайдера? Два настоящих
 * [SyncRuntime] с общими in-memory хранилищами (B2 поверх [B2Drive]):
 *  * переведённое облако (новая группа): воркер ТВ2 получает INITIAL_CHOICE_REQUIRED, маршрут
 *    встаёт в PAUSED, UI показывает выбор данных; несинхронизированные изменения ТВ2 остаются
 *    локальными (молчаливой потери нет);
 *  * облако подтверждённого маршрута (та же группа, новое поколение): решение владельца 2026-12-10
 *    — молчаливый барьер поколения отменён. С несинхронизированными изменениями ТВ2 воркер встаёт
 *    в PAUSED с ошибкой и ждёт решения пользователя («Обновить»/«Позже»); без них замена
 *    поколения происходит молча, как и прежде.
 * Маршруты, набор и хранение — настоящие; ТВ2 «офлайн во время смены» — [SyncRuntime.onNetworkChanged].
 * Тест-страж «изменения ТВ2 не теряются молча» проверяет инвариант в сильнейшей верной форме
 * для обеих конфигураций.
 */
class SecondTvDatasetSwitchTest {
    @get:Rule val temp = TemporaryFolder()

    /** One device: the local set, the runtime, the link store and its routes. */
    private class Rig(scope: CoroutineScope, group: String, generation: String? = null, device: String = "sim-$group") {
        val core = SyncCore(object : SyncStore {
            val state = SyncState(group, device, generation ?: "generation-$group")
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

    private fun B2Drive.dataset() = destination()

    /** What a fresh empty TV reads from this cloud: the entities that reached the visible set. */
    private suspend fun cloudEntities(scope: CoroutineScope, drive: B2Drive): Set<String> {
        val reader = Rig(scope, "reader-${System.nanoTime()}", device = "sim-reader")
        try {
            reader.route("reader", drive.dataset()).connect()
            return reader.core.snapshot().records.map { it.address.entity }.toSet()
        } finally { reader.shutdown() }
    }

    /** Waits until every route's worker has finished an attempt (nothing RUNNING, an attempt happened)
     *  AND the focused statuses stay unchanged for [stableMs]. Attaching a route wakes its worker twice
     *  ([SyncScheduler] start + resume); under load the worker can run between the two wakes and perform
     *  a second pass, so returning at the first non-RUNNING poll can land in the gap between passes and
     *  a queued pass would then race the test's next step. The stable window proves no further pass is
     *  pending before the caller reads the status or triggers the next exchange. */
    private suspend fun awaitQuiet(runtime: SyncRuntime, ids: List<String>, timeoutMs: Long = 20_000, stableMs: Long = 250) {
        val deadline = System.currentTimeMillis() + timeoutMs
        var last: Map<String, ProviderStatus?>? = null
        var stableSince = 0L
        while (System.currentTimeMillis() < deadline) {
            val now = runtime.status.value
            val quiet = ids.all { id -> now[id]?.let { it.lastAttemptMs != null && it.phase != ProviderPhase.RUNNING } == true }
            val focused = ids.associateWith { now[it] }
            if (quiet && focused == last && System.currentTimeMillis() - stableSince >= stableMs) return
            if (!quiet || focused != last) { last = focused; stableSince = System.currentTimeMillis() }
            delay(20)
        }
        throw AssertionError("routes never went quiet: ${runtime.status.value}")
    }

    /** Waits until every route publishes a terminal status DIFFERENT from [before] — a fresh attempt,
     *  not the leftover of the previous one ([SyncRuntime.syncNow] only wakes the worker).
     *  RUNNING and WAITING_NETWORK are not attempt results: the worker is between passes or offline. */
    private suspend fun awaitNewSettled(runtime: SyncRuntime, ids: List<String>,
        before: Map<String, ProviderStatus>, timeoutMs: Long = 20_000): Map<String, ProviderStatus> {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            val now = runtime.status.value
            if (ids.all { id ->
                val s = now[id]
                s != null && s != before[id] && s.lastAttemptMs != null &&
                    s.phase != ProviderPhase.RUNNING && s.phase != ProviderPhase.WAITING_NETWORK
            }) return ids.associateWith { requireNotNull(now[it]) }
            delay(20)
        }
        throw AssertionError("statuses never settled: ${runtime.status.value}")
    }

    /** The unsynced change of a TV: a viewing position that never leaves the device
     *  (progress leaves at once only when finished; the batch interval is minutes). */
    private suspend fun unsyncedPosition(rig: Rig) =
        rig.core.change(Address("progress", "movie-offline"), JsonObject(mapOf("positionMs" to JsonPrimitive(120_000))))

    private suspend fun unsyncedPosition(core: SyncCore) =
        core.change(Address("progress", "movie-offline"), JsonObject(mapOf("positionMs" to JsonPrimitive(120_000))))

    /** Пункт 1: ТВ2 связано с одними облаками; на ТВ1 выбран набор Google. Что видит ТВ2?
     *  Переведённые облака (новая группа) — вопрос о данных; несинхронизированные изменения
     *  ТВ2 не теряются молча: они остаются локальными, маршрут ждёт ответа пользователя. */
    /** Решение владельца 2026-12-10 (вариант C): «оставить данные этого ТВ» при непустом облаке —
      *  СМЕНА НАБОРА = новая group. Group облака отличается от локальной -> берётся локальная.
      *  Файловое хранилище публикует смену НОВЫМ КОРНЕМ (parent=null; головы связаны по ID публикации). */
    @Test fun `the switch to local data moves the cloud to a new root in the local group`() = runBlocking {
        val scope = CoroutineScope(Dispatchers.Default)
        val googleDrive = B2Drive()
        val google = googleDrive.dataset()
        try {
            // Набор уже в облаке (seed); группа облака — cloud-home.
            val seed = Rig(scope, "cloud-home", device = "sim-seed")
            seed.core.change(Address("favorites", "cloud-title"), JsonPrimitive(true))
            assertNull(seed.route("google", google).connect())
            val oldGeneration = requireNotNull(google.inspect()).generation

            // ТВ1: свой набор, группа tv-home отличается от группы облака -> берётся локальная.
            val tv1 = Rig(scope, "tv-home")
            tv1.core.change(Address("favorites", "tv1-title"), JsonPrimitive(true))
            val google1 = tv1.route("google-drive", google)
            val choice = requireNotNull(google1.connect())
            google1.confirm(choice, useRemote = false)

            val newGroup = tv1.core.datasetIdentity().first
            assertNotEquals("the cloud's group is left", "cloud-home", newGroup)
            val head = requireNotNull(google.inspect())
            assertEquals("the cloud head serves this TV's new group", newGroup, head.group)
            assertNull("the switch published a NEW ROOT", head.parent)
        } finally {
            scope.cancel()
        }
    }

    /** Решение владельца 2026-12-10 (вариант C): group облака совпадает с локальной -> смена получает
      *  НОВЫЙ UUID (группы, которых ещё нет). ТВ2, стоящий в старой группе, видит чужую группу. */
    @Test fun `the switch in the same group takes a fresh UUID`() = runBlocking {
        val scope = CoroutineScope(Dispatchers.Default)
        val googleDrive = B2Drive()
        val google = googleDrive.dataset()
        try {
            val seed = Rig(scope, "cloud-home", device = "sim-seed")
            seed.core.change(Address("favorites", "cloud-title"), JsonPrimitive(true))
            assertNull(seed.route("google", google).connect())
            val oldGeneration = requireNotNull(google.inspect()).generation

            // ТВ1 в той же группе, что облако, но со своим набором; явное сравнение.
            val tv1 = Rig(scope, "cloud-home", generation = oldGeneration, device = "sim-tv1")
            tv1.core.change(Address("favorites", "tv1-title"), JsonPrimitive(true))
            val google1 = tv1.route("google-drive", google)
            val choice = google1.preview()
            google1.confirm(choice, useRemote = false)

            val newGroup = tv1.core.datasetIdentity().first
            assertNotEquals("a fresh UUID, not the cloud's group", "cloud-home", newGroup)
            val head = requireNotNull(google.inspect())
            assertEquals("the cloud head serves the fresh group", newGroup, head.group)
            assertNull("the switch published a NEW ROOT", head.parent)
        } finally {
            scope.cancel()
        }
    }

    @Test fun `the second TV is asked on every migrated cloud and keeps its unsynced changes`() = runBlocking {
        val scope = CoroutineScope(Dispatchers.Default)
        val googleDrive = B2Drive(); val onedriveDrive = B2Drive(); val yandexDrive = B2Drive()
        val google = googleDrive.dataset(); val onedrive = onedriveDrive.dataset(); val yandex = yandexDrive.dataset()
        try {
            // Набор Google уже в хранилище Google (seed — другое устройство/аккаунт).
            val seed = Rig(scope, "cloud-home", device = "sim-seed")
            seed.core.change(Address("favorites", "cloud-title"), JsonPrimitive(true))
            assertNull(seed.route("google", google).connect())

            // ТВ1: свой набор; остальные облака пусты → берут набор ТВ1.
            val tv1 = Rig(scope, "tv-home")
            tv1.core.change(Address("favorites", "tv1-title"), JsonPrimitive(true))
            assertNull(tv1.route("onedrive", onedrive).connect())
            assertNull(tv1.route("yandex-disk", yandex).connect())

            // ТВ2 связан с теми же облаками: набор совпал (поколение сошлось), плюс одно
            // несинхронизированное изменение — позиция, не ушедшая с устройства.
            val tv2 = Rig(scope, "tv-home", generation = requireNotNull(onedrive.inspect()).generation, device = "sim-tv2")
            tv2.core.change(Address("favorites", "tv2-title"), JsonPrimitive(true))
            assertNull(tv2.route("onedrive", onedrive).connect())
            assertNull(tv2.route("yandex-disk", yandex).connect())
            unsyncedPosition(tv2)
            awaitQuiet(tv2.runtime, listOf("onedrive", "yandex-disk"))
            val before = tv2.runtime.status.value

            // На ТВ1 выбирают набор Google: смена происходит, остальные облака уезжают на новую группу.
            val google1 = tv1.route("google-drive", google)
            val choice = requireNotNull(google1.connect())
            google1.confirm(choice, useRemote = true)
            withTimeout(20_000) {
                while (onedrive.inspect()?.group != "cloud-home" || yandex.inspect()?.group != "cloud-home") delay(10)
            }

            // ТВ2 синхронизируется: что он видит у каждого провайдера?
            tv2.runtime.syncNow()
            val statuses = awaitNewSettled(tv2.runtime, listOf("onedrive", "yandex-disk"), before)
            val onedriveStatus = statuses.getValue("onedrive")
            val yandexStatus = statuses.getValue("yandex-disk")
            assertEquals("the migrated cloud asks TV2 for a choice",
                SyncError.INITIAL_CHOICE_REQUIRED, onedriveStatus.error)
            assertEquals(ProviderPhase.PAUSED, onedriveStatus.phase)
            assertEquals("the migrated cloud asks TV2 for a choice",
                SyncError.INITIAL_CHOICE_REQUIRED, yandexStatus.error)
            assertEquals(ProviderPhase.PAUSED, yandexStatus.phase)
            assertTrue("TV2's unsynced change is not lost",
                tv2.core.snapshot().records.any { it.address.entity == "movie-offline" })
            assertEquals("TV2 did not silently join the new group", "tv-home", tv2.core.datasetIdentity().first)
        } finally {
            scope.cancel()
        }
    }

    /** Решение владельца 2026-12-10 (вариант C): ТВ2 связан с тем же облаком подтверждённого маршрута
      *  (та же группа, поколение сошлось) и имеет несинхронизированное изменение. Смена на ТВ1 —
      *  СВЁРТКА (новое поколение той же группы): ТВ2 принимает его молча, без вопроса и ошибки, а
      *  неотправленное изменение переносится в новое поколение с теми же ID и timestamp и повторно
      *  предлагается облаку. */
    @Test fun `the second TV silently folds and carries its unsent changes`() = runBlocking {
        val scope = CoroutineScope(Dispatchers.Default)
        val googleDrive = B2Drive(); val onedriveDrive = B2Drive(); val yandexDrive = B2Drive()
        val google = googleDrive.dataset(); val onedrive = onedriveDrive.dataset(); val yandex = yandexDrive.dataset()
        try {
            val seed = Rig(scope, "cloud-home", device = "sim-seed")
            seed.core.change(Address("favorites", "cloud-title"), JsonPrimitive(true))
            assertNull(seed.route("google", google).connect())
            val cloudGeneration = requireNotNull(google.inspect()).generation

            // ТВ1: свой набор; остальные облака пусты -> берут набор ТВ1.
            val tv1 = Rig(scope, "tv-home")
            tv1.core.change(Address("favorites", "tv1-title"), JsonPrimitive(true))
            assertNull(tv1.route("onedrive", onedrive).connect())
            assertNull(tv1.route("yandex-disk", yandex).connect())

            // ТВ2 связан с тем же облаком Google: набор и поколение сошлись, плюс одно
            // несинхронизированное изменение (избранное -- уходит сразу). Во время смены ТВ2 офлайн.
            val tv2 = Rig(scope, "cloud-home", generation = cloudGeneration, device = "sim-tv2")
            assertNull(tv2.route("google-drive", google).connect())
            // The worker's initial exchange runs in the background and a favorite leaves at once: it must
            // not exist before that pass reaches nextBatch, or it is sent and acknowledged to the old
            // generation and the fold never re-offers it. Quiet first, then create the change — nothing
            // wakes the worker until TV2 returns online, so it stays unsent and is carried into the new
            // generation deterministically.
            awaitQuiet(tv2.runtime, listOf("google-drive"))
            val unsent = tv2.core.change(Address("favorites", "tv2-title"), JsonPrimitive(true))
            val before = tv2.runtime.status.value
            tv2.runtime.onNetworkChanged(false)

            // На ТВ1 выбирают набор Google: новое поколение той же группы, старое поколение убирается.
            val google1 = tv1.route("google-drive", google)
            val choice = requireNotNull(google1.connect())
            google1.confirm(choice, useRemote = true)
            val switched = tv1.core.datasetIdentity()
            withTimeout(20_000) {
                while (google.inspect()?.generation != switched.second ||
                    onedrive.inspect()?.group != "cloud-home" || yandex.inspect()?.group != "cloud-home") delay(10)
            }

            // ТВ2 вернулся: молчаливая свёртка -- без вопроса и ошибки; изменение перенесено.
            tv2.runtime.onNetworkChanged(true)
            tv2.runtime.syncNow()
            val status = awaitNewSettled(tv2.runtime, listOf("google-drive"), before).getValue("google-drive")
            assertNull("the fold is silent: no question", status.error)
            assertEquals("TV2 accepted the new generation", switched.second, tv2.core.datasetIdentity().second)
            assertTrue("the unsent change survived the fold",
                tv2.core.snapshot().records.any { it.address.entity == "tv2-title" })
            assertTrue("the carried change reached the cloud", unsent.address.entity in cloudEntities(scope, googleDrive))
            assertTrue("the chosen set arrived", tv2.core.snapshot().records.any { it.address.entity == "cloud-title" })
        } finally {
            scope.cancel()
        }
    }

    /** Пункт 2 (решение 2026-12-10): без несинхронизированных изменений новое поколение
     *  принимается молча, как и прежде — набор приходит, ошибки и вопроса нет. */
    @Test fun `the second TV without unsent changes still accepts the new generation silently`() = runBlocking {
        val scope = CoroutineScope(Dispatchers.Default)
        val googleDrive = B2Drive()
        val google = googleDrive.dataset()
        try {
            val seed = Rig(scope, "cloud-home", device = "sim-seed")
            seed.core.change(Address("favorites", "cloud-title"), JsonPrimitive(true))
            assertNull(seed.route("google", google).connect())
            val cloudGeneration = requireNotNull(google.inspect()).generation

            val tv1 = Rig(scope, "tv-home")
            tv1.core.change(Address("favorites", "tv1-title"), JsonPrimitive(true))

            // ТВ2 связан с тем же облаком Google, несинхронизированных изменений нет.
            val tv2 = Rig(scope, "cloud-home", generation = cloudGeneration, device = "sim-tv2")
            assertNull(tv2.route("google-drive", google).connect())
            awaitQuiet(tv2.runtime, listOf("google-drive"))
            val before = tv2.runtime.status.value

            val google1 = tv1.route("google-drive", google)
            val choice = requireNotNull(google1.connect())
            google1.confirm(choice, useRemote = true)
            val switched = tv1.core.datasetIdentity()
            withTimeout(20_000) {
                while (google.inspect()?.generation != switched.second) delay(10)
            }

            tv2.runtime.syncNow()
            val status = awaitNewSettled(tv2.runtime, listOf("google-drive"), before).getValue("google-drive")
            assertNull("no question and no error", status.error)
            assertEquals("TV2 accepted the new generation", switched, tv2.core.datasetIdentity())
            assertTrue("the chosen set arrived", tv2.core.snapshot().records.any { it.address.entity == "cloud-title" })
        } finally {
            scope.cancel()
        }
    }

    /** Устройство, состояние которого переживает «перезапуск процесса»: одно и то же хранилище
     *  ([FileSyncStore]) и те же ссылки открываются заново с новым [SyncRuntime] — как после краша. */
    private class PersistentRig(val scope: CoroutineScope, directory: File, group: String, generation: String, device: String) {
        val store = FileSyncStore(File(directory, "state"), { SyncState(group, device, generation) })
        private val links = mutableMapOf<String, String>()
        private val linkStore = object : ProviderLinkStore {
            override suspend fun read(providerId: String) = links[providerId]
            override suspend fun write(providerId: String, value: String) { links[providerId] = value }
            override suspend fun transaction(block: suspend () -> Unit) = block()
        }
        fun start(): Pair<SyncCore, SyncRuntime> {
            val core = SyncCore(store)
            val runtime = SyncRuntime(scope, core, object : SyncRuntimeStore {
                override val revisions = kotlinx.coroutines.flow.emptyFlow<Pair<Long, Long>>()
                override suspend fun loadStatus() = emptyMap<String, ProviderStatus>()
                override suspend fun saveStatus(state: Map<String, ProviderStatus>) = Unit
            })
            return core to runtime
        }
        fun route(runtime: SyncRuntime, id: String, destination: SyncDestination) = SyncConnections(runtime, linkStore,
            mapOf(id to { _: String -> destination })).open(id, id, "fixture-credential")
    }

    /** Решение владельца 2026-12-10 (вариант C): состояние «ждёт решения» (чужая группа +
      *  неотправленные изменения) переживает перезапуск — после нового процесса то же хранилище и те же
      *  ссылки: воркер снова встречает новую группу, встаёт в PAUSED с INITIAL_CHOICE_REQUIRED,
      *  изменение на месте, набор остаётся старым; замена не применяется до ответа. */
    @Test fun `the pending decision survives a process restart`() = runBlocking {
        val scope = CoroutineScope(Dispatchers.Default)
        val googleDrive = B2Drive()
        val google = googleDrive.dataset()
        try {
            val seed = Rig(scope, "cloud-home", device = "sim-seed")
            seed.core.change(Address("favorites", "cloud-title"), JsonPrimitive(true))
            assertNull(seed.route("google", google).connect())
            val cloudGeneration = requireNotNull(google.inspect()).generation

            val tv1 = Rig(scope, "tv-home")
            tv1.core.change(Address("favorites", "tv1-title"), JsonPrimitive(true))

            // ТВ2 в старой группе облака с неотправленным изменением; во время смены ТВ2 офлайн.
            val tv2 = PersistentRig(scope, temp.newFolder(), "cloud-home", cloudGeneration, "sim-tv2")
            val (core, runtime) = tv2.start()
            assertNull(tv2.route(runtime, "google-drive", google).connect())
            unsyncedPosition(core)
            awaitQuiet(runtime, listOf("google-drive"))
            val before = runtime.status.value
            runtime.onNetworkChanged(false)

            // На ТВ1 выбирают «оставить данные этого ТВ»: смена на новую группу (новый корень).
            val google1 = tv1.route("google-drive", google)
            val choice = requireNotNull(google1.connect())
            google1.confirm(choice, useRemote = false)
            val switched = tv1.core.datasetIdentity()
            withTimeout(20_000) {
                while (google.inspect()?.group != switched.first) delay(10)
            }

            // ТВ2 вернулся: чужая группа с неотправленным изменением — ожидает пользователя.
            runtime.onNetworkChanged(true)
            runtime.syncNow()
            val settled = awaitNewSettled(runtime, listOf("google-drive"), before)
            assertEquals(ProviderPhase.PAUSED, settled.getValue("google-drive").phase)
            assertEquals(SyncError.INITIAL_CHOICE_REQUIRED, settled.getValue("google-drive").error)
            assertEquals("the replacement is not applied until the answer", cloudGeneration, core.datasetIdentity().second)
            runtime.shutdown()

            // «Перезапуск процесса»: то же хранилище и ссылки, новый runtime и соединение.
            val (restoredCore, restoredRuntime) = tv2.start()
            val restoredRoute = tv2.route(restoredRuntime, "google-drive", google)
            assertTrue("the link is restored", restoredRoute.restore())
            awaitQuiet(restoredRuntime, listOf("google-drive"))
            val status = restoredRuntime.status.value.getValue("google-drive")
            assertEquals("the route waits again after the restart", ProviderPhase.PAUSED, status.phase)
            assertEquals("the question is re-derived after the restart", SyncError.INITIAL_CHOICE_REQUIRED, status.error)
            assertEquals("the old generation is still local", cloudGeneration, restoredCore.datasetIdentity().second)
            assertTrue("the unsent change survived the restart",
                restoredCore.snapshot().records.any { it.address.entity == "movie-offline" })
            assertFalse("the silent acceptance is impossible while changes are unsent",
                restoredRoute.acceptForeignGroupIfProven())
            assertEquals("the old set is still local after the refused acceptance",
                cloudGeneration, restoredCore.datasetIdentity().second)
        } finally {
            scope.cancel()
        }
    }

    /** Решение владельца 2026-12-10 (вариант C): неотправленные изменения не утекают в чужое
      *  поколение. ТВ1 выбирает «оставить данные этого ТВ» — смена на новую группу. ТВ2 (старая
      *  группа, неотправленные изменения) ждёт пользователя: изменения остаются локальными, ничего не
      *  уходит с устройства в новое поколение, замена не применяется. */
    @Test fun `the unsent changes never leak into a foreign generation`() = runBlocking {
        val scope = CoroutineScope(Dispatchers.Default)
        val googleDrive = B2Drive()
        val google = googleDrive.dataset()
        try {
            val seed = Rig(scope, "cloud-home", device = "sim-seed")
            seed.core.change(Address("favorites", "cloud-title"), JsonPrimitive(true))
            assertNull(seed.route("google", google).connect())
            val cloudGeneration = requireNotNull(google.inspect()).generation

            val tv1 = Rig(scope, "tv-home")
            tv1.core.change(Address("favorites", "tv1-title"), JsonPrimitive(true))

            val tv2 = Rig(scope, "cloud-home", generation = cloudGeneration, device = "sim-tv2")
            assertNull(tv2.route("google-drive", google).connect())
            val unsent = unsyncedPosition(tv2)
            awaitQuiet(tv2.runtime, listOf("google-drive"))
            val before = tv2.runtime.status.value

            // На ТВ1 выбирают «оставить данные этого ТВ»: смена на новую группу (новый корень).
            val google1 = tv1.route("google-drive", google)
            val choice = requireNotNull(google1.connect())
            google1.confirm(choice, useRemote = false)
            val switched = tv1.core.datasetIdentity()
            withTimeout(20_000) {
                while (google.inspect()?.group != switched.first) delay(10)
            }

            // «Синхронизировать сейчас»: ТВ2 ждёт пользователя, ничего не уходит в новое поколение.
            tv2.runtime.syncNow()
            val status = awaitNewSettled(tv2.runtime, listOf("google-drive"), before).getValue("google-drive")
            assertEquals(ProviderPhase.PAUSED, status.phase)
            assertEquals(SyncError.INITIAL_CHOICE_REQUIRED, status.error)
            // Повторные попытки ждущего маршрута ничего не меняют: обмен не запускается.
            repeat(2) { tv2.runtime.syncNow() }
            delay(500)
            val stable = tv2.runtime.status.value.getValue("google-drive")
            assertEquals("the waiting route stays paused", ProviderPhase.PAUSED, stable.phase)
            assertEquals(SyncError.INITIAL_CHOICE_REQUIRED, stable.error)
            assertEquals("the TV is still on the old generation", cloudGeneration, tv2.core.datasetIdentity().second)
            assertFalse("nothing of TV2 left into the new generation", unsent.address.entity in cloudEntities(scope, googleDrive))
            assertTrue("the unsent change is still local",
                tv2.core.snapshot().records.any { it.address.entity == "movie-offline" })
        } finally {
            scope.cancel()
        }
    }

    /** Решение владельца 2026-12-10 (вариант C): ожидание решения (чужая группа + неотправленные
      *  изменения) не блокирует другие маршруты — воркер нетронутого облака продолжает обмен, пока
      *  воркер ждущего маршрута в PAUSED. */
    @Test fun `the waiting route does not block the other routes`() = runBlocking {
        val scope = CoroutineScope(Dispatchers.Default)
        val googleDrive = B2Drive(); val onedriveDrive = B2Drive()
        val google = googleDrive.dataset(); val onedrive = onedriveDrive.dataset()
        try {
            val seed = Rig(scope, "cloud-home", device = "sim-seed")
            seed.core.change(Address("favorites", "cloud-title"), JsonPrimitive(true))
            assertNull(seed.route("google", google).connect())
            val cloudGeneration = requireNotNull(google.inspect()).generation

            val tv1 = Rig(scope, "tv-home")
            tv1.core.change(Address("favorites", "tv1-title"), JsonPrimitive(true))

            // ТВ2: google (сменится на ТВ1) и нетронутое onedrive того же набора и поколения.
            val tv2 = Rig(scope, "cloud-home", generation = cloudGeneration, device = "sim-tv2")
            assertNull(tv2.route("google-drive", google).connect())
            assertNull(tv2.route("onedrive", onedrive).connect())
            unsyncedPosition(tv2)
            awaitQuiet(tv2.runtime, listOf("google-drive", "onedrive"))
            val before = tv2.runtime.status.value

            // Смена на ТВ1: «оставить данные этого ТВ» — новая группа в google-облаке; onedrive не тронут.
            val google1 = tv1.route("google-drive", google)
            val choice = requireNotNull(google1.connect())
            google1.confirm(choice, useRemote = false)
            val switched = tv1.core.datasetIdentity()
            withTimeout(20_000) {
                while (google.inspect()?.group != switched.first) delay(10)
            }

            tv2.runtime.syncNow()
            val statuses = awaitNewSettled(tv2.runtime, listOf("google-drive", "onedrive"), before)
            val googleStatus = statuses.getValue("google-drive")
            val onedriveStatus = statuses.getValue("onedrive")
            assertEquals("the waiting route pauses", ProviderPhase.PAUSED, googleStatus.phase)
            assertEquals("the foreign group asks TV2 for a choice",
                SyncError.INITIAL_CHOICE_REQUIRED, googleStatus.error)
            assertNull("the untouched route keeps exchanging", onedriveStatus.error)
            assertNotEquals("the untouched route is not paused", ProviderPhase.PAUSED, onedriveStatus.phase)
            assertNotNull("the untouched route succeeded", onedriveStatus.lastSuccessMs)
            assertEquals("the unsent change survived", "cloud-home", tv2.core.datasetIdentity().first)
            assertTrue("the unsent change is still local",
                tv2.core.snapshot().records.any { it.address.entity == "movie-offline" })
        } finally {
            scope.cancel()
        }
    }

    /** Пункты 3–4: ТВ2 офлайн во время смены на ТВ1 и вернулся после уборки старого поколения.
     *  Переведённое облако встречает ТВ2 вопросом о данных (новая группа), а его
     *  несинхронизированные изменения не теряются молча — они остаются локальными. */
    @Test fun `the second TV offline during the switch is asked after the old generation is pruned`() = runBlocking {
        val scope = CoroutineScope(Dispatchers.Default)
        val googleDrive = B2Drive(); val onedriveDrive = B2Drive(); val yandexDrive = B2Drive()
        val google = googleDrive.dataset(); val onedrive = onedriveDrive.dataset(); val yandex = yandexDrive.dataset()
        try {
            val seed = Rig(scope, "cloud-home", device = "sim-seed")
            seed.core.change(Address("favorites", "cloud-title"), JsonPrimitive(true))
            assertNull(seed.route("google", google).connect())

            val tv1 = Rig(scope, "tv-home")
            tv1.core.change(Address("favorites", "tv1-title"), JsonPrimitive(true))
            assertNull(tv1.route("onedrive", onedrive).connect())
            assertNull(tv1.route("yandex-disk", yandex).connect())

            // ТВ2 связан с теми же облаками, имеет несинхронизированное изменение и уходит офлайн.
            val tv2 = Rig(scope, "tv-home", generation = requireNotNull(onedrive.inspect()).generation, device = "sim-tv2")
            tv2.core.change(Address("favorites", "tv2-title"), JsonPrimitive(true))
            assertNull(tv2.route("onedrive", onedrive).connect())
            assertNull(tv2.route("yandex-disk", yandex).connect())
            unsyncedPosition(tv2)
            awaitQuiet(tv2.runtime, listOf("onedrive", "yandex-disk"))
            val before = tv2.runtime.status.value
            tv2.runtime.onNetworkChanged(false)

            // Смена на ТВ1: остальные облака переводятся на новую группу, старое поколение убирается.
            val google1 = tv1.route("google-drive", google)
            val choice = requireNotNull(google1.connect())
            google1.confirm(choice, useRemote = true)
            withTimeout(20_000) {
                while (onedrive.inspect()?.group != "cloud-home" || yandex.inspect()?.group != "cloud-home") delay(10)
            }

            // ТВ2 вернулся: вопрос о данных на каждом переведённом облаке, изменения на месте.
            tv2.runtime.onNetworkChanged(true)
            tv2.runtime.syncNow()
            val statuses = awaitNewSettled(tv2.runtime, listOf("onedrive", "yandex-disk"), before)
            val onedriveStatus = statuses.getValue("onedrive")
            val yandexStatus = statuses.getValue("yandex-disk")
            assertEquals("the migrated cloud asks TV2 for a choice",
                SyncError.INITIAL_CHOICE_REQUIRED, onedriveStatus.error)
            assertEquals("the migrated cloud asks TV2 for a choice",
                SyncError.INITIAL_CHOICE_REQUIRED, yandexStatus.error)
            assertTrue("TV2's unsynced change survived the switch",
                tv2.core.snapshot().records.any { it.address.entity == "movie-offline" })
            assertEquals("TV2 did not silently join the new group", "tv-home", tv2.core.datasetIdentity().first)
        } finally {
            scope.cancel()
        }
    }

    /** Тест-страж: несинхронизированные изменения ТВ2 не теряются молча. Решение владельца
      *  2026-12-10 (вариант C): чужая группа (перевод облака на новую группу) — вопрос о данных
      *  (INITIAL_CHOICE_REQUIRED + PAUSED), изменения остаются локальными; та же группа (свёртка в
      *  новое поколение) — молчаливый приём с переносом неотправленных изменений. В обоих случаях
      *  изменения на месте или перенесены; «изменения исчезли без следа» быть не должно. */
    @Test fun `the unsynced changes of TV2 are never lost silently`() = runBlocking {
        val scope = CoroutineScope(Dispatchers.Default)
        try {
            // Конфигурация Y: ТВ2 в старой группе, привязан к облакам, которые мигрируют.
            val yGoogleDrive = B2Drive(); val yOneDrive = B2Drive(); val yYandexDrive = B2Drive()
            val yGoogle = yGoogleDrive.dataset(); val yOne = yOneDrive.dataset(); val yYandex = yYandexDrive.dataset()
            val ySeed = Rig(scope, "cloud-home", device = "sim-seed")
            ySeed.core.change(Address("favorites", "cloud-title"), JsonPrimitive(true))
            assertNull(ySeed.route("google", yGoogle).connect())
            val yTv1 = Rig(scope, "tv-home")
            yTv1.core.change(Address("favorites", "tv1-title"), JsonPrimitive(true))
            assertNull(yTv1.route("onedrive", yOne).connect())
            assertNull(yTv1.route("yandex-disk", yYandex).connect())
            val yTv2 = Rig(scope, "tv-home", generation = requireNotNull(yOne.inspect()).generation, device = "sim-tv2")
            assertNull(yTv2.route("onedrive", yOne).connect())
            assertNull(yTv2.route("yandex-disk", yYandex).connect())
            unsyncedPosition(yTv2)
            awaitQuiet(yTv2.runtime, listOf("onedrive", "yandex-disk"))
            val yBefore = yTv2.runtime.status.value
            val yGoogle1 = yTv1.route("google-drive", yGoogle)
            val yChoice = requireNotNull(yGoogle1.connect())
            yGoogle1.confirm(yChoice, useRemote = true)
            withTimeout(20_000) {
                while (yOne.inspect()?.group != "cloud-home" || yYandex.inspect()?.group != "cloud-home") delay(10)
            }
            yTv2.runtime.syncNow()
            val yStatuses = awaitNewSettled(yTv2.runtime, listOf("onedrive", "yandex-disk"), yBefore)
            val yPreserved = yTv2.core.snapshot().records.any { it.address.entity == "movie-offline" }
            for ((id, status) in yStatuses) {
                val asked = status.error == SyncError.INITIAL_CHOICE_REQUIRED && status.phase == ProviderPhase.PAUSED
                assertTrue("$id: the changes are preserved or a question is asked (preserved=$yPreserved, asked=$asked)",
                    yPreserved && asked)
            }

            // Конфигурация X: ТВ2 в той же группе, что облако подтверждённого маршрута. Смена создаёт
            // новое поколение (свёртка); ТВ2 молча принимает его и переносит неотправленное изменение —
            // без ожидания и без потери.
            val xGoogleDrive = B2Drive()
            val xGoogle = xGoogleDrive.dataset()
            val xSeed = Rig(scope, "cloud-home", device = "sim-seed")
            xSeed.core.change(Address("favorites", "cloud-title"), JsonPrimitive(true))
            assertNull(xSeed.route("google", xGoogle).connect())
            val cloudGeneration = requireNotNull(xGoogle.inspect()).generation
            val xTv1 = Rig(scope, "tv-home")
            xTv1.core.change(Address("favorites", "tv1-title"), JsonPrimitive(true))
            val xTv2 = Rig(scope, "cloud-home", generation = cloudGeneration, device = "sim-tv2")
            assertNull(xTv2.route("google-drive", xGoogle).connect())
            unsyncedPosition(xTv2)
            awaitQuiet(xTv2.runtime, listOf("google-drive"))
            val xBefore = xTv2.runtime.status.value
            val xGoogle1 = xTv1.route("google-drive", xGoogle)
            val xChoice = requireNotNull(xGoogle1.connect())
            xGoogle1.confirm(xChoice, useRemote = true)
            val xSwitched = xTv1.core.datasetIdentity()
            withTimeout(20_000) {
                while (xGoogle.inspect()?.generation != xSwitched.second) delay(10)
            }
            xTv2.runtime.syncNow()
            val xStatus = awaitNewSettled(xTv2.runtime, listOf("google-drive"), xBefore).getValue("google-drive")
            assertNull("the fold is silent: no question", xStatus.error)
            assertEquals("TV2 accepted the new generation", xSwitched.second, xTv2.core.datasetIdentity().second)
            assertTrue("the unsynced change is carried into the new generation",
                xTv2.core.snapshot().records.any { it.address.entity == "movie-offline" })
        } finally {
            scope.cancel()
        }
    }
}
