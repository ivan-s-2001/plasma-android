package app.plasmatv.tv.ui.catalog

import androidx.annotation.StringRes
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.plasmatv.core.model.media.*
import app.plasmatv.tv.R
import app.plasmatv.tv.data.AppSettings
import app.plasmatv.tv.data.recommendations.ForYouPart
import app.plasmatv.tv.di.AppContainer
import app.plasmatv.tv.ui.LoadState
import app.plasmatv.tv.ui.UserMessage
import app.plasmatv.tv.ui.loadState
import app.plasmatv.tv.ui.profile.UiText
import app.plasmatv.tv.ui.toStaleCatalogMessage
import app.plasmatv.tv.ui.toUserMessage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/**
 * Accumulated pages of one query. A failed next page keeps the loaded items and is retryable.
 * [total]: results of the whole query as reported by the provider (null until its first page, or
 * when it does not say). [stale]: [items] still belong to the previous query (kept on screen until
 * the first page of the new one replaces them, or after it failed).
 */
data class PagedItems(
    val items: List<MediaSummary> = emptyList(),
    val page: Int = 0,
    val hasMore: Boolean = true,
    val loading: Boolean = false,
    val error: UserMessage? = null,
    val total: Int? = null,
    val stale: Boolean = false,
    // Start of the expired page, which is replaced in place when retried.
    internal val cachedPageStart: Int? = null,
)

/**
 * Pager over a page loader. Every new query cancels the previous one, so results of an old filter
 * or search text never land in the list. Lives in a ViewModel: back navigation restores items.
 */
class Pager(private val scope: kotlinx.coroutines.CoroutineScope, private val mergeAcrossSources: Boolean = false) {
    private val _state = MutableStateFlow(PagedItems(hasMore = false))
    val state = _state.asStateFlow()
    private var loader: (suspend (Int) -> Page<MediaSummary>)? = null
    private var observer: ((Int) -> Flow<CatalogEntryState<Page<MediaSummary>>>)? = null
    private var job: Job? = null

    /**
     * Ids of the cards shown (without the expired tail page), kept from page to page: appending costs the size of the new
     * page, not of the row. [seenCount] is how many leading cards the set covers; when it does not match the cards it is
     * rebuilt (after a new query, a seeded page, an expired page that is replaced).
     */
    private val seen = HashSet<MediaId>()
    private var seenCount = -1
    /** Ids put in [seen] over the life of the pager (what building the sets cost). */
    internal var idsHashed = 0L
        private set

    private fun seenOf(base: List<MediaSummary>): HashSet<MediaId> {
        if (seenCount != base.size) {
            seen.clear()
            base.forEach { if (seen.add(it.id)) idsHashed++ }
            seenCount = base.size
        }
        return seen
    }

    private fun forget() { seen.clear(); seenCount = -1 }

    /** Some of [items] is not shown yet (the cards of the row, without its expired tail page, are the reference). */
    fun hasNew(items: List<MediaSummary>): Boolean {
        val s = _state.value
        val seen = seenOf(s.items.subList(0, s.cachedPageStart ?: s.items.size))
        return items.any { it.id !in seen }
    }

    /**
     * New query. [keepItems]: the old items stay visible until the first new page replaces them
     * (catalog filters: no empty flash, focus can stay on a title that is still in the results, and a
     * failed request does not wipe the grid).
     */
    fun reset(keepItems: Boolean = false, newLoader: suspend (Int) -> Page<MediaSummary>) {
        job?.cancel()
        observer = null
        loader = newLoader
        forget()
        val old = _state.value
        _state.value = if (keepItems && old.items.isNotEmpty()) PagedItems(items = old.items, stale = true) else PagedItems()
        loadMore()
    }

    /** New query backed by an observable cache entry (serves stale immediately, then updates in the background). */
    fun resetObserved(keepItems: Boolean = false, newObserver: (Int) -> Flow<CatalogEntryState<Page<MediaSummary>>>) {
        job?.cancel()
        loader = null
        observer = newObserver
        forget()
        val old = _state.value
        _state.value = if (keepItems && old.items.isNotEmpty()) PagedItems(items = old.items, stale = true) else PagedItems()
        loadMore()
    }

