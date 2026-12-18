package app.plasmatv.tv.ui.sync

import app.plasmatv.core.sync.*
import app.plasmatv.providers.sync.objectstore.*
import app.plasmatv.providers.sync.onedrive.OneDriveStorage
import app.plasmatv.providers.sync.onedrive.OneDriveProvider
import app.plasmatv.tv.data.sync.CloudSyncController
import java.time.Instant
import java.util.UUID
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.first
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okhttp3.OkHttpClient
import org.junit.Assert.*
import org.junit.Test

/**
 * The whole path the owner walked on the TV: app start → «Войти» → the device code → the phone
 * confirms → AUTHORIZED → the panel switches to the data choice sheet (compare + cancelSignIn).
 * Real controller, sign-in session, route enrollment and B2 over a synthetic
 * Microsoft OAuth + Graph; no Microsoft account, no Android storage.
 */
class CloudSignInFlowTest {
    private class MemoryStore(group: String) : SyncStore {
        private val state = SyncState(group, "fixture-device", "fixture-generation-$group")
        override suspend fun <T> transaction(block: (SyncState) -> T): T = synchronized(state) { block(state) }
    }

    private class MemoryVault(var grant: OAuthGrant? = null) : TokenVault {
        override suspend fun load() = grant
        override suspend fun save(grant: OAuthGrant) { this.grant = grant }
        override suspend fun clear() { grant = null }
    }

    /** The part of Microsoft OAuth and Graph the provider uses. */
    private class FakeCloud(val server: MockWebServer) : Dispatcher() {
        class Item(val id: String, val name: String, val created: Instant, val bytes: ByteArray)
        val folders = linkedMapOf<String, MutableList<Item>>()
        @Volatile var polls = 0
        /** Storage requests after the grant: the automatic connect of the sign-in session is observable by them. */
        @Volatile var storageRequests = 0
        /** Every storage answer is delayed as a real mobile network would be. */
        @Volatile var latencyMs = 0L
        private var counter = 0

        private fun json(body: String, code: Int = 200) = MockResponse.Builder().code(code)
            .addHeader("Content-Type", "application/json").body(body).build()

        override fun dispatch(request: RecordedRequest): MockResponse {
            val path = request.url.pathSegments
            val storage = path.first() != "oauth" && path.first() != "download"
            if (storage) {
                storageRequests++
                if (latencyMs > 0) Thread.sleep(latencyMs)
            }
            return when {
                path == listOf("oauth", "devicecode") ->
                    json("""{"device_code":"fixture-device-code","user_code":"TV-1234",""" +
                        """"verification_uri":"https://microsoft.com/devicelogin","expires_in":900,"interval":1}""")
                path == listOf("oauth", "token") -> {
                    polls++
                    if (polls == 1) json("""{"error":"authorization_pending"}""", 400)
                    else json("""{"token_type":"Bearer","scope":"Files.ReadWrite.AppFolder User.Read offline_access",""" +
                        """"expires_in":3600,"access_token":"fixture-access","refresh_token":"fixture-refresh"}""")
                }
                path.first() == "download" -> {
                    if (request.headers["Authorization"] != null) return json("{}", 400)
                    val item = folders.values.flatten().first { it.id == path[1] }
                    MockResponse.Builder().body(okio.Buffer().write(item.bytes)).build()
                }
                // prepare(): GET me/drive/special/approot
                path.size == 5 && path[4] == "approot" ->
                    json("""{"id":"ROOT!1"}""")
                // createFolder(): POST me/drive/special/approot/children
                path.size == 6 && path[5] == "children" && request.method == "POST" -> {
                    val name = syncJson.parseToJsonElement(request.body!!.utf8())
                        .jsonObject["name"]?.jsonPrimitive?.content ?: "fixture"
                    if (name in folders) json("""{"error":{"code":"nameAlreadyExists"}}""", 409)
                    else { folders[name] = mutableListOf(); json("""{"id":"F!$name"}""", 201) }
                }
                // list(): GET me/drive/special/approot:/<namespace>:/children
                path.size == 7 && path[4] == "approot:" && path[6] == "children" ->
                    page(path[5].removeSuffix(":"))
                // upload(): PUT me/drive/special/approot:/<namespace>/<name>:/content
                path.size == 8 && path[4] == "approot:" && request.method == "PUT" -> {
                    val items = folders.getOrPut(path[5]) { mutableListOf() }
                    val name = path[6].removeSuffix(":")
                    items.removeAll { it.name == name }
                    val item = Item("F04AA961744A809C!${++counter}", name,
                        Instant.ofEpochMilli(1_000_000L + counter), request.body!!.toByteArray())
                    items += item
                    json("""{"id":"${item.id}"}""", 201)
                }
                // download(): GET me/drive/items/<id>/content
                path.size == 6 && path[3] == "items" && path[5] == "content" ->
                    MockResponse.Builder().code(302)
                        .addHeader("Location", server.url("/download/${path[4]}?tempauth=fictional").toString())
                        .build()
                else -> json("""{"error":{"code":"itemNotFound"}}""", 404)
            }
        }

