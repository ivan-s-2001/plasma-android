package app.plasmatv.tv.ui.home

import app.plasmatv.design.OutlinedButton
import app.plasmatv.design.Button
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.IntSize
import coil3.request.allowHardware
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.*
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import coil3.BitmapImage
import coil3.compose.LocalPlatformContext
import coil3.imageLoader
import coil3.request.ImageRequest
import coil3.request.CachePolicy
import app.plasmatv.tv.playback.artworkWidth
import app.plasmatv.tv.playback.constrainedTv
import kotlin.math.roundToInt
import coil3.request.SuccessResult
import coil3.size.Scale
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.lazy.layout.LazyLayoutCacheWindow
import androidx.compose.runtime.*
import app.plasmatv.design.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.*
import androidx.compose.foundation.focusGroup
import androidx.compose.ui.text.style.TextOverflow
import app.plasmatv.tv.R
import app.plasmatv.tv.ui.profile.ProfileText
import app.plasmatv.tv.ui.profile.rememberProfileText
import app.plasmatv.tv.ui.localized
import androidx.tv.material3.*
import app.plasmatv.core.model.media.*
import app.plasmatv.tv.ui.*
import app.plasmatv.tv.ui.components.*
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
fun HomeScreen(vm: HomeViewModel, onDetails: (MediaId) -> Unit, onSettings: () -> Unit, onContinue: (MediaId) -> Unit = onDetails,
               onUpNext: (EpisodeRef) -> Unit = {}, onCatalog: () -> Unit = {}, onSearch: () -> Unit = {}) {
    app.plasmatv.tv.ui.update.HomeUpdate()
    val presentation by vm.presentation.collectAsState()
    // Rows below the focus load when it comes near; leaving the screen stops what still runs.
    DisposableEffect(vm) {
        vm.enterHome()
        onDispose { vm.cancelPending() }
    }
    // Щель 2 исследования закрыта: новый расчёт применяется всегда — политика фокуса (HomeRowHold →
    // FocusHeld, ДС 7.8) решает: под фокусом видимые карточки держатся до ухода фокуса, результат под блоком применяется сразу.
    LaunchedEffect(vm) {
        vm.showRecommendations()
        vm.recommendationsChanged.collect { vm.showRecommendations() }
    }
    // «Рекомендуем вам» во время «догоняем» показывает блок «Обновляем данные…» вместо устаревших карточек
    // (7.8, макет sync-indicator-home.html): блок занимает высоту ряда постеров.
    val catchingUp by vm.catchingUp.collectAsState()
    HomeContent(presentation.rows, catchingUp, onDetails, onSettings, onContinue, onUpNext,
        vm::approach, { vm.reload() }, { vm.loadMore(it) }, { vm.retryMore(it) },
        vm::recommendationPlaceholderFocusChanged, presentation.recommendationsReady)
}

