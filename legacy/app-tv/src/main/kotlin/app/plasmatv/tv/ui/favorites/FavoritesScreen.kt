package app.plasmatv.tv.ui.favorites

import app.plasmatv.tv.R
import app.plasmatv.tv.ui.profile.rememberProfileText
import app.plasmatv.design.LocalUiLanguage
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import app.plasmatv.core.model.media.EpisodeRef
import app.plasmatv.core.model.media.MediaDetails
import app.plasmatv.core.model.media.MediaId
import app.plasmatv.core.model.media.MediaSummary
import app.plasmatv.core.model.media.MediaType
import app.plasmatv.design.*
import app.plasmatv.tv.data.tmdbImageUrl
import app.plasmatv.tv.data.currentArtwork
import app.plasmatv.tv.data.tmdbImageBase
import app.plasmatv.tv.data.FavoriteEntry
import app.plasmatv.tv.di.AppContainer
import app.plasmatv.tv.ui.LoadState
import app.plasmatv.tv.ui.components.EmptyView
import app.plasmatv.tv.ui.components.PosterCard
import app.plasmatv.tv.ui.components.TitleList
import app.plasmatv.tv.ui.components.titleMenu
import app.plasmatv.tv.ui.loadState
import java.time.LocalDate
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

class FavoritesViewModel(private val container: AppContainer) : ViewModel() {
    init { container.cancelWithProfile(checkNotNull(viewModelScope.coroutineContext[kotlinx.coroutines.Job])) }

    /** Null until the store answers: the empty state must not flash before the list. */
    val entries: StateFlow<List<FavoriteEntry>?> = container.favorites.entries
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    private val _details = MutableStateFlow<Map<MediaId, MediaDetails>>(emptyMap())
    private val requested = HashSet<MediaId>()
    private val gate = Semaphore(DETAILS_PARALLELISM)

    /** Movies/series with anything in the history (for «Не смотрел»). */
    val started: StateFlow<Set<String>> = combine(container.watchStates,
        container.history.observeHistory().map { list -> list.map { it.media.key } }) { states, history -> startedKeys(states, history) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptySet())