        private fun page(folder: String): MockResponse {
            val items = folders[folder] ?: return json("""{"error":{"code":"itemNotFound"}}""", 404)
            return json(buildJsonObject {
                putJsonArray("value") {
                    items.forEach { item -> addJsonObject {
                        put("id", item.id); put("name", item.name)
                        put("createdDateTime", item.created.toString()); putJsonObject("file") {}
                    } }
                }
            }.toString())
        }
    }

    private class Fixture(private val localData: Boolean, private val remoteData: Boolean) {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val cloud = FakeCloud(MockWebServer())
        val web = cloud.server.apply { dispatcher = cloud; start() }
        val vault = MemoryVault()
        val core = SyncCore(MemoryStore("fixture-local"), clock = { 100 })
        val runtime = SyncRuntime(scope, core, object : SyncRuntimeStore {
            override val revisions = emptyFlow<Pair<Long, Long>>()
            override suspend fun loadStatus() = emptyMap<String, ProviderStatus>()
            override suspend fun saveStatus(state: Map<String, ProviderStatus>) = Unit
        })
        val links = object : ProviderLinkStore {
            private var value: String? = null
            override suspend fun read(providerId: String) = value
            override suspend fun write(providerId: String, value: String) { this.value = value }
            override suspend fun transaction(block: suspend () -> Unit) = block()
        }
        val http = OkHttpClient()
        val provider = OneDriveProvider(http, "fixture-client", vault,
            authority = web.url("/oauth/"), graph = web.url("/v1.0/"))
        val controller = CloudSyncController(scope, SyncConnections(runtime, links,
            mapOf(provider.type to provider::destination)), provider)
        var linked = 0
        val data = cloudDataChoice(scope, controller) { linked++ }

        suspend fun open() {
            if (localData) core.change(Address("favorites", "fixture-local-title"), JsonPrimitive(true))
            if (remoteData) {
                val other = SyncCore(MemoryStore("fixture-cloud"), clock = { 200 })
                other.change(Address("favorites", "fixture-cloud-title"), JsonPrimitive(true))
                val seedRuntime = SyncRuntime(scope, other, object : SyncRuntimeStore {
                    override val revisions = emptyFlow<Pair<Long, Long>>()
                    override suspend fun loadStatus() = emptyMap<String, ProviderStatus>()
                    override suspend fun saveStatus(state: Map<String, ProviderStatus>) = Unit
                }).apply { onNetworkChanged(false) }
                val graph = OneDriveStorage(http, AccessToken { "fixture" }, api = web.url("/v1.0/"))
                val storage = CloudFolderDestination(graph::objects, graph::prepare)
                val seedLinks = object : ProviderLinkStore {
                    private var value: String? = null
                    override suspend fun read(providerId: String): String? = value
                    override suspend fun write(providerId: String, value: String) { this.value = value }
                    override suspend fun transaction(block: suspend () -> Unit) = block()
                }
                try {
                    assertNull(SyncConnections(seedRuntime, seedLinks, mapOf("test" to { storage }))
                        .open("test", "seed", "fixture").connect())
                } finally {
                    seedRuntime.shutdown()
                    cloud.storageRequests = 0
                }
            }
        }