    /**
     * [items] are page 1 taken from the device, no request: [loadMore] asks for the page after it. Followed by
     * [reset] with `keepItems` this is a refresh of a stored page.
     */
    fun seed(items: List<MediaSummary>, hasMore: Boolean, newLoader: suspend (Int) -> Page<MediaSummary>) {
        job?.cancel()
        observer = null
        loader = newLoader
        forget()
        _state.value = PagedItems(items = items, page = 1, hasMore = hasMore)
    }

    /** Device-seeded page 1 whose subsequent pages (and refreshes) come from an observable cache entry. */
    fun seedObserved(items: List<MediaSummary>, hasMore: Boolean, newObserver: (Int) -> Flow<CatalogEntryState<Page<MediaSummary>>>) {
        job?.cancel()
        loader = null
        observer = newObserver
        forget()
        _state.value = PagedItems(items = items, page = 1, hasMore = hasMore)
    }

    /** Stops the request that runs, keeping what is loaded; [loadMore] asks for the same page again. */
    fun cancel() {
        job?.cancel()
        _state.update { it.copy(loading = false) }
    }

    fun clear() {
        job?.cancel()
        loader = null
        observer = null
        forget()
        _state.value = PagedItems(hasMore = false)
    }

    fun loadMore() {
        val s = _state.value
        val obs = observer
        val load = loader
        if (obs == null && load == null) return
        if (s.loading || !s.hasMore) return
        _state.update { current ->
            current.copy(loading = true, error = current.error.takeIf { current.cachedPageStart != null })
        }
        val next = s.page + 1
        job?.cancel()
        if (obs != null) {
            job = scope.launch {
                try {
                    obs(next).collect { entry ->
                        ensureActive()
                        applyObservedPage(next, entry)
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    applyPageError(e)
                }
            }
            return
        }
        job = scope.launch {
            try {
                val page = load!!(next)
                ensureActive()
                applyPage(next, page, refreshing = false, refreshError = page.refreshError)
            } catch (e: CancellationException) { throw e
            } catch (e: Exception) {
                applyPageError(e)
            }
        }
    }

    private fun applyObservedPage(next: Int, entry: CatalogEntryState<Page<MediaSummary>>) {
        val error = entry.refreshError
        val page = entry.value
        if (error != null && (!error.isTransient || page == null)) {
            applyPageError(CatalogException(error))
            return
        }
        if (page == null) {
            _state.update { it.copy(loading = entry.refreshing) }
            return
        }
        applyPage(next, page, refreshing = entry.refreshing, refreshError = error ?: page.refreshError)
    }

    private fun applyPage(next: Int, page: Page<MediaSummary>, refreshing: Boolean, refreshError: CatalogError?) {
        // Pages can overlap while popularity shifts: keep each title once. The first page
        // replaces whatever is shown (items of the previous query).
        val before = _state.value
        val base = if (next == 1) emptyList() else before.items.take(before.cachedPageStart ?: before.items.size)
        val seen = seenOf(base)
        val fresh = page.items.filter { seen.add(it.id).also { added -> if (added) idsHashed++ } }
        val namespace = base.firstOrNull()?.id?.namespace ?: page.items.firstOrNull()?.id?.namespace
        val mixed = mergeAcrossSources && namespace != null &&
            (base.any { it.id.namespace != namespace || it.searchAliases.isNotEmpty() } ||
                page.items.any { it.id.namespace != namespace || it.searchAliases.isNotEmpty() })
        val merged = if (mixed) app.plasmatv.core.model.media.mergeSearchResults(base, page.items) else base + fresh
        seenCount = if (mixed) -1 else merged.size
        val staleResult = refreshing || refreshError != null
        _state.update { old ->
            old.copy(
                items = merged,
                page = if (staleResult) old.page else next,
                hasMore = staleResult || (page.hasMore && (page.items.isNotEmpty() || page.partialError != null)),
                loading = refreshing,
                stale = false,
                error = refreshError?.toStaleCatalogMessage(),
                cachedPageStart = base.size.takeIf { staleResult },
                total = if (next == 1) page.totalResults else old.total ?: page.totalResults,
            )
        }
    }

    private fun applyPageError(e: Exception) {
        _state.update { old ->
            // A retry can reveal an authentication or other hard error. Keep valid earlier
            // pages, but discard the expired page the provider would no longer serve.
            old.copy(
                items = old.items.take(old.cachedPageStart ?: old.items.size),
                loading = false,
                error = e.toUserMessage(),
                cachedPageStart = null,
                total = old.total.takeIf { old.page > 0 },
            )
        }
    }
}

enum class YearRange(@StringRes val label: Int, val from: Int?, val to: Int?) {
    ANY(R.string.browse_year_any, null, null),
    Y2020(R.string.browse_year_2020, 2020, null),
    Y2010(R.string.browse_year_2010, 2010, 2019),
    Y2000(R.string.browse_year_2000, 2000, 2009),
    Y1990(R.string.browse_year_1990, 1990, 1999),
    OLDER(R.string.browse_year_older, null, 1989),
}

/** «Рейтинг TMDB» of the filter panel (8.15): from this value, with the vote floor of docs/11-decisions.md. */
enum class RatingFloor(@StringRes val label: Int, val value: Double?) {
    ANY(R.string.browse_rating_any, null), R6(R.string.browse_rating_6, 6.0), R7(R.string.browse_rating_7, 7.0), R8(R.string.browse_rating_8, 8.0),
}

/** «Длительность» (8.15): movies by runtime, series by episode runtime; minutes, inclusive. */
enum class RuntimeRange(@StringRes val movieLabel: Int, @StringRes val seriesLabel: Int, val movieRange: IntRange?, val seriesRange: IntRange?) {
    ANY(R.string.browse_runtime_any, R.string.browse_runtime_any, null, null),
    SHORT(R.string.browse_runtime_movie_short, R.string.browse_runtime_series_short, 1..90, 1..30),
    MEDIUM(R.string.browse_runtime_movie_medium, R.string.browse_runtime_series_medium, 90..120, 30..60),
    LONG(R.string.browse_runtime_movie_long, R.string.browse_runtime_series_long, 120..Int.MAX_VALUE, 60..Int.MAX_VALUE);

