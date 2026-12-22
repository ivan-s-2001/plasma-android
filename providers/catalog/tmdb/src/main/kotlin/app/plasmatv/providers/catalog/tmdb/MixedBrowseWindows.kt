package app.plasmatv.providers.catalog.tmdb

import app.plasmatv.core.model.media.*
import java.time.Clock
import java.time.LocalDate
import kotlinx.coroutines.async
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * An explicit rating/newest sort interleaves adjacent provider pages before emitting them, without
 * ever resorting an already visible grid. It needs no per-title calls and at most two logical
 * pages in flight. One small bounded LRU preserves the same page boundaries when navigating.
 * Provider ranking isn't a shared global ordering (KP has only a year on many list cards), so
 * this deliberately doesn't promise a globally sorted catalog.
 */
internal class MixedBrowseWindows(private val clock: Clock) {
    private data class Key(val filter: CatalogFilter, val first: Int)
    private data class Window(val first: Page<MediaSummary>, val second: Page<MediaSummary>?, val expires: Long)
    private val lock = Mutex()
    private val windows = LinkedHashMap<Key, Window>(8, 0.75f, true)

    suspend fun page(filter: CatalogFilter, page: Int, load: suspend (Int) -> Page<MediaSummary>): Page<MediaSummary> {
        val firstNumber = ((page.coerceAtLeast(1) - 1) / 2) * 2 + 1
        val key = Key(filter, firstNumber)
        // Avoid holding the lock across network I/O; cache's per-key sharing bounds duplicate requests.
        lock.withLock {
            windows[key]?.takeIf { clock.millis() < it.expires }?.let { window ->
                if (page == firstNumber) return window.first
                window.second?.let { return it }
            }
        }
        // If a second page is requested without a retained first-half boundary, preserve the
        // earlier page's positions rather than guessing a new boundary from changed API data.
        if (page != firstNumber) return load(page)
        return supervisorScope {
            val first = async { load(firstNumber) }
            val second = async {
                try { load(firstNumber + 1) } catch (_: CatalogException) { null }
            }
            val a = first.await()
            if (!a.hasMore) { second.cancel(); return@supervisorScope a }
            val b = withTimeoutOrNull(1_200L) { second.await() }
            if (b == null) { second.cancel(); return@supervisorScope a }
            val ordered = sortMixed(mergeSearchResults(a.items, b.items), filter.sort)
            // Preserve a nonempty first page. Avoid claiming an empty second page ends the provider
            // when the second source failed; partial metadata survives on both segments.
            val split = (ordered.size + 1) / 2
            val last = maxOf(a.totalPages, b.totalPages)
            val error = a.partialError ?: b.partialError ?: a.refreshError ?: b.refreshError
            val p1 = Page(ordered.take(split), firstNumber, last, partialError = error)
            val p2 = Page(ordered.drop(split), firstNumber + 1, last, partialError = error)
            // A wholly empty second segment cannot be used as evidence that all later pages ended.
            if (p2.items.isEmpty() && p2.hasMore) return@supervisorScope a
            val window = Window(p1, p2, clock.millis() + if (error == null) 3_600_000L else 30_000L)
            lock.withLock {
                windows[key] = window
                while (windows.size > 6) windows.remove(windows.keys.first())
            }
            p1
        }
    }
}

internal fun sortMixed(items: List<MediaSummary>, sort: CatalogSort?): List<MediaSummary> = when (sort) {
    CatalogSort.RATING -> items.sortedWith(compareByDescending<MediaSummary> { it.rating?.value ?: 0.0 }
        .thenByDescending { it.rating?.votes ?: 0 })
    CatalogSort.NEWEST -> items.sortedWith(compareByDescending<MediaSummary> { it.year ?: Int.MIN_VALUE }
        .thenByDescending { it.releaseDate ?: LocalDate.MIN })
    else -> items
}
