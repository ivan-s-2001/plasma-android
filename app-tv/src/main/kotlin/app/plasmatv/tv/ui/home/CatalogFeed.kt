package app.plasmatv.tv.ui.home

import app.plasmatv.core.catalog.ReleaseWhenUnused
import app.plasmatv.core.model.media.CatalogEntryState
import app.plasmatv.core.model.media.CatalogSection
import app.plasmatv.core.model.media.Genre
import app.plasmatv.core.model.media.MediaSummary
import app.plasmatv.core.model.media.Page
import app.plasmatv.tv.data.home.FirstPageCache
import app.plasmatv.tv.ui.FocusHeld
import app.plasmatv.tv.ui.HomeRow
import app.plasmatv.tv.ui.LoadState
import app.plasmatv.tv.ui.RowTail
import app.plasmatv.tv.ui.catalog.PagedItems
import app.plasmatv.tv.ui.catalog.Pager
import app.plasmatv.tv.ui.catalog.CatalogVisibility
import app.plasmatv.tv.ui.catalog.FILTER_EMPTY_PAGE_LIMIT
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.takeWhile
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext

/**
 * Catalog rows of the home screen, each paged to the right on its own [Pager] (docs/18, 8.1):
 * one request per row in flight, a card once, a failed next page keeps what is loaded.
 * The screen only asks for the next page ([loadMore]) when focus nears the end of a row.
 *
 * The rows are known at once, their cards are not: the first [initialRows] load right away, the others when
 * focus comes within [ahead] rows of them ([approach]) and show a skeleton until then. At most [maxConcurrent]
 * list requests run together; [cancelPending] stops them when the screen is left.
 *
 * [cache] keeps the first page of each row on the device: a row starts with its stored page (no request when the page
 * is younger than [FRESH_PAGE_MS], a refresh in the background when it is older, nothing shown when it is older than
 * [USABLE_PAGE_MS]). A refresh that changes a row does not land while that row has the focus: it waits until the focus
 * leaves ([approach]), so the cards never move under the user's eyes.
 *
 * Rows keep every card they have loaded (the farthest page is the last one of TMDB). Memory is held by stopping instead of
 * cutting: when the rows together pass [maxCards], only the row with the focus asks for further pages ([loadMore]).
 *
 * Lives in the ViewModel's scope; [load] is the (cached) catalog request for one page of a section.
 */