    fun label(type: MediaType) = if (type == MediaType.MOVIE) movieLabel else seriesLabel
    fun range(type: MediaType) = if (type == MediaType.MOVIE) movieRange else seriesRange
}

/** Common countries for the Russian-speaking audience; ISO 3166-1, with the name in the profile language. */
val COUNTRY_CODES = listOf("RU", "FOREIGN", "US", "GB", "FR", "KR", "JP", "DE", "ES", "IT", "TR", "IN")

internal fun countryName(code: String, text: UiText): String = text(when (code) {
    "RU" -> R.string.browse_country_RU; "FOREIGN" -> R.string.browse_country_foreign; "US" -> R.string.browse_country_US; "GB" -> R.string.browse_country_GB
    "FR" -> R.string.browse_country_FR; "KR" -> R.string.browse_country_KR; "JP" -> R.string.browse_country_JP
    "DE" -> R.string.browse_country_DE; "ES" -> R.string.browse_country_ES; "IT" -> R.string.browse_country_IT
    "TR" -> R.string.browse_country_TR; "IN" -> R.string.browse_country_IN
    else -> error("country $code has no name")
})

data class BrowseFilter(
    val type: MediaType = MediaType.MOVIE,
    val genreId: String? = null,
    val years: YearRange = YearRange.ANY,
    val country: String? = null,
    val sort: CatalogSort = CatalogSort.POPULAR,
    val rating: RatingFloor = RatingFloor.ANY,
    val runtime: RuntimeRange = RuntimeRange.ANY,
    /** Subgenre of [genreId] (second row of tabs); never set without a genre. */
    val subgenreId: String? = null,
) {
    fun toCatalog(): CatalogFilter {
        val minutes = runtime.range(type)
        return CatalogFilter(type, genreId, years.from, years.to, country, sort, rating.value,
            minutes?.first, minutes?.last?.takeIf { it != Int.MAX_VALUE }, subgenreId)
    }

    /** Filters of the panel that differ from «any» («Фильтры · N»); type, genre, subgenre and sort are not counted. */
    val panelCount: Int get() = listOf(years != YearRange.ANY, country != null, rating != RatingFloor.ANY, runtime != RuntimeRange.ANY).count { it }

    /** «Сбросить» of the panel: type, genre, subgenre and sort stay. */
    fun resetPanel() = copy(years = YearRange.ANY, country = null, rating = RatingFloor.ANY, runtime = RuntimeRange.ANY)
}

/**
 * Second row of tabs (8.3): subgenres of [genreId]. The row exists for the chosen genre even with an empty answer
 * (the band keeps its height, DS 8.3); it is absent (null) only for «Все».
 */
data class SubgenreRow(val genreId: String, val state: LoadState<List<Subgenre>>)

/**
 * Tab label of a subgenre. Russian names are shown as the provider gives them; English ones in title case, with roman
 * numerals as abbreviations: «World War II», «Coming of Age».
 */
internal fun subgenreLabel(name: String, language: String): String {
    if (!language.startsWith("en")) return name
    var first = true
    return Regex("\\p{L}+").replace(name) { match ->
        val word = match.value.lowercase(java.util.Locale.ROOT)
        val label = when {
            word in ROMAN_NUMERALS -> word.uppercase(java.util.Locale.ROOT)
            !first && word in MINOR_WORDS -> word
            else -> word.replaceFirstChar { it.titlecase(java.util.Locale.ROOT) }
        }
        first = false
        label
    }
}

private val ROMAN_NUMERALS = setOf("i", "ii", "iii", "iv", "v", "vi")
private val MINOR_WORDS = setOf("a", "an", "and", "at", "for", "in", "of", "on", "or", "the", "to")

/**
 * «Применяется сразу · найдено ≈ 3 200 фильмов»; null while the count is unknown (never a made-up number).
 * TMDB stops counting at [RESULTS_CAP] (observed 2026-11-24: 20 001 for all movies and for the 2010s alike),
 * so a larger value is shown as «больше 20 000».
 */
internal fun foundText(total: Int?, type: MediaType, text: UiText): String? {
    total ?: return null
    fun number(n: Int) = "%,d".format(java.util.Locale.ROOT, n).replace(',', '\u00A0')
    val movies = type == MediaType.MOVIE
    return when {
        total == 0 -> text(R.string.browse_empty_title)
        total > RESULTS_CAP -> text.plural(if (movies) R.plurals.browse_found_movies_over else R.plurals.browse_found_series_over, RESULTS_CAP, number(RESULTS_CAP))
        else -> text.plural(if (movies) R.plurals.browse_found_movies else R.plurals.browse_found_series, total, number(total))
    }
}

private const val RESULTS_CAP = 20_000

/** Whether the «Для вас» sort can be chosen (8.19): hidden with the switch off, disabled until there is a history. */
enum class ForYouState { OFF, NO_PROFILE, READY }

/**
 * Genre chips in the order of the user's taste (docs/29-recommendations.md, owner 2026-11-25): the genres with the largest share
 * of the taste profile first, the rest in the provider's order. «Все» is not part of this list and stays first. Without a profile
 * the list is unchanged.
 */
internal fun orderGenresByTaste(genres: List<Genre>, profile: Map<String, Double>): List<Genre> {
    if (profile.isEmpty()) return genres
    val liked = genres.filter { (profile[it.name] ?: 0.0) > 0 }.sortedByDescending { profile.getValue(it.name) }
    return liked + genres.filter { it !in liked }
}

internal fun forYouState(switchOn: Boolean, hasProfile: Boolean) = when {
    !switchOn -> ForYouState.OFF
    hasProfile -> ForYouState.READY
    else -> ForYouState.NO_PROFILE
}

/**
 * Pages of the «Для вас» sort (docs/29-recommendations.md): page 1 is the whole personal part, the following pages are the
 * plain popular list of the same filter from TMDB page 4 on — pages 1–3 are what the personal part was built from. Without
 * a personal part (a narrow filter) the popular list starts at page 1 and there is no divider.
 * [onSplit]: the number of personal titles for the divider, or null.
 */
internal class ForYouPaging(
    private val personal: suspend () -> ForYouPart,
    private val popular: suspend (page: Int) -> Page<MediaSummary>,
    private val onSplit: (Int?) -> Unit,
) {
    private var hasPersonal = false

    suspend fun page(page: Int): Page<MediaSummary> {
        if (page == 1) {
            val part = personal()
            hasPersonal = part.items.isNotEmpty()
            onSplit(part.items.size.takeIf { it > 0 })
            return if (hasPersonal) Page(part.items, 1, 2, part.totalResults, part.refreshError) else popular(1)
        }
        val tailPage = if (hasPersonal) page + PERSONAL_PAGES - 1 else page
        val tail = popular(tailPage)
        return tail.copy(page = page, totalPages = tail.totalPages - (tailPage - page))
    }

    private companion object { const val PERSONAL_PAGES = 3 }
}

/** What the catalog screen needs from the application; replaced in tests. */
internal interface CatalogBrowseSource {
    /** Switch «use the history for recommendations». */
    val useHistory: Flow<Boolean>
    /** There is enough history for «Для вас»; null while unknown. */
    val recommendationsAvailable: StateFlow<Boolean?>
    /** «Догоняем» (решение владельца 2026-12-16, 7.8): во время обмена «Для вас» показывает блок
      * «Обновляем данные…» и популярную часть без устаревшей личной; после обмена страницы пересобираются. */
    val catchingUp: Flow<Boolean> get() = kotlinx.coroutines.flow.flowOf(false)
    var sessionSort: CatalogSort?
    fun genreProfile(): Map<String, Double>
    suspend fun forYouPart(catalog: Catalog<AppSettings>, filter: CatalogFilter, genreName: String?): ForYouPart
    fun configuration(settings: AppSettings): Pair<String, String>
    fun catalog(settings: AppSettings): Catalog<AppSettings>
}

private class ContainerBrowseSource(private val container: AppContainer) : CatalogBrowseSource {
    private val recommendations = container.recommendations
    override val useHistory = container.settings.settings.map { it.recoUseHistory }
    override val recommendationsAvailable = recommendations.available
    override val catchingUp = container.freshness.state.map { it == app.plasmatv.core.sync.SyncFreshness.CatchingUp }
    override var sessionSort by recommendations::sessionSort
    override fun genreProfile() = recommendations.genreProfile()
    override suspend fun forYouPart(catalog: Catalog<AppSettings>, filter: CatalogFilter, genreName: String?) =
        recommendations.forYouPart(catalog, filter, genreName)
    override fun configuration(settings: AppSettings) = container.catalogConfiguration(settings)
    override fun catalog(settings: AppSettings) = container.catalog(settings)
}

class CatalogBrowseViewModel internal constructor(private val source: CatalogBrowseSource) : ViewModel() {
    constructor(container: AppContainer) : this(ContainerBrowseSource(container)) {
        container.cancelWithProfile(checkNotNull(viewModelScope.coroutineContext[kotlinx.coroutines.Job]))
    }

