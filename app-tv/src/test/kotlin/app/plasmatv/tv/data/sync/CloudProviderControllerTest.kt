package app.plasmatv.tv.data.sync

import app.plasmatv.core.sync.*
import app.plasmatv.providers.sync.objectstore.*
import app.plasmatv.providers.sync.onedrive.OneDriveProvider
import app.plasmatv.providers.sync.yandexdisk.YandexDiskProvider
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import okhttp3.OkHttpClient
import org.junit.Assert.*
import org.junit.Test

/** The shared cloud controller with the OneDrive and Yandex Disk providers: factory type and own route. No HTTP. */
class CloudProviderControllerTest {
    private class MemoryStore : SyncStore {
        private val state = SyncState("fixture-local", "fixture-device", "fixture-generation")
        override suspend fun <T> transaction(block: (SyncState) -> T): T = synchronized(state) { block(state) }
    }

    private suspend fun run(route: String, factory: (OkHttpClient, TokenVault) -> CloudProvider,
                            block: suspend (CloudSyncController, MutableList<String>) -> Unit) {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val runtime = SyncRuntime(scope, SyncCore(MemoryStore()), object : SyncRuntimeStore {
            override val revisions = emptyFlow<Pair<Long, Long>>()
            override suspend fun loadStatus() = emptyMap<String, ProviderStatus>()
            override suspend fun saveStatus(state: Map<String, ProviderStatus>) = Unit
        })
        val links = object : ProviderLinkStore {
            val values = mutableMapOf(route to """{"credential":"fixture-credential","group":"fixture-local","enabled":true}""")
            override suspend fun read(providerId: String) = values[providerId]
            override suspend fun write(providerId: String, value: String) { values[providerId] = value }
            override suspend fun transaction(block: suspend () -> Unit) = block()
        }
        val vault = object : TokenVault {
            override suspend fun load() = OAuthGrant("fixture-client", "fixture-credential", "fictional-access", "fictional-refresh", Long.MAX_VALUE)
            override suspend fun save(grant: OAuthGrant) = error("No authorization or token refresh expected")
            override suspend fun clear() = error("No sign-out expected")
        }
        val opened = mutableListOf<String>()
        val destination = object : SyncDestination {
            override suspend fun inspect(): RemoteCut? = null
            override suspend fun block(cut: RemoteCut, index: Int) = error("empty")
            override suspend fun readPackets(cut: RemoteCut, progress: suspend (Int, Int?) -> Unit, receive: suspend (ByteArray) -> Unit) = Unit
            override suspend fun stage(publication: Publication, progress: suspend (Int, Int?) -> Unit): String = error("a restored route publishes nothing")
            override suspend fun commit(expectedVersion: String?, staged: String) = error("a restored route publishes nothing")
            override fun connect(routeId: String, port: SyncRoutePort, wake: () -> Unit) = object : SyncProvider {
                override val id = routeId
                override suspend fun exchange() = ExchangeResult(id, DeliveryScope.STORAGE, 0, 0)
            }
        }
        val http = OkHttpClient()
        val provider = factory(http, vault)
        val controller = CloudSyncController(scope, SyncConnections(runtime, links,
            mapOf(provider.type to { id: String -> opened += id; destination })), provider)
        try {
            controller.start()
            block(controller, opened)
        } finally {
            controller.close()
            runtime.shutdown()
            scope.cancel()
            http.connectionPool.evictAll()
            http.dispatcher.executorService.shutdown()
        }
    }

    private val noFile = object : PrivateCredentialFile {
        override suspend fun read(): String? = null
        override suspend fun write(value: String) = error("No sign-in expected")
        override suspend fun clear() = Unit
    }
    private fun providers(client: String): Map<String, (OkHttpClient, TokenVault) -> CloudProvider> = mapOf(
        "onedrive" to { http, vault -> OneDriveProvider(http, client, vault) },
        "yandex" to { http, vault -> YandexDiskProvider(http, client, client, vault, noFile, "Plasma TV") },
    )

    @Test fun `a stored grant restores the provider's own route`() = runBlocking {
        for ((route, factory) in providers("fixture-client")) run(route, factory) { controller, opened ->
            withTimeout(5000) { controller.enabled.first { it } }
            assertEquals(route, controller.providerId)
            assertEquals(listOf("fixture-credential"), opened)
            assertEquals(ProviderAuthPhase.AUTHORIZED, controller.authState.value.phase)
        }
    }

    @Test fun `a grant stored before the secret was removed does not resume the route`() = runBlocking {
        run("yandex", { http, vault -> YandexDiskProvider(http, "fixture-client", "", vault, noFile, "Plasma TV") }) { controller, opened ->
            withTimeout(5000) { controller.remoteSignIn() }
            assertEquals(ProviderAuthPhase.CONFIGURATION_REQUIRED, controller.authState.value.phase)
            assertFalse(controller.enabled.value)
            assertTrue(opened.isEmpty())
        }
    }

    @Test fun `a build without the keys leaves the provider unavailable and untouched`() = runBlocking {
        for ((route, factory) in providers("")) run(route, factory) { controller, opened ->
            assertFalse(controller.configured)
            withTimeout(5000) { controller.remoteSignIn() }
            assertEquals(ProviderAuthPhase.CONFIGURATION_REQUIRED, controller.authState.value.phase)
            assertFalse(controller.enabled.value)
            assertTrue(opened.isEmpty())
        }
    }
}
