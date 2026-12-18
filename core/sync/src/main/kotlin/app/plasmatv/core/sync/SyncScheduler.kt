package app.plasmatv.core.sync

import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.selects.onTimeout
import kotlinx.coroutines.selects.select
import kotlinx.serialization.Serializable
import kotlin.random.Random

@Serializable enum class ProviderPhase { IDLE, RUNNING, WAITING_NETWORK, WAITING_RETRY, PAUSED, DISABLED }
@Serializable data class ProviderStatus(
    val id: String,
    val scope: DeliveryScope,
    val phase: ProviderPhase = ProviderPhase.IDLE,
    val lastAttemptMs: Long? = null,
    val lastSuccessMs: Long? = null,
    val error: SyncError? = null,
    val failures: Int = 0,
    val nextRetryAtMs: Long? = null,
    val uploaded: Int = 0,
    val downloaded: Int = 0,
    val paused: Boolean = false,
)

/** Journal size that triggers a generation switch: the runtime folds the whole journal into one
 * fresh snapshot and the storage removes the superseded generation's objects (owner decision
 * 2026-12-08: the cloud object count is bounded and does not grow over time). */
const val JOURNAL_CAP = 50

/** Independent per-route workers: network errors retry, actionable errors pause until explicit resume. */
class SyncScheduler(
    scope: CoroutineScope,
    providers: List<SyncProvider>,
    private val report: (List<ExchangeResult>) -> Unit = {},
    initialStatus: Map<String, ProviderStatus> = emptyMap(),
    private val clock: () -> Long = System::currentTimeMillis,
    private val retryClock: () -> Long = { System.nanoTime() / 1_000_000 },
    private val progressBatchMs: Long = PROGRESS_PUBLICATION_MS,
    private val retryDelayMs: (Int) -> Long = { n -> minOf(60_000, (1L shl (n - 1).coerceIn(0, 6)) * 1000 + Random.nextLong(1001)) },
    /** Runs inside the route's worker after a journal above [JOURNAL_CAP] was fully received. */
    private val onMaintenance: suspend (String) -> Unit = {},
) : AutoCloseable {
    private val owner = SupervisorJob(scope.coroutineContext[Job])
    private val workersScope = CoroutineScope(scope.coroutineContext + owner)
    private val mutableStatus = MutableStateFlow(initialStatus.mapValues { (id, s) ->
        s.copy(phase = when {
            providers.none { it.id == id } -> ProviderPhase.DISABLED
            s.phase == ProviderPhase.RUNNING -> ProviderPhase.IDLE
            else -> s.phase
        }, paused = s.paused || s.phase == ProviderPhase.PAUSED,
            nextRetryAtMs = if (providers.none { it.id == id } || s.phase == ProviderPhase.RUNNING) null else s.nextRetryAtMs)
    })
    val status: StateFlow<Map<String, ProviderStatus>> = mutableStatus.asStateFlow()
    private val workers = linkedMapOf<String, Worker>()
    private val connected = AtomicBoolean(true)
    private val progress = Channel<Unit>(Channel.CONFLATED)
    private var closed = false

    init {
        require(progressBatchMs > 0)
        workersScope.launch {
            for (signal in progress) {
                delay(progressBatchMs)
                while (progress.tryReceive().isSuccess) { /* batch ticks without extending the deadline */ }
                request()
            }
        }
        updateProviders(providers)
    }

    /** Replace capabilities only; removing a route never changes data, group or its durable receipts. */
    @Synchronized fun updateProviders(providers: List<SyncProvider>) {
        check(!closed)
        require(providers.map { it.id }.distinct().size == providers.size)
        val incoming = providers.associateBy { it.id }
        workers.keys.toList().forEach { id ->
            if (incoming[id] !== workers.getValue(id).provider) {
                workers.remove(id)?.close()
                mutableStatus.update { all -> all[id]?.let { all + (id to it.copy(phase = ProviderPhase.DISABLED, nextRetryAtMs = null)) } ?: all }
            }
        }
        providers.forEach { p -> if (p.id !in workers) Worker(p).also { workers[p.id] = it; it.start() } }
    }
    @Synchronized fun request(id: String) { workers[id]?.wake?.trySend(Unit) }
    @Synchronized internal fun requestIdle(id: String, intervalMs: Long) {
        workers[id]?.let { worker ->
            if (worker.lastExchange?.let { retryClock() - it >= intervalMs } != false) worker.wake.trySend(Unit)
        }
    }
    @Synchronized fun request() { if (!closed) workers.values.forEach { it.wake.trySend(Unit) } }
    fun changed(progressOnly: Boolean) { if (progressOnly) progress.trySend(Unit) else request() }
    /** Holds a route's worker during a dataset switch (SYNC-MULTI 2026-12-10): it publishes PAUSED
     *  without an error and exchanges nothing until [resume] — a held route never asks a question. */
    @Synchronized fun hold(id: String) { workers[id]?.let { it.held.set(true); it.wake.trySend(Unit) } }
    @Synchronized fun resume(id: String) {
        workers[id]?.let { it.held.set(false); it.resume.set(true); it.expedite.set(true); it.wake.trySend(Unit) }
    }
    @Synchronized fun networkAvailable(available: Boolean) {
        val was = connected.getAndSet(available)
        if (available && !was) workers.values.forEach { it.expedite.set(true); it.wake.trySend(Unit) }
        if (!available) request()
    }
    @Synchronized override fun close() {
        if (closed) return
        closed = true; workers.values.forEach(Worker::close); workers.clear(); progress.close(); owner.cancel()
    }

    private inner class Worker(val provider: SyncProvider) : AutoCloseable {
        val wake = Channel<Unit>(Channel.CONFLATED)
        val resume = AtomicBoolean(false)
        val expedite = AtomicBoolean(false)
        val held = AtomicBoolean(false)
        @Volatile var lastExchange: Long? = null
            private set
        private var state = mutableStatus.value[provider.id]?.copy(scope = provider.deliveryScope)
            ?: ProviderStatus(provider.id, provider.deliveryScope)
        private var paused = state.paused || state.phase == ProviderPhase.PAUSED
        private var watcher: Job? = null
        private val job = workersScope.launch(start = CoroutineStart.LAZY) { run() }
        private suspend fun updateWatcher(enabled: Boolean) {
            if (!enabled) { watcher?.cancelAndJoin(); watcher = null }
            else if (watcher?.isActive != true) watcher = workersScope.launch {
                try { provider.watchChanges { wake.trySend(Unit) } }
                catch (e: CancellationException) { throw e }
                catch (_: Exception) { delay(60_000); wake.trySend(Unit) }
            }
        }
        fun start() { job.start(); wake.trySend(Unit) }
        private fun publish(next: ProviderStatus) = synchronized(this@SyncScheduler) {
            if (workers[provider.id] !== this) return@synchronized
            state = next
            mutableStatus.update { it + (provider.id to next) }
        }
        @OptIn(ExperimentalCoroutinesApi::class)
        private suspend fun run() {
            var deadline: Long? = state.nextRetryAtMs?.let { retryClock() + (it - clock()).coerceIn(0, 60_000) }
            while (currentCoroutineContext().isActive) {
                val remaining = deadline?.let { (it - retryClock()).coerceAtLeast(0) }
                if (remaining == null) wake.receive()
                else if (remaining > 0) select<Unit> { wake.onReceive { }; onTimeout(remaining) { } }
                while (wake.tryReceive().isSuccess) { /* collapse a wake delivered to a suspended receiver plus buffered wakes */ }
                currentCoroutineContext().ensureActive()
                if (provider.requiresNetwork && !connected.get()) {
                    updateWatcher(false)
                    deadline = null
                    publish(state.copy(phase = if (paused) ProviderPhase.PAUSED else ProviderPhase.WAITING_NETWORK, nextRetryAtMs = null))
                    continue
                }
                if (resume.getAndSet(false)) { paused = false; state = state.copy(failures = 0, error = null, paused = false) }
                // Held for a dataset switch (SYNC-MULTI 2026-12-10): pause WITHOUT an error, so the UI
                // never reads a held route as a question and no exchange races the migrating storage.
                if (held.get()) {
                    updateWatcher(false)
                    publish(state.copy(phase = ProviderPhase.PAUSED, paused = true, error = null, failures = 0, nextRetryAtMs = null))
                    continue
                }
                val fast = expedite.getAndSet(false)
                if (paused) { updateWatcher(false); publish(state.copy(phase = ProviderPhase.PAUSED, paused = true)); continue }
                if (!fast && deadline != null && retryClock() < deadline) continue
                lastExchange = retryClock()
                publish(state.copy(phase = ProviderPhase.RUNNING, lastAttemptMs = clock(), nextRetryAtMs = null))
                val result = exchangeOne(provider)
                currentCoroutineContext().ensureActive()
                val error = result.error
                val failures = if (error == null) 0 else state.failures + 1
                paused = error != null && error !in RETRYABLE
                val retryAfter = when {
                    error == null && result.morePending -> 0L
                    error in RETRYABLE -> retryDelayMs(failures).coerceIn(1, 60_000)
                    else -> null
                }
                deadline = retryAfter?.let { retryClock() + it }
                publish(state.copy(
                    phase = when { paused -> ProviderPhase.PAUSED; deadline != null -> ProviderPhase.WAITING_RETRY; else -> ProviderPhase.IDLE },
                    lastSuccessMs = if (error == null && !result.morePending) clock() else state.lastSuccessMs,
                    error = error, failures = failures, nextRetryAtMs = retryAfter?.let { clock() + it }, paused = paused,
                    uploaded = result.uploaded, downloaded = result.downloaded,
                ))
                updateWatcher(error == null)
                // The journal this pass fully received reached the cap: fold it into a new generation
                // right here, serialized with this route's exchanges.
                if (error == null && (result.journalCount ?: 0) >= JOURNAL_CAP) onMaintenance(provider.id)
                report(listOf(result))
            }
        }
        override fun close() { watcher?.cancel(); job.cancel(); wake.close() }
    }
    private companion object {
        val RETRYABLE = setOf(SyncError.OFFLINE, SyncError.TIMEOUT, SyncError.QUOTA, SyncError.TEMPORARY_FAILURE)
    }
}
