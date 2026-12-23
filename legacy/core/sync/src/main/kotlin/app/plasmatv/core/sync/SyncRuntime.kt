package app.plasmatv.core.sync

import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

interface SyncRuntimeStore {
    val revisions: Flow<Pair<Long, Long>>
    suspend fun loadStatus(): Map<String, ProviderStatus>
    suspend fun saveStatus(state: Map<String, ProviderStatus>)
}

/** Application-owned scheduler for enabled cloud providers. */
class SyncRuntime(
    parentScope: CoroutineScope,
    val core: SyncCore,
    private val store: SyncRuntimeStore,
    private val progressBatchMs: Long = PROGRESS_PUBLICATION_MS,
    private val nowMs: () -> Long = System::currentTimeMillis,
) : AutoCloseable {
    private val owner = SupervisorJob(parentScope.coroutineContext[Job])
    fun reportFailure(error: SyncFailure) {
        logSyncException(error)
        mutableSetupError.value = error.reason
    }
    private val parentHandler = parentScope.coroutineContext[CoroutineExceptionHandler]
    private val appScope = CoroutineScope(parentScope.coroutineContext + owner + CoroutineExceptionHandler { context, error ->
        when {
            error is SyncFailure -> reportFailure(error)
            parentHandler != null -> parentHandler.handleException(context, error)
            else -> Thread.currentThread().uncaughtExceptionHandler.uncaughtException(Thread.currentThread(), error)
        }
    })
    /** Network availability as the runtime sees it (owner decision 2026-12-10, 8b): the modal's
      *  «Продолжить без синхронизации» closes only while there is no network. */
    private val networkMutable = MutableStateFlow(true)
    val networkAvailable = networkMutable.asStateFlow()
    private val lock = Mutex()
    /** One enrollment gate per route: one provider's slow storage never queues another provider. */
    private val gates = java.util.concurrent.ConcurrentHashMap<String, Mutex>()
    internal fun routeGate(id: String): Mutex = gates.computeIfAbsent(id) { Mutex() }
    /** One lock for the whole dataset switch (confirm) — two set replacements never run at once
     *  (SYNC-MULTI 2026-12-10). Ordinary enrollments keep the per-route gate: a hung provider never
     *  queues another one again. The fold (compactRoute) is deliberately never taken inside it. */
    private val switchGate = Mutex()
    /** Takes the switch lock for a confirm; false while another switch is in flight — the second
     *  confirm is then refused at once and touches no history. */
    internal fun tryEnterSwitch(): Boolean = switchGate.tryLock()
    internal fun exitSwitch() = switchGate.unlock()
    private val mutableStatus = MutableStateFlow<Map<String, ProviderStatus>>(emptyMap())
    val status = mutableStatus.asStateFlow()
    /** Routes whose cloud storage is being moved to the dataset chosen on another route
     *  (SYNC-MULTI 2026-12-10). PENDING while the transfer runs, FAILED until «Синхронизировать
     *  сейчас» retries it; the durable mark is the link's `migratingTo`, this map feeds the UI. */
    private val mutableMigration = MutableStateFlow<Map<String, MigrationState>>(emptyMap())
    val migration = mutableMigration.asStateFlow()
    private val mutableSetupError = MutableStateFlow<SyncError?>(null)
    val setupError = mutableSetupError.asStateFlow()
    /** Wall-clock time of the latest return to the foreground (DS 7.8, research §1): freshness
      *  re-arms «догоняем» when the absence is longer than [FOREGROUND_STALE_MS]. */
    private val mutableForegroundAt = MutableStateFlow<Long?>(null)
    val foregroundAt = mutableForegroundAt.asStateFlow()
    private class Route(val provider: SyncProvider, val exchange: Mutex, val destination: SyncDestination,
        val destinationId: String)
    private val routes = linkedMapOf<String, Route>()
    @Volatile private var scheduler: SyncScheduler? = null
    private var started = false
    @Volatile private var closed = false
    private val initialization = appScope.launch(Dispatchers.IO, start = CoroutineStart.LAZY) {
        var attempt = 0L
        do {
            initialize()
            if (mutableSetupError.value != SyncError.TEMPORARY_FAILURE || started) break
            val backoff = storageBackoff(attempt)
            SyncTrace.event("runtime: storage retry in $backoff ms (attempt ${attempt + 1})")
            delay(backoff); attempt++
        } while (isActive)
    }

    private fun storageBackoff(attempt: Long) = minOf(60_000L, 1000L shl attempt.coerceIn(0, 6).toInt())

    private fun <T> Flow<T>.retryStorage() = retryWhen { cause, attempt ->
        if (cause !is SyncFailure || cause.reason != SyncError.TEMPORARY_FAILURE) return@retryWhen false
        delay(storageBackoff(attempt))
        true
    }

    fun start() { initialization.start() }
    private suspend fun initialize() = lock.withLock {
        if (closed || started) return@withLock
        try {
            core.replayUnknown() // retry opaque operations supported by the installed application version
            val old = store.loadStatus()
            mutableSetupError.value = null
            val worker = SyncScheduler(appScope, emptyList(), initialStatus = old.filterValues { it.scope == DeliveryScope.STORAGE },
                progressBatchMs = progressBatchMs, onMaintenance = ::compactRoute)
            scheduler = worker; worker.networkAvailable(networkMutable.value); started = true
            mutableStatus.value = worker.status.value
            appScope.launch(Dispatchers.IO) {
                worker.status.onEach { state ->
                    mutableStatus.value = state
                    store.saveStatus(state)
                }.retryStorage().collect()
            }
            appScope.launch(Dispatchers.IO) {
                var previous: Pair<Long, Long>? = null
                try { store.revisions.retryStorage().distinctUntilChanged().collect { revision ->
                    val before = previous; previous = revision
                    if (before == null || revision.second != before.second) worker.changed(progressOnly = false)
                    else if (revision.first != before.first) worker.changed(progressOnly = true)
                } } catch (e: CancellationException) { throw e }
                catch (e: SyncFailure) { reportFailure(e); worker.updateProviders(emptyList()) }
            }
            appScope.launch(Dispatchers.IO) {
                while (isActive) {
                    delay(60_000)
                    lock.withLock {
                        routes.forEach { (id, route) ->
                            if (route.destination.fileGroups) worker.requestIdle(id, PROGRESS_PUBLICATION_MS)
                            else worker.request(id)
                        }
                    }
                }
            }
            worker.request() // app start, even if the only providers are added later
        } catch (e: SyncFailure) { mutableSetupError.value = e.reason }
        catch (e: CancellationException) { throw e }
        catch (e: Exception) {
            logSyncException(e)
            mutableSetupError.value = when (e) {
                is java.io.IOException -> SyncError.STORAGE
                else -> exchangeError(e)
            }
        }
    }

    internal suspend fun attachDestination(id: String, destinationId: String, destination: SyncDestination, group: String, resume: Boolean) {
        if (destination.apiVersion != 1) throw SyncFailure(SyncError.UPDATE_REQUIRED)
        start()
        if (!started) SyncTrace.event("attach($id): waiting for runtime initialization")
        initialization.join()
        var inFlight: Mutex? = null
        val began = SyncTrace.now()
        lock.withLock {
            inFlight = removeRoute(id)
            val bound = core.bind(id, destinationId, group, file = destination.fileGroups,
                active = { !closed && owner.isActive })
            val port = SyncRoutePort(bound, "$id/out", destination)
            val provider = destination.connect(id, port) { scheduler?.request(id) }
            require(provider.id == id)
            install(provider, resume, destination, destinationId)
        }
        SyncTrace.event("attach($id): route installed in ${SyncTrace.now() - began} ms")
        // Wait for cancellation of in-flight I/O before a controller compares/replaces the data;
        // outside the runtime lock, so one route's tail I/O never delays another provider's attach.
        inFlight?.withLock { }
    }

    private fun install(provider: SyncProvider, resume: Boolean, destination: SyncDestination, destinationId: String) {
        val worker = scheduler ?: throw SyncFailure(SyncError.STORAGE)
        val exchange = Mutex()
        val guarded = object : SyncProvider by provider {
            override suspend fun exchange() = exchange.withLock { provider.exchange() }
        }
        routes[provider.id] = Route(guarded, exchange, destination, destinationId)
        worker.updateProviders(routes.values.map { it.provider })
        if (resume) worker.resume(provider.id)
    }

    suspend fun detach(id: String) {
        start()
        if (!started) SyncTrace.event("detach($id): waiting for runtime initialization")
        initialization.join()
        var inFlight: Mutex? = null
        lock.withLock { inFlight = removeRoute(id) }
        // Same ordering contract as attach: no in-flight route I/O past this point, without
        // holding the runtime lock while the tail call unwinds.
        inFlight?.withLock { }
    }

    /** Removes the route inside the runtime lock; its in-flight I/O gate is awaited by the caller. */
    private suspend fun removeRoute(id: String): Mutex? {
        core.unbind(id)
        val old = routes.remove(id) ?: return null
        scheduler?.updateProviders(routes.values.map { it.provider })
        return old.exchange
    }
    fun onForeground() { start(); mutableForegroundAt.value = nowMs(); scheduler?.request() }
    fun onNetworkChanged(available: Boolean) { networkMutable.value = available; scheduler?.networkAvailable(available) }
    fun syncNow() { scheduler?.request() }
    /** A migrating route is never resumed here: an exchange before its storage lands would ask a
     *  question; the migration itself resumes the worker when it completes (or the user retries). */
    fun resumeRoute(id: String) {
        if (migration.value.containsKey(id)) { SyncTrace.event("resume($id): migration in progress, deferred"); return }
        scheduler?.resume(id)
    }

    /** Stops every OTHER worker before a dataset switch and marks them migrating (SYNC-MULTI
     *  2026-12-10). Returns the held route IDs: their workers publish PAUSED without an error and
     *  exchange nothing until [migrateRoute] lands their storage and resumes them. The in-flight
     *  exchange gate is awaited so no pass is mid-flight when the group changes underneath it. */
    internal suspend fun otherRoutes(exclude: String): List<String> =
        lock.withLock { routes.keys.filter { it != exclude } }

    internal suspend fun holdOthers(exclude: String): List<String> {
        val targets = otherRoutes(exclude)
        for (id in targets) {
            scheduler?.hold(id)
            routes[id]?.exchange?.withLock { }
            mutableMigration.update { it + (id to MigrationState.PENDING) }
        }
        SyncTrace.event("holdOthers($exclude): held ${targets.joinToString()}")
        return targets
    }

    /** Rollback of [holdOthers] when the switch transaction did not happen: the workers resume on
     *  the unchanged set and the UI stops showing a migration that never started. */
    internal suspend fun releaseOthers(exclude: String) {
        val targets = otherRoutes(exclude)
        releaseRoutes(targets)
        SyncTrace.event("releaseOthers($exclude): released ${targets.joinToString()}")
    }

    internal fun releaseRoutes(targets: List<String>) {
        for (id in targets) {
            mutableMigration.update { it - id }
            scheduler?.resume(id)
        }
    }

    /** Moves ONE other route to the current dataset, storage first (SYNC-MULTI 2026-12-10): the
     *  local snapshot is staged and committed under the version this device inspected (CAS), the
     *  visible head is verified, the superseded chain pruned — and ONLY THEN the link group, the
     *  binding and the worker follow. A crash at any point leaves the old cloud intact and the
     *  link's `migratingTo` mark, so [RouteConnection.restore] continues the transfer by itself.
     *  Returns whether THIS call migrated the storage. A route that is already attached and
     *  already serves the current set is only cleaned up (mark cleared, hold released): re-binding
     *  it would churn its epoch under a live worker and reorder the route map. */
    internal suspend fun migrateRoute(id: String, destination: SyncDestination, destinationId: String,
        relink: suspend (routeId: String, group: String) -> Unit): Boolean {
        val identity = core.datasetIdentity()
        val attached = lock.withLock { routes[id] != null }
        // REV-SYNC P1-4а: the mark is set BEFORE the first inspect, which now sits inside the handler,
        // so a failure there lands FAILED (retryable) instead of leaving the PENDING holdOthers set.
        mutableMigration.update { it + (id to MigrationState.PENDING) }
        try {
            val cut = destination.inspect()
            val migrated = cut?.group == identity.first && (destination.fileGroups || cut.generation == identity.second)
            if (attached && migrated) {
                // Already bound and serving the current set: clear the mark, drop the hold and leave
                // the binding untouched (no epoch churn, no route-map reorder — the live worker keeps
                // its port and its receipt stream).
                relink(id, identity.first)
                scheduler?.resume(id)
                mutableMigration.update { it - id }
                return false
            }
            if (!migrated) {
                // Blocks go up first, the manifest lands last under the version this device inspected
                // (CAS); only after it is the visible head the superseded chain is pruned.
                val selected = core.snapshot().let {
                    when {
                        destination.fileGroups -> it.copy(parent = null)
                        cut != null && cut.group != it.group -> it.copy(parent = destination.switchParent(cut))
                        else -> it
                    }
                }
                val staged = destination.stage(Publication(selected))
                try {
                    destination.commit(cut?.version, staged)
                } catch (e: CancellationException) {
                    throw e // SYNC-MULTI 1b: отмена — не ошибка: ни очистки staging, ни лога skipped
                } catch (e: Exception) {
                    // An ambiguous commit — the manifest may have landed while the response was lost
                    // or the post-check failed. The visible manifest decides: same publication, the
                    // commit stands; otherwise the staging is discarded and the failure is logged.
                    val landed = try {
                        destination.inspect()?.publication == staged
                    } catch (ce: CancellationException) {
                        throw ce
                    } catch (_: Exception) {
                        null
                    }
                    if (landed != true) {
                        destination.discardStaged(staged)
                        throw e
                    }
                }
                val head = requireNotNull(destination.inspect())
                if (head.publication != staged) throw SyncFailure(SyncError.GENERATION_CONFLICT)
                if (!destination.fileGroups) destination.compacted(head)
            }
            // The storage serves the new set: the link, the binding epoch and the worker follow.
            relink(id, identity.first)
            core.recordDestination(id, destinationId, identity.first)
            attachDestination(id, destinationId, destination, identity.first, resume = false)
            scheduler?.resume(id)
            mutableMigration.update { it - id }
            return !migrated // this call moved the storage only when it was still on the old set
        } catch (e: CancellationException) {
            throw e // SYNC-MULTI 1b: отмена — не ошибка, отметку не трогаем
        } catch (e: Exception) {
            mutableMigration.update { it + (id to MigrationState.FAILED) }
            throw e
        }
    }

    /**
     * Folds an over-cap journal into a fresh generation (owner decision 2026-12-08: the cloud object
     * count is bounded). Called from the route's worker after a pass that fully received the journal,
     * and once after linking. Serialized with the route's enrollment by its own gate; a wedged
     * enrollment (or a concurrent fold by another TV, which fails the cloud CAS) just skips this
     * attempt — the next pass retries. The local state must already sit at the inspected generation:
     * what is folded is exactly the merged set the receiver just applied. Public for the application
     * and its tests; providers never see the runtime, only their [SyncRoutePort].
     */
    suspend fun compactRoute(id: String) {
        val route = routes[id] ?: return
        if (route.destination.fileGroups) return
        val outcome = withTimeoutOrNull(60_000) {
            routeGate(id).lock()
            try {
                val cut = route.destination.inspect() ?: return@withTimeoutOrNull
                val journal = cut.packetCount ?: 0
                if (journal < JOURNAL_CAP) return@withTimeoutOrNull
                if (core.datasetIdentity().second != cut.generation) return@withTimeoutOrNull
                val began = SyncTrace.now()
                val expected = core.snapshot()
                val selected = core.prepareCompaction()
                val staged = route.destination.stage(Publication(selected))
                try {
                    route.destination.commit(cut.version, staged)
                } catch (e: SyncFailure) {
                    route.destination.discardStaged(staged)
                    SyncTrace.event("compact($id): skipped (${e.reason})")
                    return@withTimeoutOrNull
                } catch (e: Exception) {
                    route.destination.discardStaged(staged)
                    SyncTrace.event("compact($id): skipped (${e.javaClass.simpleName})")
                    return@withTimeoutOrNull
                }
                core.commitReplacement(selected, expected, compaction = true)
                // Вторая потеря закрывается у источника (решение владельца 2026-12-10): между чтением
                // журнала и его уборкой другой ТВ мог уронить пакет в журнал старого поколения.
                // Перечитываем старый журнал и сливаем в новое поколение события, которых нет в
                // принятый срез; только затем уборка. Сбой перечитывания пропускает уборку — мусор
                // остаётся, любая последующая уборка сначала перечитывает. Отмена не глотается.
                val reRead = try {
                    route.destination.readPackets(cut, { _, _ -> }) { bytes -> core.mergeSuperseded(bytes) }
                    true
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    false
                }
                val head = route.destination.inspect()
                if (head != null && reRead) {
                    route.destination.compacted(head)
                    SyncTrace.event("compact($id): journal of $journal packets folded into" +
                        " generation ${selected.generation} in ${SyncTrace.now() - began} ms")
                }
            } finally {
                routeGate(id).unlock()
            }
        }
        if (outcome == null) SyncTrace.event("compact($id): gate busy, deferred to the next pass")
    }

    /**
     * After a dataset switch (owner pipeline 2026-12-08, step 5): every OTHER attached route moves to
     * the new set in the background, without a question — [migrateRoute] moves its cloud storage to the
     * new group and then the link group, the route binding and the worker follow. The link rewrite goes
     * through [relink], which owns the private link format. Failures only log and mark the route
     * FAILED for an explicit retry: the data itself is safe — it is the local set this TV now owns.
     * Cancellation is not a failure (SYNC-MULTI 1b): it propagates without staging cleanup, skip logs
     * or moving on to the next route.
     */
    fun republishOthers(exclude: String, relink: suspend (routeId: String, group: String) -> Unit) {
        val targets = routes.keys.filter { it != exclude }
        if (targets.isEmpty()) return
        appScope.launch {
            for (id in targets) {
                val route = routes[id] ?: continue
                val began = SyncTrace.now()
                try {
                    val migrated = routeGate(id).withLock { migrateRoute(id, route.destination, route.destinationId, relink) }
                    if (migrated)
                        SyncTrace.event("republish($id): storage migrated in ${SyncTrace.now() - began} ms")
                } catch (e: CancellationException) {
                    throw e // SYNC-MULTI 1b: отмена — не ошибка: нет лога skipped и перехода к следующему маршруту
                } catch (e: SyncFailure) { SyncTrace.event("republish($id): skipped (${e.reason})") }
                catch (e: Exception) { SyncTrace.event("republish($id): skipped (${e.javaClass.simpleName})") }
            }
        }
    }

    override fun close() {
        closed = true; owner.cancel(); scheduler?.close()
    }
    suspend fun shutdown() { close(); owner.join() }
}
