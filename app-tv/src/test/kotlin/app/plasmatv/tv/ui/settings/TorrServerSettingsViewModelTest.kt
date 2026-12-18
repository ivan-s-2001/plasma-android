package app.plasmatv.tv.ui.settings

import androidx.lifecycle.ViewModelStore
import app.plasmatv.engine.torrserver.TorrServerConfig
import app.plasmatv.engine.torrserver.TorrServerSettings
import app.plasmatv.engine.torrserver.TorrServerSettingsClient
import app.plasmatv.tv.data.FRESH_READ_WINDOW_MS
import app.plasmatv.tv.data.FreshReadCache
import app.plasmatv.tv.data.TorrServerTarget
import app.plasmatv.tv.ui.LoadState
import app.plasmatv.tv.ui.UserMessage
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.MainCoroutineDispatcher
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * ViewModel экрана «Параметры TorrServer»: загрузка, ошибка, сохранение, сброс и отмена.
 * Настоящий [TorrServerSettingsClient] против локального стаба: модель TorrServerSettings
 * нельзя собрать вне модуля движка, а стаб даёт настоящий ответ сервера. HTTP — реальный,
 * поэтому тесты идут через runBlocking на реальных потоках (как TorrServerSettingsClientTest);
 * Main и io — по одному controlled-потоку, чтобы барьер на них гарантированно вычерпывал
 * всю работу ViewModel перед утверждением. Тесты смены цели (REV-PQ1 P0) держат два стаба:
 * снимок привязан к адресу, с которого прочитан, и смена адреса его сбрасывает. Тесты дебаунса
 * шага (REV-PQ1 P1-2) приковывают отложенную запись к ViewModel: она ждёт своего окна, соседние
 * нажатия сливаются в одну запись и отменяются сменой цели. Тесты записи при задержанном ответе
 * (REV-PQ1 P1-3) держат первую запись до прихода второй: правка во время записи не теряется,
 * неудачная правка не едет в следующую запись, перечитывание её отзывает. Тесты сброса во время
 * правки (REV-PQ1 P2-8) держат `def` сброса: правка ждёт результата сброса и строится от него,
 * а неудачный сброс правку не принимает.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class TorrServerSettingsViewModelTest {
    private lateinit var server: MockWebServer
    private lateinit var mainExecutor: ExecutorService
    private lateinit var ioExecutor: ExecutorService
    private lateinit var mainDispatcher: CoroutineDispatcher
    private lateinit var ioDispatcher: CoroutineDispatcher
    private val requestBodies = CopyOnWriteArrayList<String>()

    /** The second server of the target-change tests (REV-PQ1 P0): a different TorrServer behind a different address. */
    private lateinit var serverB: MockWebServer
    private val requestBodiesB = CopyOnWriteArrayList<String>()

    @Volatile private var responseCode = 200

    /** Every typed value differs from the model defaults, so the tests prove parsing, not fallbacks. */
    @Volatile private var responseBody = LIVE_JSON

    /** Runs on the server thread right after the request is recorded with its body; tests hold chosen responses in flight. */
    @Volatile private var onRequestRecorded: ((String) -> Unit)? = null

    /** The same hook for the second server; the target-change tests hold its get in flight. */
    @Volatile private var onRequestRecordedB: ((String) -> Unit)? = null

    @Before
    fun setUp() {
        server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                requestBodies += request.body?.utf8().orEmpty()
                onRequestRecorded?.invoke(request.body?.utf8().orEmpty())
                return MockResponse.Builder()
                    .code(responseCode)
                    .addHeader("Content-Type", "application/json")
                    .body(responseBody)
                    .build()
            }
        }
        server.start()
        serverB = MockWebServer()
        serverB.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                requestBodiesB += request.body?.utf8().orEmpty()
                onRequestRecordedB?.invoke(request.body?.utf8().orEmpty())
                return MockResponse.Builder()
                    .code(200)
                    .addHeader("Content-Type", "application/json")
                    .body(LIVE_JSON_B)
                    .build()
            }
        }
        serverB.start()
        mainExecutor = Executors.newSingleThreadExecutor { Thread(it, "torrserver-vm-main").apply { isDaemon = true } }
        ioExecutor = Executors.newSingleThreadExecutor { Thread(it, "torrserver-vm-io").apply { isDaemon = true } }
        mainDispatcher = mainExecutor.asCoroutineDispatcher()
        ioDispatcher = ioExecutor.asCoroutineDispatcher()
        Dispatchers.setMain(SingleThreadMain(mainDispatcher))
    }

    @After
    fun tearDown() {
        try {
            server.close() // breaks any call still waiting for the server
            serverB.close()
            mainExecutor.shutdown()
            ioExecutor.shutdown()
            assertTrue("the main executor leaked work", mainExecutor.awaitTermination(5, TimeUnit.SECONDS))
            assertTrue("the io executor leaked work", ioExecutor.awaitTermination(5, TimeUnit.SECONDS))
        } finally {
            Dispatchers.resetMain()
        }
    }

    @Test fun `loading shows the settings the server returned`() = runBlocking {
        val store = ViewModelStore()
        val vm = viewModel(store)
        try {
            assertEquals(LoadState.Loading, vm.settings.value)
            val loaded = content(awaitState(vm, "the first load", { it is LoadState.Content }))
            assertEquals(33554432L, loaded.cacheSizeBytes)
            assertEquals(42, loaded.preloadCachePercent)
            assertEquals(90, loaded.readerReadAheadPercent)
            assertTrue(loaded.useDisk)
            assertEquals("/storage/torrserver", loaded.torrentsSavePath)
            assertTrue(loaded.removeCacheOnDrop)
            assertEquals(40, loaded.connectionsLimit)
            assertEquals(512, loaded.downloadRateLimitKbs)
            assertEquals(256, loaded.uploadRateLimitKbs)
            assertTrue(loaded.disableUpload)
            assertEquals(2, loaded.retrackersMode)
            assertEquals(listOf("get"), requestBodies.map { it.actionOf() })
            assertNull(vm.operationError.value)
        } finally {
            store.clear()
        }
    }

    @Test fun `a server error becomes a failed state`() = runBlocking {
        responseCode = 500
        val store = ViewModelStore()
        val vm = viewModel(store)
        try {
            val failed = awaitState(vm, "a failed load", { it is LoadState.Failed }) as LoadState.Failed
            assertEquals("TorrServer ответил ошибкой 500.", failed.message.text)
            // A malformed answer means this is not a TorrServer at that address.
            responseCode = 200
            responseBody = "<html>not json</html>"
            vm.reload()
            val malformed = awaitState(
                vm, "a malformed answer",
                { it is LoadState.Failed && it.message.text == "По этому адресу не TorrServer." },
            ) as LoadState.Failed
            assertEquals("По этому адресу не TorrServer.", malformed.message.text)
        } finally {
            store.clear()
        }
    }

    @Test fun `saving writes the changed fields and keeps the model on screen`() = runBlocking {
        val store = ViewModelStore()
        val vm = viewModel(store)
        try {
            content(awaitState(vm, "the first load", { it is LoadState.Content }))
            requestBodies.clear()
            lateinit var edited: TorrServerSettings
            vm.save {
                edited = it.copy(connectionsLimit = 99, downloadRateLimitKbs = 1024)
                edited
            }
            awaitState(vm, "the saved model", { (it as? LoadState.Content<TorrServerSettings>)?.value === edited })
            val body = Json.parseToJsonElement(requestBodies.single()).jsonObject
            assertEquals("set", body["action"]!!.jsonPrimitive.content)
            val sets = body["sets"]!!.jsonObject
            assertEquals(99, sets["ConnectionsLimit"]!!.jsonPrimitive.content.toInt())
            assertEquals(1024, sets["DownloadRateLimit"]!!.jsonPrimitive.content.toInt())
            // Untouched typed fields and unknown server fields pass through unchanged.
            assertEquals(33554432L, sets["CacheSize"]!!.jsonPrimitive.content.toLong())
            assertEquals("PlasmaTV", sets["FriendlyName"]!!.jsonPrimitive.content)
            assertNull(vm.operationError.value)
        } finally {
            store.clear()
        }
    }

    @Test fun `saving the remaining network fields writes them and keeps the untouched ones`() = runBlocking {
        val store = ViewModelStore()
        val vm = viewModel(store)
        try {
            content(awaitState(vm, "the first load", { it is LoadState.Content }))
            requestBodies.clear()
            // Group «Сеть» (PILOT-Q3B шаг 3): upload limit, upload switch and retrackers mode.
            lateinit var edited: TorrServerSettings
            vm.save {
                edited = it.copy(uploadRateLimitKbs = 128, disableUpload = false, retrackersMode = 3)
                edited
            }
            awaitState(vm, "the saved model", { (it as? LoadState.Content<TorrServerSettings>)?.value === edited })
            val body = Json.parseToJsonElement(requestBodies.single()).jsonObject
            assertEquals("set", body["action"]!!.jsonPrimitive.content)
            val sets = body["sets"]!!.jsonObject
            assertEquals(128, sets["UploadRateLimit"]!!.jsonPrimitive.content.toInt())
            assertEquals(false, sets["DisableUpload"]!!.jsonPrimitive.content.toBoolean())
            assertEquals(3, sets["RetrackersMode"]!!.jsonPrimitive.content.toInt())
            // The snapshot passes untouched fields through unchanged.
            assertEquals(40, sets["ConnectionsLimit"]!!.jsonPrimitive.content.toInt())
            assertEquals(512, sets["DownloadRateLimit"]!!.jsonPrimitive.content.toInt())
            assertNull(vm.operationError.value)
        } finally {
            store.clear()
        }
    }

    @Test fun `a failed save reports the error and keeps the loaded settings`() = runBlocking {
        val store = ViewModelStore()
        val vm = viewModel(store)
        try {
            val loaded = content(awaitState(vm, "the first load", { it is LoadState.Content }))
            responseCode = 500
            vm.save { it.copy(connectionsLimit = 77) }
            val error = awaitOperationError(vm, "a failed save")
            assertEquals("TorrServer ответил ошибкой 500.", error.text)
            // The failure is shown on top of the settings already on screen.
            assertSame(loaded, content(vm.settings.value))
            vm.clearOperationError()
            assertNull(vm.operationError.value)
        } finally {
            store.clear()
        }
    }

    @Test fun `reset to defaults shows the answer of the server's own get`() = runBlocking {
        val store = ViewModelStore()
        val vm = viewModel(store)
        try {
            content(awaitState(vm, "the first load", { it is LoadState.Content }))
            requestBodies.clear()
            responseBody = DEFAULT_JSON
            vm.resetToDefaults()
            awaitState(vm, "the reset result", { (it as? LoadState.Content<TorrServerSettings>)?.value?.cacheSizeBytes == 16777216L })
            assertEquals(listOf("def", "get"), requestBodies.map { it.actionOf() })
            val shown = content(vm.settings.value)
            assertEquals("/storage/defaults", shown.torrentsSavePath)
            assertEquals(25, shown.connectionsLimit)
            assertEquals(1, shown.retrackersMode)
            assertNull(vm.operationError.value)
        } finally {
            store.clear()
        }
    }

    @Test fun `a failed reset reports the error and keeps the settings`() = runBlocking {
        val store = ViewModelStore()
        val vm = viewModel(store)
        try {
            val loaded = content(awaitState(vm, "the first load", { it is LoadState.Content }))
            responseCode = 500
            vm.resetToDefaults()
            val error = awaitOperationError(vm, "a failed reset")
            assertEquals("TorrServer ответил ошибкой 500.", error.text)
            assertSame(loaded, content(vm.settings.value))
        } finally {
            store.clear()
        }
    }

    @Test fun `a successful save counts up and a failed one does not`() = runBlocking {
        val store = ViewModelStore()
        val vm = viewModel(store)
        try {
            content(awaitState(vm, "the first load", { it is LoadState.Content }))
            assertEquals(0L, vm.savedCount.value)
            vm.save { it.copy(connectionsLimit = 99) }
            // The screen toasts when the counter moves: wait for the count, not for a guess.
            assertEquals(1L, awaitSaved(vm, 1L, "the saved model"))
            responseCode = 500
            vm.save { it.copy(connectionsLimit = 77) }
            awaitOperationError(vm, "a failed save")
            assertEquals(1L, vm.savedCount.value) // the failure does not count
            responseCode = 200
            responseBody = DEFAULT_JSON
            vm.resetToDefaults()
            assertEquals(2L, awaitSaved(vm, 2L, "the reset"))
        } finally {
            store.clear()
        }
    }

    @Test fun `a failed operation counts up so the rows can return to the server value`() = runBlocking {
        val store = ViewModelStore()
        val vm = viewModel(store)
        try {
            val loaded = content(awaitState(vm, "the first load", { it is LoadState.Content }))
            assertEquals(0L, vm.failedCount.value)
            // REV-PQ1 P2-1: the write fails, the model keeps the server value — the counter is
            // the rows' signal to show that server value instead of the unsaved local step.
            responseCode = 500
            vm.save { it.copy(connectionsLimit = 77) }
            awaitOperationError(vm, "a failed save")
            assertEquals(1L, vm.failedCount.value)
            assertSame(loaded, content(vm.settings.value)) // the model still holds the server value
            assertEquals(0L, vm.savedCount.value)
            // A successful operation is not a failure: the counter stays.
            responseCode = 200
            vm.save { it.copy(connectionsLimit = 99) }
            assertEquals(1L, awaitSaved(vm, 1L, "the saved model"))
            assertEquals(1L, vm.failedCount.value)
            // A failed reset counts too: after it the rows show the settings still on screen.
            responseCode = 500
            vm.resetToDefaults()
            awaitOperationError(vm, "a failed reset")
            assertEquals(2L, vm.failedCount.value)
        } finally {
            store.clear()
        }
    }

    @Test fun `a cancelled operation is not a failure for the rows`() = runBlocking {
        val arrived = CountDownLatch(1)
        val release = CountDownLatch(1)
        // Hold the write in flight: a target change cancels it, and a cancellation is no failure.
        onRequestRecorded = { body ->
            if (body.contains("\"action\":\"set\"")) {
                arrived.countDown()
                release.await(10, TimeUnit.SECONDS)
            }
        }
        val targets = MutableStateFlow(TorrServerTarget(server.url("/").toString()))
        val store = ViewModelStore()
        val vm = viewModel(store, targets)
        try {
            content(awaitState(vm, "the load from the first address", { it is LoadState.Content }))
            vm.save { it.copy(connectionsLimit = 99) }
            assertTrue("the set did not reach the server", arrived.await(5, TimeUnit.SECONDS))
            targets.value = TorrServerTarget(serverB.url("/").toString())
            release.countDown()
            withContext(ioDispatcher) {}
            withContext(mainDispatcher) {}
            content(awaitState(vm, "the load from the second address", { it is LoadState.Content }))
            assertEquals(0L, vm.failedCount.value)
            assertNull(vm.operationError.value)
        } finally {
            release.countDown()
            onRequestRecorded = null
            store.clear()
        }
    }

    @Test fun `leaving the screen while loading cancels the request`() = runBlocking {
        val arrived = CountDownLatch(1)
        val release = CountDownLatch(1)
        // Signal when the request reaches the server, then hold the response so the call is
        // still in flight when the screen is gone (no timing delays).
        onRequestRecorded = { _ ->
            arrived.countDown()
            release.await(10, TimeUnit.SECONDS)
        }
        val store = ViewModelStore()
        val vm = viewModel(store)
        try {
            assertTrue("the request did not reach the server", arrived.await(5, TimeUnit.SECONDS))
            store.clear() // the screen is gone: viewModelScope is cancelled, the HTTP call with it
            release.countDown() // the server answers too late
            // Drain both threads: whatever the ViewModel could have done with the late answer has run.
            withContext(ioDispatcher) {}
            withContext(mainDispatcher) {}
            assertEquals(LoadState.Loading, vm.settings.value)
            assertNull(vm.operationError.value)
        } finally {
            release.countDown()
            onRequestRecorded = null
        }
    }

    // --- REV-PQ1 P0: the snapshot is bound to the TorrServer address it was read from. ---

    @Test fun `a target change resets the snapshot and gets the settings of the new address`() = runBlocking {
        val arrived = CountDownLatch(1)
        val release = CountDownLatch(1)
        // Hold the second server's answer: while its get is in flight, the old snapshot must be gone.
        onRequestRecordedB = {
            arrived.countDown()
            release.await(10, TimeUnit.SECONDS)
        }
        val targets = MutableStateFlow(TorrServerTarget(server.url("/").toString()))
        val store = ViewModelStore()
        val vm = viewModel(store, targets)
        try {
            val fromA = content(awaitState(vm, "the load from the first address", { it is LoadState.Content }))
            assertEquals(33554432L, fromA.cacheSizeBytes)
            targets.value = TorrServerTarget(serverB.url("/").toString())
            assertTrue("the get did not reach the second server", arrived.await(5, TimeUnit.SECONDS))
            // The change drops the old snapshot at once: Loading, never the old server's values.
            assertEquals(LoadState.Loading, vm.settings.value)
            release.countDown()
            val fromB = content(awaitState(vm, "the load from the second address", { it is LoadState.Content }))
            assertEquals(8388608L, fromB.cacheSizeBytes)
            assertEquals(10, fromB.connectionsLimit)
            assertEquals(listOf("get"), requestBodiesB.map { it.actionOf() })
            assertNull(vm.operationError.value)
        } finally {
            release.countDown()
            onRequestRecordedB = null
            store.clear()
        }
    }

    @Test fun `a target change cancels the write in flight and its late answer never lands`() = runBlocking {
        val arrived = CountDownLatch(1)
        val release = CountDownLatch(1)
        val targets = MutableStateFlow(TorrServerTarget(server.url("/").toString()))
        val store = ViewModelStore()
        val vm = viewModel(store, targets)
        try {
            content(awaitState(vm, "the load from the first address", { it is LoadState.Content }))
            // Hold the answer to `set`: the write is still in flight when the address changes.
            onRequestRecorded = { body ->
                if (body.contains("\"action\":\"set\"")) {
                    arrived.countDown()
                    release.await(10, TimeUnit.SECONDS)
                }
            }
            vm.save { it.copy(connectionsLimit = 99) }
            assertTrue("the set did not reach the server", arrived.await(5, TimeUnit.SECONDS))
            targets.value = TorrServerTarget(serverB.url("/").toString())
            release.countDown() // the old server answers too late; the single main thread runs the cancel first
            withContext(ioDispatcher) {}
            withContext(mainDispatcher) {}
            val fromB = content(awaitState(vm, "the load from the second address", { it is LoadState.Content }))
            // The cancelled write never lands: the snapshot is the new server's own, untouched.
            assertEquals(8388608L, fromB.cacheSizeBytes)
            assertEquals(10, fromB.connectionsLimit)
            assertEquals(emptyList<String>(), requestBodiesB.filter { it.contains("\"action\":\"set\"") })
            assertEquals(0L, vm.savedCount.value)
            assertNull(vm.operationError.value)
        } finally {
            release.countDown()
            onRequestRecorded = null
            store.clear()
        }
    }

    @Test fun `a save during the reset after a target change writes nothing`() = runBlocking {
        val arrived = CountDownLatch(1)
        val release = CountDownLatch(1)
        onRequestRecordedB = {
            arrived.countDown()
            release.await(10, TimeUnit.SECONDS)
        }
        val targets = MutableStateFlow(TorrServerTarget(server.url("/").toString()))
        val store = ViewModelStore()
        val vm = viewModel(store, targets)
        try {
            content(awaitState(vm, "the load from the first address", { it is LoadState.Content }))
            targets.value = TorrServerTarget(serverB.url("/").toString())
            assertTrue("the get did not reach the second server", arrived.await(5, TimeUnit.SECONDS))
            // The snapshot is being re-read: a save until the new model arrives writes nowhere.
            vm.save { it.copy(connectionsLimit = 99) }
            withContext(mainDispatcher) {}
            withContext(ioDispatcher) {}
            assertEquals(listOf("get"), requestBodiesB.map { it.actionOf() }) // no `set` to the new address
            assertEquals(LoadState.Loading, vm.settings.value)
            release.countDown()
            val fromB = content(awaitState(vm, "the load from the second address", { it is LoadState.Content }))
            assertEquals(10, fromB.connectionsLimit) // the refused edit did not land
            assertEquals(0L, vm.savedCount.value)
            assertNull(vm.operationError.value)
        } finally {
            release.countDown()
            onRequestRecordedB = null
            store.clear()
        }
    }

    // --- REV-PQ1 P1-2: the debounced step write waits for its window, coalesces and dies with the target. ---

    @Test fun `a debounced step write waits for the window and reaches the server`() = runBlocking {
        val store = ViewModelStore()
        val vm = viewModel(store)
        try {
            content(awaitState(vm, "the first load", { it is LoadState.Content }))
            requestBodies.clear()
            vm.saveDebounced("connectionsLimit") { it.copy(connectionsLimit = 99) }
            // The write lands only after the debounce window: the count moves when it does.
            assertEquals(1L, awaitSaved(vm, 1L, "the debounced write"))
            assertEquals(99, content(vm.settings.value).connectionsLimit)
            val body = Json.parseToJsonElement(requestBodies.single { it.contains("\"action\":\"set\"") }).jsonObject
            assertEquals(99, body["sets"]!!.jsonObject["ConnectionsLimit"]!!.jsonPrimitive.content.toInt())
            assertNull(vm.operationError.value)
        } finally {
            store.clear()
        }
    }

    @Test fun `two steps of one row inside the window collapse into the last value`() = runBlocking {
        val store = ViewModelStore()
        val vm = viewModel(store)
        try {
            content(awaitState(vm, "the first load", { it is LoadState.Content }))
            requestBodies.clear()
            // Two presses back to back: the second cancels the first write, the last value wins.
            vm.saveDebounced("cacheSizeBytes") { it.copy(cacheSizeBytes = 48L * 1024 * 1024) }
            vm.saveDebounced("cacheSizeBytes") { it.copy(cacheSizeBytes = 64L * 1024 * 1024) }
            assertEquals(1L, awaitSaved(vm, 1L, "the coalesced write"))
            // Drain both threads: no second write is coming behind the coalesced one.
            withContext(mainDispatcher) {}
            withContext(ioDispatcher) {}
            assertEquals(1, requestBodies.count { it.contains("\"action\":\"set\"") })
            val body = Json.parseToJsonElement(requestBodies.single { it.contains("\"action\":\"set\"") }).jsonObject
            assertEquals(64L * 1024 * 1024, body["sets"]!!.jsonObject["CacheSize"]!!.jsonPrimitive.content.toLong())
        } finally {
            store.clear()
        }
    }

    @Test fun `a target change cancels the pending debounced write`() = runBlocking {
        val targets = MutableStateFlow(TorrServerTarget(server.url("/").toString()))
        val store = ViewModelStore()
        val vm = viewModel(store, targets)
        try {
            content(awaitState(vm, "the load from the first address", { it is LoadState.Content }))
            requestBodies.clear()
            requestBodiesB.clear()
            vm.saveDebounced("connectionsLimit") { it.copy(connectionsLimit = 99) }
            // The address changes inside the window: the pending write must reach neither server.
            switchTarget(targets, TorrServerTarget(serverB.url("/").toString()))
            content(awaitState(vm, "the load from the second address", { it is LoadState.Content }))
            delay(DEBOUNCE_WINDOW_MS) // the cancelled write's window would have elapsed by now
            withContext(mainDispatcher) {}
            withContext(ioDispatcher) {}
            assertEquals(emptyList<String>(), requestBodies.filter { it.contains("\"action\":\"set\"") })
            assertEquals(emptyList<String>(), requestBodiesB.filter { it.contains("\"action\":\"set\"") })
            assertEquals(0L, vm.savedCount.value)
            assertNull(vm.operationError.value)
        } finally {
            store.clear()
        }
    }

    // --- REV-PQ1 P1-3: an edit made while the previous write is in flight is not lost. ---

    @Test fun `two edits with the answer held both reach the server`() = runBlocking {
        val arrived = CountDownLatch(1)
        val release = CountDownLatch(1)
        // Hold the answer to the first `set` (the real TorrServer restarts its services for seconds):
        // the second edit lands while the first write is still in flight.
        onRequestRecorded = { body ->
            if (body.contains("\"action\":\"set\"")) {
                arrived.countDown()
                release.await(10, TimeUnit.SECONDS)
            }
        }
        val store = ViewModelStore()
        val vm = viewModel(store)
        try {
            val fromServer = content(awaitState(vm, "the first load", { it is LoadState.Content }))
            assertTrue(fromServer.useDisk) // the fixture starts with the disk cache on
            requestBodies.clear()
            // The review scenario: switch «Кеш на диске» off, then «Удалять кеш при закрытии» on.
            vm.save { it.copy(useDisk = false) }
            assertTrue("the first set did not reach the server", arrived.await(5, TimeUnit.SECONDS))
            vm.save { it.copy(removeCacheOnDrop = true) }
            release.countDown()
            // The cancelled write does not count; the winning one does.
            assertEquals(1L, awaitSaved(vm, 1L, "the second write"))
            // The last model on the wire carries BOTH edits: the first edit survived the in-flight write.
            val lastSet = requestBodies.filter { it.contains("\"action\":\"set\"") }.last()
            val sets = Json.parseToJsonElement(lastSet).jsonObject["sets"]!!.jsonObject
            assertEquals(false, sets["UseDisk"]!!.jsonPrimitive.content.toBoolean())
            assertEquals(true, sets["RemoveCacheOnDrop"]!!.jsonPrimitive.content.toBoolean())
            val final = content(awaitState(vm, "the final model", { (it as? LoadState.Content<TorrServerSettings>)?.value?.removeCacheOnDrop == true }))
            assertEquals(false, final.useDisk)
            assertEquals(true, final.removeCacheOnDrop)
            assertNull(vm.operationError.value)
        } finally {
            release.countDown()
            onRequestRecorded = null
            store.clear()
        }
    }

    // --- REV-PQ1 P2-6 (mutation 10): «побеждает последняя» — the cancelled write never lands. ---

    @Test fun `the last write wins and the cancelled write never lands`() = runBlocking {
        val arrived = CountDownLatch(1)
        val release = CountDownLatch(1)
        // Hold only the FIRST `set`: the second write must not wait behind the cancelled one.
        var holdNextSet = true
        onRequestRecorded = { body ->
            if (body.contains("\"action\":\"set\"") && holdNextSet) {
                holdNextSet = false
                arrived.countDown()
                release.await(10, TimeUnit.SECONDS)
            }
        }
        val store = ViewModelStore()
        val vm = viewModel(store)
        try {
            content(awaitState(vm, "the first load", { it is LoadState.Content }))
            requestBodies.clear()
            vm.save { it.copy(uploadRateLimitKbs = 100) } // the first write is held in flight
            assertTrue("the first set did not reach the server", arrived.await(5, TimeUnit.SECONDS))
            // The second write cancels the first: the last one wins. The edits differ in their
            // final model, so a late answer of the cancelled write would be visible (mutation 10
            // of REV-PQ1 P2-6 removed the cancellation and stayed green).
            vm.save { it.copy(connectionsLimit = 99) }
            assertEquals(1L, awaitSaved(vm, 1L, "the winning write"))
            release.countDown() // the cancelled write's answer arrives too late — or it must not arrive at all
            val late = withTimeoutOrNull(2_000) { vm.savedCount.filter { it == 2L }.first() }
            assertNull("the cancelled write counted as well; the last one must win", late)
            assertEquals(1L, vm.savedCount.value)
            val final = content(vm.settings.value)
            assertEquals(99, final.connectionsLimit) // the winning edit
            assertEquals(100, final.uploadRateLimitKbs) // the first edit rides along in the full model
            val sets = Json.parseToJsonElement(
                requestBodies.filter { it.contains("\"action\":\"set\"") }.last()
            ).jsonObject["sets"]!!.jsonObject
            assertEquals(99, sets["ConnectionsLimit"]!!.jsonPrimitive.content.toInt())
            assertEquals(100, sets["UploadRateLimit"]!!.jsonPrimitive.content.toInt())
        } finally {
            release.countDown()
            onRequestRecorded = null
            store.clear()
        }
    }

    @Test fun `a fresh read discards edits that never reached the server`() = runBlocking {
        val store = ViewModelStore()
        val vm = viewModel(store)
        try {
            content(awaitState(vm, "the first load", { it is LoadState.Content }))
            requestBodies.clear()
            responseCode = 500
            vm.save { it.copy(connectionsLimit = 99) } // the edit fails: it stays in the expected model
            awaitOperationError(vm, "the failed save")
            responseCode = 200
            responseBody = DEFAULT_JSON // the server's truth: the defaults
            vm.reload() // a fresh read is the truth: the failed edit must not ride along
            content(awaitState(vm, "the fresh read", { it is LoadState.Content }))
            requestBodies.clear()
            vm.save { it.copy(uploadRateLimitKbs = 64) }
            assertEquals(1L, awaitSaved(vm, 1L, "the save after the fresh read"))
            val sets = Json.parseToJsonElement(requestBodies.single { it.contains("\"action\":\"set\"") }).jsonObject["sets"]!!.jsonObject
            assertEquals(25, sets["ConnectionsLimit"]!!.jsonPrimitive.content.toInt()) // the server's, not 99
            assertEquals(64, sets["UploadRateLimit"]!!.jsonPrimitive.content.toInt())
            assertNull(vm.operationError.value)
        } finally {
            store.clear()
        }
    }

    @Test fun `a failed edit does not ride along with the next write`() = runBlocking {
        val store = ViewModelStore()
        val vm = viewModel(store)
        try {
            val fromServer = content(awaitState(vm, "the first load", { it is LoadState.Content }))
            assertTrue(fromServer.useDisk) // the fixture starts with the disk cache on
            requestBodies.clear()
            responseCode = 500
            vm.save { it.copy(useDisk = false) } // the write fails: the server keeps the disk cache on
            awaitOperationError(vm, "the failed save")
            responseCode = 200
            requestBodies.clear()
            // The next edit is built from the last successful model: the failed `UseDisk=false`
            // must not ride along and flip the switch by itself after the next success.
            vm.save { it.copy(connectionsLimit = 99) }
            assertEquals(1L, awaitSaved(vm, 1L, "the second save"))
            val sets = Json.parseToJsonElement(requestBodies.single { it.contains("\"action\":\"set\"") }).jsonObject["sets"]!!.jsonObject
            assertEquals(99, sets["ConnectionsLimit"]!!.jsonPrimitive.content.toInt())
            assertEquals(true, sets["UseDisk"]!!.jsonPrimitive.content.toBoolean()) // the server's, not the failed false
            val final = content(awaitState(vm, "the final model", { (it as? LoadState.Content<TorrServerSettings>)?.value?.connectionsLimit == 99 }))
            assertEquals(true, final.useDisk)
            assertEquals(99, final.connectionsLimit)
        } finally {
            store.clear()
        }
    }

    // --- REV-PQ1 P2-8: an edit during the reset rides on its result, not on the old model. ---

    @Test fun `an edit during the reset waits for its result and rides on it`() = runBlocking {
        val arrived = CountDownLatch(1)
        val release = CountDownLatch(1)
        // Hold the answer to `def` (the real TorrServer restarts its services for seconds): the
        // reset is in flight when the toggle arrives — exactly the review scenario.
        onRequestRecorded = { body ->
            if (body.contains("\"action\":\"def\"")) {
                arrived.countDown()
                release.await(10, TimeUnit.SECONDS)
            }
        }
        val store = ViewModelStore()
        val vm = viewModel(store)
        try {
            content(awaitState(vm, "the first load", { it is LoadState.Content }))
            requestBodies.clear()
            responseBody = DEFAULT_JSON // the reset's own get answers with the server defaults
            vm.resetToDefaults()
            assertTrue("the def did not reach the server", arrived.await(5, TimeUnit.SECONDS))
            // The toggle arrives while the reset is in flight: it must not cancel the reset.
            // The fixture default has the disk cache off, so a meaningful edit is `useDisk = true`.
            vm.save { it.copy(useDisk = true) }
            release.countDown()
            // The reset completes and counts, and the edit lands on top of the reset's result.
            assertEquals(2L, awaitSaved(vm, 2L, "the edit after the reset"))
            val sets = Json.parseToJsonElement(
                requestBodies.filter { it.contains("\"action\":\"set\"") }.single()
            ).jsonObject["sets"]!!.jsonObject
            // The write is built from the reset result, not from the pre-reset model.
            assertEquals(16777216L, sets["CacheSize"]!!.jsonPrimitive.content.toLong())
            assertEquals(25, sets["ConnectionsLimit"]!!.jsonPrimitive.content.toInt())
            assertEquals(true, sets["UseDisk"]!!.jsonPrimitive.content.toBoolean())
            val final = content(awaitState(vm, "the final model", { (it as? LoadState.Content<TorrServerSettings>)?.value?.useDisk == true }))
            assertEquals(16777216L, final.cacheSizeBytes)
            assertNull(vm.operationError.value)
        } finally {
            release.countDown()
            onRequestRecorded = null
            store.clear()
        }
    }

    @Test fun `an edit waiting on a failed reset is not accepted`() = runBlocking {
        val arrived = CountDownLatch(1)
        val release = CountDownLatch(1)
        // REV-Q3B-TAILS P2-2: signal of a `set` request reaching the stub. The barriers on Main
        // and io passed before the asynchronous OkHttp request arrived, so the empty list was
        // checked too early — mutation M4 (save without `if (ok)`) stayed green.
        val setArrived = CountDownLatch(1)
        onRequestRecorded = { body ->
            when {
                body.contains("\"action\":\"def\"") -> {
                    arrived.countDown()
                    release.await(10, TimeUnit.SECONDS)
                }
                body.contains("\"action\":\"set\"") -> setArrived.countDown()
            }
        }
        val store = ViewModelStore()
        val vm = viewModel(store)
        try {
            content(awaitState(vm, "the first load", { it is LoadState.Content }))
            requestBodies.clear()
            vm.resetToDefaults()
            assertTrue("the def did not reach the server", arrived.await(5, TimeUnit.SECONDS))
            vm.save { it.copy(useDisk = false) } // the edit waits for the reset's result
            responseCode = 500 // the reset fails: the server state stays unknown
            release.countDown()
            awaitOperationError(vm, "the failed reset")
            // The edit is not built from the old model: it is refused, nothing is written. The
            // signal, not the barrier: under mutation M4 the chained write reaches the stub right
            // away, and the empty list alone could not tell a refusal from a late request.
            assertFalse(
                "the edit waiting on the failed reset was accepted: a set reached the server",
                setArrived.await(LEAK_WINDOW_MS, TimeUnit.MILLISECONDS),
            )
            assertEquals(emptyList<String>(), requestBodies.filter { it.contains("\"action\":\"set\"") })
            assertEquals(0L, vm.savedCount.value)
            assertEquals(1L, vm.failedCount.value)
        } finally {
            release.countDown()
            onRequestRecorded = null
            store.clear()
        }
    }

    // --- REV-Q3B-TAILS P0: the completion signal of the reset must not re-enter the chained edit. ---

    @Test fun `an edit during a successful reset lands with the immediate main`() = runBlocking {
        // REV-Q3B-TAILS P0: на настоящем `immediate` Main `outcome.complete` возобновляет цепную
        // правку синхронно, внутри себя. До исправления флаг сброса снимался после сигнала — правка
        // видела его и ревенилась в ту же цепь: главный поток крутился, правка не писала никогда
        // (ожидание записи уходило в таймаут при savedCount: 1). После — правка ложится на результат сброса.
        val immediateMain = ImmediateSingleThreadMain()
        Dispatchers.setMain(immediateMain)
        val arrived = CountDownLatch(1)
        val release = CountDownLatch(1)
        // Hold the answer to `def` (the real TorrServer restarts its services for seconds): the
        // reset is in flight when the toggle arrives.
        onRequestRecorded = { body ->
            if (body.contains("\"action\":\"def\"")) {
                arrived.countDown()
                release.await(10, TimeUnit.SECONDS)
            }
        }
        val store = ViewModelStore()
        val vm = viewModel(store)
        try {
            content(awaitState(vm, "the first load", { it is LoadState.Content }))
            requestBodies.clear()
            responseBody = DEFAULT_JSON // the reset's own get answers with the server defaults
            vm.resetToDefaults()
            assertTrue("the def did not reach the server", arrived.await(5, TimeUnit.SECONDS))
            vm.save { it.copy(useDisk = true) } // the edit waits for the reset's result
            release.countDown()
            // The edit lands on top of the reset's result: the signal does not re-enter the chain.
            assertEquals(2L, awaitSaved(vm, 2L, "the edit after the reset"))
            val sets = Json.parseToJsonElement(
                requestBodies.filter { it.contains("\"action\":\"set\"") }.single()
            ).jsonObject["sets"]!!.jsonObject
            // The write is built from the reset result, not from the pre-reset model.
            assertEquals(16777216L, sets["CacheSize"]!!.jsonPrimitive.content.toLong())
            assertEquals(true, sets["UseDisk"]!!.jsonPrimitive.content.toBoolean())
            val final = content(awaitState(vm, "the final model", { (it as? LoadState.Content<TorrServerSettings>)?.value?.useDisk == true }))
            assertEquals(16777216L, final.cacheSizeBytes)
            assertNull(vm.operationError.value)
        } finally {
            release.countDown()
            onRequestRecorded = null
            store.clear()
            Dispatchers.resetMain()
            immediateMain.shutdown()
        }
    }

    // --- A60-6 (пункт 2): кеш короткой свежести чтений настроек TorrServer. ---

    @Test fun `back-to-back reloads within the freshness window read once`() = runBlocking {
        val store = ViewModelStore()
        val cache = FreshReadCache<TorrServerSettings>(FRESH_READ_WINDOW_MS) { 1_000_000L }
        val vm = viewModel(store, MutableStateFlow(TorrServerTarget(server.url("/").toString())), cache)
        try {
            content(awaitState(vm, "the first load", { it is LoadState.Content }))
            requestBodies.clear()
            // The second reload is back-to-back, inside the window: the cache answers it.
            vm.reload()
            content(awaitState(vm, "the second load", { it is LoadState.Content }))
            assertEquals("the cached reload must not reach the server", 0, requestBodies.count { it.actionOf() == "get" })
        } finally {
            store.clear()
        }
    }

    @Test fun `a save invalidates the cache so the next reload reads fresh`() = runBlocking {
        val store = ViewModelStore()
        val cache = FreshReadCache<TorrServerSettings>(FRESH_READ_WINDOW_MS) { 1_000_000L }
        val vm = viewModel(store, MutableStateFlow(TorrServerTarget(server.url("/").toString())), cache)
        try {
            content(awaitState(vm, "the first load", { it is LoadState.Content }))
            vm.save { it.copy(connectionsLimit = 99) }
            awaitState(vm, "the saved model", { (it as? LoadState.Content<TorrServerSettings>)?.value?.connectionsLimit == 99 })
            requestBodies.clear()
            // The save changed the server: the cache was invalidated, the reload reads again.
            vm.reload()
            content(awaitState(vm, "the reload after the save", { it is LoadState.Content }))
            assertEquals("the invalidated cache must force a fresh read", 1, requestBodies.count { it.actionOf() == "get" })
        } finally {
            store.clear()
        }
    }

    @Test fun `a reset invalidates the cache so the next reload reads fresh`() = runBlocking {
        val store = ViewModelStore()
        val cache = FreshReadCache<TorrServerSettings>(FRESH_READ_WINDOW_MS) { 1_000_000L }
        val vm = viewModel(store, MutableStateFlow(TorrServerTarget(server.url("/").toString())), cache)
        try {
            content(awaitState(vm, "the first load", { it is LoadState.Content }))
            responseBody = DEFAULT_JSON
            vm.resetToDefaults()
            awaitState(vm, "the reset result", { (it as? LoadState.Content<TorrServerSettings>)?.value?.cacheSizeBytes == 16777216L })
            requestBodies.clear()
            vm.reload()
            content(awaitState(vm, "the reload after the reset", { it is LoadState.Content }))
            assertEquals("the invalidated cache must force a fresh read", 1, requestBodies.count { it.actionOf() == "get" })
        } finally {
            store.clear()
        }
    }

    @Test fun `a target change reads the new address, not the cached old one`() = runBlocking {
        val store = ViewModelStore()
        val cache = FreshReadCache<TorrServerSettings>(FRESH_READ_WINDOW_MS) { 1_000_000L }
        val targets = MutableStateFlow(TorrServerTarget(server.url("/").toString()))
        val vm = viewModel(store, targets, cache)
        try {
            val fromA = content(awaitState(vm, "the load from the first address", { it is LoadState.Content }))
            assertEquals(33554432L, fromA.cacheSizeBytes)
            requestBodies.clear()
            requestBodiesB.clear()
            // Changing the address must not serve the old target's cached settings.
            switchTarget(targets, TorrServerTarget(serverB.url("/").toString()))
            val fromB = content(awaitState(vm, "the load from the second address", { it is LoadState.Content }))
            assertEquals(8388608L, fromB.cacheSizeBytes)
            assertEquals("the new address reads its own settings", 1, requestBodiesB.count { it.actionOf() == "get" })
        } finally {
            store.clear()
        }
    }

    // --- A60-6 FIX (F2/F3): возврат к прежней цели читает свежее значение; новый ViewModel не
    // очищает кеш при первичной инициализации. ---

    @Test fun `returning to a previous target reads fresh, not the stale cache`() = runBlocking {
        val store = ViewModelStore()
        val cache = FreshReadCache<TorrServerSettings>(FRESH_READ_WINDOW_MS) { 1_000_000L }
        val targets = MutableStateFlow(TorrServerTarget(server.url("/").toString()))
        val vm = viewModel(store, targets, cache)
        try {
            val fromA = content(awaitState(vm, "the load from the first address", { it is LoadState.Content }))
            assertEquals(33554432L, fromA.cacheSizeBytes)
            requestBodies.clear()
            requestBodiesB.clear()
            // A → B
            switchTarget(targets, TorrServerTarget(serverB.url("/").toString()))
            val fromB = content(awaitState(vm, "the load from the second address", { it is LoadState.Content }))
            assertEquals(8388608L, fromB.cacheSizeBytes)
            requestBodies.clear()
            requestBodiesB.clear()
            // B → A: устаревшая запись A не должна отдаваться из кеша — чтение идёт в сеть.
            switchTarget(targets, TorrServerTarget(server.url("/").toString()))
            val fromA2 = content(awaitState(vm, "the reload of the first address", { it is LoadState.Content }))
            assertEquals(33554432L, fromA2.cacheSizeBytes)
            assertEquals("возврат к цели читает свежее значение, а не устаревший кеш", 1, requestBodies.count { it.actionOf() == "get" })
        } finally {
            store.clear()
        }
    }

    @Test fun `a fresh view model reuses the cache instead of clearing it on init`() = runBlocking {
        val store1 = ViewModelStore()
        val store2 = ViewModelStore()
        val cache = FreshReadCache<TorrServerSettings>(FRESH_READ_WINDOW_MS) { 1_000_000L }
        val targetA = TorrServerTarget(server.url("/").toString())
        val vm1 = viewModel(store1, MutableStateFlow(targetA), cache)
        try {
            content(awaitState(vm1, "the first view model's load", { it is LoadState.Content }))
            requestBodies.clear()
            // Второй ViewModel для той же цели в пределах окна свежести должен переиспользовать кеш,
            // а не очищать его при первичной инициализации (A60-6 FIX F2).
            val vm2 = viewModel(store2, MutableStateFlow(targetA), cache)
            try {
                content(awaitState(vm2, "the second view model's load", { it is LoadState.Content }))
                assertEquals("новый ViewModel переиспользует свежую запись кеша", 0, requestBodies.count { it.actionOf() == "get" })
            } finally {
                store2.clear()
            }
        } finally {
            store1.clear()
        }
    }

    /** viewModelScope on a real single thread: every test can barrier it and know the ViewModel is idle. */
    private class SingleThreadMain(private val delegate: CoroutineDispatcher) : MainCoroutineDispatcher() {
        override fun dispatch(context: CoroutineContext, block: Runnable) = delegate.dispatch(context, block)
        override val immediate: MainCoroutineDispatcher get() = this
    }

    /**
     * REV-Q3B-TAILS P0: Main с настоящей семантикой `immediate` — на своём потоке
     * `isDispatchNeeded` ложен и блоки выполняются сразу (как Android `Dispatchers.Main.immediate`).
     * Цепная правка, ждущая результат сброса, возобновляется внутри `outcome.complete` — и порядок
     * в finally сброса решает, ревенится ли правка в ту же цепь (вращение главного потока)
     * или ложится на результат сброса.
     */
    private class ImmediateSingleThreadMain : MainCoroutineDispatcher() {
        @Volatile private var thread: Thread? = null
        private val executor = Executors.newSingleThreadExecutor { r ->
            Thread(r, "torrserver-vm-immediate-main").apply { isDaemon = true; thread = this }
        }

        override val immediate: MainCoroutineDispatcher get() = this

        override fun isDispatchNeeded(context: CoroutineContext): Boolean = Thread.currentThread() !== thread

        override fun dispatch(context: CoroutineContext, block: Runnable) {
            if (Thread.currentThread() === thread) block.run() else executor.execute(block)
        }

        fun shutdown() = executor.shutdown()
    }

    private fun viewModel(store: ViewModelStore): TorrServerSettingsViewModel =
        viewModel(store, MutableStateFlow(TorrServerTarget(server.url("/").toString())))

    /** A VM behind two servers: every operation routes to the server the target names (REV-PQ1 P0). */
    private fun viewModel(store: ViewModelStore, targets: Flow<TorrServerTarget>): TorrServerSettingsViewModel =
        viewModel(store, targets, null)

    /** A VM behind two servers with an optional freshness cache (A60-6 п2). */
    private fun viewModel(
        store: ViewModelStore,
        targets: Flow<TorrServerTarget>,
        readCache: FreshReadCache<TorrServerSettings>?,
    ): TorrServerSettingsViewModel {
        val urlA = server.url("/").toString()
        val urlB = serverB.url("/").toString()
        val clientA = TorrServerSettingsClient(TorrServerConfig(server.url("/")), OkHttpClient(), ioDispatcher)
        val clientB = TorrServerSettingsClient(TorrServerConfig(serverB.url("/")), OkHttpClient(), ioDispatcher)
        val vm = TorrServerSettingsViewModel(
            targets = targets,
            fetch = { target -> if (target.url == urlB) clientB.get() else clientA.get() },
            write = { target, settings -> if (target.url == urlB) clientB.set(settings) else clientA.set(settings) },
            restoreDefaults = { target -> if (target.url == urlB) clientB.resetToDefaults() else clientA.resetToDefaults() },
            readCache = readCache,
        )
        store.put("torrserver", vm)
        return vm
    }

    private suspend fun switchTarget(
        targets: MutableStateFlow<TorrServerTarget>,
        next: TorrServerTarget,
    ) {
        targets.value = next
        withContext(mainDispatcher) {}
    }

    private fun content(state: LoadState<TorrServerSettings>): TorrServerSettings =
        (state as LoadState.Content<TorrServerSettings>).value

    private suspend fun awaitState(
        vm: TorrServerSettingsViewModel,
        what: String,
        pred: (LoadState<TorrServerSettings>) -> Boolean,
    ): LoadState<TorrServerSettings> =
        withTimeoutOrNull(TIMEOUT_MS) { vm.settings.first(pred) }
            ?: throw AssertionError("timed out waiting for $what; current state: ${vm.settings.value}")

    private suspend fun awaitOperationError(vm: TorrServerSettingsViewModel, what: String): UserMessage =
        withTimeoutOrNull(TIMEOUT_MS) { vm.operationError.filterNotNull().first() }
            ?: throw AssertionError("timed out waiting for $what; settings state: ${vm.settings.value}")

    private suspend fun awaitSaved(vm: TorrServerSettingsViewModel, count: Long, what: String): Long =
        withTimeoutOrNull(TIMEOUT_MS) { vm.savedCount.filter { it == count }.first() }
            ?: throw AssertionError(
                "timed out waiting for $what; savedCount: ${vm.savedCount.value}, settings state: ${vm.settings.value}",
            )

    private fun String.actionOf(): String = Json.parseToJsonElement(this).jsonObject["action"]!!.jsonPrimitive.content

    private companion object {
        private const val TIMEOUT_MS = 5_000L

        /** Longer than the ViewModel's debounce window (600 ms): proves a cancelled write never fires. */
        private const val DEBOUNCE_WINDOW_MS = 800L

        /** REV-Q3B-TAILS P2-2: the window a refused edit gets to leak a `set` request before the test decides. */
        private const val LEAK_WINDOW_MS = 3_000L
        private val LIVE_JSON =
            """{"CacheSize":33554432,"PreloadCache":42,"ReaderReadAHead":90,"UseDisk":true,""" +
            """"TorrentsSavePath":"/storage/torrserver","RemoveCacheOnDrop":true,"ConnectionsLimit":40,""" +
            """"DownloadRateLimit":512,"UploadRateLimit":256,"DisableUpload":true,"RetrackersMode":2,""" +
            """"FriendlyName":"PlasmaTV"}"""
        private val DEFAULT_JSON =
            """{"CacheSize":16777216,"PreloadCache":50,"ReaderReadAHead":95,"UseDisk":false,""" +
            """"TorrentsSavePath":"/storage/defaults","RemoveCacheOnDrop":false,"ConnectionsLimit":25,""" +
            """"DownloadRateLimit":0,"UploadRateLimit":0,"DisableUpload":false,"RetrackersMode":1}"""

        /** The second server's answer (REV-PQ1 P0): every typed value differs from the first server's. */
        private val LIVE_JSON_B =
            """{"CacheSize":8388608,"PreloadCache":10,"ReaderReadAHead":20,"UseDisk":false,""" +
            """"TorrentsSavePath":"/storage/b","RemoveCacheOnDrop":false,"ConnectionsLimit":10,""" +
            """"DownloadRateLimit":1,"UploadRateLimit":2,"DisableUpload":false,"RetrackersMode":3,""" +
            """"FriendlyName":"SecondServer"}"""
    }
}