class CatalogFeed(
    private val scope: CoroutineScope,
    private val initialRows: Int = INITIAL_ROWS,
    private val ahead: Int = ROWS_AHEAD,
    maxConcurrent: Int = MAX_CONCURRENT_REQUESTS,
    cache: FirstPageCache? = null,
    /** Cards of all rows together above which rows without the focus stop asking for further pages; nothing is cut ([loadMore]). */
    private val maxCards: Int = MAX_RETAINED_CARDS,
    private val nowMs: () -> Long = System::currentTimeMillis,
    load: (suspend (sectionId: String, page: Int) -> Page<MediaSummary>)? = null,
) {
    private val defaultSource = load?.let { FeedSource(cache, load = it) }

    private var visibility = CatalogVisibility()

    /** Apply a snapshot on entry, preserving provider pages and first-page cache independently. */
    internal fun setVisibility(next: CatalogVisibility) {
        if (visibility == next) return
        visibility = next
        entries.values.forEach { entry -> entry.present(entry.pager.state.value, force = false) }
    }

    private val permits = Semaphore(maxConcurrent)
    private val _rows = MutableStateFlow<List<HomeRow>>(emptyList())
    val rows: StateFlow<List<HomeRow>> = _rows.asStateFlow()

    private inner class Entry(val section: CatalogSection, var source: FeedSource) {
        val pager = Pager(scope, mergeAcrossSources = true)
        var watcher: Job? = null
        var startJob: Job? = null
        /** A retry of a failed page is running: its tile stays where it is (focus must not be lost). */
        @Volatile var retrying = false
        /** The first page has been asked for (and not cancelled since). */
        var started = false
        /** The first page was asked for at least once, even if leaving the screen cancelled it since: such a row has been seen coming, it keeps its place. */
        var asked = false

        /** The requests of one start: its source stays the same for every page, whatever the screen is configured with later. */
        private fun loaderOf(src: FeedSource): suspend (Int) -> Page<MediaSummary> = { page ->
            // The home screen is a reader that has nothing to gain from a request once it has left: the shared cache may stop it.
            val result = permits.withPermit { withContext(ReleaseWhenUnused) { src.load(section.id, page) } }
            // An answer of a source that has been replaced since is dropped, not stored and not shown.
            currentCoroutineContext().ensureActive()
            if (page == 1 && result.refreshError == null && result.partialError == null) src.cache?.let { scope.launch { try { it.write(section.id, result) } catch (e: Exception) { if (e is CancellationException) throw e } } }
            // A provider may ignore `page` (then every page is the first one): a page with nothing new is the end.
            // An expired copy proves nothing about the end: it stays a failed page with its retry, whatever cards it holds.
            if (page > 1 && result.refreshError == null && result.partialError == null && !pager.hasNew(result.items)) Page(emptyList(), page, page) else result
        }

        private fun observerOf(src: FeedSource): ((Int) -> Flow<CatalogEntryState<Page<MediaSummary>>>)? {
            val observe = src.observe ?: return null
            return { page ->
                flow {
                    permits.acquire()
                    var permitHeld = true
                    try {
                        observe(section.id, page).flowOn(ReleaseWhenUnused).collect { entry ->
                            currentCoroutineContext().ensureActive()
                            if (!entry.refreshing && permitHeld) {
                                permits.release()
                                permitHeld = false
                            }
                            val value = entry.value
                            if (page == 1 && !entry.refreshing && value != null && entry.refreshError == null && value.refreshError == null && value.partialError == null) {
                                src.cache?.let { scope.launch { try { it.write(section.id, value) } catch (e: Exception) { if (e is CancellationException) throw e } } }
                            }
                            val mapped = if (page > 1 && !entry.refreshing && value != null && entry.refreshError == null && value.refreshError == null && value.partialError == null && !pager.hasNew(value.items)) {
                                entry.copy(value = Page(emptyList(), page, page))
                            } else entry
                            emit(mapped)
                        }
                    } finally {
                        if (permitHeld) permits.release()
                    }
                }
            }
        }

        /** First page: from the device if it is there, then (if it is not fresh) from the network. Cards on screen stay until it lands. */
        fun start(invalidate: Boolean = false) {
            started = true
            asked = true
            retrying = false
            startJob?.cancel()
            val keep = pager.state.value.items.isNotEmpty()
            val src = source
            if (invalidate) src.invalidate?.invoke(section.id, 1)
            val observer = observerOf(src)
            val loader = loaderOf(src)
            val cache = src.cache
            if (cache == null || keep) {
                if (observer != null) pager.resetObserved(keep, observer) else pager.reset(keep, loader)
                return
            }
            startJob = scope.launch {
                val stored = try { cache.read(section.id) } catch (e: Exception) { if (e is CancellationException) throw e; null }
                val age = stored?.let { nowMs() - it.savedAtMs }
                when {
                    stored == null || stored.items.isEmpty() || age!! !in 0..USABLE_PAGE_MS ->
                        if (observer != null) pager.resetObserved(false, observer) else pager.reset(false, loader)
                    age < FRESH_PAGE_MS ->
                        if (observer != null) pager.seedObserved(stored.items, stored.totalPages > 1, observer) else pager.seed(stored.items, stored.totalPages > 1, loader)
                    else -> {
                        if (observer != null) {
                            pager.seedObserved(stored.items, stored.totalPages > 1, observer)
                            pager.resetObserved(true, observer)
                        } else {
                            pager.seed(stored.items, stored.totalPages > 1, loader)
                            pager.reset(true, loader)
                        }
                    }
                }
            }
        }

        fun watch() {
            watcher = scope.launch {
                pager.state.collect { state ->
                    val fromRetry = retrying
                    if (!state.loading) retrying = false
                    present(state, force = fromRetry)
                }
            }
        }

        fun present(state: PagedItems, force: Boolean) {
            val filtered = visibility.apply(state.items)
            val skippedAll = state.items.isNotEmpty() && filtered.isEmpty()
            val scanFurther = skippedAll && state.page >= 1 && state.page < FILTER_EMPTY_PAGE_LIMIT &&
                state.hasMore && state.error == null && !state.stale
            val row = state.copy(items = filtered,
                cachedPageStart = state.cachedPageStart?.let { start -> state.items.take(start).count(visibility::shows) })
                .toRow(section, retrying, waiting = !started)
            // A hidden first page must not be mistaken for the provider's end. Keep the shelf's
            // placeholder while scanning a bounded number of pages, under the usual semaphore.
            val shown = when {
                skippedAll && state.error != null -> row.copy(state = LoadState.Failed(state.error), hideWhenEmpty = false)
                scanFurther -> row.copy(state = LoadState.Loading)
                else -> row
            }
            focusHeld.submit(section.id, shown, force = force,
                changes = replacesShownCards(_rows.value.firstOrNull { it.section.id == section.id }, shown))
            if (scanFurther && !state.loading && !left && started) loadMore(section.id)
            if (shown.isEmptyFeedRow()) advance()
        }

        fun isEmptyRow() = _rows.value.firstOrNull { it.section.id == section.id }?.isEmptyFeedRow() == true

        fun stop() {
            startJob?.cancel()
            watcher?.cancel()
            pager.clear()
        }
    }

    /**
     * A refresh that changes the cards under the focus waits until the focus leaves that row
     * ([FocusHeld]); rows without the focus land at once.
     */
    private val focusHeld = FocusHeld<HomeRow>(land = ::publish)

    /**
     * The screen was left ([cancelPending]) and has not come back ([approach]). Nothing starts a request meanwhile: not an
     * answer seen late by a row watcher ([advance]), not a configuration that arrives late ([configure]). Cancelling the
     * requests that run is not enough, the watchers live on in the ViewModel's scope and would start the next row.
     */
    private var left = false

    private val entries = LinkedHashMap<String, Entry>()

    /**
     * Sets the rows in [sections] order and starts the first page of each. [keepRows]: the cards of rows that
     * were already shown stay until their first page arrives again (reload), no empty flash.
     */
    fun configure(
        sections: List<CatalogSection>,
        keepRows: Boolean,
        ordering: GenreOrdering? = null,
        source: FeedSource? = defaultSource,
        invalidate: Boolean = false,
    ) {
        // Clearing the rows asks nothing: a catalog that is not configured has no source, and still must be able to say so.
        if (sections.isNotEmpty()) checkNotNull(source) { "no source to load the rows from" }
        orderJob?.cancel()
        orderJob = null
        orderSections = null
        val previous = entries.toMap()
        entries.clear()
        previous.forEach { (id, entry) -> if (!keepRows || sections.none { it.id == id }) entry.stop() }
        sections.forEach { section ->
            entries[section.id] = previous[section.id]?.takeIf { keepRows }?.also { it.source = source!! } ?: Entry(section, source!!)
        }
        _rows.value = sections.map { section ->
            _rows.value.firstOrNull { it.section.id == section.id }?.takeIf { keepRows } ?: HomeRow(section, LoadState.Loading)
        }
        entries.values.forEach { entry -> if (entry.watcher == null) entry.watch() }
        // A reload refreshes the rows that were asked for; the others still wait for the focus.
        // A screen that is left starts nothing: the rows that would start now are asked for again by [approach].
        entries.values.forEachIndexed { index, entry ->
            if (index < initialRows || (keepRows && entry.started)) { if (left) entry.started = false else entry.start(invalidate = invalidate) }
        }
        // The cards do not wait for the genre list: it only decides where the genre rows stand, and only while none of them was asked for.
        orderSections = sections.takeIf { ordering != null && it.any { s -> s.genreId != null } }
        this.ordering = ordering
        orderInterrupted = left
        if (!left) startOrdering()
    }

    /** New actor rows arrive without resetting any existing pager or moving focus. */
    fun appendSections(sections: List<CatalogSection>, source: FeedSource) {
        if (entries.isEmpty() || entries.values.first().source !== source) return
        val added = sections.filter { it.id !in entries }.distinctBy { it.id }
        if (added.isEmpty()) return
        val newEntries = added.map { section -> Entry(section, source).also { entries[section.id] = it } }
        _rows.update { rows -> rows + added.map { HomeRow(it, LoadState.Loading) } }
        newEntries.forEach { it.watch() }
        advance()
    }

    private var orderSections: List<CatalogSection>? = null
    private var ordering: GenreOrdering? = null
    /** The screen was left while the genres were being asked for: coming back asks again. */
    private var orderInterrupted = false

    private fun startOrdering() {
        val sections = orderSections ?: return
        val ordering = ordering ?: return
        orderInterrupted = false
        orderJob?.cancel()
        orderJob = scope.launch {
            // A reader the shared cache may stop: nobody needs the genres of a screen that has been left.
            val genres = try { withContext(ReleaseWhenUnused) { ordering.genres() } } catch (e: Exception) { if (e is CancellationException) throw e; return@launch }
            // As long as a genre row is left that was not asked for: a taste restored late still orders those rows.
            ordering.taste.takeWhile { sections.any { s -> s.genreId != null && entries[s.id]?.asked != true } }
                .collect { reorder(orderGenreSections(sections, genres, it)) }
        }
    }

    private var orderJob: Job? = null

    /**
     * Puts the genre rows in the order of [ordered] (the same sections in another order) as far as that moves nothing the
     * user may have seen: a genre row that was asked for, or that stands at or above the focused row, keeps its place; the
     * genre rows that were not asked for and are below the focus take the remaining places in the order of [ordered].
     */
    fun reorder(ordered: List<CatalogSection>) {
        val current = entries.keys.toList()
        val wanted = ordered.map { it.id }
        if (wanted == current || !current.containsAll(wanted) || wanted.distinct().size != wanted.size) return
        val focusIndex = current.indexOf(focusHeld.focused)
        val places = current.indices.filter { i ->
            val entry = entries.getValue(current[i])
            i > focusIndex && entry.section.genreId != null && !entry.asked
        }
        if (places.size < 2) return
        val movable = places.mapTo(HashSet()) { current[it] }
        val order = wanted.filter { it in movable }
        val result = current.toMutableList()
        places.forEachIndexed { k, place -> result[place] = order[k] }
        if (result == current) return
        val byId = entries.toMap()
        entries.clear()
        result.forEach { entries[it] = byId.getValue(it) }
        _rows.update { rows -> val shown = rows.associateBy { it.section.id }; result.map { shown.getValue(it) } }
    }

    /**
     * Focus is in the row [sectionId] (null or a row of another source: none): starts the [ahead] rows after it that
     * were not asked for yet, and the first [initialRows] if they were cancelled. Rows start in screen order.
     */
    fun approach(sectionId: String?) {
        val returning = left
        left = false
        focusHeld.focus(sectionId)
        if (orderInterrupted) startOrdering()
        if (returning && visibility.active) entries.values.filter { it.started }.forEach { entry ->
            val state = entry.pager.state.value
            if (state.items.isNotEmpty() && visibility.apply(state.items).isEmpty()) entry.present(state, force = false)
        }
        advance()
    }

    /**
     * Starts what the focus ([focused]) is near: the first [initialRows] rows and the [ahead] rows after the focused one.
     * A row that was loaded without a card is hidden by the screen, so it does not count as a row ahead: the rows after it
     * start in its place. Runs again when such a row appears, because the focus does not move then.
     */
    private fun advance() {
        if (left) return
        val list = entries.values.toList()
        list.take(initialRows).forEach { if (!it.started) it.start() }
        val index = list.indexOfFirst { it.section.id == focusHeld.focused }
        // The focused row whose refresh was postponed (a reload that came while the screen was left) takes it before it pages on.
        list.getOrNull(index)?.let { if (!it.started && it.pager.state.value.items.isNotEmpty()) it.start() }
        // No focus in the feed (nothing to focus yet, or a row of the screen above it): the rows count from the top, so that
        // [initialRows] rows with cards come first even when the rows at the top came back empty and there is no card to focus.
        val (candidates, limit) = if (index < 0) list to initialRows else list.drop(index + 1) to ahead
        var counted = 0
        for (entry in candidates) {
            if (counted >= limit) break
            if (entry.isEmptyRow()) continue
            if (!entry.started) entry.start()
            counted++
        }
    }

    /**
     * The screen is left: requests that run stop and their rows are asked for again by [approach] (first pages) or
     * by the end of the row (next pages). The cached provider keeps its own answers for the others.
     */
    fun cancelPending() {
        left = true
        if (orderJob?.isActive == true) { orderJob?.cancel(); orderInterrupted = true }
        entries.values.forEach { entry ->
            // The read of the device is a start in progress too: it would ask the network as soon as it ends.
            val reading = entry.startJob?.isActive == true
            entry.startJob?.cancel()
            if (reading) { entry.started = false; return@forEach }
            if (!entry.pager.state.value.loading) return@forEach
            val before = entry.pager.state.value
            entry.pager.cancel()
            // The first page, or the refresh of a stored one: asked for again when the row is approached.
            if (before.page == 0 || before.stale) entry.started = false
        }
    }

    /** The next page of [sectionId]; nothing while one is in flight, after the last page or for a row that is not here. */
    fun loadMore(sectionId: String) {
        // Memory budget (docs/27): over it, only the row with the focus goes on; the others keep what they have and
        // ask again once the focus is in them. Rows are never cut: a card the user has seen stays where it was.
        if (sectionId != focusHeld.focused && retainedCards() > maxCards) return
        val entry = entries[sectionId] ?: return
        // A row with cards whose first page is to be asked for again pages on only after that, from the new source.
        if (!entry.started && entry.pager.state.value.items.isNotEmpty()) return
        entry.pager.loadMore()
    }

    private fun retainedCards() = entries.values.sumOf { it.pager.state.value.items.size }

    /** Same request as [loadMore], issued from the retry tile: the tile stays until the page is there or failed again. */
    fun retryMore(sectionId: String) {
        val entry = entries[sectionId] ?: return
        val state = entry.pager.state.value
        if (state.loading || !state.hasMore) return
        entry.retrying = true
        entry.source.invalidate?.invoke(sectionId, state.page + 1)
        entry.pager.loadMore()
    }

    private fun publish(sectionId: String, row: HomeRow) {
        _rows.update { rows -> rows.map { if (it.section.id == sectionId) row else it } }
    }

    private fun PagedItems.toRow(section: CatalogSection, retrying: Boolean, waiting: Boolean): HomeRow {
        // Items shown from an expired cache page, or kept while a reload failed: one notice for the screen.
        // A next page from an expired copy is not a notice for the screen: its row asks to retry that page.
        val tailStale = page >= 1 && cachedPageStart != null
        val expired = error != null && !tailStale && (cachedPageStart != null || page == 0) && items.isNotEmpty()
        val shown = items.isNotEmpty() || page >= 1 || cachedPageStart != null
        val state = when {
            shown -> LoadState.Content(items)
            error != null -> LoadState.Failed(error)
            else -> LoadState.Loading
        }
        val paging = page >= 1 && !this.stale
        return HomeRow(section, state, hideWhenEmpty = true, waiting = waiting,
            refreshError = error.takeIf { expired },
            tail = RowTail(page = page, hasMore = paging && hasMore, loadingMore = paging && loading,
                moreError = error.takeIf { paging }, retrying = paging && retrying && loading, staleFrom = cachedPageStart.takeIf { paging }))
    }
}

