package app.plasmatv.tv.ui.catalog

import app.plasmatv.tv.ui.components.appliedFooter
import androidx.annotation.StringRes
import app.plasmatv.tv.R
import app.plasmatv.tv.ui.profile.UiText
import app.plasmatv.tv.ui.profile.rememberProfileText
import app.plasmatv.tv.ui.localized
import app.plasmatv.design.OutlinedButton
import app.plasmatv.design.Button
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.*
import androidx.compose.foundation.background
import androidx.compose.ui.Alignment
import app.plasmatv.design.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.unit.dp
import androidx.tv.material3.*
import app.plasmatv.core.model.media.CatalogSort
import app.plasmatv.core.model.media.MediaId
import app.plasmatv.core.model.media.MediaType
import app.plasmatv.tv.ui.LoadState
import app.plasmatv.tv.ui.components.PosterCard

@Composable
private fun Chip(label: String, selected: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier) {
    FilterChip(label, selected, modifier, onClick)
}

@Composable
fun CatalogScreen(vm: CatalogBrowseViewModel, onDetails: (MediaId) -> Unit, onBack: () -> Unit, onSettings: (() -> Unit)? = null, settings: app.plasmatv.tv.data.AppSettings? = null) {
    val text = rememberProfileText()
    val filter by vm.filter.collectAsState()
    val runtimeSupported by vm.runtimeSupported.collectAsState()
    val genres by vm.genres.collectAsState()
    val subgenres by vm.subgenres.collectAsState()
    val rawPaged by vm.pager.state.collectAsState()
    // Snapshot when entering the screen/settings change, like home: remote watch changes must not
    // remove the card currently under focus. The raw provider pager is unchanged.
    val watchStates = app.plasmatv.tv.ui.components.LocalWatchStates.current
    val visibility = remember(settings?.catalogHideUpcoming, settings?.catalogHideWatched, settings?.catalogMinRating) {
        CatalogVisibility.from(settings, watchStates)
    }
    val paged = remember(rawPaged, visibility) {
        if (visibility.active) rawPaged.copy(items = visibility.apply(rawPaged.items), total = null)
        else rawPaged
    }
    val forYou by vm.forYou.collectAsState()
    val split by vm.forYouSplit.collectAsState()
    val catchingUp by vm.catchingUp.collectAsState()
    var options by remember { mutableStateOf<String?>(null) }
    val first = remember { FocusRequester() }
    val filtersChip = remember { FocusRequester() }
    val sortChip = remember { FocusRequester() }
    val chosenGenre = remember { FocusRequester() }
    fun genreTab(selected: Boolean) = if (selected) Modifier.focusRequester(chosenGenre) else Modifier
    LaunchedEffect(Unit) { if (vm.focusedId == null) { withFrameNanos { }; runCatching { first.requestFocus() } } }
    // Back on Каталог: to the tabs at the top first, then to the menu.
    var atTop by remember { mutableStateOf(false) }
    var toTop by remember { mutableIntStateOf(0) }
    RegisterRootStart(atStart = { atTop }, toStart = { toTop++ })
    LaunchedEffect(toTop) { if (toTop > 0) { vm.focusedId = null; withFrameNanos { }; runCatching { first.requestFocus() } } }
    Column(Modifier.fillMaxSize().padding(start = PlasmaSpace.ContentStart, end = PlasmaSpace.SafeEnd, top = PlasmaSpace.SafeTop)) {
        Row(Modifier.focusRow().onFocusChanged { atTop = it.hasFocus }, horizontalArrangement = Arrangement.spacedBy(PlasmaSpace.x3), verticalAlignment = Alignment.CenterVertically) {
            Text(text(R.string.browse_title), style = MaterialTheme.typography.headlineLarge)
            Spacer(Modifier.width(PlasmaSpace.x3))
            SegmentedTabs(listOf(text(R.string.browse_movies), text(R.string.browse_series)), if (filter.type == MediaType.MOVIE) 0 else 1,
                { index -> vm.update { it.copy(type = if (index == 0) MediaType.MOVIE else MediaType.SERIES) } }, Modifier.focusRequester(first))
            Spacer(Modifier.weight(1f))
            // 8.3 / 7.4: «Фильтры · N» (tune) opens the right panel; sort is «Параметр: значение» (swap_vert).
            val count = filter.panelCount
            OptionChip(text(R.string.browse_filters) + if (count > 0) " · $count" else "", PlasmaIcon.Tune, count > 0, { options = "filters" },
                Modifier.focusRequester(filtersChip), expand = false)
            // 8.19: «Для вас» is the chip itself, in the active look.
            OptionChip(if (filter.sort == CatalogSort.FOR_YOU) sortLabel(filter.sort, text) else text(R.string.browse_sort_chip, sortLabel(filter.sort, text).replaceFirstChar { it.lowercase() }),
                PlasmaIcon.Sort, filter.sort != CatalogSort.POPULAR, { options = "sort" }, Modifier.focusRequester(sortChip))
        }
        Spacer(Modifier.height(PlasmaSpace.x2))
        when (val g = genres) {
            // Up from the rows below returns to the chosen genre.
            is LoadState.Content -> FocusRow(Modifier.offset(x = -PlasmaSpace.x3).enterOnChosen(chosenGenre, listOf(FocusDirection.Up)),
                horizontalArrangement = Arrangement.spacedBy(PlasmaSpace.x2), contentPadding = PaddingValues(vertical = PlasmaSpace.x2)) {
                item { GenreTab(text(R.string.browse_all), filter.genreId == null, { vm.update { it.copy(genreId = null) } }, genreTab(filter.genreId == null)) }
                items(g.value, key = { it.id }) { genre ->
                    GenreTab(genre.name, filter.genreId == genre.id, { vm.update { it.copy(genreId = genre.id) } }, genreTab(filter.genreId == genre.id))
                }
            }
            // The grid below explains a shared failure; repeat nothing here.
            is LoadState.Failed -> if (paged.error == null) Text(text(R.string.browse_genres_failed), color = PlasmaColors.TextSecondary)
            // The tabs' own height, so the grid does not move when the genres arrive (A59-P1 L5).
            LoadState.Loading -> SkeletonTabs(Modifier.padding(vertical = PlasmaSpace.x2))
        }
        SubgenreTabs(subgenres, filter.subgenreId, { id -> vm.update { it.copy(subgenreId = id) } }, vm::retrySubgenres,
            sharedFailure = paged.error != null)
        // Щель 3 исследования (7.8, макет sync-indicator-catalog.html): во время «догоняем» «Для вас»
        // показывает блок фиксированной высоты над популярной сеткой без устаревшей личной части; блок не
        // фокусируется, чип «Для вас» остаётся в фокусе, раздел не переключается.
        if (catchingUp && filter.sort == CatalogSort.FOR_YOU) {
            SyncAwareSection(catchingUp = true, caption = text(R.string.sync_section_caption_catalog), animated = true) { }
        }
        MediaGrid(paged, vm.focusedId, { vm.focusedId = it }, vm.pager::loadMore, vm::retry, onDetails,
            emptyText = text(R.string.browse_empty_hint), toTop = toTop, onSettings = onSettings,
            dividerAt = split.takeIf { filter.sort == CatalogSort.FOR_YOU }?.let { rawSplit ->
                rawPaged.items.take(rawSplit).count(visibility::shows)
            },
            manualEmptyPaging = visibility.active && paged.items.isEmpty() && paged.page >= FILTER_EMPTY_PAGE_LIMIT)
    }
    // The sheet is a dialog window: after it closes, focus goes back to the chip that opened it.
    var closed by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(closed) {
        val which = closed ?: return@LaunchedEffect
        withFrameNanos { }
        runCatching { (if (which == "sort") sortChip else filtersChip).requestFocus() }
        closed = null
    }
    val close = { closed = options; options = null }
    when (options) {
        "sort" -> OptionSheet(text(R.string.browse_sort), close) {
            CatalogSort.entries.forEach { sort ->
                when {
                    // 8.19: the personal sort is first; no history yet → visible but unavailable, the switch off → absent.
                    sort == CatalogSort.FOR_YOU && forYou == ForYouState.OFF -> Unit
                    sort == CatalogSort.FOR_YOU && forYou == ForYouState.NO_PROFILE ->
                        OptionRow(sortLabel(sort, text), text(R.string.browse_sort_for_you_soon), false, {}, enabled = false)
                    else -> OptionRow(sortLabel(sort, text), if (sort == CatalogSort.FOR_YOU) text(R.string.browse_sort_for_you_hint) else null,
                        filter.sort == sort, { vm.chooseSort(sort); close() })
                }
            }
        }
        "filters" -> CatalogFilterPanel(filter, paged, vm::update, close, runtimeSupported)
    }
}