        suspend fun close() {
            controller.close()
            runtime.shutdown()
            scope.cancel()
            web.close()
            http.connectionPool.evictAll()
            http.dispatcher.executorService.shutdown()
        }
    }

    private fun scenario(local: Boolean = false, remote: Boolean = false, block: suspend Fixture.() -> Unit) = runBlocking {
        val fixture = Fixture(local, remote)
        try {
            fixture.open()
            withTimeout(30_000) { fixture.block() }
        } finally { fixture.close() }
    }

    /** The row button of Settings and onboarding. */
    private fun Fixture.pressSignIn() {
        controller.beginSignIn()
    }

    /** The panel's LaunchedEffect(AUTHORIZED) → compare(), then the disposed panel's cancelSignIn(). */
    private suspend fun Fixture.authorizedOnScreen() {
        controller.authState.first { it.phase == ProviderAuthPhase.AUTHORIZED }
        data.compare()
        controller.cancelSignIn()
    }

    private suspend fun Fixture.favoriteTitles() = core.snapshot().records
        .filter { it.address.section == "favorites" }.map { it.address.entity }

    @Test fun `an empty storage silently links after a successful device login`() = scenario {
        controller.start()
        controller.authState.first { it.phase == ProviderAuthPhase.SIGNED_OUT }
        pressSignIn()
        controller.authState.first { it.phase == ProviderAuthPhase.WAITING }
        authorizedOnScreen()
        // The choice sheet settles without a question and closes.
        data.state.first { !it.busy }
        assertNull(data.state.value.error)
        assertNull(data.state.value.choice)
        assertEquals(1, linked)
        assertTrue(controller.enabled.value)
    }

    /** The TV interleaving: the login job's automatic connect is already enrolling when the panel
     * disposes and cancels it, and the sheet's own compare queues behind it. */
    @Test fun `an automatic connect cancelled by the disposed panel still links this TV`() = scenario {
        controller.start()
        controller.authState.first { it.phase == ProviderAuthPhase.SIGNED_OUT }
        pressSignIn()
        controller.authState.first { it.phase == ProviderAuthPhase.WAITING }
        controller.authState.first { it.phase == ProviderAuthPhase.AUTHORIZED }
        val seen = cloud.storageRequests
        while (cloud.storageRequests == seen) delay(10)
        data.compare()
        delay(50) // one TV frame before the disposed panel cancels the login job
        controller.cancelSignIn()
        data.state.first { !it.busy }
        assertNull(data.state.value.error)
        assertNull(data.state.value.choice)
        assertEquals(1, linked)
        assertTrue(controller.enabled.value)
    }

    @Test fun `a cancelled automatic connect still offers the stored set`() =
        scenario(local = true, remote = true) {
            controller.start()
            controller.authState.first { it.phase == ProviderAuthPhase.SIGNED_OUT }
            pressSignIn()
            controller.authState.first { it.phase == ProviderAuthPhase.WAITING }
            controller.authState.first { it.phase == ProviderAuthPhase.AUTHORIZED }
            val seen = cloud.storageRequests
            while (cloud.storageRequests == seen) delay(10)
            data.compare()
            delay(50)
            controller.cancelSignIn()
            data.state.first { !it.busy }
            assertNotNull("The cancelled automatic connect must not eat the data question", data.state.value.choice)
            assertNull(data.state.value.error)
            data.choose(true)
            data.state.first { !it.busy && it.choice == null }
            assertNull(data.state.value.error)
            assertEquals(1, linked)
            assertTrue(controller.enabled.value)
            assertEquals(listOf("fixture-cloud-title"), favoriteTitles())
        }