    private val _filter = MutableStateFlow(BrowseFilter())
    val filter = _filter.asStateFlow()
    private val _runtimeSupported = MutableStateFlow(true)
    val runtimeSupported = _runtimeSupported.asStateFlow()
    private val _genres = MutableStateFlow<LoadState<List<Genre>>>(LoadState.Loading)
    val genres = _genres.asStateFlow()
    private val _subgenres = MutableStateFlow<SubgenreRow?>(null)
    val subgenres = _subgenres.asStateFlow()
    val pager = Pager(viewModelScope, mergeAcrossSources = true)
    private var genresJob: Job? = null
    private var subgenresJob: Job? = null
    /** Focus restore after details/back. */
    var focusedId: String? = null

    private var catalog: Catalog<AppSettings>? = null
    private var configuration: Pair<String, String>? = null
    private var language = ""
    private var sortDecided = false

    /** «Для вас»: how many leading titles are the personal part; the line «Дальше — популярное» goes after them. */
    private val _forYouSplit = MutableStateFlow<Int?>(null)
    val forYouSplit = _forYouSplit.asStateFlow()

    /** «Догоняем» для блока «Обновляем данные…» (щель 3 исследования, решение владельца 2026-12-16). */
    val catchingUp = source.catchingUp.stateIn(viewModelScope, SharingStarted.Eagerly, false)
    private var wasCatchingUp = false

