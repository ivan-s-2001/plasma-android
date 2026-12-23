package app.plasmatv.core.sync

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

/**
 * Freshness of data for the current profile (owner decision 2026-12-16, research
 * startup-sync-freshness-2026-12.md §1): one source for every screen, derived from the existing
 * exchange statuses, without a second scheduler and without fixed exchange timeouts.
 */
enum class SyncFreshness {
    /** The first exchange on the enabled routes has not completed yet. */
    CatchingUp,
    /** Every enabled route completed its exchange successfully (or there are no enabled routes). */
    Fresh,
    /** At least one route completed with an error, or there is no network. */
    Failed,
}

/**
 * Absence from which a return to the foreground counts as «long» (DS 7.8, research §1): while the
 * process is alive the periodic exchange runs every 60 s, so the data stays fresh; after a longer
 * absence another TV could have written new history, so the return re-arms «догоняем» until the
 * first exchange on the enabled routes completes. 30 minutes — the length of a typical viewing
 * evening on another TV; shorter returns keep the data as Fresh without the indicator.
 */
const val FOREGROUND_STALE_MS = 30L * 60 * 1000

/**
 * Derives [SyncFreshness] from [SyncRuntime.status], [SyncRuntime.networkAvailable] and
 * [SyncRuntime.foregroundAt]. A route counts while its phase is not DISABLED. Catching up is armed
 * by the first enabled route (process start), by the appearance of the network and by a foreground
 * return after [FOREGROUND_STALE_MS]; it ends when every enabled route shows a success at or after
 * the arming time ([ProviderStatus.lastSuccessMs]) or as soon as any route shows an error.
 */
class SyncFreshnessTracker(
    scope: CoroutineScope,
    status: Flow<Map<String, ProviderStatus>>,
    network: Flow<Boolean>,
    foregroundAt: Flow<Long?>,
    private val clock: () -> Long = System::currentTimeMillis,
    private val foregroundStaleMs: Long = FOREGROUND_STALE_MS,
) {
    // Until the first statuses arrive the data is not known to be fresh: a history-derived section must
    // not flash its stale content and then switch to «Обновляем данные…» (no routes → Fresh on the first emission).
    private val mutable = MutableStateFlow(SyncFreshness.CatchingUp)
    val state: StateFlow<SyncFreshness> = mutable.asStateFlow()

    /** Arming time of the current «догоняем» window; null when no catch-up is owed. */
    @Volatile private var catchUpSince: Long? = null
    private var prevEnabled = false
    private var prevNetwork = true
    private var prevForeground: Long? = null

    init {
        scope.launch {
            combine(status, network, foregroundAt) { s, net, fg -> Triple(s, net, fg) }.collect { (s, net, fg) ->
                val now = clock()
                val enabled = s.filterValues { it.phase != ProviderPhase.DISABLED }
                val hasEnabled = enabled.isNotEmpty()
                if (hasEnabled && !prevEnabled) catchUpSince = now
                if (net && !prevNetwork && hasEnabled) catchUpSince = now
                val prevFg = prevForeground
                if (fg != null && prevFg != null && fg - prevFg >= foregroundStaleMs && hasEnabled)
                    catchUpSince = now
                prevEnabled = hasEnabled; prevNetwork = net; prevForeground = fg
                val since = catchUpSince
                mutable.value = when {
                    !hasEnabled -> SyncFreshness.Fresh
                    !net -> SyncFreshness.Failed
                    since != null -> when {
                        // An error counts when it came from an attempt of this catch-up, or when the route will
                        // not retry by itself (paused, e.g. sign-in needed). A transient error restored from an
                        // earlier session (offline, retry scheduled) does not cancel «догоняем».
                        enabled.values.any { it.error != null &&
                            ((it.lastAttemptMs ?: Long.MIN_VALUE) >= since || it.phase == ProviderPhase.PAUSED) } -> SyncFreshness.Failed
                        enabled.values.all { it.error == null && it.lastSuccessMs != null && it.lastSuccessMs >= since } ->
                            SyncFreshness.Fresh.also { catchUpSince = null }
                        else -> SyncFreshness.CatchingUp
                    }
                    else -> if (enabled.values.any { it.error != null }) SyncFreshness.Failed else SyncFreshness.Fresh
                }
            }
        }
    }
}