private fun sortLabel(sort: CatalogSort, text: UiText) = text(when (sort) {
    CatalogSort.FOR_YOU -> R.string.browse_sort_for_you; CatalogSort.POPULAR -> R.string.browse_sort_popular
    CatalogSort.RATING -> R.string.browse_sort_rating; CatalogSort.NEWEST -> R.string.browse_sort_newest
})

/** Rows of the panel that open a nested choice. */
private enum class FilterRow(@StringRes val title: Int) { COUNTRY(R.string.browse_filter_country), RATING(R.string.browse_filter_rating), RUNTIME(R.string.browse_filter_runtime) }

/**
 * Filter panel of the catalog (8.15, dialog-catalog-filters.html): right panel 320 dp, «Сбросить» on
 * top, years as chips, «Страна» / «Рейтинг TMDB» / «Длительность» open a nested choice in the same
 * panel. Every change applies at once; the caption shows the count TMDB reports for the query. Back
 * in a nested choice returns to the panel, Back in the panel closes it.
 */
private val countryChoices: List<String?> = listOf<String?>(null) + COUNTRY_CODES

@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
private fun CatalogFilterPanel(filter: BrowseFilter, paged: PagedItems, update: ((BrowseFilter) -> BrowseFilter) -> Unit, onClose: () -> Unit, runtimeSupported: Boolean = true) {
    var nested by remember { mutableStateOf<FilterRow?>(null) }
    val rows = remember { FilterRow.entries.associateWith { FocusRequester() } }
    var returnTo by remember { mutableStateOf<FilterRow?>(null) }
    LaunchedEffect(nested, returnTo) {
        val row = returnTo ?: return@LaunchedEffect
        if (nested != null) return@LaunchedEffect
        withFrameNanos { }
        runCatching { rows.getValue(row).requestFocus() }
        returnTo = null
    }
    // Entering a nested choice: focus on the current value (the row that had focus is gone).
    val chosen = remember { FocusRequester() }
    LaunchedEffect(nested) {
        if (nested == null) return@LaunchedEffect
        withFrameNanos { }
        runCatching { chosen.requestFocus() }
    }
    val back = { val open = nested; if (open != null) { returnTo = open; nested = null } else onClose() }
    val text = rememberProfileText()
    val language = LocalUiLanguage.current
    val applied = text(R.string.filter_applied_now)
    val footer = when {
        paged.error != null -> paged.error.localized(language).text.let { if (paged.stale) text(R.string.browse_filter_stale_colon, it) else it }
        paged.loading || paged.total == null -> appliedFooter(applied, null)
        else -> appliedFooter(applied, foundText(paged.total, filter.type, text)!!.replaceFirstChar { it.lowercase() })
    }
    OptionSheet(nested?.let { text(it.title) } ?: text(R.string.browse_filters), back, footer = footer,
        headerAction = if (nested == null && filter.panelCount > 0) ({ GhostButton(onClick = { update { it.resetPanel() } }) { Text(text(R.string.browse_filter_reset)) } }) else null) {
        when (val open = nested) {
            null -> {
                Text(text(R.string.browse_filter_years), style = MaterialTheme.typography.bodySmall, color = PlasmaColors.TextSecondary)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(PlasmaSpace.x2), verticalArrangement = Arrangement.spacedBy(PlasmaSpace.x2)) {
                    YearRange.entries.filter { it != YearRange.ANY }.forEach { y ->
                        // OK on the chosen decade clears it again.
                        Chip(text(y.label), filter.years == y, { update { it.copy(years = if (it.years == y) YearRange.ANY else y) } })
                    }
                }
                FilterRow.entries.filter { runtimeSupported || it != FilterRow.RUNTIME }.forEach { row ->
                    val value = when (row) {
                        FilterRow.COUNTRY -> filter.country?.let { countryName(it, text) } ?: text(R.string.browse_any)
                        FilterRow.RATING -> text(filter.rating.label)
                        FilterRow.RUNTIME -> text(filter.runtime.label(filter.type))
                    }
                    SettingRow(text(row.title), value, { nested = row }, Modifier.focusRequester(rows.getValue(row)))
                }
            }
            else -> {
                val choices: List<Pair<String, Boolean>> = when (open) {
                    FilterRow.COUNTRY -> countryChoices.map { code -> (code?.let { countryName(it, text) } ?: text(R.string.browse_any)) to (filter.country == code) }
                    FilterRow.RATING -> RatingFloor.entries.map { text(it.label) to (filter.rating == it) }
                    FilterRow.RUNTIME -> RuntimeRange.entries.map { text(it.label(filter.type)) to (filter.runtime == it) }
                }
                choices.forEachIndexed { index, (label, selected) ->
                    SettingRow(label, null, {
                        when (open) {
                            FilterRow.COUNTRY -> update { it.copy(country = countryChoices[index]) }
                            FilterRow.RATING -> update { it.copy(rating = RatingFloor.entries[index]) }
                            FilterRow.RUNTIME -> update { it.copy(runtime = RuntimeRange.entries[index]) }
                        }
                        back()
                    }, if (selected) Modifier.focusRequester(chosen) else Modifier, trailing = { if (selected) PlasmaIconImage(PlasmaIcon.Check) })
                }
            }
        }
    }
}

