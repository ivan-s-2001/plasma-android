package app.plasmatv.tv.data.sync

import app.plasmatv.core.sync.*
import app.plasmatv.providers.sync.plasmasync.*
import app.plasmatv.tv.data.FRESH_READ_WINDOW_MS
import app.plasmatv.tv.data.FreshReadCache
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.longOrNull

/** A device registered on the server. [lastSeenMs] is null until its first authenticated request. */
data class PlasmaSyncDevice(val id: String, val name: String, val current: Boolean, val lastSeenMs: Long?)

/** Non-UI controller for settings/onboarding. SyncScheduler owns the route and its long-poll.
 *  Implements [DatasetSwitchController] so the 8b mandatory question covers Plasma Sync like the cloud storages. */
class PlasmaSyncController(scope: CoroutineScope, private val connections: SyncConnections, val provider: PlasmaSyncProvider,
    private val quarantined: suspend () -> Boolean = { false },
) : DatasetSwitchController {
    private val owner = SupervisorJob(scope.coroutineContext[Job])
    private val work = CoroutineScope(scope.coroutineContext + owner + Dispatchers.IO)
    private val lock = Mutex()
    private var connection: RouteConnection? = null
    /** A60-6 (пункт 2): кеш короткой свежести списка устройств по учётной записи (адресу сервера).
      *  Повторные чтения подряд в пределах окна не ходят на сервер повторно; отзыв устройства и
      *  смена учётной записи инвалидируют кеш. */
    private val devicesCache = FreshReadCache<List<PlasmaSyncDevice>>(FRESH_READ_WINDOW_MS)
    override val providerId get() = provider.id
    val authState = provider.state
    override val status = connections.status
    /** Dataset migration state of this server's route (SYNC-MULTI 2026-12-10): null when the route is
      *  not migrating, PENDING while another route's switch moves this storage, FAILED until
      *  «Синхронизировать сейчас» retries the transfer (REV-SYNC P1-4б). */
    val migration = connections.migration.map { it[providerId] }
        .stateIn(work, kotlinx.coroutines.flow.SharingStarted.Eagerly, null)
    private val mutableEnabled = MutableStateFlow(false)
    /** The route of this server is linked and exchanging (it may still be failing, see [status]). */
    val enabled = mutableEnabled.asStateFlow()
    private val mutableError = MutableStateFlow<SyncError?>(null)
    /** Why a signed-in TV is not linked; [SyncError.INITIAL_CHOICE_REQUIRED] waits for the user. */
    override val error = mutableError.asStateFlow()
    private val mutableDownload = MutableStateFlow<TransferProgress?>(null)
    /** Counted work of the running enrollment (blocks and packets of the route), null when idle. */
    val downloadProgress = mutableDownload.asStateFlow()
    private var downloadPipe: Job? = null

    private fun connection(): RouteConnection = connection ?: connections.open("plasma-sync", provider.id,
        provider.serverId() ?: throw SyncFailure(SyncError.AUTHORIZATION)).also { route ->
        connection = route
        downloadPipe?.cancel()
        downloadPipe = work.launch { route.downloads.collect { mutableDownload.value = it } }
    }

    private fun linked(choice: DatasetChoice?): DatasetChoice? {
        mutableEnabled.value = choice == null
        mutableError.value = if (choice == null) null else SyncError.INITIAL_CHOICE_REQUIRED
        return choice
    }

    private fun unlinked() {
        mutableEnabled.value = false
        mutableError.value = null
    }

    suspend fun restore() = withContext(Dispatchers.IO) { lock.withLock {
        provider.restore()
        if (provider.serverId() == null) return@withLock
        try {
            val route = connection()
            mutableEnabled.value = route.restore()
            if (!mutableEnabled.value && !route.linked()) {
                // Signed in but never linked: a choice left open (also by a phone sign-in) or a killed
                // process. A link the user paused stays paused.
                if (quarantined()) mutableError.value = SyncError.STORAGE
                else linked(route.connect())
            }
        } catch (e: SyncFailure) {
            mutableError.value = e.reason
        }
    } }

    /**
     * A rejected or cancelled sign-in leaves the current route and its grant untouched. [signedIn] runs once
     * the server accepted the password and before the data sets are compared: a setting written later would
     * make the returned choice stale.
     */
    suspend fun login(address: String, password: String, deviceName: String,
        signedIn: suspend () -> Unit = {},
    ): DatasetChoice? = withContext(Dispatchers.IO) {
        lock.withLock {
            val previous = connection
            // Clients of the old route are bound to the old grant: they cannot exchange under the new one.
            provider.login(address, password, deviceName)
            // A60-6 (пункт 2): a new sign-in is a new account — the cached device list is not this one's.
            devicesCache.clear()
            downloadPipe?.cancel()
            mutableDownload.value = null
            connection = null
            previous?.pause()
            unlinked()
            reportingFailure { signedIn(); linked(connection().connect()) }
        }
    }

    suspend fun connect(): DatasetChoice? = withContext(Dispatchers.IO) { lock.withLock {
        reportingFailure { linked(connection().connect()) }
    } }

    suspend fun confirm(choice: DatasetChoice, useServer: Boolean) = withContext(Dispatchers.IO) {
        lock.withLock {
            try {
                connection().confirm(choice, useServer)
            } catch (e: SyncFailure) {
                if (e.reason == SyncError.GENERATION_CONFLICT) mutableError.value = e.reason
                throw e
            }
            linked(null)
            Unit
        }
    }

    /** 8b (owner decision 2026-12-10): the silent acceptance of a proven foreign-group head — the same
      *  path as the cloud storages. The unsent check is per-route (this server's route); false when the
      *  user must decide. A silent acceptance clears the pending question. */
    override suspend fun acceptForeignGroupIfProven(): Boolean = withContext(Dispatchers.IO) { lock.withLock {
        val accepted = connection().acceptForeignGroupIfProven()
        if (accepted) linked(null)
        accepted
    } }

    /** 8b (owner decision 2026-12-10): the question of a waiting server plus the group its head moved
      *  to — the same group key the cloud storages use, so one answer covers one new group together with
      *  them. Null when there is nothing to ask (the route resolved silently meanwhile). */
    override suspend fun waitingQuestion(): DatasetSwitchQuestion? = withContext(Dispatchers.IO) { lock.withLock {
        val route = connection()
        val choice = try {
            route.connect(retryRejected = false)
        } catch (e: CancellationException) {
            throw e // REV-TV-BUG-1-2 P3-1: cancellation is not a failed comparison — keep the pending state.
        } catch (e: Exception) {
            val reason = exchangeError(e)
            mutableError.value = reason
            if (reason != SyncError.GENERATION_CONFLICT) throw e
            return@withLock null
        }
        val resolved = linked(choice) ?: return@withLock null
        val group = requireNotNull(route.previewedGroup())
        DatasetSwitchQuestion(group, resolved.localDateMs, resolved.cloudDateMs) { useCloud ->
            withContext(Dispatchers.IO) {
                lock.withLock {
                    if (connection() !== route) throw SyncFailure(SyncError.STALE_CHOICE)
                    route.answerGroup(group, useCloud)
                    linked(null)
                }
            }
        }
    } }

    suspend fun pause() = withContext(Dispatchers.IO) { lock.withLock {
        connection?.pause()
        unlinked()
    } }

    /**
     * Only the user signs a TV out; otherwise the grant goes only when the server rejects it. The shared
     * `sync.plasma.url` never does: it is a hint for a TV that has not signed in, and nothing is asked there.
     */
    suspend fun signOut() = withContext(Dispatchers.IO) { lock.withLock {
        connection?.pause(); provider.signOut(); downloadPipe?.cancel(); mutableDownload.value = null; connection = null
        // A60-6 (пункт 2): signing out ends the account — the cached device list is dropped.
        devicesCache.clear()
        unlinked()
    } }

    /**
     * Revoked devices are history of the server, not something the user can act on. A60-6 (пункт 2):
     * the list is read through a short-freshness cache keyed by the signed-in address, so repeated
     * reads back-to-back do not hit the server again; a revoke or a new sign-in invalidates it.
     */
    suspend fun devices(): List<PlasmaSyncDevice> = withContext(Dispatchers.IO) {
        val key = provider.authenticatedAddress()
        if (key == null) return@withContext loadDevices()
        devicesCache.getOrLoad(key) { loadDevices() }
    }

    private suspend fun loadDevices(): List<PlasmaSyncDevice> = provider.devices().mapNotNull { element ->
        val device = element as? JsonObject ?: throw SyncFailure(SyncError.INVALID_DATA)
        fun text(key: String) = (device[key] as? JsonPrimitive)?.takeIf { it.isString }?.content
            ?: throw SyncFailure(SyncError.INVALID_DATA)
        if (device["revokedAt"].let { it != null && it != JsonNull }) return@mapNotNull null
        PlasmaSyncDevice(text("id"), text("name").filterNot(Char::isISOControl),
            (device["current"] as? JsonPrimitive)?.booleanOrNull == true,
            (device["lastSeenAt"] as? JsonPrimitive)?.longOrNull)
    }

    suspend fun revoke(deviceId: String) = withContext(Dispatchers.IO) {
        provider.revoke(deviceId)
        // A60-6 (пункт 2): the list changed on the server — the cached list is stale.
        val address = provider.authenticatedAddress()
        if (address == null) devicesCache.clear() else devicesCache.invalidate(address)
    }

    /** REV-SYNC P1-4б: «Синхронизировать сейчас» повторяет FAILED-миграцию (resumeRoute её блокирует),
      *  затем будит воркер — тот же путь, что у облачных контроллеров. */
    fun syncNow() {
        if (migration.value == MigrationState.FAILED) {
            work.launch {
                try { lock.withLock { connection().retryMigration() } }
                catch (e: CancellationException) { throw e }
                catch (e: Exception) { SyncLog.warn("syncNow(${provider.id}): migration retry failed (${e.javaClass.simpleName})") }
            }
        }
        connections.syncNow(provider.id)
    }

    private suspend fun <T> reportingFailure(block: suspend () -> T): T = try {
        block()
    } catch (e: SyncFailure) {
        mutableError.value = e.reason
        throw e
    }
}
