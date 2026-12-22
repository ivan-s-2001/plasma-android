package app.plasmatv.tv.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.plasmatv.core.catalog.ReleaseWhenUnused
import app.plasmatv.core.catalog.enrichOpenedDetails
import app.plasmatv.core.model.media.*
import app.plasmatv.core.model.source.*
import app.plasmatv.tv.data.currentArtwork
import app.plasmatv.tv.data.tmdbImageBase
import app.plasmatv.tv.data.storedArtwork
import app.plasmatv.tv.data.AppSettings
import app.plasmatv.tv.data.tmdbApiCacheSuffix
import app.plasmatv.tv.data.SearchEndpointSettings
import app.plasmatv.tv.data.history.WatchedEntity
import app.plasmatv.tv.data.history.WatchHistory
import app.plasmatv.tv.data.history.episodeKey
import app.plasmatv.core.torrentsearch.SearchEndpoint
import app.plasmatv.tv.di.AppContainer
import app.plasmatv.tv.ui.files.TorrentSelection
import app.plasmatv.tv.ui.files.TorrentSelectionState
import app.plasmatv.tv.ui.sources.SourceTabs
import app.plasmatv.core.model.torrent.TorrentFileId
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

sealed interface LoadState<out T> {
    data object Loading : LoadState<Nothing>
    data class Content<T>(val value: T) : LoadState<T>
    data class Failed(val message: UserMessage) : LoadState<Nothing>
}

suspend fun <T> loadState(block: suspend () -> T): LoadState<T> = try {
    LoadState.Content(block())
} catch (e: CancellationException) { throw e
} catch (e: Exception) { LoadState.Failed(e.toUserMessage()) }

data class HomeRow(
    val section: CatalogSection,
    val state: LoadState<List<MediaSummary>>,
    /** Watched share per item (0..1), shown as a bar on the poster. */
    val progress: Map<MediaId, Float> = emptyMap(),
    val continueEntries: Map<MediaId, app.plasmatv.tv.data.history.ContinueEntry> = emptyMap(),
    /** «Продолжить просмотр»: series whose next or new episode is out (no progress bar). */
    val upNext: Map<MediaId, app.plasmatv.tv.ui.home.UpNext> = emptyMap(),
    val refreshError: UserMessage? = null,
    /** Paging to the right (docs/18, 7.7); rows without more pages keep the default. */
    val tail: RowTail = RowTail(),
    /** Loaded without a single card: the screen removes the row where that moves nothing under the focus. */
    val hideWhenEmpty: Boolean = false,
    /** Not asked for yet (the focus is far from it): a skeleton, not a load in progress. */
    val waiting: Boolean = false,
)

/**
 * The end of a catalog row: [page] loaded so far, [hasMore] says the provider has a next one,
 * [loadingMore] a request for it runs (skeleton tail), [moreError] it failed (retry tile; the cards stay),
 * [retrying] that retry is running (the tile stays where it is, so focus does not jump).
 */
data class RowTail(
    val page: Int = 0,
    val hasMore: Boolean = false,
    val loadingMore: Boolean = false,
    val moreError: UserMessage? = null,
    val retrying: Boolean = false,
    /** The next page came from an expired copy: the cards from this index on are it, and the retry replaces them. */
    val staleFrom: Int? = null,
)

const val CONTINUE_SECTION_ID = "continue"
const val FOR_YOU_SECTION_ID = "for_you"

internal data class HomePresentation(val rows: List<HomeRow>, val recommendationsReady: Boolean)

class HomeViewModel(container: AppContainer) : ViewModel() {
    private val container = container
    init { container.cancelWithProfile(checkNotNull(viewModelScope.coroutineContext[Job])) }
    private val recommendations = container.recommendations
    private var visibility = app.plasmatv.tv.ui.catalog.CatalogVisibility()
    private var visibilityJob: Job? = null
    private val feed = if (container.constrainedPlaybackDevice) {
        app.plasmatv.tv.ui.home.CatalogFeed(viewModelScope, initialRows = 2, ahead = 1, maxConcurrent = 2, maxCards = 2048)
    } else app.plasmatv.tv.ui.home.CatalogFeed(viewModelScope)
    /** The catalog itself is not usable (no provider, no sections): one row says so instead of the feed. */
    private val _catalogMessage = MutableStateFlow<HomeRow?>(null)
    private val _continueRow = MutableStateFlow<HomeRow?>(null)
    private data class RecommendationShelf(val row: HomeRow? = null, val ready: Boolean = false)
    private val recommendationShelf = MutableStateFlow(RecommendationShelf())
    /** A row maps only the cards it did not map before: a page of one row must not re-parse the whole of every row. */
    private val artwork = app.plasmatv.tv.ui.home.RowArtwork { item, proxy -> item.currentArtwork(proxy) }

    /** «Продолжить просмотр» first (local, offline), then «Рекомендуем вам», then catalog rows. */
    internal val presentation = combine(_continueRow, recommendationShelf, feed.rows, _catalogMessage, container.settings.settings) { c, r, feedRows, message, settings ->
        val rows = (listOfNotNull(c, r.row) + (message?.let(::listOf) ?: feedRows)).map { row ->
            val content = row.state as? LoadState.Content
            if (content == null) row else row.copy(state = LoadState.Content(artwork.of(row.section.id, content.value, settings.tmdbImageBase)))
        }
        HomePresentation(rows, r.ready)
    }
        // The cards of long rows are mapped here, not on the main thread: one collector, so the mapping needs no lock.
        .flowOn(kotlinx.coroutines.Dispatchers.Default)
        .stateIn(viewModelScope, SharingStarted.Eagerly, HomePresentation(emptyList(), recommendationsReady = false))
    private val summaries = mutableMapOf<MediaId, MediaSummary>()

    /** A new calculation finished; the row applies it by the focus policy ([showRecommendations]). */
    val recommendationsChanged = combine(recommendations.latest, recommendations.initialEvaluationComplete) { _, _ -> Unit }

    /** «Рекомендуем вам» во время «догоняем» показывает блок «Обновляем данные…» вместо устаревших карточек
      * (ДС 7.8); блок занимает высоту ряда постеров. */
    val catchingUp = container.freshness.state.map { it == app.plasmatv.core.sync.SyncFreshness.CatchingUp }
        .stateIn(viewModelScope, SharingStarted.Eagerly, true)

    /**
     * Обновление рядов главной по таблице §7 исследования (ДС 7.8): состав под фокусом ждёт ухода фокуса
     * ([app.plasmatv.tv.ui.FocusHeld], как A58), остальное приземляется сразу; появление/опустение строки
     * ниже фокуса откладывается, пока фокус не придёт выше неё. Щель 2 закрыта: новый расчёт применяется
     * и после постановки фокуса — под фокусом он держится, вне фокуса — приземляется.
     */
    private var focusedSection: String? = null
    private var recommendationPlaceholderFocused = false
    private val hold = app.plasmatv.tv.ui.home.HomeRowHold(
        shown = ::shownRow,
        publish = ::publishRow,
        focused = { focusedSection },
        place = ::rowPlace,
    )

