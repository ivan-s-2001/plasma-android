package app.plasmatv.sync.testing

import app.plasmatv.core.sync.*
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.emptyFlow

/** Reopen the same device directory to simulate process restart. Exchanges run on demand. */
class TestDevice(scope: CoroutineScope, val directory: File, group: String) {
    val core = SyncCore(FileSyncStore(File(directory, "state"), { SyncState(group, group, "initial-$group") }))
    val runtime = SyncRuntime(scope, core, object : SyncRuntimeStore {
        override val revisions = emptyFlow<Pair<Long, Long>>()
        override suspend fun loadStatus() = emptyMap<String, ProviderStatus>()
        override suspend fun saveStatus(state: Map<String, ProviderStatus>) {}
    }).apply { onNetworkChanged(false) }
    private val destinations = mutableMapOf<String, SyncDestination>()
    val ports = mutableMapOf<String, SyncRoutePort>()
    val workers = mutableMapOf<String, SyncProvider>()
    val connections = SyncConnections(runtime, object : ProviderLinkStore {
        override suspend fun read(providerId: String) = File(directory, providerId).takeIf { it.exists() }?.readText()
        override suspend fun write(providerId: String, value: String) = File(directory, providerId).writeText(value)
        override suspend fun transaction(block: suspend () -> Unit) = block()
    }, mapOf("test" to { key -> destinations.getValue(key) }))

    fun open(id: String, key: String, destination: SyncDestination): RouteConnection {
        destinations[key] = object : SyncDestination by destination {
            override fun connect(routeId: String, port: SyncRoutePort, wake: () -> Unit): SyncProvider {
                ports[routeId] = port
                return destination.connect(routeId, port, wake).also { workers[routeId] = it }
            }
        }
        return connections.open("test", id, key)
    }
    fun reopen(scope: CoroutineScope) = TestDevice(scope, directory, "restored")
}
