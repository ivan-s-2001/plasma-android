package app.plasmatv.tv.playback

import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import coil3.compose.AsyncImage
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import app.plasmatv.tv.R
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.tv.material3.Button
import androidx.tv.material3.ButtonDefaults
import androidx.tv.material3.LocalContentColor
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import app.plasmatv.core.model.media.MediaDetails
import app.plasmatv.core.model.media.EpisodeRef
import app.plasmatv.core.model.media.EpisodeSummary
import app.plasmatv.core.model.source.AutoPick
import app.plasmatv.core.model.source.AutoPickPreferences
import app.plasmatv.core.model.source.SourceCandidate
import app.plasmatv.core.model.source.SearchRuntimeState
import app.plasmatv.core.model.source.SearchState
import app.plasmatv.core.model.source.TitleAttributeParser
import app.plasmatv.design.*
import app.plasmatv.tv.data.history.SavedProgress
import app.plasmatv.tv.data.history.SourceKey
import app.plasmatv.tv.data.history.Viewing
import app.plasmatv.tv.data.history.WatchHistory
import app.plasmatv.tv.data.history.episodeKey
import app.plasmatv.tv.ui.files.TorrentSelectionState
import app.plasmatv.tv.ui.components.formatSize
import app.plasmatv.tv.ui.sources.releaseFormat
import app.plasmatv.tv.ui.sources.releaseTags
import app.plasmatv.tv.ui.sources.SearchSourceOptions
import app.plasmatv.tv.ui.sources.searchProgress
import app.plasmatv.tv.ui.SourcesViewModel
import app.plasmatv.core.model.source.VideoResolution
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.withContext