    private fun shownRow(sectionId: String) = if (sectionId == CONTINUE_SECTION_ID) _continueRow.value else recommendationShelf.value.row
    private fun publishRow(sectionId: String, row: HomeRow?) {
        when (sectionId) {
            CONTINUE_SECTION_ID -> _continueRow.value = row
            FOR_YOU_SECTION_ID -> recommendationShelf.value = recommendationShelf.value.copy(row = row)
        }
    }
    /** Ряды каталога стоят ниже рядов истории: фокус в каталоге — ниже места любого из них. */
    private fun rowPlace(sectionId: String) = when (sectionId) {
        CONTINUE_SECTION_ID -> 0
        FOR_YOU_SECTION_ID -> if (_continueRow.value != null) 1 else 0
        else -> Int.MAX_VALUE
    }

    /**
     * Publish the latest cards through [hold]. A focused placeholder can be replaced in place.
     * While a visible card has focus, composition changes wait until the focus leaves the row.
     */
    fun showRecommendations() {
        val evaluationComplete = recommendations.initialEvaluationComplete.value
        val items = visibility.apply(recommendations.visible())
        hold.submit(FOR_YOU_SECTION_ID, items.takeIf { it.isNotEmpty() }
            ?.let { HomeRow(CatalogSection(FOR_YOU_SECTION_ID, "Рекомендуем вам", null), LoadState.Content(it)) },
            replacingPlaceholder = recommendationPlaceholderFocused)
        recommendationShelf.value = recommendationShelf.value.copy(
            ready = items.isNotEmpty() && evaluationComplete,
        )
    }

    fun recommendationPlaceholderFocusChanged(focused: Boolean) {
        recommendationPlaceholderFocused = focused
        if (focused) showRecommendations()
    }

    init {
        showRecommendations()
        viewModelScope.launch(start = CoroutineStart.UNDISPATCHED) {
            container.history.localChanges.collect { (change, rolledBack) ->
                if (change.profile == container.currentProfile.id.value?.value) {
                    if (rolledBack) hold.userChangeRolledBack(CONTINUE_SECTION_ID, change.media, change)
                    else hold.userChanged(CONTINUE_SECTION_ID, change.media, change)
                }
            }
        }
        viewModelScope.launch {
            var lastContinueConfig: Pair<String, String>? = null
            combine(
                container.history.observeAll(),
                container.settings.settings.map { container.catalogConfiguration(it) }.distinctUntilChanged(),
                ::Pair,
            ).collectLatest { (history, config) ->
                val (progress, marks) = history
                val recent = progress.take(200)
                val identities = container.mediaIdentity.snapshot()
                val configured = container.configuredCatalogNamespaces(container.settings.current())
                val entries = app.plasmatv.tv.data.history.continueEntries(recent, marks, 15, identities, configured)
                val seeds = app.plasmatv.tv.data.history.WatchStates.upNextSeeds(recent, marks, identities, configured).take(10)
                val sameConfig = lastContinueConfig == config
                if (!sameConfig) summaries.clear()
                lastContinueConfig = config
                if (entries.isEmpty() && seeds.isEmpty()) { hold.submit(CONTINUE_SECTION_ID, null); return@collectLatest }
                // Reserve the shelf while artwork resolves: inserting it later pushes every row down.
                if (_continueRow.value == null && entries.isNotEmpty()) {
                    hold.submit(CONTINUE_SECTION_ID, HomeRow(CatalogSection(CONTINUE_SECTION_ID, "Продолжить просмотр", null), LoadState.Loading))
                }
                val currentSettings = container.settings.current()
                // A local edit of the row can reuse its posters while the catalog is unreachable.
                val shown = if (sameConfig && hold.hasUserChanges(CONTINUE_SECTION_ID)) {
                    (_continueRow.value?.state as? LoadState.Content)?.value.orEmpty().associateBy { it.id }
                } else emptyMap()
                val catalog = if (entries.any { it.media !in summaries && it.media !in shown }) {
                    (loadState { container.catalog(currentSettings) } as? LoadState.Content)?.value
                } else null
                val today = java.time.LocalDate.now()
                val states = app.plasmatv.tv.data.history.WatchStates.of(progress, marks)
                // Series with a finished last episode: one request per series and day, kept on the device.
                val next = coroutineScope {
                    seeds.map { seed -> async {
                        val airing = try {
                            recommendations.airing.get(
                                series = seed.series,
                                allowStale = true,
                                expectedLanguage = currentSettings.language,
                                sourceScope = currentSettings.tmdbApiCacheSuffix(),
                                isCurrent = { lastContinueConfig == config },
                            ) { container.freshAiringDetails(seed.series, currentSettings) }
                        } catch (e: CancellationException) {
                            currentCoroutineContext().ensureActive()
                            return@async null
                        } catch (_: Exception) { return@async null }
                        app.plasmatv.tv.ui.home.upNextOf(seed, airing, states, today)?.let { it to airing.summary }
                    } }.awaitAll().filterNotNull()
                }
                val items = coroutineScope {
                    entries.map { e -> async {
                        summaries[e.media] ?: shown[e.media] ?: (catalog?.let {
                            (loadState {
                                it.details(e.media).also { d -> recommendations.noteDetails(d, language = currentSettings.language) }.summary
                            } as? LoadState.Content)?.value
                        } ?: MediaSummary(e.media, e.title ?: e.filePath.substringAfterLast('/'), null, null, null, emptyList(), null, Artwork(null, null)))
                            .also { if (it.artwork.posterUrl != null) summaries[e.media] = it.storedArtwork() }
                    } }.awaitAll()
                }
                // Genres of titles loaded anyway save requests in the next recommendation calculation.
                recommendations.noteTitles(items + next.map { it.second }, language = currentSettings.language)
                // New episodes first, the rest by the time of the last viewing.
                class Item(val summary: MediaSummary, val entry: app.plasmatv.tv.data.history.ContinueEntry?, val next: app.plasmatv.tv.ui.home.UpNext?)
                val merged = entries.zip(items) { e, summary -> Item(summary, e, null) } + next.map { (n, summary) -> Item(summary, null, n) }
                val ordered = app.plasmatv.tv.ui.home.orderContinue(merged, { it.next?.isNew == true }, { it.entry?.updatedAtMs ?: it.next?.viewedAtMs ?: 0L }).take(15)
                if (ordered.isEmpty()) { hold.submit(CONTINUE_SECTION_ID, null); return@collectLatest }
                hold.submit(CONTINUE_SECTION_ID, HomeRow(CatalogSection(CONTINUE_SECTION_ID, "Продолжить просмотр", null), LoadState.Content(ordered.map { it.summary }),
                    ordered.mapNotNull { i -> i.entry?.let { i.summary.id to it.fraction } }.toMap(),
                    ordered.mapNotNull { i -> i.entry?.let { i.summary.id to it } }.toMap(),
                    ordered.mapNotNull { i -> i.next?.let { i.summary.id to it } }.toMap()))
            }
        }
    }
    private var job: Job? = null
    private var loadedConfiguration: Pair<String, String>? = null
    fun configure(configuration: Pair<String, String>) {
        if (loadedConfiguration == configuration && (feed.rows.value.isNotEmpty() || _catalogMessage.value != null)) return
        val changed = loadedConfiguration != null && loadedConfiguration != configuration
        loadedConfiguration = configuration
        if (changed) { recommendationShelf.value = RecommendationShelf(); hold.clearPending() }
        loadRows(keepRows = false)
    }
    fun reload() = loadRows(keepRows = true, invalidate = true)