    val forYou = combine(source.useHistory, source.recommendationsAvailable) { on, available ->
        forYouState(on, available == true)
    }.stateIn(viewModelScope, SharingStarted.Eagerly, ForYouState.NO_PROFILE)

    init {
        // The history was reset or the switch turned off while «Для вас» is open: fall back to the popular order.
        viewModelScope.launch {
            forYou.collect { state ->
                if (state != ForYouState.READY && _filter.value.sort == CatalogSort.FOR_YOU && source.recommendationsAvailable.value != null) {
                    update { it.copy(sort = CatalogSort.POPULAR) }
                }
            }
        }
        // Щель 3 исследования (решение владельца 2026-12-16): каталог НЕ переключается на «Для вас»
        // автоматически после обмена. Во время «догоняем» «Для вас» показывает блок «Обновляем данные…»
        // и популярную часть без устаревшей личной; после обмена первая страница пересобирается по
        // свежей истории (для вас), раздел и фокус остаются на месте.
        viewModelScope.launch {
            source.catchingUp.collect { up ->
                if (up != wasCatchingUp) {
                    wasCatchingUp = up
                    val f = _filter.value
                    if (f.sort == CatalogSort.FOR_YOU && catalog != null) apply(f)
                }
            }
        }
    }

    fun configure(settings: AppSettings) {
        val next = source.configuration(settings)
        if (next == configuration) return
        configuration = next
        language = settings.language
        catalog = source.catalog(settings)
        _runtimeSupported.value = try { CatalogCapability.RUNTIME_FILTER in checkNotNull(catalog).capabilities() }
            catch (_: CatalogException) { false }
        if (!_runtimeSupported.value) _filter.value = _filter.value.copy(runtime = RuntimeRange.ANY)
        _genres.value = LoadState.Loading
        // Genre ids belong to the previous configuration, and so does the subgenre row.
        clearSubgenres()
        if (sortDecided) { apply(_filter.value.copy(genreId = null, subgenreId = null)); return }
        // First open: «Для вас» when there is a history, else «Популярные»; the sort picked earlier in this session wins.
        viewModelScope.launch {
            val available = combine(source.useHistory, source.recommendationsAvailable.filterNotNull(), ::forYouState)
                .first() == ForYouState.READY
            val sort = source.sessionSort?.takeIf { it != CatalogSort.FOR_YOU || available }
                ?: if (available) CatalogSort.FOR_YOU else CatalogSort.POPULAR
            sortDecided = true
            apply(_filter.value.copy(genreId = null, subgenreId = null, sort = sort))
        }
    }

