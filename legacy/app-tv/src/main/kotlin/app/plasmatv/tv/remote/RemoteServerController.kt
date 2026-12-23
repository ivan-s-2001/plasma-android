package app.plasmatv.tv.remote

import android.content.Context
import android.net.*
import app.plasmatv.remote.protocol.*
import app.plasmatv.remote.server.*
import app.plasmatv.tv.BuildConfig
import app.plasmatv.tv.data.SettingKeys
import app.plasmatv.tv.data.SettingsRepository
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.net.Inet4Address

enum class RemoteServerStatus { Disabled, NoNetwork, Starting, Listening, BindError, StorageError }
data class RemoteDevice(val id: String, val name: String, val createdAtMs: Long, val lastAccessMs: Long)
/** Sensitive pairing intentionally has no generated toString. */
class RemoteServerState(val status: RemoteServerStatus, val addresses: List<String> = emptyList(),
    val pairing: Pairing? = null, val pairingRemainingSeconds: Long = 0, val devices: List<RemoteDevice> = emptyList(),
    /** Devices whose phone page is open right now. */
    val connectedDeviceIds: Set<String> = emptySet())

/** Device boundaries injected into the real controller, so lifecycle failures can be tested on JVM. */
internal class RemoteControllerEnvironment(
    val scope: CoroutineScope, val enabled: Flow<Boolean>, val writeEnabled: suspend (Boolean) -> Unit,
    val addresses: StateFlow<Set<String>>, val store: SessionStore, val assets: AssetSource,
    val debug: Boolean, val ports: IntRange = 8095..8099, val close: () -> Unit = {},
    val tmdbProxyUrl: suspend () -> String = { "" },
)