@Composable
internal fun PlaybackChoicePanel(
    library: PlaybackLibrary,
    ready: TorrentSelectionState.Ready,
    current: EpisodeRef?,
    positionMs: Long,
    playback: StateFlow<PlaybackUiState>,
    preferences: AutoPickPreferences,
    history: WatchHistory,
    title: String,
    showReleases: Boolean,
    onChoose: (PlaybackChoice) -> Unit,
    onDismiss: () -> Unit,
) {
    val text = app.plasmatv.tv.ui.profile.rememberProfileText()
    val series = library.series
    var tab by remember { mutableStateOf(if (series == null || showReleases) ChoiceTab.RELEASES else ChoiceTab.EPISODES) }
    var filteredEpisode by remember { mutableStateOf<EpisodeRef?>(null) }
    val top = remember { FocusRequester() }
    val sourceFocus = remember { FocusRequester() }
    val releaseTab = remember { FocusRequester() }
    val details by produceState<MediaDetails?>(null, library) { value = library.details() }
    var sourcePanel by remember { mutableStateOf(false) }
    val sourceOptions = library.searchSources
    var selectedSource by remember(library) { mutableStateOf(sourceOptions?.initial) }
    val retries = remember(library) { Channel<Unit>(Channel.CONFLATED) }
    val wanted = filteredEpisode ?: current
    val filter by rememberUpdatedState(PanelReleaseFilter(ready.files, wanted, filteredEpisode != null, details, preferences))
    val list by produceState<Result<PanelReleases>?>(null, library) {
        value = null
        snapshotFlow { tab }.first { it == ChoiceTab.RELEASES }
        panelReleases(
            snapshotFlow { selectedSource }, retries.receiveAsFlow(), snapshotFlow { filter },
            library::searchReleases, library::rankReleases,
            library::previousReleases,
        ).collect { value = it }
    }
    val initial = if (series == null && sourceOptions != null) sourceFocus else if (series != null && showReleases) releaseTab else top
    PlayerPanel({ if (sourcePanel) sourcePanel = false else onDismiss() }, initial,
        if (tab == ChoiceTab.EPISODES) title else text(R.string.cinema_quality), text(R.string.remote_close)) {
        if (series != null) {
            Row(Modifier.padding(bottom = PlasmaSpace.x2), horizontalArrangement = Arrangement.spacedBy(PlasmaSpace.x3)) {
                GenreTab(text(app.plasmatv.tv.R.string.player_episodes), tab == ChoiceTab.EPISODES, { sourcePanel = false; filteredEpisode = null; tab = ChoiceTab.EPISODES },
                    Modifier.focusRequester(top))
                GenreTab(text(app.plasmatv.tv.R.string.player_releases), tab == ChoiceTab.RELEASES, { filteredEpisode = null; tab = ChoiceTab.RELEASES },
                    Modifier.focusRequester(releaseTab))
            }
        } else {
            Text(text(app.plasmatv.tv.R.string.player_releases), style = MaterialTheme.typography.titleMedium, modifier = Modifier.focusRequester(top).focusable())
        }
        when (tab) {
            ChoiceTab.EPISODES -> {
                val episodeFiles by produceState<Map<EpisodeRef, EpisodeFile>?>(null, ready, details) {
                    value = playbackDataOrNull { library.rows(ready.files, details) }?.let { rows ->
                        withContext(Dispatchers.Default) { playableEpisodes(rows) }
                    }.orEmpty()
                }
                val files = episodeFiles
                if (files == null) {
                    // The tabs, the rows and the caption of the answer, in their own sizes (A59-P1-FIX 6).
                    SkeletonTabs(widths = PlasmaSize.EpisodeTabSkeleton)
                    EpisodeSkeletonRows(Modifier.weight(1f))
                    PanelSkeletonCaption()
                } else {
                    val seasons = remember(files, details, current) {
                        (files.keys.map { it.season } + details?.seasons.orEmpty().map { it.number } +
                            listOfNotNull(current?.season)).distinct().sorted()
                    }
                    var chosenSeason by remember { mutableStateOf(current?.season) }
                    val season = chosenSeason?.takeIf { it in seasons } ?: seasons.firstOrNull()
                    if (season == null) PanelCaption(text(app.plasmatv.tv.R.string.player_episodes_unrecognized))
                    else {
                        val progress by remember(ready) { history.observeTorrent(ready.files.metadata.infoHash.hex) }
                            .collectAsState(initial = emptyMap())
                        val watched by remember(series) { history.observeWatchedEpisodes(checkNotNull(series)) }
                            .collectAsState(initial = emptyMap())
                        val seasonList = rememberLazyListState(initialFirstVisibleItemIndex = seasons.indexOf(season))
                        LazyRow(state = seasonList, contentPadding = PaddingValues(PlasmaSpace.x2), horizontalArrangement = Arrangement.spacedBy(PlasmaSpace.x3)) {
                            items(seasons, key = { it }) { number ->
                                FilterChip(if (number == 0) text(app.plasmatv.tv.R.string.player_specials) else text(app.plasmatv.tv.R.string.player_season_n, number), season == number, onClick = {
                                    chosenSeason = number
                                })
                            }
                        }
                        key(season) {
                            val catalog by produceState<List<EpisodeSummary>?>(null, library, season) {
                                value = playbackDataOrNull { library.loadEpisodes(season) }.orEmpty()
                            }
                            val inSeason = remember(files, season) { files.filterKeys { it.season == season } }
                            val byRef = remember(catalog) { catalog.orEmpty().associateBy { it.ref } }
                            val entries = remember(byRef, inSeason, current) {
                                (byRef.keys + inSeason.keys + listOfNotNull(current?.takeIf { it.season == season }))
                                    .distinct().sortedBy { it.episode }
                            }
                            if (entries.isEmpty()) {
                                if (catalog == null) EpisodeSkeletonRows(Modifier.weight(1f))
                                else {
                                    PanelCaption(text(app.plasmatv.tv.R.string.player_season_empty))
                                    Spacer(Modifier.weight(1f))
                                }
                            } else {
                                EpisodeList(entries, byRef, inSeason, current, progress, watched, playback, Modifier.weight(1f)) { ref ->
                                    when {
                                        ref == current -> onDismiss()
                                        ref in inSeason -> onChoose(PlaybackChoice(ready.files.source, ref, requireExact = true))
                                        else -> { filteredEpisode = ref; tab = ChoiceTab.RELEASES }
                                    }
                                }
                            }
                            val total = details?.seasons?.firstOrNull { it.number == season }?.episodeCount
                                ?.coerceAtLeast(entries.size) ?: entries.size
                            PanelCaption(text(app.plasmatv.tv.R.string.player_release_episodes_summary, releaseSummary(ready.files.source), inSeason.size, total), reserve = true)
                        }
                    }
                }
            }
            ChoiceTab.RELEASES -> {
                val retryFocus = remember { FocusRequester() }
                val retry: () -> Unit = { retries.trySend(Unit) }
                var sourceOpened by remember { mutableStateOf(false) }
                val progress = sourceOptions?.state?.collectAsState()?.value
                if (sourceOptions != null && sourcePanel) {
                    val runtime by sourceOptions.runtime.collectAsState(initial = SearchRuntimeState())
                    Column(Modifier.weight(1f).verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(PlasmaSpace.x1)) {
                        PanelCaption(text(app.plasmatv.tv.R.string.player_release_source))
                        SearchSourceOptions(sourceOptions.servers, runtime, selectedSource ?: SourcesViewModel.AUTO_SOURCE) { id, remember ->
                            selectedSource = id
                            if (remember) sourceOptions.rememberSource(id)
                            sourcePanel = false
                        }
                    }
                    return@PlayerPanel
                }
                if (sourceOptions != null) {
                    val auto = selectedSource == SourcesViewModel.AUTO_SOURCE
                    val label = if (auto) listOfNotNull(text(app.plasmatv.tv.R.string.player_auto), (progress as? SearchState.Results)?.server?.name).joinToString(" · ")
                        else sourceOptions.servers.firstOrNull { it.id.value == selectedSource }?.name.orEmpty()
                    SettingRow(text(app.plasmatv.tv.R.string.player_source_value, label), null, { sourceOpened = true; sourcePanel = true },
                        Modifier.focusRequester(sourceFocus), height = PlasmaSize.PanelSourceRow)
                    LaunchedEffect(sourcePanel) {
                        if (sourceOpened) { withFrameNanos { }; sourceFocus.requestFocus() }
                    }
                }
                val result = list?.getOrNull()
                if (result != null) {
                    val all = result.items
                    val qualities = remember(all) { all.mapNotNull { it.source.resolution?.value }.distinct().sortedByDescending { it.lines } }
                    var quality by remember(all) { mutableStateOf<VideoResolution?>(null) }
                    val releases = remember(all, quality) { if (quality == null) all else all.filter { it.source.resolution?.value == quality } }
                    if (qualities.isNotEmpty()) LazyRow(contentPadding = PaddingValues(PlasmaSpace.x2),
                        horizontalArrangement = Arrangement.spacedBy(PlasmaSpace.x3)) {
                        item { FilterChip(text(R.string.cinema_all), quality == null) { quality = null } }
                        items(qualities) { resolution ->
                            FilterChip(AutoPick.qualityLabel(resolution), quality == resolution) { quality = resolution }
                        }
                    }
                    PanelCaption(listOfNotNull(filteredEpisode?.shortLabel(text), text(app.plasmatv.tv.R.string.player_autopick_rules), text.plural(app.plasmatv.tv.R.plurals.player_releases_count, releases.size, releases.size)).joinToString(" · "), reserve = true)
                    if (result.refreshFailed) PanelCaption(text(app.plasmatv.tv.R.string.player_refresh_failed))
                    if (result.emptyAnswer || result.refreshFailed) {
                        OutlinedButton(onClick = retry, modifier = Modifier.focusRequester(retryFocus)) {
                            Text(text(app.plasmatv.tv.R.string.player_retry_search))
                        }
                        if (releases.isEmpty() && sourceOptions == null) RequestFocusOnShow(retryFocus)
                    }
                    if (releases.isEmpty()) {
                        if (!result.emptyAnswer && sourceOptions == null) RequestFocusOnShow(if (series != null) releaseTab else top)
                        PanelCaption(text(app.plasmatv.tv.R.string.player_no_releases_for_episode))
                        Spacer(Modifier.weight(1f))
                    } else {
                        ReleaseList(releases, wanted, Modifier.weight(1f), takeFocus = sourceOptions == null && qualities.isEmpty()) { release ->
                            if (release.current) onDismiss()
                            else onChoose(PlaybackChoice(release.source, wanted, requireExact = filteredEpisode != null))
                        }
                    }
                } else {
                    val trying = progress as? SearchState.Trying
                    if (list != null) PanelCaption(text(app.plasmatv.tv.R.string.player_load_releases_failed), reserve = true)
                    else if (trying != null) PanelCaption(text(app.plasmatv.tv.R.string.player_searching_playing, trying.searchProgress(text)), reserve = true)
                    else Column {
                        // Two lines like the caption that replaces it: the rows below stay in place (A59-P1 L7).
                        SkeletonTextLine(.9f, MaterialTheme.typography.bodySmall)
                        SkeletonTextLine(.5f, MaterialTheme.typography.bodySmall)
                    }
                    if (list?.isFailure == true) {
                        OutlinedButton(onClick = retry, modifier = Modifier.focusRequester(retryFocus)) { Text(text(app.plasmatv.tv.R.string.player_retry_search)) }
                        RequestFocusOnShow(retryFocus)
                    } else {
                        if (sourceOptions == null) RequestFocusOnShow(if (series != null) releaseTab else top)
                        SkeletonList(rows = 4, rowHeight = PlasmaSize.SkeletonRow, modifier = Modifier.weight(1f))
                    }
                    if (list != null) Spacer(Modifier.weight(1f))
                }
                Box(Modifier.fillMaxWidth().padding(vertical = PlasmaSpace.x1).height(PlasmaSize.MenuBorder).background(PlasmaColors.Stroke))
                PanelCaption(text(app.plasmatv.tv.R.string.player_switch_hint, clock(positionMs)))
            }
        }
    }
}

