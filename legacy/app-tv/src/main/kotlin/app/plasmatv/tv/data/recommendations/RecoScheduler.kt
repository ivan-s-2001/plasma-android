package app.plasmatv.tv.data.recommendations

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Whether a stream is being prepared or played (pause included). The recommendations stay out of its way:
 * the TV decodes video and the network belongs to the torrent.
 */
class PlaybackActivity {
    private val count = MutableStateFlow(0)
    private val _playing = MutableStateFlow(false)
    val playing: StateFlow<Boolean> = _playing.asStateFlow()

    @Synchronized fun enter() { count.value += 1; _playing.value = true }
    @Synchronized fun leave() { count.value = (count.value - 1).coerceAtLeast(0); _playing.value = count.value > 0 }
}

/**
 * When the recommendations are calculated (docs/29-recommendations.md, «Вычисление и производительность»).
 *
 * - While [playing] nothing runs: no new snapshots are read and a calculation in flight is cancelled (its cached
 *   TMDB answers stay, so the next run is cheap).
 * - After playback the heavy part waits [graceMs] of quiet: the next episode usually starts within seconds, and a
 *   calculation in that gap would only be cancelled again. A snapshot marked [immediate] (a setting the user just
 *   changed) skips the grace but never runs during playback.
 * - The first calculation after launch waits [startDelayMs], so it does not compete with the first frames.
 * - The cheap local part ([local]: «seen» titles, availability of «Для вас») runs right after playback ends, so a
 *   title just watched leaves the row at once.
 *
 * [now]: a monotonic clock in milliseconds.
 */
internal class RecoScheduler<S>(
    private val playing: StateFlow<Boolean>,
    private val now: () -> Long,
    private val debounceMs: Long = 2_000,
    private val graceMs: Long = 30_000,
    private val startDelayMs: Long = 0,
) {
    private var playbackEndedAt: Long? = null

    @OptIn(FlowPreview::class, ExperimentalCoroutinesApi::class)
    suspend fun run(snapshots: Flow<S>, local: (S) -> Unit, immediate: (S) -> Boolean, heavy: suspend (S) -> Unit) = coroutineScope {
        launch {
            var was = playing.value
            playing.collect { now ->
                if (was && !now) playbackEndedAt = this@RecoScheduler.now()
                was = now
            }
        }
        var first = true
        playing.flatMapLatest { busy -> if (busy) emptyFlow() else snapshots }
            .onEach(local)
            .debounce(debounceMs)
            .collectLatest { snapshot ->
                if (first) { first = false; if (startDelayMs > 0) delay(startDelayMs) }
                awaitQuiet(if (immediate(snapshot)) 0 else graceMs)
                abortOnPlayback { heavy(snapshot) }
            }
    }

    /** Returns when nothing has been playing for [grace] ms (or ever). */
    private suspend fun awaitQuiet(grace: Long) {
        while (true) {
            playing.first { !it }
            val ended = playbackEndedAt
            val remaining = if (ended == null) 0 else ended + grace - now()
            if (remaining <= 0) return
            // Playback came back inside the grace: start over.
            if (withTimeoutOrNull(remaining) { playing.first { it } } == null) return
        }
    }

    /** [block] is cancelled when playback starts. A fresh snapshot after playback restarts the work. */
    private suspend fun abortOnPlayback(block: suspend () -> Unit) = coroutineScope {
        val work = launch { block() }
        val guard = launch { playing.first { it }; work.cancel() }
        work.join()
        guard.cancel()
    }
}
