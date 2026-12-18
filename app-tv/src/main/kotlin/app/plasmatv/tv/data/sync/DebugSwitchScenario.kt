package app.plasmatv.tv.data.sync

import app.plasmatv.core.sync.SyncError
import app.plasmatv.core.sync.SyncFailure
import kotlinx.coroutines.delay

/**
 * Debug-only (SYNC-EMU): scenarios that bring the 8b window into each state on the emulator without
 * a real cloud. The launch extra `plasmatv.debug.switch_scenario` is `<routes>[/<failure>]`: routes
 * `gd`, `od`, `yd`, `plasma` joined by `+`, or `all`; failure `storage`, `offline` or `server-old`
 * (the old Plasma Sync server refuses the new group). The caller gates on `BuildConfig.DEBUG`, so a
 * release build never reads the extra. The scenario feeds the real [DatasetSwitchPrompt].
 */
internal object DebugSwitchScenario {
    /** Debug preferences holding the pending scenario: a killed process finds the question again. */
    const val PREFS = "plasmatv_debug"
    const val PREF_KEY = "switch_scenario"

    enum class Failure { NONE, STORAGE, OFFLINE, SERVER_OLD, LOADING, AUTH_LOADING, AUTH_ERROR }

    /** One launch of a scenario. Deliberately not a data class: a StateFlow drops an equal value, and the
     *  same scenario launched again after it was answered has to ask again. */
    class Injection(val spec: Spec)

    data class Spec(val routes: List<String>, val failure: Failure)

    private val all = listOf("gd", "od", "yd", "plasma")
    /** Real provider ids, so the window words the names like it does for the real routes. */
    private val routeKeys = mapOf("gd" to "google", "od" to "onedrive", "yd" to "yandex", "plasma" to "plasma-sync")
    private val failures = mapOf("storage" to Failure.STORAGE, "offline" to Failure.OFFLINE,
        "server-old" to Failure.SERVER_OLD, "loading" to Failure.LOADING, "auth-loading" to Failure.AUTH_LOADING,
        "auth-error" to Failure.AUTH_ERROR)

    fun parse(raw: String?): Spec? {
        if (raw.isNullOrBlank()) return null
        val parts = raw.split('/')
        if (parts.size > 2) return null
        val routes = if (parts[0] == "all") all else parts[0].split('+').takeIf { list -> list.all { it in all } }
        val failure = if (parts.size == 2) failures[parts[1]] ?: return null else Failure.NONE
        return routes?.let { Spec(it, failure) }
    }

    /** One waiting route per scenario route, all in one group (one answer applies to all). The first
     *  route is the one the window asks about; [Failure.SERVER_OLD] fails only the Plasma Sync route. */
    fun waitings(spec: Spec, titles: Map<String, String>, applied: () -> Unit): List<DatasetSwitchPrompt.Waiting> =
        spec.routes.sortedBy { if (spec.failure == Failure.SERVER_OLD && it == "plasma") 0 else 1 }.map { route ->
            DatasetSwitchPrompt.Waiting(routeKeys.getValue(route), titles.getValue(route), "debug-group",
                SyncError.AUTHORIZATION.takeIf { spec.failure == Failure.AUTH_LOADING || spec.failure == Failure.AUTH_ERROR }) {
                if (spec.failure == Failure.LOADING) delay(60_000)
                val reason = when (spec.failure) {
                    Failure.NONE -> null
                    Failure.STORAGE -> SyncError.STORAGE
                    Failure.OFFLINE -> SyncError.OFFLINE
                    Failure.SERVER_OLD -> SyncError.GENERATION_CONFLICT.takeIf { route == "plasma" }
                    Failure.LOADING -> null
                    Failure.AUTH_LOADING, Failure.AUTH_ERROR -> null
                }
                if (reason != null) throw SyncFailure(reason)
                applied()
            }
        }
}