private enum class ChoiceTab { EPISODES, RELEASES }

@Composable
private fun EpisodeSkeletonRows(modifier: Modifier) {
    // A row of the list is [PlasmaSize.PanelEpisodeRow] high without a gap; its skeleton is a bar and a gap that add up to the same.
    Box(modifier.clipToBounds()) {
        SkeletonList(rows = 10, rowHeight = PlasmaSize.EpisodeSkeletonRow, spacing = PlasmaSpace.x2)
    }
}

/** Two lines like [PanelCaption] with `reserve`. */
@Composable
private fun PanelSkeletonCaption() {
    Column {
        SkeletonTextLine(.9f, MaterialTheme.typography.bodySmall)
        SkeletonTextLine(.5f, MaterialTheme.typography.bodySmall)
    }
}

@Composable
private fun EpisodeList(
    entries: List<EpisodeRef>,
    catalog: Map<EpisodeRef, EpisodeSummary>,
    files: Map<EpisodeRef, EpisodeFile>,
    current: EpisodeRef?,
    progress: Map<SourceKey, SavedProgress>,
    watched: Map<EpisodeRef, Boolean>,
    playback: StateFlow<PlaybackUiState>,
    modifier: Modifier,
    select: (EpisodeRef) -> Unit,
) {
    val currentIndex = entries.indexOf(current)
    val focusIndex = if (currentIndex in 0 until entries.lastIndex) currentIndex + 1 else currentIndex.coerceAtLeast(0)
    val state = rememberLazyListState(initialFirstVisibleItemIndex = currentIndex.coerceAtLeast(0))
    val first = remember { FocusRequester() }
    LaunchedEffect(currentIndex, entries[focusIndex]) {
        if (state.layoutInfo.visibleItemsInfo.none { it.index == focusIndex }) state.scrollToItem(currentIndex.coerceAtLeast(0))
        withFrameNanos { }
        first.requestFocus()
    }
    val text = app.plasmatv.tv.ui.profile.rememberProfileText()
    val words = WatchWords.of(LocalUiLanguage.current)
    LazyColumn(modifier.clipToBounds(), state = state, contentPadding = PaddingValues(PlasmaSize.FocusOutset),
        verticalArrangement = Arrangement.spacedBy(PlasmaSpace.x2)) {
        items(entries, key = { it.episode }) { ref ->
            val episode = catalog[ref]
            val file = files[ref]?.row
            val isCurrent = ref == current
            val saved = progress[file?.source]?.takeIf {
                it.entityKey == episodeKey(ref) || file?.episodeRefs?.size == 1 &&
                    (it.entityKey == ref.series.key || it.entityKey == Viewing.FileOnly(ref.series).key)
            }
            val live = if (isCurrent) playback.collectAsState().value else null
            val duration = live?.durationMs?.takeIf { it > 0 } ?: saved?.durationMs?.takeIf { it > 0 }
                ?: (episode?.runtimeMinutes ?: 0) * 60_000L
            val position = live?.positionMs ?: saved?.positionMs ?: 0
            val fraction = if (duration > 0 && position > 0) (position.toFloat() / duration).coerceIn(0f, 1f) else null
            ChoiceRow(isCurrent, PlasmaSize.PanelEpisodeRow, if (entries[focusIndex] == ref) Modifier.focusRequester(first) else Modifier, { select(ref) }) {
                Box(Modifier.size(PlasmaSize.PanelEpisodeThumb, PlasmaSize.PanelEpisodeThumbHeight)
                    .clip(RoundedCornerShape(PlasmaShape.Xs)).background(PlasmaColors.Surface3),
                    contentAlignment = Alignment.Center) {
                    if (episode?.stillUrl != null) {
                        AsyncImage(episode.stillUrl, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                    } else {
                        PlayerIconImage(PlayerIcon.Episodes, tint = PlasmaColors.TextSecondary)
                    }
                    if (fraction != null) ThinBar(fraction, PlasmaSize.PanelEpisodeThumb, PlasmaColors.Plasma,
                        Modifier.align(Alignment.BottomCenter))
                }
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(PlasmaSpace.x1)) {
                    val faded = file == null && !isCurrent
                    Text("${ref.episode}. ${episode?.name?.takeIf { it.isNotBlank() } ?: file?.file?.name ?: text(app.plasmatv.tv.R.string.player_episode_n, ref.episode)}",
                        color = rowColor(if (isCurrent) PlasmaColors.PlasmaText else if (faded) PlasmaColors.TextTertiary else PlasmaColors.TextPrimary),
                        style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    val locale = LocalUiLanguage.current
                    val date = remember(episode?.airDate, locale) {
                        episode?.airDate?.let { app.plasmatv.tv.ui.details.premiereDate(it, locale) }
                    }
                    val runtime = duration.takeIf { it > 0 }?.let { remainingDuration(0, it, words) ?: words.duration(1) }
                    val remaining = if (position > 0 && saved?.finished != true) remainingWords(position, duration, words) else null
                    if (isCurrent) {
                        Row(horizontalArrangement = Arrangement.spacedBy(PlasmaSpace.SmallGap), verticalAlignment = Alignment.CenterVertically) {
                            val time = listOfNotNull(date, runtime, remaining).joinToString(" · ")
                            if (time.isNotEmpty()) {
                                Text(time, style = MaterialTheme.typography.bodySmall, color = rowColor(PlasmaColors.TextSecondary),
                                    maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                            }
                            PanelCaption(text(app.plasmatv.tv.R.string.player_now_playing), rowColor(PlasmaColors.PlasmaText), 1)
                        }
                    } else if (faded) {
                        PanelCaption(listOfNotNull(date, text(R.string.player_not_in_release)).joinToString(" · "), rowColor(PlasmaColors.TextTertiary), 1)
                    } else {
                        listOfNotNull(date, remaining ?: runtime).joinToString(" · ").takeIf { it.isNotBlank() }
                            ?.let { PanelCaption(it, rowColor(PlasmaColors.TextSecondary), 1) }
                    }
                }
                val seen = watched[ref] ?: (saved?.finished == true)
                PlayerIconImage(if (seen) PlayerIcon.Check else PlayerIcon.Eye,
                    tint = rowColor(if (isCurrent || seen) PlasmaColors.PlasmaText else PlasmaColors.TextSecondary))
            }
        }
    }
}

@Composable
private fun ReleaseList(
    releases: List<PanelRelease>,
    wanted: EpisodeRef?,
    modifier: Modifier,
    takeFocus: Boolean,
    choose: (PanelRelease) -> Unit,
) {
    val focusIndex = releases.indexOfFirst { it.current }.coerceAtLeast(0)
    val state = rememberLazyListState(initialFirstVisibleItemIndex = focusIndex)
    val first = remember { FocusRequester() }
    LaunchedEffect(releases[focusIndex].source.locator) {
        if (state.layoutInfo.visibleItemsInfo.none { it.index == focusIndex }) state.scrollToItem(focusIndex)
        withFrameNanos { }
        if (takeFocus) first.requestFocus()
    }
    LazyColumn(
        modifier.clipToBounds(),
        state = state,
        verticalArrangement = Arrangement.spacedBy(PlasmaSpace.x2),
        contentPadding = PaddingValues(PlasmaSize.FocusOutset),
    ) {
        items(releases, key = { "${it.source.providerId}/${it.source.sourceId}" }) { release ->
            val source = release.source
            Column {
                ChoiceRow(release.current, PlasmaSize.PanelReleaseRow, if (releases[focusIndex] == release) Modifier.focusRequester(first) else Modifier, { choose(release) }) {
                    Box(Modifier.size(PlasmaSize.CompactTag)) {
                        if (release.current) PlayerIconImage(PlayerIcon.Check, size = PlasmaSize.CompactTag, tint = rowColor(PlasmaColors.PlasmaText))
                    }
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(PlasmaSpace.LineGap)) {
                        Text(source.title, style = PanelTitleText, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        val profileText = app.plasmatv.tv.ui.profile.rememberProfileText()
                        val tags = remember(release, profileText) { releaseTags(source, release.presentation, compact = true, text = profileText) }
                        if (tags.isNotEmpty()) {
                            val focused = LocalContentColor.current == PlasmaColors.OnFocus
                            Row(horizontalArrangement = Arrangement.spacedBy(PlasmaSpace.LineGap)) {
                                tags.forEach { tag ->
                                    Box(Modifier.height(PlasmaSize.CompactTag).widthIn(max = PlasmaSize.TagMaxWidth)
                                        .background(if (focused) PlasmaColors.OnFocus.copy(alpha = 0.08f) else PlasmaColors.Surface3, RoundedCornerShape(PlasmaShape.Xs))
                                        .padding(horizontal = PlasmaSpace.x1), contentAlignment = Alignment.Center) {
                                        Text(tag, color = if (focused) PlasmaColors.OnFocusSecondary else PlasmaColors.TextSecondary, style = PanelTagText,
                                            maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    }
                                }
                            }
                        }
                        PanelCaption(listOfNotNull(formatSize(source.sizeBytes, profileText), source.seeders?.let { "↑ $it" },
                            source.trackers.joinToString(", ").ifBlank { null }).joinToString(" · "),
                            if (LocalContentColor.current == PlasmaColors.OnFocus) PlasmaColors.OnFocusSecondary else PlasmaColors.TextSecondary, 1,
                            style = PanelCaptionText)
                    }
                }
                if (wanted != null && release.containsEpisode == false) {
                    val profileText = app.plasmatv.tv.ui.profile.rememberProfileText()
                    Text(profileText(app.plasmatv.tv.R.string.player_missing_episode_hint, wanted.shortLabel(profileText)), color = PlasmaColors.Warning,
                        style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(start = PlasmaSpace.x8, bottom = PlasmaSpace.x1))
                }
            }
        }
    }
}

@Composable
private fun ChoiceRow(current: Boolean, height: Dp, modifier: Modifier, onClick: () -> Unit, content: @Composable RowScope.() -> Unit) {
    val shape = RoundedCornerShape(PlasmaShape.Md)
    Button(onClick = onClick, modifier = modifier.fillMaxWidth().defaultMinSize(minHeight = height).plasmaFocus(shape, 1f), shape = ButtonDefaults.shape(shape),
        contentPadding = PaddingValues(horizontal = PlasmaSpace.x2, vertical = PlasmaSpace.SmallGap), scale = ButtonDefaults.scale(focusedScale = 1f),
        colors = ButtonDefaults.colors(containerColor = if (current) PlasmaColors.PlasmaContainer else PlasmaColors.Surface1,
            contentColor = PlasmaColors.TextPrimary, focusedContainerColor = PlasmaColors.Focus, focusedContentColor = PlasmaColors.OnFocus)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(PlasmaSpace.x2), content = content)
    }
}

@Composable
private fun rowColor(normal: Color) = if (LocalContentColor.current == PlasmaColors.OnFocus) PlasmaColors.OnFocus else normal

@Composable
private fun PanelCaption(text: String, color: Color = PlasmaColors.TextSecondary, lines: Int = 2, reserve: Boolean = false,
                         style: androidx.compose.ui.text.TextStyle = MaterialTheme.typography.bodySmall) {
    Text(text, color = color, style = style, maxLines = lines, minLines = if (reserve) lines else 1, overflow = TextOverflow.Ellipsis)
}

internal fun releaseSummary(source: SourceCandidate) = listOfNotNull(
    listOfNotNull(releaseFormat(source), source.resolution?.value?.let(AutoPick::qualityLabel)).joinToString(" ").ifBlank { null },
    source.voices.firstOrNull { TitleAttributeParser.voices(it).isEmpty() } ?: source.voices.firstOrNull(),
).joinToString(" · ").ifBlank { source.title }