/** Endless poster grid: next page near the end, focus restored to the last focused title. */
@Composable
fun MediaGrid(
    paged: PagedItems,
    focusedId: String?,
    onFocused: (String) -> Unit,
    loadMore: () -> Unit,
    retry: () -> Unit,
    onDetails: (MediaId) -> Unit,
    emptyText: String,
    columns: Int = 6,
    emptyTitle: String? = null,
    /** Increment to return the grid to its first row (Back on a root screen). */
    toTop: Int = 0,
    onSettings: (() -> Unit)? = null,
    /** «Для вас»: the first [dividerAt] titles are personal; a full-width line «Дальше — популярное» follows them. */
    dividerAt: Int? = null,
    /** Explicit action instead of scanning an unlimited number of hidden pages. */
    manualEmptyPaging: Boolean = false,
) {
    val text = rememberProfileText()
    val tileWidth = PlasmaSize.GridWidth
    val tileHeight = PlasmaSize.GridHeight
    val grid = rememberLazyGridState()
    // Up/Down keep the column in every row, visited or not (rows with memory are MediaRow's rule, not a grid's).
    val gridFocus = rememberGridFocus(grid, columns)
    LaunchedEffect(toTop) { if (toTop > 0) grid.scrollToItem(0) }
    val restore = remember { FocusRequester() }
    var restored by remember { mutableStateOf(false) }
    LaunchedEffect(paged.items.isNotEmpty()) {
        val index = paged.items.indexOfFirst { it.id.key == focusedId }
        if (!restored && index >= 0) {
            grid.scrollToItem(index)
            withFrameNanos { }
            runCatching { restore.requestFocus() }
            restored = true
        }
    }
    val nearEnd by remember { derivedStateOf {
        val last = grid.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0
        last >= grid.layoutInfo.totalItemsCount - 14
    } }
    LaunchedEffect(nearEnd, paged.items.size, paged.page, manualEmptyPaging) {
        if (nearEnd && paged.error == null && !manualEmptyPaging) loadMore()
    }
    Box(Modifier.fillMaxSize()) {
        LazyVerticalGrid(GridCells.Fixed(columns), modifier = Modifier.focusBlock(), state = grid, contentPadding = PaddingValues(vertical = PlasmaSpace.x3),
            horizontalArrangement = Arrangement.spacedBy(PlasmaSpace.x5), verticalArrangement = Arrangement.spacedBy(PlasmaSpace.x6)) {
            val divider = dividerAt?.takeIf { it in 1 until paged.items.size }
            val card: @Composable (Int) -> Unit = { index ->
                val item = paged.items[index]
                PosterCard(item, onClick = { onDetails(item.id) }, expandOnFocus = false, modifier = Modifier
                    .then(gridFocus.item(index, paged.items.size, divider))
                    .then(if (item.id.key == focusedId) Modifier.focusRequester(restore) else Modifier)
                    .onFocusChanged { if (it.isFocused) onFocused(item.id.key) })
            }
            items(divider ?: paged.items.size, key = { paged.items[it].id.key }) { card(it) }
            if (divider != null) {
                // A full-width line between the personal part and the popular tail; not focusable, focus skips it.
                item(key = "for-you-divider", span = { GridItemSpan(maxLineSpan) }) { PopularDivider() }
                items(paged.items.size - divider, key = { paged.items[divider + it].id.key }) { card(divider + it) }
            }
            // Next page: placeholders in the same grid cells, so the grid does not jump.
            if (paged.loading && paged.items.isNotEmpty() && !paged.stale) items(columns) { SkeletonBox(tileWidth, tileHeight) }
        }
        if (paged.loading && paged.items.isEmpty()) SkeletonGrid(columns, tileWidth, tileHeight)
        val error = paged.error
        // A failed next page keeps what is loaded; only an empty grid becomes a full error state.
        if (error != null && paged.items.isEmpty()) app.plasmatv.tv.ui.components.ErrorView(error, retry, onSettings, takeFocus = false)
        else if (error != null) Row(Modifier.align(androidx.compose.ui.Alignment.BottomCenter).padding(PlasmaSpace.x4),
            horizontalArrangement = Arrangement.spacedBy(PlasmaSpace.x4), verticalAlignment = Alignment.CenterVertically) {
            // Stale items: the new filter failed, the grid still shows the previous results.
            Text(error.localized(LocalUiLanguage.current).text.let { if (paged.stale) text(R.string.browse_filter_stale, it) else it },
                modifier = Modifier.weight(1f, fill = false), color = PlasmaColors.TextSecondary)
            Button(onClick = retry) { Text(text(R.string.browse_retry)) }
        } else if (!paged.loading && manualEmptyPaging && paged.hasMore) {
            Button(onClick = loadMore, modifier = Modifier.align(Alignment.Center)) { Text(text(R.string.browse_more_filtered)) }
        } else if (!paged.loading && paged.items.isEmpty() && !paged.hasMore) app.plasmatv.tv.ui.components.EmptyView(emptyTitle ?: text(R.string.browse_empty_title), emptyText)
    }
}

/** «Дальше — популярное» (8.19): `caption` `textTertiary` and a 1 dp `surface3` line over the full grid width. */
@Composable
private fun PopularDivider() {
    Column(Modifier.fillMaxWidth().padding(top = PlasmaSpace.x2), verticalArrangement = Arrangement.spacedBy(PlasmaSpace.x2)) {
        Text(rememberProfileText()(R.string.browse_popular_next), style = MaterialTheme.typography.bodySmall, color = PlasmaColors.TextTertiary)
        Box(Modifier.fillMaxWidth().height(PlasmaSize.MenuBorder).background(PlasmaColors.Surface3))
    }
}