    /** Focus is near the end of a row: its next page (one request per row, nothing after the last page). */
    fun loadMore(sectionId: String) = feed.loadMore(sectionId)
    /** Focus is in this row of the screen: the rows just below it start loading; отложенные строки главной
      * приземляются, пока вставка под фокусом их больше не сдвигает ([HomeRowHold], ДС 7.8). */
    fun approach(sectionId: String?) { focusedSection = sectionId; feed.approach(sectionId); hold.approach(sectionId) }
    /** Resume feed requests on return, even when all cards are still loading. */
    fun enterHome() {
        visibilityJob?.cancel()
        visibilityJob = viewModelScope.launch {
            updateVisibility(container.settings.current())
            feed.approach(focusedSection)
        }
    }

    private fun updateVisibility(settings: AppSettings) {
        visibility = app.plasmatv.tv.ui.catalog.CatalogVisibility.from(settings, container.watchStates.value)
        feed.setVisibility(visibility)
        showRecommendations()
    }

    /** The screen is left: running list requests stop and held history rows land. */
    fun cancelPending() {
        visibilityJob?.cancel()
        recommendationPlaceholderFocused = false
        focusedSection = null
        hold.approach(null)
        feed.cancelPending()
    }
    /** The retry tile at the end of a row. */
    fun retryMore(sectionId: String) = feed.retryMore(sectionId)

    private fun loadRows(keepRows: Boolean, invalidate: Boolean = false) {
        job?.cancel()
        job = viewModelScope.launch {
            val settings = container.settings.current()
            updateVisibility(settings)
            val provider = when (val state = loadState { container.catalog(settings) }) {
                is LoadState.Content -> state.value
                is LoadState.Failed -> {
                    feed.configure(emptyList(), keepRows = false)
                    _catalogMessage.value = HomeRow(CatalogSection("configuration", "Каталог", null), state)
                    return@launch
                }
                LoadState.Loading -> return@launch
            }
            val configured = loadState { provider.homeSections() }
            val sections = when (configured) {
                is LoadState.Content -> configured.value
                is LoadState.Failed -> {
                    feed.configure(emptyList(), keepRows = false)
                    _catalogMessage.value = HomeRow(CatalogSection("configuration", "Каталог", null), configured)
                    return@launch
                }
                LoadState.Loading -> return@launch
            }
            if (sections.isEmpty()) {
                feed.configure(emptyList(), keepRows = false)
                _catalogMessage.value = HomeRow(CatalogSection("catalog", "Каталог", null), LoadState.Content(emptyList()))
                return@launch
            }
            _catalogMessage.value = null
            // One snapshot of the settings for everything this load does: the request, the stored page it starts from
            // and the page it stores. A language changed meanwhile configures the rows again, with its own snapshot.
            val cache = container.homePageCache(settings)
            // Pages nobody would show any more, of every language, go with the next start of the screen.
            launch { try { cache.pruneOld(app.plasmatv.tv.ui.home.USABLE_PAGE_MS) } catch (e: CancellationException) { throw e } catch (_: Exception) { } }
            val source = app.plasmatv.tv.ui.home.FeedSource(
                cache = cache,
                load = { id, page -> provider.section(id, page) },
                observe = { id, page -> provider.observeSection(id, page) },
                invalidate = { id, page -> provider.invalidateSection(id, page) },
            )
            // Rows made of a genre follow the taste of the profile, but never wait for it: cards from the device come first.
            feed.configure(sections, keepRows, app.plasmatv.tv.ui.home.GenreOrdering(
                { (loadState { provider.genres(MediaType.MOVIE) } as? LoadState.Content)?.value.orEmpty() },
                recommendations.latest.map { it?.genreProfile.orEmpty() }.distinctUntilChanged()), source, invalidate = invalidate)
            // Optional Lampa actor collections never delay or replace initial rows.
            val actors = try { provider.extraHomeSections() } catch (e: CancellationException) { throw e } catch (_: Exception) { emptyList() }
            feed.appendSections(actors, source)
        }
    }
}

/**
 * Atomic view of a details screen's card, selected season, episodes, and the catalog configuration
 * they belong to, so configuration changes swap all parts together without dropping to Loading or
 * mixing configurations.
 */
data class DetailsContentState(
    val details: LoadState<MediaDetails> = LoadState.Loading,
    val episodes: app.plasmatv.tv.ui.details.SeasonEpisodesState =
        app.plasmatv.tv.ui.details.SeasonEpisodesState(null, LoadState.Loading),
    val selectedSeason: Int? = null,
    val stale: Boolean = false,
    val configuration: Any? = null,
)

private class CatalogConfigSlot(val key: Any, val settings: AppSettings) {
    override fun equals(other: Any?): Boolean = other is CatalogConfigSlot && key == other.key
    override fun hashCode(): Int = key.hashCode()
}