    /** Display data: catalog details in the current profile language when loaded, else the bookmark's own cache. */
    val items: StateFlow<List<FavoriteEntry>?> = combine(entries, _details, container.settings.settings) { list, details, settings ->
        list?.map { e ->
            val resolved = details[e.summary.id]?.let { e.copy(summary = it.summary, cached = true) } ?: e
            resolved.copy(summary = resolved.summary.currentArtwork(settings.tmdbImageBase))
        }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    /** 8.11 «Новые серии»: newest air date first. Empty offline or while details load. */
    val newEpisodes: StateFlow<List<NewEpisode>> = combine(items, _details, container.watchStates, container.settings.settings) { list, details, states, settings ->
        val today = LocalDate.now()
        list.orEmpty().mapNotNull { e -> newEpisodeOf(e.summary, details[e.summary.id]?.lastAiredEpisode?.let { episode ->
            if (e.summary.id.namespace == MediaId.TMDB) episode.copy(stillUrl = tmdbImageUrl(episode.stillUrl, settings.tmdbImageBase, "w300")) else episode
        }, states, today) }
            .sortedByDescending { it.episode.airDate }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    private var lastConfig: Pair<String, String>? = null

    init {
        // Refresh catalog details in the active profile language (and last aired episode for series).
        // Failures stay silent: the grid works from the local cache and the block simply does not appear.
        viewModelScope.launch {
            combine(
                entries.filterNotNull(),
                container.settings.settings.map { it to container.catalogConfiguration(it) }.distinctUntilChanged { a, b -> a.second == b.second },
            ) { list, (settings, config) -> Triple(list, settings, config) }.collect { (list, settings, config) ->
                if (lastConfig != null && lastConfig != config) {
                    _details.value = emptyMap()
                    requested.clear()
                }
                lastConfig = config
                list.map { it.summary.id }.filter(requested::add)
                    .forEach { id -> launch { loadDetails(id, settings, config) } }
            }
        }
    }

    private suspend fun loadDetails(id: MediaId, settings: app.plasmatv.tv.data.AppSettings, config: Pair<String, String>) {
        val details = gate.withPermit { (loadState { container.catalog(settings).details(id) } as? LoadState.Content)?.value }
        if (lastConfig != config) return
        if (details != null) _details.update { it + (id to details) } else requested.remove(id)
    }

    private companion object { const val DETAILS_PARALLELISM = 4 }
}

/** «Избранное» (18-design-system.md 8.11). */
@Composable
fun FavoritesScreen(vm: FavoritesViewModel, onDetails: (MediaId) -> Unit, onEpisode: (EpisodeRef) -> Unit, onCatalog: () -> Unit) {
    val text = rememberProfileText()
    val language = LocalUiLanguage.current
    val all by vm.items.collectAsState()
    val started by vm.started.collectAsState()
    val newEpisodes by vm.newEpisodes.collectAsState()
    var sortName by rememberSaveable { mutableStateOf(FavoritesSort.RECENT.name) }
    var filterName by rememberSaveable { mutableStateOf(FavoritesFilter.ALL.name) }
    val sort = FavoritesSort.valueOf(sortName)
    val filter = FavoritesFilter.valueOf(filterName)
    var choosingSort by remember { mutableStateOf(false) }
    // Survives a trip to the details page: focus comes back to the card it left from.
    var focusedKey by rememberSaveable { mutableStateOf<String?>(null) }
    val list = all
    val shown = remember(list, sort, filter, started) {
        sortFavorites(list.orEmpty(), sort).map { it.summary }.filter { filter.accepts(it, started) }
    }
    // New episodes belong to series; the movies tab does not show them.
    val fresh = if (filter == FavoritesFilter.MOVIES) emptyList() else newEpisodes.filter { n -> shown.any { it.id == n.series.id } }
    val cards = remember { mutableMapOf<String, FocusRequester>() }
    fun card(key: String) = cards.getOrPut(key) { FocusRequester() }
    val firstTab = remember { FocusRequester() }
    val sortButton = remember { FocusRequester() }
    val grid = rememberLazyGridState()
    // Up/Down keep the column in every row (GridFocus), like the catalog grid.
    val gridFocus = rememberGridFocus(grid, GRID_COLUMNS)
    val today = remember(newEpisodes) { LocalDate.now() }

    // Initial focus once the store answers: the remembered card, else the first poster, else the tabs.
    // Later loads (new episodes appearing above) never move it.
    var focusPlaced by remember { mutableStateOf(false) }
    LaunchedEffect(list != null) {
        if (list == null || focusPlaced) return@LaunchedEffect
        val target = focusedKey?.takeIf { key -> shown.any { posterKey(it) == key } } ?: shown.firstOrNull()?.let(::posterKey)
        val index = shown.indexOfFirst { posterKey(it) == target }
        if (index >= 0) grid.scrollToItem(index + headerItems(fresh))
        withFrameNanos { }
        focusPlaced = runCatching { if (target != null) card(target).requestFocus() else firstTab.requestFocus() }.getOrDefault(false)
            || list.isEmpty()
    }

    Column(Modifier.fillMaxSize().padding(start = PlasmaSpace.ContentStart, top = PlasmaSpace.x6)) {
        Row(Modifier.padding(end = PlasmaSpace.SafeEnd).height(PlasmaSpace.x12), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(PlasmaSpace.x4)) {
            Text(text(R.string.favorites_title), style = MaterialTheme.typography.headlineLarge)
            if (!list.isNullOrEmpty()) Text(favoritesCount(list.map { it.summary }, text), style = MaterialTheme.typography.bodySmall,
                color = PlasmaColors.TextTertiary)
            Spacer(Modifier.weight(1f))
            if (!list.isNullOrEmpty()) OutlinedButton(onClick = { choosingSort = true }, modifier = Modifier.focusRequester(sortButton)) {
                Text(text(sort.label))
            }
        }
        if (!list.isNullOrEmpty()) Row(Modifier.offset(x = -PlasmaSpace.x3).focusRow().padding(top = PlasmaSpace.x1), horizontalArrangement = Arrangement.spacedBy(PlasmaSpace.x1)) {
            FavoritesFilter.entries.forEach { f ->
                GenreTab(text(f.label), f == filter, onClick = { filterName = f.name },
                    modifier = if (f == FavoritesFilter.ALL) Modifier.focusRequester(firstTab) else Modifier)
            }
        }
        when {
            list == null -> SkeletonGrid(columns = 6, width = PlasmaSize.GridWidth, height = PlasmaSize.GridHeight,
                modifier = Modifier.padding(top = PlasmaSpace.x6))
            list.isEmpty() -> EmptyView(text(R.string.favorites_empty),
                text(R.string.favorites_empty_hint),
                Modifier.fillMaxHeight().padding(end = PlasmaSpace.SafeEnd), actionLabel = text(R.string.favorites_catalog), onAction = onCatalog,
                icon = PlasmaIcon.Bookmark, takeFocus = true)
            shown.isEmpty() -> Box(Modifier.fillMaxWidth().padding(top = PlasmaSpace.x10, end = PlasmaSpace.SafeEnd), contentAlignment = Alignment.Center) {
                Text(if (filter == FavoritesFilter.UNWATCHED) text(R.string.favorites_no_unwatched) else text(R.string.favorites_filter_empty),
                    style = MaterialTheme.typography.bodyLarge, color = PlasmaColors.TextSecondary)
            }
            else -> LazyVerticalGrid(GridCells.Fixed(GRID_COLUMNS), Modifier.fillMaxSize().focusBlock(), state = grid,
                contentPadding = PaddingValues(top = PlasmaSpace.x4, bottom = PlasmaSpace.x10, end = PlasmaSpace.SafeEnd),
                horizontalArrangement = Arrangement.spacedBy(PlasmaSpace.x5), verticalArrangement = Arrangement.spacedBy(PlasmaSpace.x6)) {
                if (fresh.isNotEmpty()) {
                    item(key = "new", span = { GridItemSpan(maxLineSpan) }, contentType = "new") {
                        Column(verticalArrangement = Arrangement.spacedBy(PlasmaSpace.x3)) {
                            Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(PlasmaSpace.x3)) {
                                Text(text(R.string.favorites_new), style = MaterialTheme.typography.titleLarge)
                                Text(text(R.string.favorites_new_hint), style = MaterialTheme.typography.bodySmall, color = PlasmaColors.TextTertiary)
                            }
                            // The scaled focus frame needs room on the left; the offset keeps cards aligned with the title.
                            FocusRow(Modifier.offset(x = -PlasmaSpace.x3), contentPadding = PaddingValues(start = PlasmaSpace.x3,
                                top = PlasmaSpace.x2, bottom = PlasmaSpace.x2, end = PlasmaSpace.x3),
                                horizontalArrangement = Arrangement.spacedBy(PlasmaSpace.x4)) {
                                items(fresh, key = { "new:" + it.series.id.key }) { n ->
                                    val key = "new:" + n.series.id.key
                                    NewEpisodeCard(n.series.title, newEpisodeCaption(n.episode, today, text, language),
                                        n.episode.stillUrl ?: n.series.artwork.backdropUrl, onClick = { onEpisode(n.episode.ref) },
                                        modifier = Modifier.focusRequester(card(key)).onFocusChanged { if (it.hasFocus) focusedKey = key }
                                            .titleMenu(n.series, TitleList.FAVORITES))
                                }
                            }
                        }
                    }
                    item(key = "all", span = { GridItemSpan(maxLineSpan) }, contentType = "title") {
                        Text(text(R.string.favorites_all_titles), style = MaterialTheme.typography.titleLarge)
                    }
                }
                itemsIndexed(shown, key = { _, it -> posterKey(it) }, contentType = { _, _ -> "poster" }) { index, item ->
                    val key = posterKey(item)
                    PosterCard(item, onClick = { onDetails(item.id) }, expandOnFocus = false, menu = TitleList.FAVORITES,
                        modifier = gridFocus.item(index, shown.size).focusRequester(card(key)).onFocusChanged { if (it.isFocused) focusedKey = key })
                }
            }
        }
    }

    // After the sheet closes, focus returns to the sort button (the sheet's dialog window owned it).
    var sortClosed by remember { mutableIntStateOf(0) }
    LaunchedEffect(sortClosed) { if (sortClosed > 0) { withFrameNanos { }; runCatching { sortButton.requestFocus() } } }
    if (choosingSort) OptionSheet(text(R.string.favorites_sort), { choosingSort = false; sortClosed++ }) {
        FavoritesSort.entries.forEach { s ->
            FilterChip(text(s.label), s == sort, onClick = { sortName = s.name; choosingSort = false; sortClosed++ })
        }
    }
}

private fun posterKey(item: MediaSummary) = item.id.key
private fun headerItems(fresh: List<NewEpisode>) = if (fresh.isEmpty()) 0 else 2
private const val GRID_COLUMNS = 6