class RemoteServerController internal constructor(private val environment: RemoteControllerEnvironment) {
    constructor(context: Context, settings: SettingsRepository, parentScope: CoroutineScope) :
        this(androidEnvironment(context, settings, parentScope))
    private val scope = environment.scope
    private val networkAddresses = environment.addresses
    private val backend = MutableStateFlow<RemoteBackend>(UnavailableBackend)
    @Volatile private var generation = 0L
    private val storeFailures = Channel<Long>(Channel.CONFLATED)
    private val sessions = Sessions(object : SessionStore {
        override suspend fun read() = storeCall { environment.store.read() }
        override suspend fun write(sessions: List<StoredSession>) = storeCall { environment.store.write(sessions) }
    })
    private var server: RemoteServer? = null
    private var pairingTimer: Job? = null
    private var connectionWatcher: Job? = null
    private val lifecycle = Mutex()
    private val retryRequests = MutableStateFlow(0L)
    @Volatile private var enabledNow = false
    private var pendingClear = false
    private val mutableState = MutableStateFlow(RemoteServerState(RemoteServerStatus.Disabled))
    val state: StateFlow<RemoteServerState> = mutableState.asStateFlow()
    private val connected = MutableSharedFlow<RemoteDevice>(extraBufferCapacity = 8)
    /** Local phone.connected notification for A57, outside the protocol sequence. */
    val phoneConnected: SharedFlow<RemoteDevice> = connected.asSharedFlow()
    init {
        scope.launch {
            for (failedGeneration in storeFailures) lifecycle.withLock {
                if (generation == failedGeneration && state.value.status != RemoteServerStatus.StorageError) storageError()
            }
        }
        scope.launch {
            try {
                combine(environment.enabled, networkAddresses, backend, retryRequests) { enabled, addresses, bridge, _ -> Triple(enabled, addresses, bridge) }
                    .collect { (enabled, addresses, bridge) -> lifecycle.withLock { configure(enabled, addresses, bridge) } }
            } finally { withContext(NonCancellable) {
                try { lifecycle.withLock { stopServer(); mutableState.value = RemoteServerState(RemoteServerStatus.Disabled) } }
                finally { environment.close() }
            } }
        }
    }
    private suspend fun configure(enabled: Boolean, addresses: Set<String>, bridge: RemoteBackend) {
        generation++
        enabledNow = enabled
        if (!enabled) pendingClear = true
        try {
            stopServer(clearSessions = !enabled)
            if (pendingClear) { sessions.clear(); pendingClear = false }
            // Validate storage before binding. Failure must never leave a listening port.
            if (enabled) sessions.devices()
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { storageError(); return }
        if (!enabled) { mutableState.value = RemoteServerState(RemoteServerStatus.Disabled); return }
        if (addresses.isEmpty()) { mutableState.value = RemoteServerState(RemoteServerStatus.NoNetwork); return }
        mutableState.value = RemoteServerState(RemoteServerStatus.Starting)
        val service = RemoteServer(bridge, sessions, environment.assets,
            { networkAddresses.value + if (environment.debug) setOf("127.0.0.1") else emptySet() }, environment.debug, scope,
            tmdbProxyUrl = environment.tmdbProxyUrl) { device ->
            connected.emit(device.device())
            // Do not block a request on the lifecycle lock while stop is draining requests.
            scope.launch { storageOperation { refreshState() } }
        }
        server = service
        try { service.start(environment.ports) }
        catch (e: CancellationException) { throw e }
        catch (_: Exception) {
            stopServer(); mutableState.value = RemoteServerState(RemoteServerStatus.BindError); return
        }
        mutableState.value = RemoteServerState(RemoteServerStatus.Listening, addresses.map { "http://$it:${service.port}" })
        try { refreshState() }
        catch (e: CancellationException) { throw e }
        catch (_: Exception) { storageError(); return }
        // Sockets open and close without any other event: refresh the list with each change.
        connectionWatcher = scope.launch {
            service.connectedDeviceIds.collect { ids ->
                // Socket ownership is independent of the slower session-store refresh. Publish it
                // immediately so phone stats unsubscribe as soon as the WebSocket closes.
                mutableState.update { state ->
                    if (state.status == RemoteServerStatus.Listening) RemoteServerState(
                        state.status, state.addresses, state.pairing, state.pairingRemainingSeconds,
                        state.devices, ids,
                    ) else state
                }
                scope.launch { storageOperation { refreshState() } }
            }
        }
    }
    private suspend fun <T> storeCall(block: suspend () -> T): T {
        val attemptedGeneration = generation
        try { return block() }
        catch (e: CancellationException) { throw e }
        catch (e: Exception) { storeFailures.trySend(attemptedGeneration); throw e }
    }
    private suspend fun stopServer(clearSessions: Boolean = false) {
        pairingTimer?.cancel(); pairingTimer = null
        connectionWatcher?.cancel(); connectionWatcher = null
        val active = server ?: return
        try { active.stop(clearSessions); if (clearSessions) pendingClear = false }
        finally { server = null }
    }
    private suspend fun storageError() {
        try { stopServer() }
        catch (e: CancellationException) { throw e }
        catch (_: Exception) { /* The listener's own finally still releases its resources. */ }
        finally { mutableState.value = RemoteServerState(RemoteServerStatus.StorageError) }
    }
    private suspend fun storageOperation(block: suspend () -> Unit) = lifecycle.withLock {
        try { block() }
        catch (e: CancellationException) { throw e }
        catch (_: Exception) { storageError() }
    }
    /** A52 attaches its application-owned bridge. Until then commands return NOT_CONFIGURED. */
    fun attachBackend(value: RemoteBackend) { backend.value = value }
    suspend fun setEnabled(enabled: Boolean) {
        val unchanged = enabled == enabledNow
        environment.writeEnabled(enabled)
        if (unchanged && state.value.status == RemoteServerStatus.StorageError) retry()
    }
    /** One attempt on demand (or configuration/network change); no retry timer or busy loop. */
    fun retry() { retryRequests.update { it + 1 } }
    suspend fun openPairing() = storageOperation {
        if (state.value.status != RemoteServerStatus.Listening) return@storageOperation
        sessions.openPairing(); refreshState()
        pairingTimer?.cancel()
        pairingTimer = scope.launch {
            while (sessions.currentPairing() != null && state.value.status == RemoteServerStatus.Listening) {
                delay(1000); storageOperation { refreshState() }
            }
            storageOperation { refreshState() }
        }
    }
    suspend fun revoke(deviceId: String) = storageOperation {
        val wasPending = pendingClear
        pendingClear = true // A failed revocation must be cleared before another listener is opened.
        server?.revoke(deviceId) ?: sessions.revoke(deviceId)
        pendingClear = wasPending
        refreshState()
    }
    private suspend fun refreshState() {
        val previous = mutableState.value
        if (previous.status != RemoteServerStatus.Listening) return
        val pair = sessions.currentPairing()
        val next = RemoteServerState(previous.status, previous.addresses, pair,
            pair?.let { ((it.expiresAtMs - System.currentTimeMillis() + 999) / 1000).coerceAtLeast(0) } ?: 0, sessions.devices().map { it.device() },
            server?.connectedDeviceIds?.value.orEmpty())
        mutableState.update { if (it === previous) next else it }
    }
    private fun StoredSession.device() = RemoteDevice(deviceId, displayName, createdAtMs, lastAccessMs)
    private object UnavailableBackend : RemoteBackend {
        override val events: Flow<BackendEvent> = emptyFlow()
        override suspend fun snapshot() = BackendSnapshot(ProfileSnapshot(null, 0, emptyList()), null,
            Connections(ConnectionStatus.notConfigured, ConnectionStatus.notConfigured, ConnectionStatus.notConfigured), Revisions(0, 0, 0))
        override suspend fun execute(command: Command, client: ClientInfo): CommandOutcome =
            CommandOutcome.Failure(command.id, RemoteError(ErrorCode.NOT_CONFIGURED, "TV bridge unavailable"))
        override suspend fun operation(operationId: String, client: ClientInfo): Operation? = null
    }
}

private fun androidEnvironment(context: Context, settings: SettingsRepository, parentScope: CoroutineScope): RemoteControllerEnvironment {
    val app = context.applicationContext
    val scope = CoroutineScope(parentScope.coroutineContext + SupervisorJob(parentScope.coroutineContext[Job]) + Dispatchers.IO)
    val connectivity = app.getSystemService(ConnectivityManager::class.java)
    val addresses = MutableStateFlow<Set<String>>(emptySet())
    @Suppress("DEPRECATION")
    fun refresh() {
        addresses.value = connectivity.allNetworks.filter { network -> connectivity.getNetworkCapabilities(network)?.let {
            it.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) || it.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)
        } == true }.flatMap { connectivity.getLinkProperties(it)?.linkAddresses.orEmpty() }
            .mapNotNull { (it.address as? Inet4Address)?.hostAddress }.toSet()
    }
    val callback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) = refresh()
        override fun onLost(network: Network) = refresh()
        override fun onLinkPropertiesChanged(network: Network, properties: LinkProperties) = refresh()
    }
    connectivity.registerNetworkCallback(NetworkRequest.Builder().addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
        .addTransportType(NetworkCapabilities.TRANSPORT_ETHERNET).build(), callback)
    refresh()
    return RemoteControllerEnvironment(scope, settings.remoteEnabled, { settings.set(SettingKeys.REMOTE_ENABLED, it.toString()) },
        addresses, RemoteSessionStore(app, scope), AssetSource { path -> withContext(Dispatchers.IO) {
            try { app.assets.open("remote/$path").use { it.readBytes() } } catch (_: java.io.IOException) { null }
        } }, BuildConfig.DEBUG, close = { connectivity.unregisterNetworkCallback(callback) },
        tmdbProxyUrl = { settings.settings.first().tmdbProxyUrl })
}