class DetailsViewModel internal constructor(
    private val id: MediaId,
    private val history: WatchHistory?,
    autoPick: Flow<Boolean>,
    private val loadDetails: suspend () -> MediaDetails,
    private val loadEpisodes: suspend (Int) -> List<EpisodeSummary>,
    private val observeDetails: (() -> Flow<CatalogEntryState<MediaDetails>>)? = null,
    private val invalidateDetails: (suspend () -> Unit)? = null,
    private val observeEpisodes: ((Int) -> Flow<CatalogEntryState<List<EpisodeSummary>>>)? = null,
    invalidateEpisodes: (suspend (Int) -> Unit)? = null,
    private val onDetailsLoaded: (MediaDetails) -> Unit = {},
    private val catalogConfiguration: Flow<Any>? = null,
    private val loadDetailsFor: (suspend (Any?) -> MediaDetails)? = null,
    private val loadEpisodesFor: (suspend (Any?, Int) -> List<EpisodeSummary>)? = null,
    private val observeDetailsFor: ((Any?) -> Flow<CatalogEntryState<MediaDetails>>)? = null,
    private val invalidateDetailsFor: (suspend (Any?) -> Unit)? = null,
    private val observeEpisodesFor: ((Any?, Int) -> Flow<CatalogEntryState<List<EpisodeSummary>>>)? = null,
    invalidateEpisodesFor: (suspend (Any?, Int) -> Unit)? = null,
    /** Last viewing of the title, reactive: a background sync exchange lands while the card is open
      * (щель 4 исследования, DETAILS-REACTIVE-LAST) — вместо однократного чтения при входе на экран.
      * null: [WatchHistory.observeLatestFor] of [history]. */
    private val lastViewingFlow: Flow<app.plasmatv.tv.data.history.ContinueEntry?>? = null,
) : ViewModel() {
    constructor(container: AppContainer, id: MediaId) : this(
        id = id,
        history = container.history,
        lastViewingFlow = container.history.observeLatestFor(id),
        autoPick = container.settings.settings.map { it.autoPick.enabled },
        loadDetails = { container.detailsWithFallback(id).also(container.recommendations::noteDetails) },
        loadEpisodes = { season -> container.catalog().episodes(id, season) },
        onDetailsLoaded = container.recommendations::noteDetails,
        catalogConfiguration = container.settings.settings
            .map { CatalogConfigSlot(container.catalogConfiguration(it), it) }
            .distinctUntilChanged(),
        observeDetailsFor = { cfg ->
            kotlinx.coroutines.flow.flow {
                val settings = (cfg as? CatalogConfigSlot)?.settings ?: container.settings.current()
                val observed = try { container.catalog(settings).observeDetails(id) }
                catch (e: CatalogException) { kotlinx.coroutines.flow.flowOf(CatalogEntryState<MediaDetails>(refreshError = e.error)) }
                val stream = container.catalogMetadataCache(settings).details(id, observed)
                stream.enrichOpenedDetails(id,
                    enrich = { base -> container.enrichCatalogDetails(settings, base) },
                    fallback = { container.fallbackCatalogDetails(settings, id) },
                ).collect { emit(it) }
            }
        },
        invalidateDetailsFor = { cfg ->
            val catalog = (cfg as? CatalogConfigSlot)?.let { container.catalog(it.settings) } ?: container.catalog()
            catalog.invalidateDetails(id)
        },
        observeEpisodesFor = { cfg, season ->
            kotlinx.coroutines.flow.flow {
                val settings = (cfg as? CatalogConfigSlot)?.settings ?: container.settings.current()
                val observed = container.catalog(settings).observeEpisodes(id, season)
                val stream = container.catalogMetadataCache(settings).episodes(id, season, observed)
                stream.collect { emit(it) }
            }
        },
        invalidateEpisodesFor = { cfg, season ->
            val catalog = (cfg as? CatalogConfigSlot)?.let { container.catalog(it.settings) } ?: container.catalog()
            catalog.invalidateEpisodes(id, season)
        },
    ) { container.cancelWithProfile(checkNotNull(viewModelScope.coroutineContext[Job])) }

    private val _contentState = MutableStateFlow(DetailsContentState())
    val contentState = _contentState.asStateFlow()
    private val _details = MutableStateFlow<LoadState<MediaDetails>>(LoadState.Loading)
    val details = _details.asStateFlow()
    private val _episodes = MutableStateFlow(app.plasmatv.tv.ui.details.SeasonEpisodesState(null, LoadState.Loading))
    val episodes = _episodes.asStateFlow()
    /** Last viewing of this title, for «Продолжить»; refreshed when the screen returns. */
    private val _lastViewing = MutableStateFlow<app.plasmatv.tv.data.history.ContinueEntry?>(null)
    val lastViewing = _lastViewing.asStateFlow()
    /** The first history read finished: before it a series cannot know which episode to pick for. */
    private val lastLoaded = MutableStateFlow(false)
    val historyReady = lastLoaded.asStateFlow()
    private val _markEpisode = MutableStateFlow<EpisodeRef?>(null)
    val markEpisode = _markEpisode.asStateFlow()
    private val _undoMark = MutableStateFlow<WatchedEntity?>(null)
    val undoMark = _undoMark.asStateFlow()
    private val _markError = MutableStateFlow(false)
    val markError = _markError.asStateFlow()
    private var markJob: Job? = null

    fun setWatched(episode: EpisodeRef?, watched: Boolean) {
        val key = when (id.type) {
            MediaType.MOVIE -> id.key
            MediaType.SERIES -> episode?.takeIf { it.series == id }?.let(::episodeKey) ?: return
        }
        val h = history ?: return
        saveMark {
            val mark = h.setWatched(key, watched)
            _markEpisode.value = episode.takeIf { watched }
            _undoMark.value = mark.takeIf { watched }
        }
    }

    fun undoWatched(mark: WatchedEntity) {
        if (_undoMark.value != mark) return
        val h = history ?: return
        saveMark {
            h.undoWatched(mark)
            _markEpisode.value = null
            dismissUndo(mark)
        }
    }

    fun dismissUndo(mark: WatchedEntity) {
        if (_undoMark.value == mark) _undoMark.value = null
    }

    fun dismissMarkError() { _markError.value = false }

    private fun saveMark(write: suspend () -> Unit) {
        if (markJob?.isActive == true) return
        _markError.value = false
        markJob = viewModelScope.launch {
            try { write() }
            catch (e: CancellationException) { throw e }
            catch (_: Exception) { _markError.value = true }
        }
    }

    /** Щель 4 закрыта: поток вместо однократного чтения — обмен, пришедший на открытой карточке,
      * обновляет «Продолжить» сам; смена отметки сбрасывает выбранный эпизод, как и раньше. */
    private fun observeLastViewing() {
        val flow = lastViewingFlow ?: history?.observeLatestFor(id) ?: return
        viewModelScope.launch {
            try {
                flow.collect { latest ->
                    if (latest != _lastViewing.value && lastLoaded.value) _markEpisode.value = null
                    _lastViewing.value = latest
                    lastLoaded.value = true
                }
            } catch (e: CancellationException) { throw e } catch (_: Exception) { }
        }
    }
    val watchedEpisodes = if (id.type == MediaType.SERIES && history != null) history.observeWatchedEpisodes(id)
        else kotlinx.coroutines.flow.flowOf(emptyMap<EpisodeRef, Boolean>())
    private var latestConfiguration: Any? = null
    private fun displayedConfiguration(): Any? = _contentState.value.configuration ?: latestConfiguration
    private fun isConfigMismatchWithoutConfigAwareLoader(): Boolean =
        observeEpisodesFor == null && loadEpisodesFor == null &&
            _contentState.value.details is LoadState.Content &&
            _contentState.value.configuration != latestConfiguration

    private val seasons = (when {
        observeEpisodesFor != null -> app.plasmatv.tv.ui.details.SeasonEpisodes(
            viewModelScope,
            observe = { season -> observeEpisodesFor(displayedConfiguration(), season) },
            invalidate = invalidateEpisodesFor?.let { inv -> { season -> inv(displayedConfiguration(), season) } },
        )
        loadEpisodesFor != null -> app.plasmatv.tv.ui.details.SeasonEpisodes(viewModelScope) { season ->
            loadEpisodesFor(displayedConfiguration(), season)
        }
        observeEpisodes != null -> app.plasmatv.tv.ui.details.SeasonEpisodes(viewModelScope, observeEpisodes, invalidateEpisodes)
        else -> app.plasmatv.tv.ui.details.SeasonEpisodes(viewModelScope, loadEpisodes)
    }).also { it.onStateChanged = ::onSeasonStateChanged }
    private var desiredSeason: Int? = null
    private var stagedJob: Job? = null
    private var configGeneration = 0
    fun loadSeason(number: Int) {
        desiredSeason = number
        if (stagedJob?.isActive == true) return
        if (isConfigMismatchWithoutConfigAwareLoader()) {
            if (!seasons.selectCached(number)) {
                stageConfigurationReload()
            }
            return
        }
        seasons.load(number)
    }
    fun retrySeason(number: Int) {
        desiredSeason = number
        if (stagedJob?.isActive == true) return
        if (isConfigMismatchWithoutConfigAwareLoader()) {
            stageConfigurationReload()
            return
        }
        seasons.retry(number)
    }
    fun cancelSeason() = seasons.cancel()
    private var job: Job? = null

    private fun publish(next: DetailsContentState) {
        _contentState.value = next
        _details.value = next.details
        _episodes.value = next.episodes
    }

    private fun onSeasonStateChanged(epState: app.plasmatv.tv.ui.details.SeasonEpisodesState) {
        if (stagedJob?.isActive == true) return
        publish(_contentState.value.copy(
            episodes = epState,
            selectedSeason = epState.season ?: _contentState.value.selectedSeason,
        ))
    }

    /** «Смотреть» (8.10): off in settings → it opens the release list. Nothing is searched here. */
    val autoPickEnabled = autoPick
        .stateIn(viewModelScope, SharingStarted.Eagerly, true)
    init {
        observeLastViewing()
        val cfg = catalogConfiguration
        if (cfg == null) {
            startDetails(invalidate = false, config = null)
        } else {
            viewModelScope.launch {
                var first = true
                cfg.distinctUntilChanged().collect { config ->
                    latestConfiguration = config
                    if (first) {
                        first = false
                        startDetails(invalidate = false, config = config)
                    } else if (_contentState.value.details is LoadState.Content) {
                        stageConfigurationReload()
                    } else {
                        startDetails(invalidate = false, config = config)
                        seasons.rebind()
                    }
                }
            }
        }
    }

    fun reload() {
        if (_contentState.value.details is LoadState.Content && _contentState.value.configuration != latestConfiguration) {
            stageConfigurationReload(invalidate = true)
            return
        }
        stagedJob?.cancel()
        stagedJob = null
        startDetails(invalidate = true, config = displayedConfiguration())
    }

    private fun stageConfigurationReload(invalidate: Boolean = false) {
        stagedJob?.cancel()
        job?.cancel()
        seasons.cancel()
        val gen = ++configGeneration
        val targetConfig = latestConfiguration
        val initialSeason = desiredSeason ?: _contentState.value.selectedSeason
        stagedJob = viewModelScope.launch(ReleaseWhenUnused) {
            if (invalidate) {
                try {
                    invalidateDetailsFor?.invoke(targetConfig) ?: invalidateDetails?.invoke()
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    // Surface any error through fetchDetailsOnce below.
                }
            }
            val detailsDeferred = async { fetchDetailsOnce(targetConfig) }
            val initialSeasonDeferred = initialSeason?.let { season ->
                async { fetchSeasonOnce(targetConfig, season) }
            }
            val detailsResult = detailsDeferred.await()
            if (configGeneration != gen) {
                initialSeasonDeferred?.cancel()
                return@launch
            }
            if (detailsResult !is LoadState.Content) {
                initialSeasonDeferred?.cancel()
                markStaleAndResumeSeason()
                return@launch
            }
            val newDetails = detailsResult.value
            var prefetchedSeason = initialSeason
            var prefetchedDeferred = initialSeasonDeferred
            var committedSeason: Int?
            var committedEpisodesList: List<EpisodeSummary>?
            while (true) {
                val targetSeason = resolveSeason(newDetails.seasons, desiredSeason ?: initialSeason)
                if (targetSeason == null) {
                    prefetchedDeferred?.cancel()
                    committedSeason = null
                    committedEpisodesList = null
                    break
                }
                val epResult = if (targetSeason == prefetchedSeason && prefetchedDeferred != null) {
                    val d = prefetchedDeferred
                    prefetchedDeferred = null
                    d.await()
                } else {
                    prefetchedDeferred?.cancel()
                    prefetchedDeferred = null
                    fetchSeasonOnce(targetConfig, targetSeason)
                }
                if (configGeneration != gen) return@launch
                val latestTarget = resolveSeason(newDetails.seasons, desiredSeason ?: initialSeason)
                if (latestTarget != targetSeason) {
                    continue
                }
                if (epResult !is LoadState.Content) {
                    markStaleAndResumeSeason()
                    return@launch
                }
                committedSeason = targetSeason
                committedEpisodesList = epResult.value
                break
            }
            if (configGeneration != gen) return@launch
            desiredSeason = committedSeason
            onDetailsLoaded(newDetails)
            seasons.resetWith(committedSeason, committedEpisodesList)
            stagedJob = null
            val committedEpisodes = if (committedSeason != null && committedEpisodesList != null) {
                app.plasmatv.tv.ui.details.SeasonEpisodesState(committedSeason, LoadState.Content(committedEpisodesList))
            } else {
                app.plasmatv.tv.ui.details.SeasonEpisodesState(null, LoadState.Loading)
            }
            publish(DetailsContentState(
                details = LoadState.Content(newDetails),
                episodes = committedEpisodes,
                selectedSeason = committedSeason,
                stale = false,
                configuration = targetConfig,
            ))
            if (observeDetailsFor != null || observeDetails != null) {
                startDetails(invalidate = false, config = targetConfig)
            }
            if (committedSeason != null && (observeEpisodesFor != null || observeEpisodes != null)) {
                seasons.observeLoaded(committedSeason)
            }
        }
    }

    private fun markStaleAndResumeSeason() {
        stagedJob = null
        publish(_contentState.value.copy(stale = true))
        val resumeSeason = desiredSeason ?: _contentState.value.selectedSeason
        if (resumeSeason != null && !isConfigMismatchWithoutConfigAwareLoader() &&
            _contentState.value.episodes.stateFor(resumeSeason) is LoadState.Loading
        ) {
            seasons.load(resumeSeason)
        }
    }

    private suspend fun fetchDetailsOnce(config: Any?): LoadState<MediaDetails> {
        val flow = observeDetailsFor?.invoke(config) ?: observeDetails?.invoke()
            ?: return loadState { loadDetailsFor?.invoke(config) ?: loadDetails() }
        return try {
            flow.mapNotNull { entry ->
                val err = entry.refreshError
                val data = entry.value
                when {
                    err != null && (!err.isTransient || data == null) ->
                        LoadState.Failed(CatalogException(err).toUserMessage())
                    err != null && data != null ->
                        LoadState.Content(data)
                    data != null && !entry.refreshing ->
                        LoadState.Content(data)
                    else -> null
                }
            }.first()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            LoadState.Failed(e.toUserMessage())
        }
    }

    private suspend fun fetchSeasonOnce(config: Any?, season: Int): LoadState<List<EpisodeSummary>> {
        val flow = observeEpisodesFor?.invoke(config, season) ?: observeEpisodes?.invoke(season)
            ?: return loadState { loadEpisodesFor?.invoke(config, season) ?: loadEpisodes(season) }
        return try {
            flow.mapNotNull { entry ->
                val err = entry.refreshError
                val data = entry.value
                when {
                    err != null && (!err.isTransient || data == null) ->
                        LoadState.Failed(CatalogException(err).toUserMessage())
                    err != null && data != null ->
                        LoadState.Content(data)
                    data != null && !entry.refreshing ->
                        LoadState.Content(data)
                    else -> null
                }
            }.first()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            LoadState.Failed(e.toUserMessage())
        }
    }

    private fun resolveSeason(seasons: List<SeasonSummary>, desired: Int?): Int? {
        if (desired == null || seasons.isEmpty()) return null
        if (seasons.any { it.number == desired }) return desired
        return seasons.minByOrNull { kotlin.math.abs(it.number - desired) }?.number
    }

    private fun startDetails(invalidate: Boolean, config: Any?) {
        job?.cancel()
        val obs = observeDetailsFor?.let { f -> { f(config) } } ?: observeDetails
        if (obs == null) {
            job = viewModelScope.launch(ReleaseWhenUnused) {
                publish(_contentState.value.copy(details = LoadState.Loading, stale = false))
                val loaded = loadState { loadDetailsFor?.invoke(config) ?: loadDetails() }
                publish(_contentState.value.copy(
                    details = loaded,
                    stale = false,
                    configuration = if (loaded is LoadState.Content) config else _contentState.value.configuration,
                ))
            }
            return
        }
        job = viewModelScope.launch(ReleaseWhenUnused) {
            if (_contentState.value.details !is LoadState.Content) {
                publish(_contentState.value.copy(details = LoadState.Loading, stale = false))
            }
            if (invalidate) {
                try {
                    invalidateDetailsFor?.invoke(config) ?: invalidateDetails?.invoke()
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    // Surface any configuration/network error through observeDetails below.
                }
            }
            try {
                obs().collect { entry ->
                    currentCoroutineContext().ensureActive()
                    val err = entry.refreshError
                    val data = entry.value
                    when {
                        err != null && (!err.isTransient || data == null) ->
                            publish(_contentState.value.copy(
                                details = LoadState.Failed(CatalogException(err).toUserMessage()),
                                stale = false,
                            ))
                        data != null -> {
                            if (!entry.refreshing && err == null) onDetailsLoaded(data)
                            publish(_contentState.value.copy(
                                details = LoadState.Content(data),
                                stale = err != null,
                                configuration = config,
                            ))
                        }
                        else -> if (_contentState.value.details !is LoadState.Content) {
                            publish(_contentState.value.copy(details = LoadState.Loading, stale = false))
                        }
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                publish(_contentState.value.copy(details = LoadState.Failed(e.toUserMessage()), stale = false))
            }
        }
    }
}

class SourcesViewModel(
    private val container: AppContainer,
    val mediaId: MediaId,
    resume: Boolean = false,
    preferredEpisode: EpisodeRef? = null,
    auto: Boolean = false,
    /** Next/new episode from «Продолжить просмотр»: the release of the previous episode is tried before a new search. */
    next: Boolean = false,
    val fromStart: Boolean = false,
) : ViewModel() {
    /** Episode chosen on the card; in the «Смотреть» flow filled from history when the card had none yet. */
    var preferredEpisode: EpisodeRef? = preferredEpisode
        private set
    init { container.cancelWithProfile(checkNotNull(viewModelScope.coroutineContext[Job])) }
    val selection = TorrentSelection(
        viewModelScope,
        container.torrentSessions,
        networkKind = container.networkSpeed::currentNetworkKind,
        onSessionSpeed = container.networkSpeed::recordSession,
        engineProvider = container::torrentEngine,
    )
    /** «Смотреть» flow (8.10); null when the list was opened directly or the user asked for it. */
    private val _auto = MutableStateFlow<AutoRun?>(if (auto) AutoRun.Waiting else null)
    val auto = _auto.asStateFlow()
    private var autoJob: Job? = null
    private val _title = MutableStateFlow<String?>(null)
    val title = _title.asStateFlow()
    private val _artwork = MutableStateFlow<Artwork?>(null)
    val artwork = _artwork.asStateFlow()

    private val detailsMutex = Mutex()
    private val _loadedDetails = MutableStateFlow<MediaDetails?>(null)
    val loadedDetails = _loadedDetails.asStateFlow()
    private var visibleSettings: AppSettings? = null
    private var resumePending = resume
    /** Release opened by «Продолжить»: the results focus it after the user backs out (Google TV, 4K HDR check). */
    var resumedHash: InfoHash? = null
        private set
    private val releaseStates = mutableMapOf<String, SearchState>()
    private val _releaseSearch = MutableStateFlow<SearchState?>(null)
    val releaseSearch = _releaseSearch.asStateFlow()
    val searchDeviceState = container.settings.searchDeviceState
    internal val sources = SourceTabs(viewModelScope, emptyList(), {}, dynamicOptions = true) { id, _, refresh ->
        coordinatedSearch(id, loadDetails(), refresh) { state ->
            releaseStates[id] = state
            _releaseSearch.value = state
        }
    }

    internal fun sourceOptions(settings: AppSettings): Map<String, SearchEndpointSettings> = buildMap {
        put(AUTO_SOURCE, SearchEndpointSettings(settings.searchServers.servers.toString(), ""))
        settings.searchServers.servers.filter { it.enabled }.forEach { server ->
            put(server.id.value, SearchEndpointSettings(server.baseUrl, "", server.name))
        }
    }

    internal fun selectSource(id: String, remember: Boolean) {
        if (sources.tab.value?.adapterId != id) _releaseSearch.value = releaseStates[id]
        sources.select(id)
        if (remember) viewModelScope.launch {
            container.settings.updateSearchServers({ it.copy(mode = sourceMode(id)) })
        }
    }

    internal fun reloadReleaseSearch() {
        _releaseSearch.value = null
        sources.reload()
    }

    internal fun stopReleaseSearch() {
        sources.stop()
        _releaseSearch.value = null
    }

    private suspend fun coordinatedSearch(
        id: String,
        details: MediaDetails,
        refresh: Boolean = false,
        onState: (SearchState) -> Unit = {},
    ): List<SourceCandidate> {
        val query = app.plasmatv.tv.ui.details.searchQuery(mediaId, details)
        val end = container.searchCoordinator.search(query, sourceMode(id), refresh)
            .first { state -> onState(state); state !is SearchState.Trying }
        return when (end) {
            is SearchState.Results -> end.items
            is SearchState.Empty -> emptyList()
            is SearchState.Offline -> throw TorrentSearchException(TorrentSearchError.Unreachable)
            is SearchState.PinnedFailed -> throw TorrentSearchException(TorrentSearchError.Unreachable)
            else -> throw TorrentSearchException(TorrentSearchError.Timeout)
        }
    }

    private fun configuredSource(settings: AppSettings): String =
        (settings.searchServers.mode as? SearchMode.Pinned)?.serverId?.value ?: AUTO_SOURCE

    private fun sourceMode(id: String): SearchMode =
        if (id == AUTO_SOURCE) SearchMode.Auto else SearchMode.Pinned(SearchServerId(id))

    companion object {
        internal const val AUTO_SOURCE = "auto"
    }

    init {
        if (auto) autoJob = viewModelScope.launch { if (!(next && openPreviousRelease())) startAuto() }
        if (resume) viewModelScope.launch {
            try {
                val entry = try { container.history.latestFor(mediaId) } catch (e: CancellationException) { throw e } catch (_: Exception) { null }
                val candidate = entry?.let(::resumeCandidate) ?: return@launch
                val fileId = entry.source.value.substringAfterLast('/').toIntOrNull() ?: return@launch
                _title.value = entry.title
                resumedHash = candidate.locator.infoHash
                launch { loadState { loadDetails() } }
                selection.select(candidate, TorrentFileId(fileId))
                selection.state.first { it !is TorrentSelectionState.Opening }
            } finally {
                resumePending = false
                if (selection.state.value == TorrentSelectionState.Idle) visibleSettings?.let(::showResults)
            }
        }
    }

    private suspend fun loadDetails(): MediaDetails = detailsMutex.withLock {
        _loadedDetails.value ?: container.detailsWithFallback(mediaId).also {
            currentCoroutineContext().ensureActive()
            _loadedDetails.value = it
            _title.value = it.summary.title
            _artwork.value = it.summary.artwork
        }
    }

    suspend fun fileEpisodes(season: Int): List<EpisodeSummary> = container.catalog().episodes(mediaId, season)

    override fun onCleared() { selection.clear() }

    /** Search + rules of the «Смотреть» flow; runs in [viewModelScope], so leaving the screen cancels it. */
    private var pickSearch: Pair<String, Map<String, app.plasmatv.tv.data.SearchEndpointSettings>>? = null
    private val picker = app.plasmatv.tv.ui.details.WatchPickSearch(
        search = { details, refresh -> coordinatedSearch(checkNotNull(pickSearch).first, details, refresh) { _releaseSearch.value = it } },
        capabilities = { container.tvCapabilities.await() },
        measuredSpeed = container.networkSpeed::effectiveSpeedMbps,
    )

    suspend fun measuredSpeedMbps(): Double? = container.networkSpeed.effectiveSpeedMbps()

    /**
     * «Смотреть» (8.10, owner 2026-11-24): the search starts here, when the user asked to watch, not
     * when the card opens. Then the best release opens; the file is chosen by [autoFile].
     */
    private suspend fun startAuto(refresh: Boolean = false) {
        val settings = container.settings.current()
        if (!settings.autoPick.enabled) { _auto.value = null; return }
        val id = configuredSource(settings)
        pickSearch = id to sourceOptions(settings)
        val (details, key) = try { loadDetails() to playbackReleaseKey(id, settings) }
        catch (e: CancellationException) { throw e
        } catch (e: Exception) {
            val message = e.toUserMessage()
            _auto.value = AutoRun.Failed(message.text, searchFailed = true, message = message)
            return
        }
        if (preferredEpisode == null && mediaId.type == MediaType.SERIES) {
            val last = try { container.history.latestFor(mediaId) } catch (e: CancellationException) { throw e } catch (_: Exception) { null }
            preferredEpisode = app.plasmatv.tv.ui.details.watchEpisode(mediaId, details.seasons, last)
        }
        pickedWith = settings.autoPick
        picker.run(key, true, settings.autoPick, details, preferredEpisode, refresh)
        when (val pick = picker.state.value) {
            is app.plasmatv.tv.ui.details.WatchPick.Picked -> open(AutoRun.Running(pick.ranked, 0, pick.preferences))
            is app.plasmatv.tv.ui.details.WatchPick.Failed -> _auto.value = AutoRun.Failed(pick.reason, pick.searchFailed, pick, pick.message)
            else -> _auto.value = null
        }
    }

    /**
     * The release the previous episode was watched from, when it has this episode's file (docs/29-recommendations.md);
     * false hands over to the usual «Смотреть» search. A release that cannot name the file is not guessed.
     */
    private suspend fun openPreviousRelease(): Boolean {
        if (preferredEpisode == null) return false
        val entry = try { container.history.latestFor(mediaId) } catch (e: CancellationException) { throw e } catch (_: Exception) { null }
        val candidate = entry?.let(::resumeCandidate) ?: return false
        open(AutoRun.Running(listOf(candidate), 0))
        val state = selection.state.first { it !is TorrentSelectionState.Opening }
        if (state is TorrentSelectionState.Preparing || state is TorrentSelectionState.Ready) return true
        selection.clear()
        _auto.value = AutoRun.Waiting
        return false
    }

    private fun open(run: AutoRun.Running) {
        _auto.value = run
        val source = run.ranked[run.index]
        val series = mediaId.takeIf { it.type == MediaType.SERIES }
        selection.select(source, chooseFile = { metadata ->
            val confirmed = series?.let { container.history.observeEpisodeFiles(it).first() }.orEmpty()
            val manual = series?.let { container.history.observeManualEpisodeFiles(it, metadata.infoHash).first() }.orEmpty()
            val file = withContext(Dispatchers.Default) {
                app.plasmatv.tv.ui.details.autoFile(metadata, series, preferredEpisode, confirmed, source.seasons, source.title, manual)
            }
            // Playing a file for this episode confirms the match, as choosing it in the file list would;
            // a single-file release is recorded on the way to the player (SourcesScreen).
            if (file != null && series != null && preferredEpisode != null && metadata.videoFiles.size > 1) {
                val key = app.plasmatv.tv.data.history.SourceKey.torrent(metadata.infoHash, file.id)
                if (confirmed[key] == null && file.path !in manual) try { container.history.confirmEpisodeFiles(series, mapOf(key to preferredEpisode)) }
                    catch (e: CancellationException) { throw e } catch (_: Exception) { }
            }
            file
        })
    }

    /** «Следующая раздача» on a stalled start; null when the ranked candidates are used up. */
    val nextAuto: (() -> Unit)? get() {
        val run = _auto.value as? AutoRun.Running ?: return null
        if (run.index + 1 >= run.ranked.size) return null
        return { open(run.copy(index = run.index + 1)) }
    }

    private var pickedWith: AutoPickPreferences? = null

    /** After «Изменить предпочтения»: a failed pick runs again with the new rules, without a new search. */
    fun preferencesChanged(prefs: AutoPickPreferences) {
        if (_auto.value !is AutoRun.Failed || pickedWith == null || prefs == pickedWith) return
        _auto.value = AutoRun.Waiting
        autoJob?.cancel()
        autoJob = viewModelScope.launch { startAuto() }
    }

    /** Leaves the «Смотреть» flow for the full list; releases the auto-picked session. */
    fun showAllSources() {
        autoJob?.cancel()
        selection.clear()
        // The list starts from the search the pick already made: no second request.
        val search = pickSearch
        val found = picker.results
        if (search != null && found != null) sources.prefill(search.first, search.second, found)
        _auto.value = null
    }

    private val _playerSearch = MutableStateFlow<SearchState?>(null)

    private val playerReleases = PlaybackReleaseMemory()

    internal fun playerSearchSources(settings: AppSettings) = app.plasmatv.tv.playback.PlaybackSearchSources(
        settings.searchServers.servers,
        sources.tab.value?.adapterId ?: configuredSource(settings),
        searchDeviceState,
        _playerSearch.asStateFlow(),
        ::playbackReleases,
        { id -> selectSource(id, remember = true) },
        ::previousPlaybackReleases,
    )

    internal suspend fun playbackReleases(refresh: Boolean): List<SourceCandidate> = playbackReleases(null, refresh)

    private suspend fun playbackReleases(source: String?, refresh: Boolean): List<SourceCandidate> {
        val settings = container.settings.current()
        val id = playbackSourceId(source, settings)
        val details = loadDetails()
        val key = playbackReleaseKey(id, settings)
        return coordinatedSearch(id, details, refresh) { _playerSearch.value = it }
            .also { playerReleases.remember(key, it) }
    }

    private suspend fun previousPlaybackReleases(source: String?): List<SourceCandidate>? {
        val settings = container.settings.current()
        val key = playbackReleaseKey(playbackSourceId(source, settings), settings)
        return playerReleases.previous(key) ?: picker.resultsFor(key)
    }

    private suspend fun playbackReleaseKey(id: String, settings: AppSettings): PlaybackReleaseKey =
        playbackReleaseKeyOf(id, container.searchEndpoints(settings.searchServers.servers))

    private fun playbackSourceId(source: String?, settings: AppSettings): String {
        val options = sourceOptions(settings)
        return source?.takeIf { it in options } ?: sources.tab.value?.adapterId?.takeIf { it in options } ?: configuredSource(settings)
    }

    internal fun retryWatchSearch() {
        _auto.value = AutoRun.Waiting
        _releaseSearch.value = null
        autoJob?.cancel()
        autoJob = viewModelScope.launch { startAuto(refresh = true) }
    }

    internal suspend fun releaseCapabilities() = container.tvCapabilities.await()

    internal suspend fun playbackDetails() = loadDetails()

    fun showResults(settings: AppSettings) {
        visibleSettings = settings
        if (!resumePending) sources.show(sourceOptions(settings), configuredSource(settings))
    }

    fun hideResults() {
        visibleSettings = null
        sources.hide()
    }
}

/** State of the «Смотреть» flow on the releases screen (8.10). */
sealed interface AutoRun {
    /** Searching and choosing: «Подбираем раздачу…». */
    data object Waiting : AutoRun
    /** Playing [ranked] at [index]; earlier ones stalled or failed. [summary] describes the best one. */
    data class Running(val ranked: List<SourceCandidate>, val index: Int, val preferences: app.plasmatv.core.model.source.AutoPickPreferences? = null) : AutoRun
    /** Nothing fits the preferences, or [searchFailed]: [reason] is shown on the pick screen. */
    data class Failed(
        val reason: String,
        val searchFailed: Boolean = false,
        val pick: app.plasmatv.tv.ui.details.WatchPick.Failed? = null,
        val message: UserMessage? = null,
    ) : AutoRun
}

/** Source for a history entry: its stored public magnet, else a bare magnet from the infohash (DHT). */
internal fun resumeCandidate(entry: app.plasmatv.tv.data.history.ContinueEntry): SourceCandidate? {
    val hash = InfoHash.parse(entry.source.value.substringAfter("btih:").substringBefore('/')) ?: return null
    val uri = entry.magnet?.takeIf { InfoHash.fromMagnet(it) == hash } ?: "magnet:?xt=urn:btih:${hash.hex}"
    return SourceCandidate(
        ProviderId("history"), "history:${hash.hex}", entry.filePath.substringBefore('/').ifBlank { entry.filePath }, emptyList(),
        TorrentLocator.Magnet(uri, hash), null, null, null, null, java.time.Instant.ofEpochMilli(entry.updatedAtMs),
        null, null, emptySet(), null, null, emptyList(), emptyList(), emptySet(), emptySet(), null,
    )
}


/** What a player search ran against: the source and the exact servers/providers it used. */
internal data class PlaybackReleaseKey(
    val id: String,
    val endpoints: List<Pair<SearchServer, TorrentSearchProvider>>,
)

internal fun playbackReleaseKeyOf(id: String, all: List<SearchEndpoint>): PlaybackReleaseKey =
    PlaybackReleaseKey(
        id,
        all.filter { it.server.enabled && (id == SourcesViewModel.AUTO_SOURCE || it.server.id.value == id) }
            .map { it.server to it.provider },
    )

/** Last player search; shown as «previous» only for the same [PlaybackReleaseKey]. */
internal class PlaybackReleaseMemory {
    private var last: Pair<PlaybackReleaseKey, List<SourceCandidate>>? = null
    fun remember(key: PlaybackReleaseKey, releases: List<SourceCandidate>) { last = key to releases }
    fun previous(key: PlaybackReleaseKey): List<SourceCandidate>? = last?.takeIf { it.first == key }?.second
}
