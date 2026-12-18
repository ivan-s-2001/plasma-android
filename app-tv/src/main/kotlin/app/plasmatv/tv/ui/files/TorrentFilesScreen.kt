package app.plasmatv.tv.ui.files

import app.plasmatv.tv.ui.profile.rememberProfileText
import app.plasmatv.tv.ui.profile.UiText
import app.plasmatv.tv.R
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.BringIntoViewSpec
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Border
import androidx.tv.material3.Card
import androidx.tv.material3.CardDefaults
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import app.plasmatv.core.model.media.EpisodeRef
import app.plasmatv.core.model.media.EpisodeSummary
import app.plasmatv.core.model.media.MediaId
import app.plasmatv.core.model.source.DynamicRange
import app.plasmatv.core.model.source.VideoCodec
import app.plasmatv.core.model.source.VideoResolution
import app.plasmatv.core.model.torrent.TorrentFileId
import app.plasmatv.design.*
import app.plasmatv.tv.data.history.ContinueEntry
import app.plasmatv.tv.data.history.ManualEpisodeFile
import app.plasmatv.tv.data.history.ProgressPolicy
import app.plasmatv.tv.data.history.SavedProgress
import app.plasmatv.tv.data.history.SourceKey
import app.plasmatv.tv.ui.components.EmptyView
import app.plasmatv.tv.ui.components.formatRuntime
import app.plasmatv.tv.ui.details.episodeCaption
import app.plasmatv.tv.ui.components.formatSize
import coil3.compose.AsyncImage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** History and catalog data for a series torrent. A null binding restores the parser result. */
class SeriesFiles(
    val series: MediaId,
    val confirmed: Map<SourceKey, EpisodeRef>,
    val watched: Map<EpisodeRef, Boolean>,
    val catalogSeasons: Set<Int> = emptySet(),
    val loadEpisodes: suspend (Int) -> List<EpisodeSummary> = { emptyList() },
    val manual: Map<String, ManualEpisodeFile>?,
    val onConfirm: suspend (EpisodeRow, EpisodeRef) -> Unit,
    val onBind: suspend (EpisodeRow, List<EpisodeRef>?) -> Unit,
)

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun TorrentFilesScreen(
    files: TorrentSelectionState.Files,
    progress: Map<SourceKey, SavedProgress>,
    seriesFiles: SeriesFiles?,
    onBack: () -> Unit,
    onPrepare: (TorrentFileId, List<EpisodeRef>?) -> Unit,
    preferredEpisode: EpisodeRef? = null,
    title: String? = null,
    backdropUrl: String? = null,
    loadLatestViewing: (suspend () -> ContinueEntry?)? = null,
) {
    val text = rememberProfileText()
    val metadata = files.metadata
    val source = files.source
    val hash = metadata.infoHash
    val videos = remember(metadata) { metadata.videoFiles }
    val manual = seriesFiles?.manual
    val samples = remember(videos, manual) { videos.filter { it.isSample && it.path !in manual.orEmpty() } }
    val fullVideos = remember(videos, samples) { videos - samples.toSet() }
    val subtitles = remember(metadata) { metadata.files.filter { it.isSubtitle } }
    val totalSize = remember(metadata, text) { formatSize(metadata.files.sumOf { it.sizeBytes }, text) }
    val series = seriesFiles?.series
    val confirmed = seriesFiles?.confirmed.orEmpty()
    val catalogSeasons = seriesFiles?.catalogSeasons.orEmpty()
    val catalogSeason = remember(catalogSeasons) { catalogSeasons.filter { it > 0 }.singleOrNull() }
    val plan by produceState<FileRows?>(null, files, series, confirmed, catalogSeason, manual) {
        if (series != null && manual == null) return@produceState
        value = withContext(Dispatchers.Default) {
            if (series == null) {
                FileRows(fullVideos.map { EpisodeRow(it, SourceKey.torrent(hash, it.id), null, null, false) }, emptyMap())
            } else {
                val rows = EpisodePlan.rows(series, hash, fullVideos, confirmed, source.seasons,
                    listOfNotNull(metadata.name, source.title), catalogSeason, manual.orEmpty())
                FileRows(rows, EpisodePlan.tabs(rows))
            }
        }
    }
    val rows = plan?.all
    val tabs = plan?.tabs.orEmpty()

    var latestViewing by remember(hash) { mutableStateOf<ContinueEntry?>(null) }
    var historyReady by remember(hash) { mutableStateOf(preferredEpisode != null || loadLatestViewing == null) }
    LaunchedEffect(hash, preferredEpisode) {
        if (preferredEpisode == null && loadLatestViewing != null) {
            try {
                latestViewing = loadLatestViewing()
            } catch (e: CancellationException) { throw e } catch (_: Exception) { }
        }
        historyReady = true
    }

    var expanded by rememberSaveable(hash.hex) { mutableStateOf(false) }
    var selected by rememberSaveable(hash.hex) { mutableStateOf<Int?>(null) }
    var selectedTab by rememberSaveable(hash.hex) { mutableStateOf<Int?>(null) }
    var editing by remember { mutableStateOf<EpisodeRow?>(null) }
    var menu by remember { mutableStateOf<FileActionMenu?>(null) }
    var focusedTab by remember { mutableStateOf<Int?>(null) }
    var enterList by remember { mutableStateOf<Int?>(null) }
    var requestedFocusId by remember { mutableStateOf<Int?>(null) }
    var restoreFocus by remember { mutableIntStateOf(0) }
    var pendingMove by remember { mutableStateOf<BindingMove?>(null) }
    var saving by remember { mutableStateOf(false) }
    var saveFailed by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val target = remember { FocusRequester() }
    val tabRequesters = remember(hash, tabs.keys) { tabs.keys.associateWith { FocusRequester() } }
    val extrasFocus = remember { FocusRequester() }
    val sampleRows = remember(samples, hash) { samples.map { EpisodeRow(it, SourceKey.torrent(hash, it.id), null, null, false) } }
    val openingRow = remember(rows, preferredEpisode, latestViewing, progress) {
        EpisodePlan.openingRow(rows.orEmpty(), preferredEpisode, latestViewing)
            ?: rows.orEmpty().filter { !it.bonus && fileStatus(progress[it.source], emptyMap(), emptyList()) is WatchState.InProgress }
                .maxByOrNull { progress[it.source]?.updatedAtMs ?: 0L }
    }
    val activeTab = selectedTab?.takeIf { it in tabs } ?: openingRow?.let(EpisodePlan::group)?.takeIf { it in tabs } ?: tabs.keys.firstOrNull()
    val visibleRows = if (series == null) rows.orEmpty() else tabs[activeTab].orEmpty()
    val showTabs = tabs.size > 1 || tabs.keys.any { it < 0 } || catalogSeasons.count { it > 0 } > 1 && tabs.isNotEmpty()
    val list = key(activeTab) { rememberLazyListState() }
    val tabFocus = tabRequesters[activeTab]
    val firstUnwatched = remember(visibleRows, progress, seriesFiles?.watched) {
        visibleRows.firstOrNull { row ->
            fileStatus(progress[row.source], seriesFiles?.watched.orEmpty(), row.episodeRefs.takeIf { row.canPlayAsEpisode }.orEmpty()) !is WatchState.Watched
        } ?: visibleRows.firstOrNull()
    }
    LaunchedEffect(focusedTab) {
        val tab = focusedTab ?: return@LaunchedEffect
        delay(150)
        selectedTab = tab
    }
    val focusId = requestedFocusId ?: selected
    val selectedRow = remember(visibleRows, focusId, expanded, sampleRows, openingRow, firstUnwatched) {
        visibleRows.firstOrNull { it.file.id.value == focusId }
            ?: sampleRows.firstOrNull { expanded && it.file.id.value == focusId }
            ?: openingRow?.takeIf { it in visibleRows }
            ?: firstUnwatched
    }
    val hasExtras = samples.isNotEmpty() || subtitles.isNotEmpty()
    LaunchedEffect(hash, rows != null && historyReady) {
        if (rows != null && historyReady) restoreFocus++
    }
    LaunchedEffect(enterList, activeTab) {
        if (enterList != activeTab || enterList == null) return@LaunchedEffect
        requestedFocusId = firstUnwatched?.file?.id?.value
        enterList = null
        restoreFocus++
    }
    LaunchedEffect(rows, pendingMove) {
        val move = pendingMove ?: return@LaunchedEffect
        val currentRows = rows ?: return@LaunchedEffect
        val updated = currentRows.firstOrNull { it.file.id == move.id }
            ?: sampleRows.firstOrNull { it.file.id == move.id } ?: return@LaunchedEffect
        if (move.removing && (updated.manual.isNotEmpty() || updated.confirmed != null)) return@LaunchedEffect
        if (!move.removing && updated.manual.toSet() != move.episodes) return@LaunchedEffect
        val tab = move.tab?.takeIf { it in tabs } ?: EpisodePlan.group(updated).takeIf { it in tabs } ?: tabs.keys.firstOrNull()
        selectedTab = tab
        val remaining = tabs[tab].orEmpty()
        requestedFocusId = remaining.firstOrNull { it.file.id == move.neighbor }?.file?.id?.value
            ?: remaining.getOrNull(move.index.coerceIn(0, (remaining.size - 1).coerceAtLeast(0)))?.file?.id?.value
        pendingMove = null
        restoreFocus++
    }
    LaunchedEffect(restoreFocus) {
        if (restoreFocus == 0) return@LaunchedEffect
        if (rows == null || !historyReady) return@LaunchedEffect
        if (selectedTab == null) selectedTab = activeTab
        withFrameNanos { }
        val row = selectedRow
        if (row != null) {
            val index = visibleRows.indexOf(row).takeIf { it >= 0 } ?: (visibleRows.size + 1 + sampleRows.indexOf(row))
            if (list.layoutInfo.visibleItemsInfo.none { it.index == index }) list.scrollToItem(index)
            withFrameNanos { }
            if (target.requestFocus()) {
                selected = row.file.id.value
                requestedFocusId = null
            }
        } else if (hasExtras) {
            extrasFocus.requestFocus()
        }
    }

    val episodes = remember(series) { mutableStateMapOf<Int, Map<EpisodeRef, EpisodeSummary>>() }
    val loadEpisodes = seriesFiles?.loadEpisodes
    LaunchedEffect(series, activeTab, catalogSeasons, historyReady, editing != null) {
        if (!historyReady || editing != null) return@LaunchedEffect
        val season = activeTab?.takeIf { it >= 0 } ?: return@LaunchedEffect
        if (loadEpisodes == null || season in episodes || (catalogSeasons.isNotEmpty() && season !in catalogSeasons)) return@LaunchedEffect
        try {
            val seasonEpisodes = loadEpisodes(season)
            episodes[season] = withContext(Dispatchers.Default) { seasonEpisodes.associateBy { it.ref } }
        } catch (e: CancellationException) { throw e } catch (_: Exception) { }
    }

    fun playKnown(row: EpisodeRow, ref: EpisodeRef, data: SeriesFiles) {
        saving = true
        scope.launch {
            try {
                data.onConfirm(row, ref)
            } catch (e: CancellationException) { throw e } catch (_: Exception) {
                // A local write failure should not prevent playing an unambiguous episode.
            } finally {
                saving = false
            }
            onPrepare(row.file.id, row.episodeRefs)
        }
    }

    fun closePanel() {
        requestedFocusId = editing?.file?.id?.value ?: menu?.row?.file?.id?.value ?: selected
        editing = null
        menu = null
        saveFailed = false
        restoreFocus++
    }

    fun save(row: EpisodeRow, refs: List<EpisodeRef>?) {
        val data = seriesFiles ?: return
        if (saving) return
        val index = visibleRows.indexOf(row).coerceAtLeast(0)
        val neighbor = visibleRows.getOrNull(index + 1) ?: visibleRows.getOrNull(index - 1)
        saving = true
        saveFailed = false
        scope.launch {
            try {
                data.onBind(row, refs)
                pendingMove = BindingMove(row.file.id, activeTab, index, neighbor?.file?.id, refs.orEmpty().toSet(), refs == null)
                editing = null
            } catch (e: CancellationException) { throw e } catch (_: Exception) {
                saveFailed = true
            } finally {
                saving = false
            }
        }
    }

    Column(
        Modifier.fillMaxSize().padding(start = PlasmaSpace.ContentStart - PlasmaSpace.x2,
            end = PlasmaSpace.SafeEnd - PlasmaSpace.x2, top = PlasmaSpace.TileGap),
    ) {
        val caption = MaterialTheme.typography.bodySmall
        Row(Modifier.padding(horizontal = PlasmaSpace.x2), horizontalArrangement = Arrangement.spacedBy(PlasmaSpace.x2)) {
            Text(if (series != null) text(R.string.files_episodes) else text(R.string.files_title), Modifier.alignByBaseline(), style = MaterialTheme.typography.headlineLarge, maxLines = 1)
            Text(listOfNotNull(title, if (series == null) null else seriesSeasonLabel(catalogSeasons, tabs.keys, text)).joinToString(" · "),
                Modifier.weight(1f).alignByBaseline(), style = MaterialTheme.typography.bodyMedium, color = PlasmaColors.TextSecondary,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (series != null && videos.isNotEmpty()) {
                Text(text(R.string.files_hold), Modifier.alignByBaseline(),
                    style = caption, color = PlasmaColors.TextTertiary)
            }
        }

        val tags = remember(source) { releaseTags(source) }
        Row(
            Modifier.padding(start = PlasmaSpace.x2, end = PlasmaSpace.x2, top = PlasmaSpace.x1, bottom = if (showTabs) PlasmaSpace.x3 else PlasmaSpace.TagRowBottom)
                .heightIn(min = PlasmaSpace.TileGap),
            horizontalArrangement = Arrangement.spacedBy(PlasmaSpace.x1),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            tags.forEach { ReleaseTag(it) }
            Text(
                listOfNotNull(source.title.ifBlank { metadata.name }, source.trackers.joinToString(", ").ifBlank { null }, totalSize).joinToString(" · "),
                Modifier.weight(1f), style = caption, color = PlasmaColors.TextTertiary,
                maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
        }

        if (showTabs) {
            val tabList = rememberLazyListState()
            val tabKeys = remember(tabs) { tabs.keys.toList() }
            LaunchedEffect(tabKeys, activeTab) {
                val index = tabKeys.indexOf(activeTab)
                if (index >= 0 && tabList.layoutInfo.visibleItemsInfo.none { it.index == index }) tabList.scrollToItem(index)
            }
            FocusRow(
                modifier = Modifier.offset(x = -PlasmaSpace.x3),
                state = tabList,
                contentPadding = PaddingValues(end = PlasmaSpace.x2, top = PlasmaSpace.x2, bottom = PlasmaSpace.x2),
                horizontalArrangement = Arrangement.spacedBy(PlasmaSpace.x1),
            ) {
                items(tabKeys, key = { it }) { tab ->
                    val requester = tabRequesters.getValue(tab)
                    GenreTab(seasonTabLabel(tab, text), tab == activeTab, onClick = { selectedTab = tab },
                        count = tabs.getValue(tab).size, warning = tab == EpisodePlan.UNRECOGNIZED,
                        modifier = Modifier.focusRequester(requester).onFocusChanged {
                            if (it.isFocused) focusedTab = tab else if (focusedTab == tab) focusedTab = null
                        }.onPreviewKeyEvent {
                            if (it.key != Key.DirectionDown) return@onPreviewKeyEvent false
                            if (it.type == KeyEventType.KeyDown) {
                                selectedTab = tab
                                enterList = tab
                            }
                            true
                        })

                }
            }
        }
        if (activeTab == EpisodePlan.UNRECOGNIZED) {
            Text(text(R.string.files_unknown_hint),
                Modifier.padding(horizontal = PlasmaSpace.x2).padding(top = PlasmaSpace.x3),
                style = MaterialTheme.typography.bodyMedium, color = PlasmaColors.TextSecondary)
        }
        if (rows?.isEmpty() == true && !hasExtras) {
            EmptyView(text(R.string.files_no_video), text(R.string.files_choose_release),
                actionLabel = text(R.string.files_back_to_releases), onAction = onBack, takeFocus = true)
        }
        val margin = with(LocalDensity.current) { PlasmaSpace.x3.toPx() }
        val fadeMargin = with(LocalDensity.current) { PlasmaSpace.SafeTop.toPx() }
        val focusSpec = remember(margin, fadeMargin) {
            object : BringIntoViewSpec {
                override fun calculateScrollDistance(offset: Float, size: Float, containerSize: Float): Float = when {
                    offset < margin -> offset - margin
                    offset + size > containerSize - fadeMargin -> offset + size - containerSize + fadeMargin
                    else -> 0f
                }
            }
        }
        CompositionLocalProvider(LocalBringIntoViewSpec provides focusSpec) {
            LazyColumn(
                state = list,
                modifier = Modifier.weight(1f).focusBlock().drawWithCache {
                    val fadeHeight = fadeMargin.coerceAtMost(size.height)
                    val top = size.height - fadeHeight
                    val fade = Brush.verticalGradient(listOf(Color.Transparent, PlasmaColors.Bg), top, size.height)
                    onDrawWithContent {
                        drawContent()
                        if (list.canScrollForward) drawRect(fade, topLeft = Offset(0f, top), size = Size(size.width, fadeHeight))
                    }
                },
                contentPadding = PaddingValues(horizontal = PlasmaSpace.x2, vertical = PlasmaSpace.x3),
                verticalArrangement = Arrangement.spacedBy(PlasmaSpace.x2),
            ) {
                itemsIndexed(visibleRows, key = { _, row -> row.file.id.value }, contentType = { _, _ -> "file" }) { index, row ->
                    val artRef = row.episodeRefs.firstOrNull()
                    val episode = artRef?.let { episodes[it.season]?.get(it) }
                    val known = row.canPlayAsEpisode && (row.manual.isNotEmpty() || row.confirmed != null || episode != null)
                    val needsReview = series != null && !known && !row.bonus && row.combined == null &&
                        activeTab != EpisodePlan.UNRECOGNIZED &&
                        (row.conflicting || episodes[activeTab]?.let { artRef !in it } == true)
                    val playable = when {
                        series == null -> null
                        known -> row.episodeRefs
                        // Unambiguous paths can play before catalog data arrives.
                        row.canPlayAsEpisode && !needsReview -> row.episodeRefs
                        else -> emptyList()
                    }
                    val status = fileStatus(progress[row.source], seriesFiles?.watched.orEmpty(),
                        row.episodeRefs.takeIf { row.canPlayAsEpisode }.orEmpty())
                    val modifier = Modifier
                        .then(if (row.file.id == selectedRow?.file?.id) Modifier.focusRequester(target) else Modifier)
                        .onFocusChanged { if (it.isFocused) selected = row.file.id.value }
                        .onPreviewKeyEvent { event ->
                            if (event.key != Key.DirectionUp || index == 0 && !showTabs) {
                                return@onPreviewKeyEvent false
                            }
                            if (event.type == KeyEventType.KeyDown) {
                                if (index == 0) tabFocus?.requestFocus()
                                else {
                                    requestedFocusId = visibleRows[index - 1].file.id.value
                                    restoreFocus++
                                }
                            }
                            true
                        }
                    val click = {
                        if (!saving) when {
                            activeTab == EpisodePlan.UNRECOGNIZED -> menu = FileActionMenu(row, correction = false)
                            needsReview -> editing = row
                            known && row.manual.isEmpty() && row.confirmed == null && row.episodeRefs.size == 1 && seriesFiles != null ->
                                playKnown(row, row.episodeRefs.single(), seriesFiles)
                            else -> onPrepare(row.file.id, playable)
                        }
                    }
                    val longClick: (() -> Unit)? = if (series == null) null else ({
                        if (!saving) menu = FileActionMenu(row, correction = true)
                    })
                    if (row.bonus || activeTab == EpisodePlan.UNRECOGNIZED) {
                        CompactFileCard(row, status, progress[row.source]?.durationMs, activeTab == EpisodePlan.UNRECOGNIZED, modifier,
                            onClick = click, onEdit = longClick)
                    } else {
                        EpisodeFileCard(row, episode, backdropUrl, status, needsReview, modifier,
                            onClick = click, onEdit = longClick)
                    }
                }

                // Do not anchor the lazy list to the footer while the rows are being parsed.
                if (hasExtras && rows != null) {
                    item(key = "extras") {
                        val summary = listOfNotNull(
                            samples.size.takeIf { it > 0 }?.let { if (it == 1) text(R.string.files_sample) else text(R.string.files_samples, it) },
                            subtitles.size.takeIf { it > 0 }?.let { text(R.string.files_subtitles, it) },
                        ).joinToString().replaceFirstChar(Char::uppercase)
                        GhostButton(onClick = { expanded = !expanded }, modifier = Modifier.focusRequester(extrasFocus)) {
                            Text("$summary · ${if (expanded) text(R.string.files_hide) else text(R.string.files_show)}")
                        }
                    }
                    if (expanded) {
                        items(sampleRows, key = { it.file.id.value }, contentType = { "file" }) { row ->
                            EpisodeFileCard(row, null, null, WatchState.None, false,
                                modifier = Modifier.then(if (row == selectedRow) Modifier.focusRequester(target) else Modifier)
                                    .onFocusChanged { if (it.isFocused) selected = row.file.id.value },
                                onClick = { onPrepare(row.file.id, emptyList()) }, onEdit = if (series == null) null else ({
                                    if (!saving) menu = FileActionMenu(row, correction = true)
                                }))
                        }
                        items(subtitles, key = { it.id.value }, contentType = { "subtitle" }) { subtitle ->
                            Text(
                                subtitle.path,
                                Modifier.fillMaxWidth().plasmaFocus(scale = 1f).focusable().padding(PlasmaSpace.x3),
                                style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis,
                                color = PlasmaColors.TextSecondary,
                            )
                        }
                    }
                }
            }
        }
    }

    menu?.let { action ->
        FileActions(action.row, action.correction, onDismiss = ::closePanel,
            onEdit = { menu = null; editing = action.row },
            onPlayFile = { closePanel(); onPrepare(action.row.file.id, emptyList()) })
    }
    editing?.let { edit ->
        val occupied = remember(rows, edit.source) { EpisodePlan.occupiedEpisodes(rows.orEmpty(), edit.source) }
        EpisodeMappingPanel(edit, checkNotNull(series), catalogSeasons + tabs.keys.filter { it >= 0 } + source.seasons, activeTab?.takeIf { it >= 0 } ?: preferredEpisode?.season,
            occupied, episodes, loadEpisodes, saving, saveFailed, onSave = { save(edit, it) },
            onPlayFile = { closePanel(); onPrepare(edit.file.id, emptyList()) },
            onDismiss = { if (!saving) closePanel() })
    }
}

private data class FileRows(val all: List<EpisodeRow>, val tabs: Map<Int, List<EpisodeRow>>)

private data class FileActionMenu(val row: EpisodeRow, val correction: Boolean)

private data class BindingMove(val id: TorrentFileId, val tab: Int?, val index: Int,
    val neighbor: TorrentFileId?, val episodes: Set<EpisodeRef>, val removing: Boolean)

private fun seriesSeasonLabel(catalogSeasons: Set<Int>, tabs: Set<Int>, text: UiText): String {
    val n = catalogSeasons.count { it > 0 }.takeIf { it > 0 } ?: tabs.count { it > 0 }
    return if (n > 0) text.plural(R.plurals.files_seasons, n, n) else text(R.string.home_type_series)
}

internal fun seasonTabLabel(tab: Int, text: UiText): String = when (tab) {
    EpisodePlan.UNRECOGNIZED -> text(R.string.files_unrecognized)
    EpisodePlan.BONUS -> text(R.string.files_bonus)
    0 -> text(R.string.files_specials)
    else -> text(R.string.files_season_number, tab)
}

private fun releaseTags(source: app.plasmatv.core.model.source.SourceCandidate): List<String> = buildList {
    source.resolution?.value?.let {
        add(when (it) {
            VideoResolution.UHD_4K -> "4K"
            VideoResolution.FULL_HD -> "FHD"
            VideoResolution.HD -> "HD"
            VideoResolution.SD -> "SD"
        })
    }
    source.videoCodec?.value?.let { add(if (it == VideoCodec.H264) "H.264" else it.name) }
    source.dynamicRange.forEach { add(when (it) {
        DynamicRange.DOLBY_VISION -> "DV"
        DynamicRange.HDR10_PLUS -> "HDR10+"
        else -> it.name
    }) }
    val audio = listOfNotNull(source.audioLanguages.take(2).joinToString(", ").ifBlank { null }?.uppercase(),
        source.voices.firstOrNull()).joinToString(" · ")
    if (audio.isNotBlank()) add(sanitizeLabel(audio, max = 40))
}

@Composable
private fun EpisodeFileCard(
    row: EpisodeRow,
    episode: EpisodeSummary?,
    backdropUrl: String?,
    status: WatchState,
    needsReview: Boolean,
    modifier: Modifier,
    onClick: () -> Unit,
    onEdit: (() -> Unit)?,
) {
    val text = rememberProfileText()
    val language = app.plasmatv.design.LocalUiLanguage.current
    var focused by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(PlasmaShape.Lg)
    val longClick = if (onEdit == null) Modifier else Modifier.longPressOk { onEdit(); true }
    val typography = MaterialTheme.typography
    val caption = typography.bodySmall
    Card(
        onClick = onClick,
        modifier = modifier.fillMaxWidth().onFocusChanged { focused = it.isFocused }
            .then(longClick).plasmaFocus(shape, scale = 1f),
        shape = CardDefaults.shape(shape),
        scale = CardDefaults.scale(focusedScale = 1f),
        border = CardDefaults.border(focusedBorder = Border.None),
        colors = CardDefaults.colors(containerColor = PlasmaColors.Surface1,
            focusedContainerColor = PlasmaColors.Surface3, contentColor = PlasmaColors.TextPrimary,
            focusedContentColor = PlasmaColors.TextPrimary),
    ) {
        Row(
            Modifier.padding(start = if (row.bonus) PlasmaSpace.x4 else PlasmaSpace.SmallGap, top = PlasmaSpace.SmallGap, bottom = PlasmaSpace.SmallGap, end = PlasmaSpace.x4)
                .heightIn(min = if (row.bonus) PlasmaSpace.x12 else PlasmaSize.FileThumbHeight),
            horizontalArrangement = Arrangement.spacedBy(PlasmaSpace.x4),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val ref = row.effective
            val combined = row.combined
            val number = combined?.numberLabel ?: row.manual.takeIf { it.size > 1 }?.let { refs ->
                if (refs.first().season == refs.last().season) refs.joinToString(", ") { it.episode.toString() }
                else refs.joinToString(" / ") { "${it.season}×${it.episode}" }
            } ?: (ref?.episode ?: row.tag?.episode)?.toString()
            val still = episode?.stillUrl
            if (onEdit != null && !row.file.isSample) {
                Box(Modifier.size(PlasmaSize.FileThumb, PlasmaSize.FileThumbHeight).clip(RoundedCornerShape(PlasmaShape.Md)).background(PlasmaColors.Surface4)) {
                    AsyncImage(still ?: backdropUrl, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop,
                        alpha = if (still == null) 0.4f else if (status is WatchState.Watched) 0.75f else 1f)
                    if (number != null) {
                        Box(Modifier.align(Alignment.TopStart).padding(PlasmaSpace.WatchBadgeInset)
                            .height(PlasmaSize.WatchBadge).widthIn(min = PlasmaSize.WatchBadge)
                            .background(PlasmaColors.Bg.copy(alpha = PlasmaScrim.Badge), RoundedCornerShape(50))
                            .padding(horizontal = PlasmaSpace.x1), contentAlignment = Alignment.Center) {
                            Text(number, style = MaterialTheme.typography.labelMedium)
                        }
                    }
                    WatchOverlay(status)
                }
            }

            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(PlasmaSpace.LineGap)) {
                Row(horizontalArrangement = Arrangement.spacedBy(PlasmaSpace.x2), verticalAlignment = Alignment.CenterVertically) {
                    val name = number?.takeIf { combined != null || row.manual.size > 1 }?.let { text(R.string.files_episode_range, it) } ?: episode?.name ?: ref?.let { text(R.string.rel_season_episode, it.season, it.episode) }
                        ?: number?.let { text(R.string.files_episode_label, it) } ?: row.file.name
                    Text(name, Modifier.weight(1f, fill = false), style = typography.titleLarge,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (needsReview) ReviewChip(text(R.string.files_review), focused)
                }
                Row(horizontalArrangement = Arrangement.spacedBy(PlasmaSpace.x2), verticalAlignment = Alignment.CenterVertically) {
                    val episodeInfo = episode?.takeIf { combined == null }
                        ?.let { episodeCaption(it.runtimeMinutes, it.airDate, language).ifEmpty { null } }
                    val metadata = listOfNotNull(episodeInfo,
                        formatSize(row.file.sizeBytes, text), text(R.string.files_sample_tag).takeIf { row.file.isSample }).joinToString(" · ")
                    Text(metadata + if (status == WatchState.None) "" else " ·", style = caption,
                        color = PlasmaColors.TextSecondary, maxLines = 1)
                    if (status is WatchState.Watched) {
                        PlayerIconImage(PlayerIcon.Check, size = PlasmaSize.WatchCheck, tint = PlasmaColors.Success)
                        Text(text(R.string.history_watched), style = caption, color = PlasmaColors.Success, maxLines = 1)
                    } else {
                        WatchStatusLine(status, style = caption)
                    }
                }
                val overview = if (needsReview && episode == null && focused) text(R.string.files_assign_hint)
                    else episode?.overview?.takeIf { combined == null }
                if (!overview.isNullOrBlank()) {
                    Text(overview, style = typography.bodyMedium,
                        color = if (focused) PlasmaColors.TextSecondary else PlasmaColors.TextTertiary,
                        maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
                val fileLabel = if (number != null || episode != null) row.file.name else {
                    row.file.path.substringBeforeLast('/', "").split('/').takeLast(2).joinToString("/")
                }
                if (fileLabel.isNotBlank()) {
                    Text(fileLabel, style = typography.bodySmall,
                        color = PlasmaColors.TextTertiary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
}

private fun fileStatus(saved: SavedProgress?, watched: Map<EpisodeRef, Boolean>, refs: List<EpisodeRef>): WatchState = when {
    saved?.finished == true -> WatchState.Watched(saved.updatedAtMs)
    refs.isNotEmpty() && refs.all { watched[it] == true } -> WatchState.Watched(0)
    saved != null && saved.positionMs >= ProgressPolicy.MIN_RESUME_MS -> WatchState.InProgress(saved.positionMs, saved.durationMs)
    else -> WatchState.None
}

@Composable
private fun ReviewChip(label: String, focused: Boolean) {
    val color = if (focused) PlasmaColors.Warning else PlasmaColors.TextTertiary
    Text(label, style = MaterialTheme.typography.labelMedium, color = color, maxLines = 1,
        modifier = Modifier.height(PlasmaSpace.x5).drawWithCache {
            val stroke = Stroke(PlasmaSize.MenuBorder.toPx(),
                pathEffect = PathEffect.dashPathEffect(floatArrayOf(PlasmaSize.ReviewDash.toPx(), PlasmaSize.ReviewDash.toPx())))
            onDrawBehind {
                drawRoundRect(if (focused) PlasmaColors.Warning else PlasmaColors.Surface4,
                    cornerRadius = CornerRadius(PlasmaShape.Badge.toPx()), style = stroke)
            }
        }.wrapContentHeight().padding(horizontal = PlasmaSpace.EpisodeBadgeInset))
}

@Composable
private fun CompactFileCard(
    row: EpisodeRow,
    status: WatchState,
    durationMs: Long?,
    unknown: Boolean,
    modifier: Modifier,
    onClick: () -> Unit,
    onEdit: (() -> Unit)?,
) {
    val text = rememberProfileText()
    var focused by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(PlasmaShape.Lg)
    val longClick = if (onEdit == null) Modifier else Modifier.longPressOk { onEdit(); true }
    Card(onClick, modifier.fillMaxWidth().onFocusChanged { focused = it.isFocused }
        .then(longClick).plasmaFocus(shape, scale = 1f),
        shape = CardDefaults.shape(shape), scale = CardDefaults.scale(focusedScale = 1f),
        border = CardDefaults.border(focusedBorder = Border.None),
        colors = CardDefaults.colors(containerColor = PlasmaColors.Surface1, focusedContainerColor = PlasmaColors.Surface3)) {
        Row(Modifier.padding(start = if (unknown) PlasmaSpace.x4 else PlasmaSpace.SmallGap, end = PlasmaSpace.x4,
            top = if (unknown) PlasmaSpace.RowPadding else PlasmaSpace.MinorGap, bottom = if (unknown) PlasmaSpace.RowPadding else PlasmaSpace.MinorGap),
            horizontalArrangement = Arrangement.spacedBy(PlasmaOnboarding.PanelPadding), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(if (unknown) PlasmaSize.CompactUnknownIcon else PlasmaSize.CompactThumb, if (unknown) PlasmaSize.CompactUnknownIcon else PlasmaSize.CompactThumbHeight)
                .clip(RoundedCornerShape(PlasmaShape.Md))
                .background(if (unknown) PlasmaColors.Surface4 else PlasmaColors.Surface2), contentAlignment = Alignment.Center) {
                PlasmaIconImage(if (unknown) PlasmaIcon.Info else PlasmaIcon.Movie,
                    tint = if (unknown) PlasmaColors.Warning else PlasmaColors.TextPrimary)
                if (!unknown) WatchOverlay(status)
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(PlasmaSpace.LineGap)) {
                Text(row.file.name, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                val path = row.file.path.substringBeforeLast('/', "").split('/').takeLast(2).joinToString(" / ").ifBlank { "/" }
                val duration = durationMs?.takeIf { !unknown && it >= 60_000 }
                    ?.let { formatRuntime((it / 60_000).toInt(), app.plasmatv.design.LocalUiLanguage.current) }
                val metadata = listOfNotNull(path, duration, formatSize(row.file.sizeBytes, text)).joinToString(" · ")
                Text(metadata, style = MaterialTheme.typography.bodySmall,
                    color = PlasmaColors.TextSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (unknown) row.reason?.let {
                    Text(text(it), style = MaterialTheme.typography.bodySmall, color = PlasmaColors.TextTertiary, maxLines = 1)
                }
                if (!unknown) WatchStatusLine(status, style = MaterialTheme.typography.bodySmall)
            }
            if (unknown) ReviewChip(text(R.string.files_assign), focused)
        }
    }
}