    /** A real TV network: every Graph answer takes a moment, so the disposed panel cancels the
     * automatic connect in the middle of its HTTP exchange. */
    @Test fun `a slow enrollment cancelled by the disposed panel still links this TV`() = scenario {
        cloud.latencyMs = 300
        controller.start()
        controller.authState.first { it.phase == ProviderAuthPhase.SIGNED_OUT }
        pressSignIn()
        controller.authState.first { it.phase == ProviderAuthPhase.WAITING }
        controller.authState.first { it.phase == ProviderAuthPhase.AUTHORIZED }
        val seen = cloud.storageRequests
        while (cloud.storageRequests == seen) delay(10)
        data.compare()
        delay(50)
        controller.cancelSignIn()
        withTimeout(60_000) { data.state.first { !it.busy } }
        assertNull(data.state.value.error)
        assertNull(data.state.value.choice)
        assertEquals(1, linked)
        assertTrue(controller.enabled.value)
    }

    /** The panel can also be gone before the automatic connect reaches its first request. */
    @Test fun `the sign-in cancelled right after the grant still links this TV`() = scenario {
        controller.start()
        controller.authState.first { it.phase == ProviderAuthPhase.SIGNED_OUT }
        pressSignIn()
        controller.authState.first { it.phase == ProviderAuthPhase.WAITING }
        controller.authState.first { it.phase == ProviderAuthPhase.AUTHORIZED }
        controller.cancelSignIn()
        data.compare()
        data.state.first { !it.busy }
        assertNull(data.state.value.error)
        assertNull(data.state.value.choice)
        assertEquals(1, linked)
        assertTrue(controller.enabled.value)
    }

    /** Nothing re-runs the connect when the sheet is already gone: the sign-in session's own
     * completion must link this TV without any help from the screens. */
    @Test fun `the login alone links this TV after the panel is gone`() = scenario {
        controller.start()
        controller.authState.first { it.phase == ProviderAuthPhase.SIGNED_OUT }
        pressSignIn()
        controller.authState.first { it.phase == ProviderAuthPhase.WAITING }
        controller.authState.first { it.phase == ProviderAuthPhase.AUTHORIZED }
        controller.cancelSignIn() // the disposed panel; no data sheet is opened
        controller.enabled.first { it }
        assertNull(controller.error.value)
        assertEquals(0, linked)
    }

    @Test fun `data on both sides becomes a question that links this TV to the cloud set`() =
        scenario(local = true, remote = true) {
            controller.start()
            controller.authState.first { it.phase == ProviderAuthPhase.SIGNED_OUT }
            pressSignIn()
            controller.authState.first { it.phase == ProviderAuthPhase.WAITING }
            authorizedOnScreen()
            // The sheet offers the two sets; neither data set is touched before the answer.
            data.state.first { !it.busy }
            assertNotNull(data.state.value.choice)
            // The background post-login connect asks the same question; wait for its outcome.
            controller.error.first { it == SyncError.INITIAL_CHOICE_REQUIRED }
            assertEquals(listOf("fixture-local-title"), favoriteTitles())
            data.choose(true)
            data.state.first { !it.busy && it.choice == null }
            assertNull(data.state.value.error)
            assertEquals(1, linked)
            assertTrue(controller.enabled.value)
            assertEquals(listOf("fixture-cloud-title"), favoriteTitles())
        }

    /** Q-FLAKE 2026-12-10: the interleaving the flaky full-suite run hit — the sheet's question is
     *  on screen when the post-login connect compares on its own. The background connect must
     *  report the pending question, not compare over it and void the answer in flight. */
    @Test fun `the answer applies when the background connect compares after the sheet`() =
        scenario(local = true, remote = true) {
            controller.start()
            controller.authState.first { it.phase == ProviderAuthPhase.SIGNED_OUT }
            pressSignIn()
            controller.authState.first { it.phase == ProviderAuthPhase.WAITING }
            controller.authState.first { it.phase == ProviderAuthPhase.AUTHORIZED }
            data.compare()
            data.state.first { !it.busy }
            assertNotNull("The sheet must offer the question", data.state.value.choice)
            // The post-login connect compares now — the flaky run let it land after the sheet.
            controller.connectAutomatically()
            controller.error.first { it == SyncError.INITIAL_CHOICE_REQUIRED }
            data.choose(true)
            data.state.first { !it.busy && it.choice == null }
            assertNull(data.state.value.error)
            assertEquals(1, linked)
            assertTrue(controller.enabled.value)
            assertEquals(listOf("fixture-cloud-title"), favoriteTitles())
        }
}