/**
 * Where the rows of one configuration come from: [load] asks the catalog of one language (and adapter, credential), [cache]
 * keeps its first pages under keys of that same language. Taken once when the rows are configured, so a request, the read
 * before it and the write after it can never belong to different settings.
 */
class FeedSource(
    val cache: FirstPageCache?,
    val observe: ((sectionId: String, page: Int) -> Flow<CatalogEntryState<Page<MediaSummary>>>)? = null,
    val invalidate: ((sectionId: String, page: Int) -> Unit)? = null,
    val load: suspend (sectionId: String, page: Int) -> Page<MediaSummary>,
)

/**
 * What decides the place of the genre rows: the names of the genres (loaded on their own, may take long or fail) and the
 * taste of the profile (a flow: the stored result of the profile may be read after the names came, and the order follows
 * it as long as no genre row was asked for).
 */
class GenreOrdering(val genres: suspend () -> List<Genre>, val taste: Flow<Map<String, Double>>)

/** A stored first page younger than this is shown as it is: the same hour the catalog keeps a list in memory. */
const val FRESH_PAGE_MS = 60L * 60 * 1000
/**
 * A stored first page older than [FRESH_PAGE_MS] is shown at once and refreshed behind it, up to this age. A week:
 * «В тренде за неделю» is a seven-day window, so after that the list is another list and no card of it is worth showing.
 */