@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
internal fun HomeContent(
    allRows: List<HomeRow>,
    catchingUp: Boolean,
    onDetails: (MediaId) -> Unit,
    onSettings: () -> Unit,
    onContinue: (MediaId) -> Unit,
    onUpNext: (EpisodeRef) -> Unit,
    approach: (String) -> Unit,
    reload: () -> Unit,
    loadMore: (String) -> Unit,
    retryMore: (String) -> Unit,
    onRecommendationPlaceholderFocus: (Boolean) -> Unit = {},
    recommendationsReady: Boolean = true,
    cardModifier: (MediaId) -> Modifier = { Modifier },
    placeholderModifier: Modifier = Modifier,
) {
    val text = rememberProfileText()
    val upNextWords = remember(text) { profileUpNextWords(text) }
    val language = LocalUiLanguage.current
    val watchWords = WatchWords.of(language)
    val reduced = LocalReducedMotion.current
    val selectedSection = rememberSaveable { mutableStateOf<String?>(null) }
    val selectedId = rememberSaveable { mutableStateOf<String?>(null) }
    val (restoredSection, restoredId) = remember { selectedSection.value to selectedId.value }
    // Keep adjacent shelves measured when the remote reverses direction. Smaller windows (none, half,
    // ahead-only) composed the next row inside the key frame on the owner's TV: 3-4x more >33 ms frames
    // in fast scrolling for ~9 MB less PSS; a 2x ahead window gave no clear gain (docs/19).
    val rowWindow = remember { LazyLayoutCacheWindow(aheadFraction = 1f, behindFraction = 1f) }
    val listState = rememberLazyListState(cacheWindow = rowWindow)
    // A row that came back empty is removed only where nothing moves under the focus: below it or off screen.
    val visibleKeys by remember { derivedStateOf { listState.layoutInfo.visibleItemsInfo.mapTo(HashSet()) { it.key } } }
    val rows = if (allRows.none { it.isEmptyFeedRow() }) allRows
        else hideEmptyRows(allRows, selectedSection.value) { it in visibleKeys }.ifEmpty { allRows }
    var focusRestored by remember { mutableStateOf(false) }
    val today = remember { java.time.LocalDate.now() }
    val shownRows by rememberUpdatedState(rows)
    LaunchedEffect(listState, reduced) {
        snapshotFlow { selectedSection.value.takeIf { focusRestored } }.collectLatest { section ->
            val index = shownRows.indexOfFirst { it.section.id == section }
            if (index >= 0) {
                // No extra frame wait: the scroll animation's own zero-progress frame then coincides with the
                // focus frame instead of leaving an empty vsync between focus and motion.
                if (listState.firstVisibleItemIndex != index || listState.firstVisibleItemScrollOffset != 0) {
                    if (reduced) listState.scrollToItem(index) else listState.animateScrollToItem(index)
                }
            }
        }
    }
    val initialFocus = remember { FocusRequester() }
    val startFocus = remember { FocusRequester() }
    val firstReady = rows.indexOfFirst {
        (!catchingUp || it.section.id != FOR_YOU_SECTION_ID) &&
            (it.state as? LoadState.Content)?.value?.isNotEmpty() == true
    }
    val targetRow = rows.firstOrNull { it.section.id == restoredSection } ?: if (firstReady >= 0 && rows.take(firstReady).none { it.state == LoadState.Loading && !it.waiting }) rows[firstReady] else null
    LaunchedEffect(targetRow) {
        if (!focusRestored && targetRow != null) {
            val index = rows.indexOf(targetRow)
            listState.scrollToItem(index)
            withFrameNanos { }
            focusRestored = runCatching { initialFocus.requestFocus() }.getOrDefault(false)
        }
    }
    // Nothing to show at all (every section failed): the first Retry is the screen's target.
    val firstFailed = rows.firstOrNull { it.state is LoadState.Failed }
    val nothingToShow = rows.isNotEmpty() && rows.none { it.state == LoadState.Loading && !it.waiting } && firstReady < 0
    // Every section failed: one error for the screen instead of the same message in each row.
    val failedState = firstFailed?.state as? LoadState.Failed
    val allFailed = nothingToShow && rows.all { it.state is LoadState.Failed || it.waiting }
    val fallbackFocus = remember { FocusRequester() }
    val focusedContinueId = selectedId.value.takeIf { selectedSection.value == CONTINUE_SECTION_ID }
    val continueCards = rows.firstOrNull { it.section.id == CONTINUE_SECTION_ID }?.state as? LoadState.Content
    val needsFocus = focusRestored && focusedContinueId != null &&
        continueCards?.value.orEmpty().none { it.id.key == focusedContinueId }
    LaunchedEffect(needsFocus, firstReady, allFailed) {
        if (needsFocus && !allFailed) {
            val requester = if (firstReady >= 0) startFocus else fallbackFocus
            if (firstReady >= 0) listState.scrollToItem(firstReady)
            withFrameNanos { }
            runCatching { requester.requestFocus() }
        }
    }
    // Row positions are owned here, so Back can return every row to its beginning.
    val rowStates = remember { mutableMapOf<String, LazyListState>() }
    val scope = rememberCoroutineScope()
    val firstRow = rows.getOrNull(firstReady)
    val firstKey = (firstRow?.state as? LoadState.Content)?.value?.firstOrNull()?.id?.key
    RegisterRootStart(
        atStart = { firstRow == null || (selectedSection.value == firstRow.section.id && selectedId.value == firstKey) },
        toStart = {
            val row = firstRow ?: return@RegisterRootStart
            selectedSection.value = row.section.id
            selectedId.value = firstKey
            scope.launch {
                rowStates[row.section.id]?.scrollToItem(0)
                listState.scrollToItem(firstReady)
                withFrameNanos { }
                runCatching { startFocus.requestFocus() }
            }
        })
    if (allFailed && failedState != null) { ErrorView(failedState.message, reload, onSettings); return }
    // No internet (8.14): the catalog rows wait for the network, «Продолжить просмотр» works from local history.
    val offline = rows.any { (it.state as? LoadState.Failed)?.message?.offline == true }
    val refreshError = rows.firstNotNullOfOrNull { it.refreshError }
    Box(Modifier.fillMaxSize()) {
        if (refreshError != null) StatusBanner(text(R.string.home_stale_title), refreshError.localized(language).text,
            PlasmaIcon.WifiOff, Modifier.padding(start = PlasmaSpace.ContentStart, end = PlasmaSpace.SafeEnd, top = PlasmaSpace.SafeTop)) {
            OutlinedButton(onClick = reload) { Text(text(R.string.home_retry)) }
        } else if (offline) StatusBanner(text(R.string.home_offline_title),
            text(R.string.home_offline_body),
            PlasmaIcon.WifiOff, Modifier.padding(start = PlasmaSpace.ContentStart, end = PlasmaSpace.SafeEnd, top = PlasmaSpace.SafeTop)) {
            OutlinedButton(onClick = reload) { Text(text(R.string.home_retry)) }
        } else HomePreview(rows, selectedSection, selectedId) {
            listState.isScrollInProgress || rowStates[selectedSection.value]?.isScrollInProgress == true
        }
        Column(Modifier.fillMaxSize()) {
            // A banner takes the place of the hero (`state-home-offline.html`): the shelves start right under it.
            Spacer(Modifier.height(if (refreshError != null || offline) PlasmaSize.BannerZone else PlasmaSize.HeroHeight))
            FocusManagedViewport {
                LazyColumn(state = listState, modifier = Modifier.fillMaxWidth().weight(1f), contentPadding = PaddingValues(bottom = PlasmaSpace.x8), verticalArrangement = Arrangement.spacedBy(PlasmaSpace.x1)) {
                    // Sections are not known yet: placeholder shelves with the geometry of real ones, so the
                    // page keeps its shape instead of collapsing and then jumping when the titles arrive.
                    if (rows.isEmpty()) items(SKELETON_SHELVES, key = { "skeleton-$it" }) { index ->
                        Column {
                            SkeletonTextLine(SkeletonTitleWidths[index % SkeletonTitleWidths.size], MaterialTheme.typography.titleLarge,
                                Modifier.padding(start = PlasmaSpace.ContentStart))
                            SkeletonRow(firstWide = index == 0)
                        }
                    }
                    if (needsFocus && firstReady < 0) item("continue-empty-focus") {
                        OutlinedButton(onClick = reload, modifier = Modifier.focusRequester(fallbackFocus)
                            .padding(start = PlasmaSpace.ContentStart)) { Text(text(R.string.home_retry)) }
                    }
                    items(rows, key = { it.section.id }) { row ->
                        val recommendations = row.section.id == FOR_YOU_SECTION_ID
                        val firstCardFocus = remember { FocusRequester() }
                        val rowEntryFocus = remember { FocusRequester() }
                        var rememberedCard by rememberSaveable { mutableStateOf<String?>(null) }
                        var rememberedIndex by rememberSaveable { mutableIntStateOf(0) }
                        var rowHasFocus by remember { mutableStateOf(false) }
                        var syncBlockFocused by remember { mutableStateOf(false) }
                        val waitingForSync = recommendations &&
                            ((catchingUp && !rowHasFocus) || (syncBlockFocused && (catchingUp || !recommendationsReady)))
                        val showBlock = waitingForSync || syncBlockFocused
                        Column(Modifier.onFocusChanged {
                            if (recommendations) rowHasFocus = it.hasFocus
                            if (it.hasFocus) {
                                selectedSection.value = row.section.id
                                approach(row.section.id)
                                focusRestored = true
                            }
                        }.focusGroup()) {
                            Text(rowTitle(row.section, text), style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(start = PlasmaSpace.ContentStart))
                            val shelf: @Composable () -> Unit = shelf@ {
                                when (val state = row.state) {
                                    LoadState.Loading -> if (row.section.id == CONTINUE_SECTION_ID) {
                                        SkeletonRow(count = 5, width = PlasmaSize.ContinueWidth, height = PlasmaSize.ContinueHeight)
                                    } else SkeletonRow(firstWide = row.section.id == rows.first().section.id)
                                    // Offline: one banner explains it, the row only shows where its titles will appear.
                                    is LoadState.Failed -> if (state.message.offline) DashedPlaceholder(text(R.string.home_offline_row),
                                        Modifier.padding(start = PlasmaSpace.ContentStart, end = PlasmaSpace.SafeEnd, top = PlasmaSpace.x3, bottom = PlasmaSpace.x3))
                                    else Row(Modifier.focusRow().padding(start = PlasmaSpace.ContentStart, end = PlasmaSpace.SafeEnd, top = PlasmaSpace.x3, bottom = PlasmaSpace.x3),
                                        horizontalArrangement = Arrangement.spacedBy(PlasmaSpace.x3), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                                        Column(Modifier.weight(1f)) { Text(state.message.localized(language).text, style = MaterialTheme.typography.bodyMedium, color = PlasmaColors.TextSecondary) }
                                        OutlinedButton(onClick = reload) { Text(text(R.string.home_retry)) }
                                        if (state.message.fixInSettings) OutlinedButton(onClick = onSettings) { Text(state.message.localized(language).settingsLabel ?: text(R.string.home_settings)) }
                                    }
                                    is LoadState.Content -> {
                                        // An empty feed row that is still on screen keeps the height its skeleton had until it can go.
                                        if (state.value.isEmpty() && emptyRowView(row) == EmptyRowView.HoldGeometry) { Spacer(Modifier.height(HeldRowHeight)); return@shelf }
                                        if (state.value.isEmpty() && row.refreshError == null) Text(text(R.string.home_row_empty), Modifier.padding(start = PlasmaSpace.ContentStart, top = PlasmaSpace.x3))
                                        val initialId = if (row.section.id == targetRow?.section?.id) {
                                            state.value.firstOrNull { it.id.key == restoredId }?.id?.key ?: state.value.firstOrNull()?.id?.key
                                        } else null
                                        val rowState = rowStates.getOrPut(row.section.id) {
                                            val index = if (row.section.id == restoredSection) {
                                                state.value.indexOfFirst { it.id.key == restoredId }.coerceAtLeast(0)
                                            } else 0
                                            LazyListState(index)
                                        }
                                        val total = state.value.size
                                        // The restorer gets first choice; the fallback also survives a lazy row being recreated.
                                        val entryId = rememberedCard?.let { key ->
                                            state.value.getOrNull(rememberedIndex)?.takeIf { it.id.key == key }?.id?.key
                                                ?: state.value.firstOrNull { it.id.key == key }?.id?.key
                                        }
                                            ?: state.value.firstOrNull()?.id?.key
                                        // After a retry that succeeds the tile is gone: focus goes to the first new card.
                                        var retryFrom by remember(row.section.id) { mutableStateOf<Int?>(null) }
                                        val retryTarget = remember { FocusRequester() }
                                        LaunchedEffect(total, row.tail.moreError) {
                                            val from = retryFrom ?: return@LaunchedEffect
                                            if (total > from) { withFrameNanos { }; runCatching { retryTarget.requestFocus() }; retryFrom = null }
                                            else if (row.tail.moreError != null) retryFrom = null
                                        }
                                        // Next page: asked for when focus nears the end of the row, one request at a time.
                                        // A failed page waits for the retry tile instead of being asked again by every key press.
                                        // Over the memory budget only the row with the focus is paged (docs/27): the effect starts again when the focus comes in.
                                        val focusHere by remember(row.section.id) { derivedStateOf { selectedSection.value == row.section.id } }
                                        if (row.tail.hasMore && row.tail.moreError == null) LaunchedEffect(RowPagingKey(row.section.id, total, row.tail.page, focusHere)) {
                                            snapshotFlow { rowState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: -1 }
                                                .first { nearRowEnd(it, total) }
                                            if (focusHere) approach(row.section.id)
                                            loadMore(row.section.id)
                                        }
                                        if (syncBlockFocused && total > 0) LaunchedEffect(firstCardFocus, state.value.first().id) {
                                            if (rowState.firstVisibleItemIndex != 0 || rowState.firstVisibleItemScrollOffset != 0) {
                                                rowState.scrollToItem(0)
                                            }
                                            withFrameNanos { }
                                            if (syncBlockFocused) runCatching { firstCardFocus.requestFocus() }
                                        }
                                        MediaRow(rowState, fallback = rowEntryFocus) {
                                            itemsIndexed(state.value, key = { _, it -> it.id.key }) { index, item ->
                                                // «С1 Э3 · ещё 47 мин» / «Ещё 1 ч 41 мин» (7.3a, state-home-offline.html).
                                                val continueLabel = row.continueEntries[item.id]?.let { c ->
                                                    watchStatusText(WatchState.InProgress(c.positionMs, c.durationMs,
                                                        c.episode?.let { EpisodeNumber(it.season, it.episode) }), wide = false, watchWords)
                                                }
                                                val next = row.upNext[item.id]
                                                PosterCard(item, progress = row.progress[item.id], continueLabel = if (next != null) upNextCaption(next, today, upNextWords) else continueLabel,
                                                    menu = if (row.section.id == CONTINUE_SECTION_ID) TitleList.CONTINUE else TitleList.DEFAULT,
                                                    wide = next != null, hasUpNext = next != null, markedEpisode = next?.markedEpisode,
                                                    pill = if (next?.isNew == true) text(R.string.home_new_episode_pill) else null,
                                                    captionColor = if (next?.isNew == true || row.section.id == CONTINUE_SECTION_ID) PlasmaColors.PlasmaText else androidx.compose.ui.graphics.Color.Unspecified,
                                                    // Offline (state-home-offline.html): the caption of the continue card is below the card.
                                                    captionBelow = offline && next == null,
                                                    onClick = { if (next != null) onUpNext(next.episode)
                                                        else if (row.section.id == CONTINUE_SECTION_ID) onContinue(item.id) else onDetails(item.id) }, modifier = cardModifier(item.id)
                                                    .then(if (index == 0 && recommendations) Modifier.focusRequester(firstCardFocus) else Modifier)
                                                    .then(if (item.id.key == entryId) Modifier.focusRequester(rowEntryFocus) else Modifier)
                                                    .then(if (item.id.key == initialId) Modifier.focusRequester(initialFocus) else Modifier)
                                                    .then(if (index == retryFrom) Modifier.focusRequester(retryTarget) else Modifier)
                                                    .then(if (row.section.id == firstRow?.section?.id && item.id.key == firstKey) Modifier.focusRequester(startFocus) else Modifier)
                                                    .onFocusChanged { if (it.isFocused) {
                                                        rememberedCard = item.id.key
                                                        rememberedIndex = index
                                                        selectedSection.value = row.section.id
                                                        selectedId.value = item.id.key
                                                        retryFrom = null
                                                    } })
                                            }
                                            if (row.tail.loadingMore && !row.tail.retrying) rowSkeletonTail()
                                            if (row.tail.moreError != null || row.tail.retrying) item(key = ROW_RETRY_TILE_KEY) {
                                                RowRetryTile(text(R.string.home_row_more_failed), text(R.string.home_row_more_retry),
                                                    row.tail.moreError?.localized(language)?.text.orEmpty(), onClick = { retryFrom = row.tail.staleFrom ?: total; retryMore(row.section.id) })
                                            }
                                        }
                                    }
                                }
                            }
                            if (!recommendations) shelf() else Box {
                                // Keep the focused plate over the new shelf until its first card can take focus.
                                if (!waitingForSync) Column { shelf() }
                                if (showBlock) {
                                    SyncAwareSection(catchingUp = true, caption = text(R.string.sync_section_caption_home), animated = catchingUp,
                                        height = PlasmaSize.PosterHeight, focusable = true,
                                        modifier = Modifier.padding(start = PlasmaSpace.ContentStart, end = PlasmaSpace.SafeEnd,
                                            top = PlasmaSpace.x3, bottom = PlasmaSpace.x3)
                                            .then(placeholderModifier)
                                            .onFocusChanged {
                                                if (syncBlockFocused != it.isFocused) {
                                                    syncBlockFocused = it.isFocused
                                                    if (it.isFocused) selectedId.value = null
                                                    onRecommendationPlaceholderFocus(it.isFocused)
                                                }
                                            }) { }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

private data class HomeBanner(val item: MediaSummary, val artwork: ImageBitmap?)

@Composable
private fun HomePreview(rows: List<HomeRow>, section: State<String?>, id: State<String?>, scrolling: () -> Boolean) {
    var banner by remember { mutableStateOf<HomeBanner?>(null) }
    val context = LocalPlatformContext.current
    val constrained = remember(context) { constrainedTv(context) }
    val reduced = LocalReducedMotion.current || constrained
    val displayWidth = LocalWindowInfo.current.containerSize.width.coerceAtLeast(1)
    val width = artworkWidth(displayWidth, constrained)
    val scale = width.toFloat() / displayWidth
    val height = with(LocalDensity.current) { (PlasmaSize.ArtworkHeight.toPx() * scale).roundToInt().coerceAtLeast(1) }
    val fadeEndX = with(LocalDensity.current) { (PlasmaSize.HeroTextWidth + PlasmaSpace.x16 + PlasmaSpace.x8).toPx() * scale }
    val firstItem = rows.firstNotNullOfOrNull { (it.state as? LoadState.Content)?.value?.firstOrNull() }
    val currentRows by rememberUpdatedState(rows)
    // The target is resolved inside the flow, not in composition: a focus move must not recompose the hero
    // in the key frame (docs/19, first frame). snapshotFlow emits only when the target changes.
    LaunchedEffect(width, height, fadeEndX) {
        snapshotFlow {
            val all = currentRows
            all.firstOrNull { it.section.id == section.value }
                ?.let { (it.state as? LoadState.Content)?.value?.firstOrNull { item -> item.id.key == id.value } }
                ?: all.firstNotNullOfOrNull { (it.state as? LoadState.Content)?.value?.firstOrNull() }
        }.collectLatest { target ->
            if (target == null) { banner = null; return@collectLatest }
            if (banner != null) delay(PlasmaMotion.HeroDwell)
            snapshotFlow(scrolling).first { !it }
            val image = target.artwork.backdropUrl?.let { url ->
                // Software bitmap: the scrims are painted into a copy off the main thread (bakeBackdrop).
                val request = ImageRequest.Builder(context).data(url).size(width, height).scale(Scale.FILL)
                    .allowHardware(false)
                    // The baked copy already remains on-screen. Don't retain a second software bitmap on low RAM.
                    .apply { if (constrained) memoryCachePolicy(CachePolicy.DISABLED) }
                    .build()
                val result = context.imageLoader.execute(request) as? SuccessResult
                (result?.image as? BitmapImage)?.bitmap?.let { source ->
                    withContext(Dispatchers.Default) { bakeBackdrop(source, width, height, fadeEndX) }
                }
            }
            snapshotFlow(scrolling).first { !it }
            banner = HomeBanner(target, image)
        }
    }
    val pending = firstItem != null || rows.isEmpty() || rows.any { it.state == LoadState.Loading && !it.waiting }
    ReportScreensaverArt(banner?.item?.artwork?.backdropUrl)
    HomeBannerView(banner, pending, reduced)
}

/**
 * Banner change (owner: 700 ms dwell, 400 ms fade). The artwork arrives with the scrims baked in
 * ([bakeBackdrop]), so a frame of the fade is two textured quads: the old image opaque and the new one
 * over it at alpha t, which also keeps the brightness (two half-transparent layers over the dark
 * background dipped by ≈6%). The text fades out during the first half and in during the second, so
 * the two titles never overlap. No offscreen layer is allocated: [CompositingStrategy.ModulateAlpha]
 * applies the alpha per glyph. Before: `Crossfade` of two full banners, each an alpha layer over its own
 * offscreen backdrop, 19-20 ms GPU per fade frame on Google TV, 4K HDR (docs/27).
 */
@Composable
private fun HomeBannerView(banner: HomeBanner?, pending: Boolean, reduced: Boolean) {
    var shown by remember { mutableStateOf(banner) }
    var previous by remember { mutableStateOf<HomeBanner?>(null) }
    val fade = remember { Animatable(1f) }
    LaunchedEffect(banner) {
        if (banner === shown) return@LaunchedEffect
        // Replaced mid-fade: keep what is mostly visible as the outgoing banner.
        previous = if (previous != null && fade.value < .5f) previous else shown
        shown = banner
        if (reduced) { fade.snapTo(1f); previous = null; return@LaunchedEffect }
        fade.snapTo(0f)
        try { fade.animateTo(1f, tween(PlasmaMotion.HeroFade, easing = LinearEasing)) }
        finally { if (fade.value >= 1f) previous = null }
    }
    // Recomposes once, at the midpoint; the alpha itself is read in the draw phase.
    val textOld by remember { derivedStateOf { previous != null && fade.value < .5f } }
    Box {
        Box(Modifier.fillMaxWidth().height(PlasmaSize.ArtworkHeight).drawBehind {
            val t = fade.value
            val dst = IntSize(size.width.toInt(), size.height.toInt())
            val incoming = shown?.artwork
            previous?.artwork?.let { drawImage(it, dstSize = dst, alpha = if (incoming == null) 1f - t else 1f) }
            incoming?.let { drawImage(it, dstSize = dst, alpha = t) }
        })
        val preview = (if (textOld) previous else shown)?.item
        Box(Modifier.graphicsLayer {
            compositingStrategy = CompositingStrategy.ModulateAlpha
            val t = fade.value
            alpha = when {
                previous == null -> t
                t < .5f -> 1f - 2 * t
                else -> 2 * t - 1f
            }
        }) { HomeBannerText(preview, preview == null && pending) }
    }
}

@Composable
private fun HomeBannerText(preview: MediaSummary?, pending: Boolean) {
    val text = rememberProfileText()
    val language = LocalUiLanguage.current
    Box(Modifier.fillMaxWidth().height(PlasmaSize.HeroHeight)) {
        Column(Modifier.padding(start = PlasmaSpace.ContentStart, top = PlasmaSpace.x16, end = PlasmaSpace.SafeEnd)
            .widthIn(max = PlasmaSize.HeroTextWidth)) {
            if (pending) HeroSkeleton() else {
                Text(preview?.title ?: text(R.string.home_hero_placeholder), style = MaterialTheme.typography.displayMedium,
                    maxLines = 2, overflow = TextOverflow.Ellipsis)
                Spacer(Modifier.height(PlasmaSpace.x3))
                preview?.let { item ->
                    // 7.5: «Фильм · … · 2026» and the IMDb / TMDB badges in one line.
                    MetaWithRatings(item.metaLine(movieLabel = text(R.string.home_type_movie), seriesLabel = text(R.string.home_type_series), language = language), item.ratingFrom("IMDb")?.value ?: imdbRating(item.id, item.externalImdbId), item.tmdbRating(), kinopoisk = item.ratingFrom("Кинопоиск")?.value)
                    Spacer(Modifier.height(PlasmaSpace.x3))
                    Text(item.overview ?: text(R.string.home_no_overview), style = MaterialTheme.typography.bodyLarge,
                        color = PlasmaColors.TextSecondary, maxLines = 3, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
}

/** The hero text block while loading: the bars of `state-home-loading.html` (title, meta line, three lines of the overview). */
@Composable
private fun HeroSkeleton() {
    SkeletonBlock(PlasmaSkeleton.HeroTitle, PlasmaShape.Sm)
    Spacer(Modifier.height(PlasmaSpace.x3))
    SkeletonBlock(PlasmaSkeleton.HeroMeta, PlasmaShape.Xs)
    PlasmaSkeleton.HeroLines.forEach { line ->
        Spacer(Modifier.height(PlasmaSpace.x3))
        SkeletonBlock(line, PlasmaShape.Xs)
    }
}

/** Rows made by the app have their title in the profile language; rows of the catalog come from it already translated. */
private fun rowTitle(section: CatalogSection, text: ProfileText): String = when (section.id) {
    CONTINUE_SECTION_ID -> text(R.string.home_row_continue)
    FOR_YOU_SECTION_ID -> text(R.string.home_row_for_you)
    "configuration", "catalog" -> text(R.string.home_row_catalog)
    else -> section.title
}

private const val SKELETON_SHELVES = 3
// Decorative skeleton line widths; reuse same-value dimension tokens, no new near-duplicates (A59-P6).
private val SkeletonTitleWidths = listOf(PlasmaSize.BufferBar, PlasmaSize.PrepareBar, PlasmaSize.PlayerTopShade)

private fun profileUpNextWords(text: ProfileText) = object : UpNextWords {
    override fun number(season: Int, episode: Int) = text(R.string.home_episode_number, season, episode)
    override fun next(number: String) = text(R.string.home_up_next, number)
    override fun aired(number: String, daysAgo: Int) = when (daysAgo) {
        0 -> text(R.string.home_aired_today, number)
        1 -> text(R.string.home_aired_yesterday, number)
        else -> text.plural(R.plurals.home_aired_days_ago, daysAgo, daysAgo, number)
    }
}
