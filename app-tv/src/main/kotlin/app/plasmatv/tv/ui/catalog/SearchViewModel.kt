package app.plasmatv.tv.ui.catalog

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.plasmatv.core.model.media.CatalogEntryState
import app.plasmatv.core.model.media.MediaSummary
import app.plasmatv.core.model.media.Page
import app.plasmatv.tv.data.AppSettings
import app.plasmatv.tv.di.AppContainer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

class SearchViewModel internal constructor(
    settings: Flow<AppSettings>,
    private val configurationOf: (AppSettings) -> Pair<String, String>,
    private val catalogOf: (AppSettings) -> suspend (String, Int) -> Page<MediaSummary>,
    private val updateHistory: suspend ((List<String>) -> List<String>) -> Unit,
    private val observeCatalogOf: ((AppSettings) -> (String, Int) -> Flow<CatalogEntryState<Page<MediaSummary>>>)? = null,
    private val invalidateCatalogOf: ((AppSettings) -> (String, Int) -> Unit)? = null,
) : ViewModel() {
    constructor(container: AppContainer) : this(
        container.settings.settings,
        container::catalogConfiguration,
        { settings ->
            val catalog = container.catalog(settings)
            val load: suspend (String, Int) -> Page<MediaSummary> = { query, page ->
                if (query.isEmpty()) catalog.searchSuggestions(page) else catalog.search(query, page)
            }
            load
        },
        container.settings::updateRecentSearches,
        observeCatalogOf = { settings ->
            val catalog = container.catalog(settings)
            val obs: (String, Int) -> Flow<CatalogEntryState<Page<MediaSummary>>> = { query, page ->
                if (query.isEmpty()) catalog.observeSearchSuggestions(page) else catalog.observeSearch(query, page)
            }
            obs
        },
        invalidateCatalogOf = { settings ->
            val catalog = container.catalog(settings)
            val inv: (String, Int) -> Unit = { query, page ->
                if (query.isEmpty()) catalog.invalidateSearchSuggestions(page) else catalog.invalidateSearch(query, page)
            }
            inv
        },
    ) { container.cancelWithProfile(checkNotNull(viewModelScope.coroutineContext[Job])) }

    private val _query = MutableStateFlow("")
    val query = _query.asStateFlow()
    private val _resultsQuery = MutableStateFlow<String?>(null)
    val resultsQuery = _resultsQuery.asStateFlow()
    val pager = Pager(viewModelScope, mergeAcrossSources = true)
    val recents = combine(query, settings.map { it.recentSearches }.distinctUntilChanged()) { text, history ->
        if (text.isEmpty()) normalizeRecents(history) else emptyList()
    }.distinctUntilChanged()

    private var searchJob: Job? = null
    private var historyJob: Job? = null
    private val historyWrites = Mutex()
    private var loadPage: (suspend (String, Int) -> Page<MediaSummary>)? = null
    private var observePage: ((String, Int) -> Flow<CatalogEntryState<Page<MediaSummary>>>)? = null
    private var invalidatePage: ((String, Int) -> Unit)? = null
    private var configuration: Pair<String, String>? = null
    /** The title opened from this screen, consumed when focus is restored on return. */
    var openedId by mutableStateOf<String?>(null)
    private var staleQuery: String? = null

    fun configure(settings: AppSettings) {
        val next = configurationOf(settings)
        if (next == configuration) return
        configuration = next
        loadPage = catalogOf(settings)
        observePage = observeCatalogOf?.invoke(settings)
        invalidatePage = invalidateCatalogOf?.invoke(settings)
        searchJob?.cancel()
        search(_query.value.trim())
    }

    /** Live input is debounced. Voice, history, layout correction and IME submission can search immediately. */
    fun setQuery(text: String, now: Boolean = false) {
        val clean = text.take(100)
        val previous = _query.value
        _query.value = clean
        if (clean != previous) {
            historyJob?.cancel()
            val term = clean.trim()
            historyJob = if (term.isEmpty()) null else viewModelScope.launch {
                delay(2_000)
                record(term)
            }
        }
        if (clean == previous && !now) return
        searchJob?.cancel()
        val term = clean.trim()
        if (term == _resultsQuery.value) return
        if (now) search(term)
        else searchJob = viewModelScope.launch {
            delay(400)
            if (term != _resultsQuery.value) search(term)
        }
    }

    fun submit() = setQuery(_query.value, now = true)

    fun recordResult(id: String) {
        openedId = id
        // While a new query is pending the visible cards can still belong to the previous one.
        val term = (if (pager.state.value.stale) staleQuery else _resultsQuery.value) ?: return
        if (term.isEmpty()) return
        if (term == _query.value.trim()) historyJob?.cancel()
        viewModelScope.launch { record(term) }
    }

    fun clearRecents() {
        historyJob?.cancel()
        viewModelScope.launch { writeHistory { emptyList() } }
    }

    fun retry() {
        val paged = pager.state.value
        val term = _query.value.trim()
        val restart = term != _resultsQuery.value || (paged.page == 0 && paged.cachedPageStart == null)
        val nextPage = if (restart) 1 else paged.page + 1
        invalidatePage?.invoke(term, nextPage)
        if (restart) search(term)
        else pager.loadMore()
    }

    private fun search(term: String) {
        val observe = observePage
        val load = loadPage
        if (observe == null && load == null) return
        if (!pager.state.value.stale) staleQuery = _resultsQuery.value
        if (observe != null) {
            pager.resetObserved(keepItems = true) { page -> observe(term, page) }
        } else {
            pager.reset(keepItems = true) { page -> load!!(term, page) }
        }
        _resultsQuery.value = term
    }

    private suspend fun record(term: String) = writeHistory { normalizeRecents(listOf(term) + it) }

    private suspend fun writeHistory(update: (List<String>) -> List<String>) {
        try {
            historyWrites.withLock { updateHistory(update) }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // Local history is optional for a successful search.
        }
    }
}

private fun normalizeRecents(items: List<String>): List<String> = items.asSequence()
    .map(String::trim)
    .filter(String::isNotEmpty)
    .distinctBy { it.lowercase() }
    .take(8)
    .toList()

private const val RU_KEYS = "йцукенгшщзфывапролдячсмить"
private const val EN_KEYS = "qwertyuiopasdfghjklzxcvbnm"

/**
 * The same keys in the other layout, or null when the result would not be a plain query: only letters of
 * one alphabet (and spaces, digits) are switched, keys that map to punctuation make the guess unreliable.
 */
internal fun switchLayout(query: String): String? {
    if (query.length < 3 || query.none { it.isLetter() }) return null
    val lower = query.lowercase()
    val cyrillic = lower.all { it in RU_KEYS || it == ' ' || it.isDigit() }
    val latin = lower.all { it in EN_KEYS || it == ' ' || it.isDigit() }
    return when {
        cyrillic -> lower.map { c -> RU_KEYS.indexOf(c).takeIf { it >= 0 }?.let { EN_KEYS[it] } ?: c }.joinToString("")
        latin -> lower.map { c -> EN_KEYS.indexOf(c).takeIf { it >= 0 }?.let { RU_KEYS[it] } ?: c }.joinToString("")
        else -> null
    }
}