const val USABLE_PAGE_MS = 7L * 24 * 60 * 60 * 1000

/**
 * Cards of all rows together after which the rows without the focus stop paging: 12 MiB at 1.5 KiB a card (REV-A58-2,
 * a JVM heap measurement of 2026-12-14: 1.42 KiB for the summary with its id in the set of seen ids + 0.12 KiB for the
 * displayed copy; ART on the TV was not measured). It is a threshold of further loading, not a cap: the row with the
 * focus goes on to the last page of TMDB (500 pages), the rows hold every card loaded. See docs/27.
 */
const val MAX_RETAINED_CARDS = 8 * 1024

/** Rows whose cards are requested before the user comes near them. */
const val INITIAL_ROWS = 4
/** Rows after the focused one that are requested ahead of the focus. */
const val ROWS_AHEAD = 2
const val MAX_CONCURRENT_REQUESTS = 3

/** How many cards before the end of a row the next page is asked for: about one screen (6–7 cards fit). */
const val ROW_PRELOAD_AHEAD = 6

/** Focus has come near the end of a row of [total] cards ([lastVisible] is the index of the last shown one, -1: none yet). */
fun nearRowEnd(lastVisible: Int, total: Int, ahead: Int = ROW_PRELOAD_AHEAD): Boolean =
    total > 0 && lastVisible >= total - ahead

/**
 * What the next-page wait of a row depends on: it is a one-shot wait for the end of the row, so it must start again whenever
 * the answer of [CatalogFeed.loadMore] may have changed. Over the card budget a row without the focus is refused, and the
 * row that gets the focus with the same cards and page is asked again only because [focusHere] is part of this key.
 */
data class RowPagingKey(val sectionId: String, val total: Int, val page: Int, val focusHere: Boolean)