    fun update(change: (BrowseFilter) -> BrowseFilter) {
        val current = _filter.value
        val next = change(current)
        if (next == current) return
        apply(when {
            next.type != current.type -> next.copy(genreId = null, subgenreId = null)
            next.genreId != current.genreId -> next.copy(subgenreId = null)
            else -> next
        })
    }

    /** The user's own choice in the sort sheet; remembered until the app exits. */
    fun chooseSort(sort: CatalogSort) {
        sortDecided = true
        source.sessionSort = sort
        update { it.copy(sort = sort) }
    }

    fun retry() {
        val paged = pager.state.value
        val currentFilter = _filter.value
        if (currentFilter.sort != CatalogSort.FOR_YOU) {
            val nextPage = if (paged.items.isEmpty() && paged.cachedPageStart == null) 1 else paged.page + 1
            catalog?.invalidateDiscover(currentFilter.toCatalog(), nextPage)
        }
        if (paged.items.isEmpty() && paged.cachedPageStart == null) apply(currentFilter) else pager.loadMore()
    }

    fun retrySubgenres() {
        if (_subgenres.value?.state is LoadState.Failed) loadSubgenres(_filter.value)
    }

    private fun apply(f: BrowseFilter) {
        val typeChanged = f.type != _filter.value.type || _genres.value !is LoadState.Content
        val genreChanged = f.type != _filter.value.type || f.genreId != _filter.value.genreId
        _filter.value = f
        // A title that is still in the new results keeps the grid position (MediaGrid restores it).
        if (typeChanged) focusedId = null
        val catalog = catalog ?: return
        if (typeChanged) {
            genresJob?.cancel()
            genresJob = viewModelScope.launch {
                _genres.value = LoadState.Loading
                // Taste order is taken once, when the list loads: chips never move under the focus later.
                _genres.value = loadState { orderGenresByTaste(catalog.genres(f.type), source.genreProfile()) }
            }
        }
        if (genreChanged) loadSubgenres(f)
        val catalogFilter = f.toCatalog()
        if (f.sort != CatalogSort.FOR_YOU) _forYouSplit.value = null
        // The grid keeps its titles until the new first page arrives (focus can stay on a title still in it).
        val forYou = if (f.sort == CatalogSort.FOR_YOU) forYouPaging(catalog, catalogFilter) else null
        if (forYou != null) {
            pager.reset(keepItems = !typeChanged) { page -> forYou(page) }
        } else {
            pager.resetObserved(keepItems = !typeChanged) { page -> catalog.observeDiscover(catalogFilter, page) }
        }
    }

