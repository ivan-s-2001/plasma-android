package app.plasmatv.tv.data.sync

import app.plasmatv.providers.sync.objectstore.CloudProvider
import app.plasmatv.providers.sync.objectstore.ProviderAuthPhase
import app.plasmatv.providers.sync.objectstore.ProviderAuthState

import app.plasmatv.core.sync.*
import app.plasmatv.tv.data.history.asSyncFailure

import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** One cloud storage on this TV. Authorization, dataset consent and ordinary exchange are separate operations.
 *  Implements [DatasetSwitchController] so the 8b mandatory question covers cloud storage and Plasma Sync alike. */
class CloudSyncController(
    scope: CoroutineScope,
    private val connections: SyncConnections,
    private val provider: CloudProvider,
    private val quarantined: suspend () -> Boolean = { false },
) : AutoCloseable, DatasetSwitchController {
    private val owner = SupervisorJob(scope.coroutineContext[Job])
    private val work = CoroutineScope(scope.coroutineContext + owner + Dispatchers.IO)
    override val providerId get() = provider.id
    val configured get() = provider.configured
    val authState = provider.state
    private val mutableError = MutableStateFlow<SyncError?>(null)
    override val error = kotlinx.coroutines.flow.combine(mutableError, connections.setupError) { local, runtime -> local ?: runtime }
        .stateIn(work, kotlinx.coroutines.flow.SharingStarted.Eagerly, null)
    private val mutableEnabled = MutableStateFlow(false)
    val enabled = mutableEnabled.asStateFlow()
    private val mutableSwitching = MutableStateFlow(false)
    /** A data-choice pipeline is running in this controller's own scope: it survives screen or
     * profile recreation; connect/restore yield to it instead of asking again. */
    val switching = mutableSwitching.asStateFlow()
    override val status = connections.status
    /** Dataset migration state of this provider's route (SYNC-MULTI 2026-12-10): null when the
     *  route is not migrating, PENDING while another route's switch moves this storage, FAILED
     *  until «Синхронизировать сейчас» retries the transfer. */
    val migration = connections.migration.map { it[providerId] }
        .stateIn(work, kotlinx.coroutines.flow.SharingStarted.Eagerly, null)
    private val lock = Mutex()
    private var connection: RouteConnection? = null
    private var credential: String? = null
    /** Q-FLAKE 2026-12-10: the data question this controller asked and the user has not answered yet.
     *  A second compare replaces RouteConnection's single preview slot (answers are matched by
     *  identity), so the post-login connect must report a pending question instead of comparing over
     *  it and voiding the answer in flight. Touched under [lock] only. */
    private var pendingQuestion: DatasetChoice? = null
    private val mutableDownload = MutableStateFlow<TransferProgress?>(null)
    /** Counted work of the running enrollment (blocks and packets of the route), null when idle. */
    val downloadProgress = mutableDownload.asStateFlow()
    private var downloadPipe: kotlinx.coroutines.Job? = null

    private suspend fun connection(): RouteConnection {
        val current = provider.credentialId() ?: throw SyncFailure(SyncError.AUTHORIZATION)
        if (credential != current || connection == null) {
            // The previous worker belongs to the old grant. A comparison under the new grant may
            // stop at a question or a network error before it can install a replacement worker.
            if (connection != null) pauseLocked()
            credential = current
            connection = connections.open(provider.type, provider.id, current).also { route ->
                downloadPipe?.cancel()
                downloadPipe = work.launch { route.downloads.collect { mutableDownload.value = it } }
            }
        }
        return requireNotNull(connection)
    }

    private val initialize = work.launch(start = CoroutineStart.LAZY) {
        var retryMs = 1000L
        while (isActive) {
            restoreConnection()
            if (mutableError.value != SyncError.TEMPORARY_FAILURE) break
            delay(retryMs)
            retryMs = minOf(retryMs * 2, 60_000L)
        }
    }

    private suspend fun restoreConnection() {
        mutableError.value = null
        val started = SyncLog.now()
        SyncLog.info("restore(${provider.id}): begin")
        try {
            provider.restore()
            val credential = provider.credentialId()
            SyncLog.info("restore(${provider.id}): grant loaded in ${SyncLog.now() - started} ms" +
                " (signedIn=${credential != null})")
            if (credential != null) {
                val route = connection()
                mutableEnabled.value = route.restore()
                // Signed in but never linked (fresh link format after the 2026-11-23 update): connect without
                // questions. A link the user paused stays paused.
                if (!mutableEnabled.value && !route.linked() && quarantined()) {
                    mutableError.value = SyncError.STORAGE
                } else if (!mutableEnabled.value && !route.linked() && !mutableSwitching.value) {
                    SyncLog.info("restore(${provider.id}): not linked yet, connecting")
                    val choice = lock.withLock { route.connect() }
                    if (choice == null) mutableEnabled.value = true else mutableError.value = SyncError.INITIAL_CHOICE_REQUIRED
                }
                SyncLog.info("restore(${provider.id}): enabled=${mutableEnabled.value} error=${mutableError.value} linked=${route.linked()} in ${SyncLog.now() - started} ms")
            } else if (authState.value.phase == ProviderAuthPhase.REAUTH_REQUIRED) {
                mutableError.value = SyncError.AUTHORIZATION
                SyncLog.info("restore(${provider.id}): sign-in required")
            } else SyncLog.info("restore(${provider.id}): signed out, nothing to link")
        } catch (e: CancellationException) { throw e }
        catch (e: SyncFailure) { mutableError.value = e.reason; SyncLog.warn("restore(${provider.id}): error=${e.reason}") }
        catch (e: android.database.sqlite.SQLiteException) { mutableError.value = e.asSyncFailure().reason; SyncLog.warn("restore(${provider.id}): storage error=${e.asSyncFailure().reason}") }
        catch (e: Exception) { mutableError.value = exchangeError(e); SyncLog.warn("restore(${provider.id}): error=${exchangeError(e)} (${e.javaClass.simpleName})") }
    }

    fun start() { initialize.start() }

    private val signIn by lazy { SignInSession(work, authState, authorize = { force ->
            start(); initialize.join()
            try {
                lock.withLock {
                    // Keep the recovery window mounted until the new grant has been compared.
                    // A new sign-in supersedes any question still pending from the previous grant.
                    pendingQuestion = null
                    // A cancelled sign-in leaves the route attached. connection() retires it after the grant changes.
                    if (force || authState.value.phase != ProviderAuthPhase.AUTHORIZED) provider.authorize()
                }
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { mutableError.value = SyncError.STORAGE }
        }, connected = {
            val started = SyncLog.now()
            SyncLog.info("post-login connect(${provider.id}): begin")
            try {
                if (connectAutomatically() != null) {
                    mutableError.value = SyncError.INITIAL_CHOICE_REQUIRED
                    SyncLog.info("post-login connect(${provider.id}): data question in ${SyncLog.now() - started} ms")
                } else SyncLog.info("post-login connect(${provider.id}): linked silently in ${SyncLog.now() - started} ms")
            }
            catch (e: CancellationException) { throw e }
            catch (e: SyncFailure) { mutableError.value = e.reason; SyncLog.warn("post-login connect(${provider.id}): error=${e.reason}") }
            catch (e: Exception) { mutableError.value = SyncError.STORAGE; SyncLog.warn("post-login connect(${provider.id}): error=STORAGE (${e.javaClass.simpleName})") }
        }) }

    fun beginSignIn() = signIn.begin()
    internal fun beginReauthentication() = signIn.begin(force = true)
    suspend fun remoteSignIn(): ProviderAuthState {
        start(); initialize.join()
        return signIn.request()
    }

    fun cancelSignIn() = signIn.cancel()
    internal fun cancelPostLoginConnect() = signIn.cancelConnected()

    /** After sign-in: connects silently unless both this TV and the storage hold different user data. */
    suspend fun connect(): DatasetChoice? = connect(automatic = false)

    internal suspend fun connectAutomatically(): DatasetChoice? = connect(automatic = true)

    private suspend fun connect(automatic: Boolean): DatasetChoice? = operation {
        if (mutableSwitching.value) {
            SyncLog.info("connect(${provider.id}, automatic=$automatic): data pipeline running, standing by")
            return@operation null
        }
        val route = status.value[provider.id]
        if (automatic && mutableError.value == null && mutableEnabled.value && provider.credentialId() == credential && route != null &&
            !route.paused && route.phase !in setOf(ProviderPhase.PAUSED, ProviderPhase.DISABLED)) {
            SyncLog.info("connect(${provider.id}, automatic): route already active, nothing to do")
            return@operation null
        }
        if (automatic && pendingQuestion != null) {
            // Q-FLAKE 2026-12-10: the question is already on screen — report it again instead of
            // comparing over it; a second preview would void the answer in flight (STALE_CHOICE).
            SyncLog.info("connect(${provider.id}, automatic): question pending, reported without re-compare")
            return@operation pendingQuestion
        }
        val started = SyncLog.now()
        SyncLog.info("connect(${provider.id}, automatic=$automatic): begin")
        try {
            connection().connect().also {
                pendingQuestion = it
                if (it == null) {
                    mutableEnabled.value = true
                    mutableError.value = null
                    SyncLog.info("connect(${provider.id}, automatic=$automatic): linked silently in ${SyncLog.now() - started} ms")
                } else {
                    if (automatic) mutableError.value = SyncError.INITIAL_CHOICE_REQUIRED
                    SyncLog.info("connect(${provider.id}, automatic=$automatic): data question (cloudExists=${it.cloudExists}) in ${SyncLog.now() - started} ms")
                }
            }
        } catch (e: SyncFailure) {
            mutableError.value = e.reason
            SyncLog.warn("connect(${provider.id}, automatic=$automatic): error=${e.reason} in ${SyncLog.now() - started} ms")
            throw e
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) {
            mutableError.value = exchangeError(e)
            SyncLog.warn("connect(${provider.id}, automatic=$automatic): error=${exchangeError(e)} (${e.javaClass.simpleName}) in ${SyncLog.now() - started} ms")
            throw e
        }
    }

    /** Owner decision 2026-12-10 (variant C): a FOREIGN-group head is accepted SILENTLY — without a
     *  question — when this TV's generation is proven in its chain and nothing is unsent. Returns
     *  whether the silent acceptance ran; otherwise the route waits for the user (8b modal). */
    override suspend fun acceptForeignGroupIfProven(): Boolean = operation {
        val accepted = connection().acceptForeignGroupIfProven()
        if (accepted) {
            // The question is resolved without an answer: no error, no pending question.
            mutableError.value = null
            pendingQuestion = null
            mutableEnabled.value = true
        }
        accepted
    }

    /** Owner decision 2026-12-10 (8b): the question of a waiting cloud plus the group its head moved
     *  to — clouds of one new group share one answer in the root modal. Null when there is nothing
     *  to ask (the route resolved silently meanwhile). Throws when the cloud cannot be compared. */
    override suspend fun waitingQuestion(): DatasetSwitchQuestion? = operation {
        val route: RouteConnection
        val choice = try {
            route = connection()
            route.connect()
        } catch (e: CancellationException) {
            throw e // REV-TV-BUG-1-2 P3-1: cancellation is not a failed comparison — keep the pending question.
        } catch (e: Exception) {
            pendingQuestion = null
            mutableError.value = exchangeError(e)
            throw e
        }
        pendingQuestion = choice
        if (choice == null) {
            mutableEnabled.value = true
            mutableError.value = null
            return@operation null
        }
        mutableError.value = SyncError.INITIAL_CHOICE_REQUIRED
        val group = requireNotNull(route.previewedGroup())
        DatasetSwitchQuestion(group, choice.localDateMs, choice.cloudDateMs) { useCloud ->
            completeAnswer(useCloud, mandatory = true) { current ->
                if (current !== route) throw SyncFailure(SyncError.STALE_CHOICE)
                current.answerGroup(group, useCloud)
            }
        }
    }

    /** The answer to the data question. The pipeline runs in THIS controller's scope: leaving the
     * screen or a profile switch mid-way does not cancel it (owner pipeline 2026-12-08); the caller
     * only waits for the outcome, and the recreated UI reads the same state flows. A failed confirm
     * THROWS (REV-SYNC P1-2а): the mandatory window keeps the error and «Повторить» instead of
     * hiding as if the answer had landed; the question stays pending for the retry. */
    suspend fun confirm(useCloud: Boolean, choice: DatasetChoice) =
        completeAnswer(useCloud, mandatory = false) { it.confirm(choice, useCloud) }

    private suspend fun completeAnswer(useCloud: Boolean, mandatory: Boolean, apply: suspend (RouteConnection) -> Unit) {
        start(); initialize.join()
        val started = SyncLog.now()
        SyncLog.info("confirm(${provider.id}, useCloud=$useCloud): begin")
        val pipeline = work.async {
            mutableSwitching.value = true
            try {
                lock.withLock {
                    apply(connection())
                    // The question is answered; a failed confirm leaves it pending for a retry.
                    pendingQuestion = null
                    mutableEnabled.value = true
                    mutableError.value = null
                }
                SyncLog.info("confirm(${provider.id}, useCloud=$useCloud): linked in ${SyncLog.now() - started} ms")
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                val failure = e as? SyncFailure ?: SyncFailure(SyncError.STORAGE).also { it.initCause(e) }
                mutableError.value = if (mandatory && failure.reason != SyncError.AUTHORIZATION) SyncError.INITIAL_CHOICE_REQUIRED else failure.reason
                SyncLog.warn("confirm(${provider.id}, useCloud=$useCloud): error=${failure.reason} in ${SyncLog.now() - started} ms")
                throw failure
            }
            finally { mutableSwitching.value = false }
        }
        // Composition cancellation only stops the WAITING; the pipeline itself continues.
        pipeline.await()
    }

    private suspend fun pauseLocked() {
        connection?.pause()
        mutableEnabled.value = false
    }
    suspend fun pause() = operation { pauseLocked() }

    /** Sign out on this TV only: sync pauses, local and cloud data stay, other TVs are unaffected. */
    suspend fun signOut() {
        cancelSignIn()
        operation {
            // The pending question belongs to the signed-out credential; a new sign-in asks again.
            pendingQuestion = null
            pauseLocked()
            provider.signOut()
            mutableError.value = null
        }
    }

    fun syncNow() {
        if (migration.value == MigrationState.FAILED) {
            // «Синхронизировать сейчас» retries a failed dataset migration (SYNC-MULTI 2026-12-10):
            // the transfer is idempotent and a completed migration is a no-op.
            work.launch {
                try { lock.withLock { connection().retryMigration() } }
                catch (e: CancellationException) { throw e }
                catch (e: Exception) { SyncLog.warn("syncNow(${provider.id}): migration retry failed (${e.javaClass.simpleName})") }
            }
        }
        connections.syncNow(provider.id)
    }

    private suspend fun <T> operation(block: suspend () -> T): T {
        start(); initialize.join()
        return withContext(Dispatchers.IO) { lock.withLock { block() } }
    }

    override fun close() { owner.cancel() }
}
