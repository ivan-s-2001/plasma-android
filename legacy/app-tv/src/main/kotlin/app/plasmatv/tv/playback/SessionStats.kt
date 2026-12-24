package app.plasmatv.tv.playback

import app.plasmatv.core.model.torrent.TorrentSession
import app.plasmatv.core.model.torrent.TorrentStats
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.onTimeout
import kotlinx.coroutines.selects.select

/**
 * A60-3: the single owner of the statistics poll of one active session.
 *
 * Every consumer of the session's stats (the preparation splash, the player controls, the phone)
 * subscribes here at the rate it needs instead of reading the session itself. One poll loop reads the
 * session at the fastest active subscription rate and publishes the latest snapshot to all of them;
 * with no subscription it keeps the [heartbeatMs] rate so the server does not unload an idle torrent.
 *
 * Scheduling uses a monotonic clock ([nowMs]) and a conflated wakeup channel instead of restarting the
 * loop: the first subscriber gets a snapshot immediately without waiting a full period, an in-flight
 * [TorrentSession.stats] call is never cancelled by [watch]/[unwatch], and subscription churn never
 * resets accumulated wait time or starves the heartbeat.
 * [stop] ends the poll and clears the snapshot, so a replaced or closed session is never read again
 * and no consumer can see a stale snapshot.
 *
 * A failed read clears the published snapshot to `null` (so consumers hide stale speed/peer values
 * instead of freezing them), hands the error to [onFailure] and keeps the loop running (the player
 * tolerates a lost server while it is Ready); [CancellationException] is never swallowed.
 */
internal class SessionStats(
    private val scope: CoroutineScope,
    private val session: TorrentSession,
    private val heartbeatMs: Long = HEARTBEAT_MS,
    private val nowMs: () -> Long = DEFAULT_CLOCK_MS,
    private val onFailure: (Exception) -> Unit = {},
    private val onSample: (TorrentStats, Long) -> Unit = { _, _ -> },
    private val onStop: () -> Unit = {},
) {
    private class Watch(val intervalMs: Long)

    // watch/unwatch run on the consumer's thread, which may differ from the poll loop's thread.
    private val watches = mutableListOf<Watch>()
    private val wakeup = Channel<Unit>(Channel.CONFLATED)
    private var job: Job? = null
    private var stopped = false
    private var stopNotified = false

    private val _latest = MutableStateFlow<TorrentStats?>(null)

    /** Starts the poll loop. Idempotent while it runs and after [stop]. */
    @Synchronized
    fun start() {
        if (stopped || job?.isActive == true) return
        job = scope.launch { pollLoop() }
    }

    /** Ends the poll, clears the snapshot and drops every subscription. */
    @Synchronized
    fun stop() {
        if (stopped) return
        stopped = true
        job?.cancel()
        job = null
        watches.clear()
        _latest.value = null
        notifyStopped()
    }

    @Synchronized
    private fun notifyStopped() {
        if (stopNotified) return
        stopNotified = true
        onStop()
    }

    /**
     * Emits the latest snapshot while [intervalMs] interest is registered. Cancelling the collection
     * removes the subscription. Every consumer reads the same shared snapshot, so one poll serves all.
     */
    fun snapshots(intervalMs: Long): Flow<TorrentStats?> = flow {
        val watch = watch(intervalMs)
        try { emitAll(_latest) } finally { unwatch(watch) }
    }

    @Synchronized
    private fun watch(intervalMs: Long): Watch = Watch(intervalMs).also {
        if (!stopped) {
            watches.add(it)
            wakeup.trySend(Unit)
        }
    }

    @Synchronized
    private fun unwatch(watch: Watch) {
        if (watches.remove(watch) && !stopped) {
            wakeup.trySend(Unit)
        }
    }

    @Synchronized
    private fun scheduleState(): Pair<Long, Boolean> =
        (watches.minOfOrNull { it.intervalMs } ?: heartbeatMs) to watches.isNotEmpty()

    private suspend fun pollLoop() {
        val startedAt = nowMs()
        var lastReadAt: Long? = null
        try {
            while (true) {
                waitUntilDue(startedAt, lastReadAt)
                try {
                    val stats = session.stats()
                    val readAt = nowMs()
                    _latest.value = stats
                    lastReadAt = readAt
                    onSample(stats, readAt)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    _latest.value = null
                    lastReadAt = nowMs()
                    onFailure(e)
                }
            }
        } finally {
            notifyStopped()
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    private suspend fun waitUntilDue(startedAt: Long, lastReadAt: Long?) {
        while (true) {
            while (wakeup.tryReceive().isSuccess) { /* drain stale wakeups before reading watches */ }
            val (interval, hasWatchers) = scheduleState()
            if (lastReadAt == null && hasWatchers) return
            val anchor = lastReadAt ?: startedAt
            val remaining = (anchor + interval) - nowMs()
            if (remaining <= 0L) return
            val timedOut = select<Boolean> {
                onTimeout(remaining) { true }
                wakeup.onReceive { false }
            }
            if (timedOut) {
                // A timeout and unwatch can become runnable at the same boundary. Recheck the
                // deadline against current watches before starting stats(); this timeout may
                // have belonged to the old rate.
                val (currentInterval, _) = scheduleState()
                val currentRemaining = (anchor + currentInterval) - nowMs()
                if (currentRemaining > 0L) continue
                return
            }
        }
    }

    companion object {
        /** MatriX unloads idle, unsaved torrents (30 s on the tested server); read sooner than that. */
        const val HEARTBEAT_MS = 10_000L
        val DEFAULT_CLOCK_MS: () -> Long = { System.nanoTime() / 1_000_000L }
    }
}
