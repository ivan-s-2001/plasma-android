package app.plasmatv.core.network

import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** Starts one candidate, hedges slow attempts and stops as soon as an answer is accepted. */
suspend fun <Host, Answer> raceHosts(
    candidates: List<Host>,
    deadlineMs: Long,
    elapsedMs: () -> Long,
    attempt: suspend (Host) -> Answer,
    onStart: suspend (Host, Int, Set<Host>) -> Unit = { _, _, _ -> },
    onTimeout: suspend (Host) -> Unit = {},
    accept: suspend (Host, Answer) -> Boolean,
): Pair<Host, Answer>? = coroutineScope {
    if (candidates.isEmpty()) return@coroutineScope null
    val completed = Channel<Pair<Host, Answer>>(Channel.UNLIMITED)
    val active = linkedMapOf<Host, Job>()
    var next = 0
    var hedgeAt = Long.MAX_VALUE

    suspend fun startNext() {
        val host = candidates[next++]
        onStart(host, next, active.keys.toSet())
        active[host] = launch { completed.send(host to attempt(host)) }
        hedgeAt = elapsedMs() + FailoverTiming.HEDGE_DELAY_MS
    }

    try {
        startNext()
        while (active.isNotEmpty()) {
            val now = elapsedMs()
            if (now >= deadlineMs) break
            val until = if (next < candidates.size) minOf(deadlineMs, hedgeAt) else deadlineMs
            val result = if (until <= now) completed.tryReceive().getOrNull()
                else withTimeoutOrNull(until - now) { completed.receive() }
            if (result == null) {
                if (next < candidates.size && elapsedMs() < deadlineMs) startNext()
                continue
            }
            val (host, answer) = result
            active.remove(host)
            if (accept(host, answer)) return@coroutineScope result
            if (next < candidates.size) startNext()
        }
        for ((host, job) in active) {
            job.cancel()
            onTimeout(host)
        }
        null
    } finally {
        active.values.forEach(Job::cancel)
        completed.cancel()
    }
}
