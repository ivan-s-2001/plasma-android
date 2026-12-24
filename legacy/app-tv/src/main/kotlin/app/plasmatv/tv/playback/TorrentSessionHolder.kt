package app.plasmatv.tv.playback

import app.plasmatv.core.model.source.InfoHash
import app.plasmatv.core.model.source.TorrentLocator
import app.plasmatv.core.model.torrent.TorrentEngine
import app.plasmatv.core.model.torrent.TorrentSession
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Owns the active torrent and, during a playback switch, one candidate.
 *
 * Dropping a torrent (`close`) is a network call: it runs outside the lock in the app scope, and
 * [open] of another torrent neither waits for it nor fails with it.
 *
 * One infohash is one torrent on a given backend, so the duty to clean it up is kept per backend and infohash: every
 * handle ever obtained stays there until its close succeeds; no other error discharges it. It is not
 * carried out while a session of that torrent is in use. A failed drop is tried again at the next
 * [open] or [release] of any session. [open] of a torrent whose drop is pending:
 * - not sent yet: takes that session back, without a drop or an add;
 * - running: awaits it (the network client's timeout bounds it), then registers as usual;
 * - failed: registers as usual; the duty waits for the release of the new session.
 */
class TorrentSessionHolder(private val appScope: CoroutineScope) {
    /** What a caller holds: a new object per [open], so a stale release cannot reach a reused session. */
    private data class TorrentKey(val namespace: Any, val hash: InfoHash)
    private class Lease(val session: TorrentSession, val key: TorrentKey, val inspection: Boolean) : TorrentSession by session

    /** What is still to be closed for one torrent on one backend. */
    private class Cleanup {
        val handles = mutableListOf<TorrentSession>()
        /** The session released last, while no close call was made for it: [open] may take it back. */
        var unsent: TorrentSession? = null
        /** Completes when the running attempt ends; null while none runs. */
        var running: Deferred<Unit>? = null
        var job: Job? = null
        var failed = false
        fun hold(handle: TorrentSession) { if (handles.none { it === handle }) handles.add(handle) }
    }

    private sealed interface Step {
        class Opened(val session: TorrentSession) : Step
        class Wait(val drop: Deferred<Unit>) : Step
    }

    private val lock = Mutex()
    private val owned = mutableListOf<Lease>()
    private val cleanups = mutableMapOf<TorrentKey, Cleanup>()
    private val _cleanupFailed = MutableStateFlow(false)
    val cleanupFailed = _cleanupFailed.asStateFlow()
    private val _busy = MutableStateFlow(false)
    /** A torrent is held or still being dropped: the engine that serves it keeps running. */
    val busy = _busy.asStateFlow()

    suspend fun open(engine: TorrentEngine, locator: TorrentLocator, active: TorrentSession? = null): TorrentSession {
        return acquire(engine, locator, active, inspection = false)
    }

    /** Metadata readers share the hash's drop obligation without replacing foreground playback. */
    suspend fun inspect(engine: TorrentEngine, locator: TorrentLocator): TorrentSession =
        acquire(engine, locator, null, inspection = true)

    private suspend fun acquire(engine: TorrentEngine, locator: TorrentLocator, active: TorrentSession?, inspection: Boolean): TorrentSession {
        while (true) {
            when (val step = lock.withLock { openLocked(engine, locator, active, inspection) }) {
                is Step.Wait -> step.drop.await() // Outside the lock: other torrents are not held up.
                is Step.Opened -> {
                    if (!currentCoroutineContext().isActive && step.session !== active) release(step.session)
                    currentCoroutineContext().ensureActive()
                    return step.session
                }
            }
        }
    }

    /**
     * Releases [session] in the app scope; the job ends with its drop attempts. A repeated or stale
     * call never touches a newer session, even when its infohash is identical.
     */
    fun release(session: TorrentSession): Job = appScope.launch {
        lock.withLock {
            val drop = owned.find { it === session }?.let(::retireLocked)
            retryLocked()
            drop
        }?.join()
    }

    /**
     * Saves, then releases [session]. Both belong to the app scope: removing a navigation entry cannot
     * cancel them. Returns the save only: the next launch waits for the position before it opens.
     */
    fun releaseAfter(session: TorrentSession, save: suspend () -> Unit): Job {
        val saved = appScope.launch { save() }
        appScope.launch {
            try { saved.join() } finally { release(session) }
        }
        return saved
    }

    fun retryCleanup(): Job = appScope.launch { lock.withLock { retryLocked() }.joinAll() }

    private suspend fun openLocked(engine: TorrentEngine, locator: TorrentLocator, active: TorrentSession?, inspection: Boolean): Step {
        val kept = active?.let { session -> checkNotNull(owned.find { it === session }) }
        // Detach only: the drops start once the lock is free.
        if (!inspection) owned.filter { it !== kept && !it.inspection }.forEach(::retireLocked)
        retryLocked()
        val namespace = engine.sessionNamespace
        locator.infoHash?.let { hash ->
            val key = TorrentKey(namespace, hash)
            if (kept?.key == key) return Step.Opened(kept)
            owned.firstOrNull { it.key == key }?.let {
                return Step.Opened(ownLocked(it.session, key, inspection))
            }
            cleanups[key]?.let { cleanup ->
                cleanup.running?.let { return Step.Wait(it) }
                cleanup.unsent?.let { return takeBackLocked(cleanup, it, key, inspection) }
            }
        }
        // Registration mutates the server. Finish this bounded API operation so cancellation
        // cannot lose the returned session between a successful add and ownership transfer.
        return withContext(NonCancellable) { registerLocked(engine, locator, kept, inspection) }
    }

    private suspend fun registerLocked(engine: TorrentEngine, locator: TorrentLocator, kept: Lease?, inspection: Boolean): Step {
        val added = engine.open(locator)
        // A .torrent link can resolve to the torrent already playing: its session covers this one.
        val key = TorrentKey(engine.sessionNamespace, added.infoHash)
        if (kept?.key == key) {
            cleanupLocked(key).hold(added)
            return Step.Opened(kept)
        }
        owned.firstOrNull { it.key == key }?.let {
            cleanupLocked(key).hold(added)
            return Step.Opened(ownLocked(it.session, key, inspection))
        }
        // Only a locator without an infohash can find a drop here that is running or not sent.
        cleanups[key]?.let { cleanup ->
            cleanup.running?.let {
                cleanup.hold(added)
                return Step.Wait(it)
            }
            cleanup.unsent?.let {
                cleanup.hold(added)
                return takeBackLocked(cleanup, it, key, inspection)
            }
        }
        return Step.Opened(ownLocked(added, key, inspection))
    }

    private fun ownLocked(session: TorrentSession, key: TorrentKey, inspection: Boolean): Lease {
        val lease = Lease(session, key, inspection).also(owned::add)
        publishLocked()
        return lease
    }

    private fun takeBackLocked(cleanup: Cleanup, session: TorrentSession, key: TorrentKey, inspection: Boolean): Step {
        cleanup.unsent = null
        cleanup.handles.removeAll { it === session }
        cleanup.job?.cancel()
        if (cleanup.handles.isEmpty()) cleanups.remove(key)
        return Step.Opened(ownLocked(session, key, inspection))
    }

    private fun cleanupLocked(key: TorrentKey): Cleanup = cleanups.getOrPut(key, ::Cleanup)

    private fun retireLocked(lease: Lease): Job {
        owned.remove(lease)
        val cleanup = cleanupLocked(lease.key)
        cleanup.hold(lease.session)
        cleanup.unsent = lease.session
        if (cleanup.running == null) cleanup.job?.cancel() // A retry delay must not postpone this drop.
        publishLocked()
        return startLocked(lease.key, cleanup)
    }

    /** Starts every cleanup that is due and idle. */
    private fun retryLocked(): List<Job> = cleanups.entries
        .filter { (key, cleanup) -> cleanup.job?.isActive != true && !inUseLocked(key) }
        .map { (key, cleanup) -> startLocked(key, cleanup) }

    private fun startLocked(key: TorrentKey, cleanup: Cleanup): Job =
        appScope.launch { releaseWithRetry(key, cleanup) }.also { cleanup.job = it }

    private fun inUseLocked(key: TorrentKey) = owned.any { it.key == key }

    private fun publishLocked() {
        _cleanupFailed.value = cleanups.any { (key, cleanup) -> cleanup.failed && !inUseLocked(key) }
        _busy.value = owned.isNotEmpty() || cleanups.isNotEmpty()
    }

    /** Closes what is due for [key], retrying; stops while a session of the torrent is in use. */
    private suspend fun releaseWithRetry(key: TorrentKey, cleanup: Cleanup) {
        repeat(CLOSE_ATTEMPTS) { attempt ->
            val running = CompletableDeferred<Unit>()
            val due = lock.withLock {
                if (cleanups[key] !== cleanup || cleanup.running != null || inUseLocked(key)) return
                cleanup.unsent = null
                cleanup.running = running
                cleanup.handles.toList()
            }
            val closed = due.filter { handle ->
                try {
                    handle.close()
                    true
                } catch (_: Exception) {
                    currentCoroutineContext().ensureActive()
                    false
                }
            }
            lock.withLock {
                cleanup.handles.removeAll { handle -> closed.any { it === handle } }
                cleanup.running = null
                cleanup.failed = closed.size < due.size
                if (cleanup.handles.isEmpty()) cleanups.remove(key)
                publishLocked()
                running.complete(Unit)
                if (cleanups[key] !== cleanup) return
            }
            if (attempt < CLOSE_ATTEMPTS - 1) delay(500L * (attempt + 1))
        }
    }

    private companion object {
        const val CLOSE_ATTEMPTS = 3
    }
}
