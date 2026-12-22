package app.plasmatv.tv.data

import app.plasmatv.core.catalog.CatalogAdapters
import app.plasmatv.tv.data.recommendations.RecoStore
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Single point that clears every catalog/language-dependent cache on catalog configuration change
 * (language, proxy, key, catalog adapter) without touching user profile data (history, favorites,
 * watch progress, or language-independent collection IDs).
 *
 * Reuses existing mechanisms:
 * - [CatalogAdapters.reset] -> [app.plasmatv.core.catalog.CachingCatalogProvider.invalidateAll]
 *   (clears in-memory catalog entries, cancels in-flight loads, drops provider instances with in-memory genres)
 * - [catalogStore] -> clears persistent `HomePageCache` ("home-page:*") and `RoomGenreStore` ("genres:*")
 * - [clearProfileCaches] -> clears active profile's `SeriesAiringCache` ("airing:*") and
 *   `RecommendationsRepository` (`known`, `stored`, `_latest`, `result`, `related:*`).
 */
internal class CatalogCacheReset<Config>(
    private val catalogs: CatalogAdapters<Config>,
    private val catalogStore: RecoStore,
    private val clearProfileCaches: suspend () -> Unit,
) {
    private val mutex = Mutex()
    private val _revision = AtomicLong(0L)
    private val _revisions = MutableStateFlow(0L)
    private var lastScope: Pair<Any?, Any>? = null

    /** Monotonically incremented on every reset; readers compare against their start revision. */
    val revision: Long get() = _revision.get()
    val revisions = _revisions.asStateFlow()

    /**
     * Records [config] for [profileScope]. When [profileScope] is unchanged and [config] changed
     * (language, proxy, key, adapter), clears all catalog/language-dependent caches and returns true.
     * Initial observation or profile switch only updates the baseline without wiping another profile's store.
     */
    suspend fun onConfiguration(profileScope: Any?, config: Any): Boolean = mutex.withLock {
        val prev = lastScope
        lastScope = profileScope to config
        if (prev != null && prev.first == profileScope && prev.second != config) {
            resetLocked()
            true
        } else {
            false
        }
    }

    /** Serialize snapshot writeback with cache reset to avoid a late result repopulating the cleared store. */
    suspend fun writeIfCurrent(expectedRevision: Long, write: suspend () -> Unit) = mutex.withLock {
        if (revision == expectedRevision) write()
    }

    private suspend fun resetLocked() {
        val revision = _revision.incrementAndGet()
        catalogs.reset()
        _revisions.value = revision
        catalogStore.clear()
        clearProfileCaches()
    }
}