    private fun clearSubgenres() {
        subgenresJob?.cancel()
        _subgenres.value = null
    }

    /**
     * Built-in provider data answers within this call (main-immediate dispatcher), so the row changes in one step;
     * a provider that has to wait shows a loading row. A chosen genre keeps the row even with an empty answer, so
     * the band holds its height and the grid does not move (DS 8.3, owner 2026-12-14); «Все» has no row at all.
     */
    private fun loadSubgenres(f: BrowseFilter) {
        clearSubgenres()
        val genreId = f.genreId ?: return
        val catalog = catalog ?: return
        val labels = language
        _subgenres.value = SubgenreRow(genreId, LoadState.Loading)
        subgenresJob = viewModelScope.launch {
            val result = loadState {
                if (CatalogCapability.SUBGENRES !in catalog.capabilities()) emptyList()
                else catalog.subgenres(f.type, genreId).map { it.copy(name = subgenreLabel(it.name, labels)) }
            }
            ensureActive()
            _subgenres.value = SubgenreRow(genreId, result)
        }
    }

    private fun forYouPaging(catalog: Catalog<AppSettings>, filter: CatalogFilter): suspend (Int) -> Page<MediaSummary> {
        val genreName = filter.genreId?.let { id -> (_genres.value as? LoadState.Content)?.value?.firstOrNull { it.id == id }?.name }
        // Во время «догоняем» личная часть устарела: первая страница — только популярная (блок «Обновляем
        // данные…» на экране заменяет её), без раздела «Дальше — популярное» (нечего отделять).
        val paging = ForYouPaging({ if (wasCatchingUp) ForYouPart(emptyList(), null) else source.forYouPart(catalog, filter, genreName) },
            { page -> catalog.discover(filter.copy(sort = CatalogSort.POPULAR), page) }) { _forYouSplit.value = it }
        return paging::page
    }

}
