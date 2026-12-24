package app.plasmatv.tv.ui.files

import app.plasmatv.tv.ui.profile.rememberProfileText
import app.plasmatv.tv.R
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.tv.material3.ButtonDefaults
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import app.plasmatv.core.model.media.EpisodeRef
import app.plasmatv.core.model.media.EpisodeSummary
import app.plasmatv.design.*
import app.plasmatv.tv.ui.components.formatSize
import app.plasmatv.tv.ui.details.episodeCaption
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
internal fun FileActions(row: EpisodeRow, correction: Boolean, onDismiss: () -> Unit, onEdit: () -> Unit, onPlayFile: () -> Unit) {
    val text = rememberProfileText()
    val first = remember { FocusRequester() }
    RegisterModal()
    Dialog(onDismissRequest = onDismiss) {
        Column(Modifier.fillMaxWidth().background(PlasmaColors.Surface1, RoundedCornerShape(PlasmaShape.Lg))
            .padding(PlasmaSpace.x6), verticalArrangement = Arrangement.spacedBy(PlasmaSpace.x3)) {
            Text(row.file.name, style = MaterialTheme.typography.titleLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Button(onClick = onEdit, modifier = Modifier.focusRequester(first)) {
                Text(if (correction) text(R.string.files_correct) else text(R.string.files_assign))
            }
            OutlinedButton(onClick = onPlayFile) { Text(text(R.string.files_play_file)) }
        }
        LaunchedEffect(Unit) { first.requestFocus() }
    }
}

@Composable
internal fun EpisodeMappingPanel(
    row: EpisodeRow,
    series: app.plasmatv.core.model.media.MediaId,
    catalogSeasons: Set<Int>,
    defaultSeason: Int?,
    occupied: Set<EpisodeRef>,
    episodes: MutableMap<Int, Map<EpisodeRef, EpisodeSummary>>,
    loadEpisodes: (suspend (Int) -> List<EpisodeSummary>)?,
    saving: Boolean,
    saveFailed: Boolean,
    onSave: (List<EpisodeRef>?) -> Unit,
    onPlayFile: () -> Unit,
    onDismiss: () -> Unit,
) {
    val text = rememberProfileText()
    val initial = remember(row) {
        when {
            row.manual.isNotEmpty() -> row.manual
            row.confirmed != null -> listOf(row.confirmed)
            row.suggestions.isNotEmpty() -> row.suggestions
            row.tag != null && defaultSeason != null -> listOf(EpisodeRef(series, defaultSeason, row.tag.episode))
            else -> emptyList()
        }
    }
    val seasons = remember(catalogSeasons, initial, defaultSeason) {
        ((catalogSeasons + initial.map { it.season } + listOfNotNull(defaultSeason)).filter { it > 0 }
            .distinct().sorted().ifEmpty { listOf(1) }) + 0
    }
    var season by remember(row) { mutableIntStateOf(initial.firstOrNull()?.season ?: defaultSeason ?: seasons.first()) }
    var selection by remember(row) { mutableStateOf(initial.toSet()) }
    val summary = remember(selection) { selection.sortedWith(compareBy({ it.season }, { it.episode })) }
    var failed by remember(season) { mutableStateOf(false) }
    var retry by remember(season) { mutableIntStateOf(0) }
    LaunchedEffect(season, retry) {
        if (season in episodes) return@LaunchedEffect
        failed = false
        try {
            val loaded = loadEpisodes?.invoke(season).orEmpty()
            episodes[season] = withContext(Dispatchers.Default) { loaded.associateBy { it.ref } }
        } catch (e: CancellationException) { throw e } catch (_: Exception) {
            failed = true
        }
    }

    val activeEpisodes = episodes[season]
    val entries = remember(activeEpisodes, season, initial) {
        val known = activeEpisodes.orEmpty()
        (known.keys + initial.filter { it.season == season }).distinct().sortedBy { it.episode }
    }
    val firstSeason = remember { FocusRequester() }
    val firstEpisode = remember { FocusRequester() }
    val initialEpisode = remember(row) { initial.firstOrNull()?.takeIf { episodes[it.season]?.containsKey(it) == true } }
    val seasonList = rememberLazyListState(seasons.indexOf(season).coerceAtLeast(0))
    val episodeList = key(season) {
        rememberLazyListState(entries.indexOfFirst { it in selection }.let { (it - 2).coerceAtLeast(0) })
    }

    RegisterModal()
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(
        usePlatformDefaultWidth = false, dismissOnClickOutside = false, decorFitsSystemWindows = false,
    )) {
        val view = LocalView.current
        SideEffect { (view.parent as? DialogWindowProvider)?.window?.setDimAmount(0f) }
        Box(Modifier.fillMaxSize().background(PlasmaColors.Bg.copy(alpha = .70f)),
            contentAlignment = Alignment.CenterEnd) {
            Column(Modifier.padding(PlasmaSpace.x3).width(PlasmaSize.MappingPanel).fillMaxHeight()
                .background(PlasmaColors.Surface1, RoundedCornerShape(PlasmaShape.Lg))
                .padding(horizontal = PlasmaOnboarding.PanelPadding, vertical = PlasmaSpace.x4)) {
                val typography = MaterialTheme.typography
                Column(Modifier.padding(horizontal = PlasmaSpace.x2), verticalArrangement = Arrangement.spacedBy(PlasmaSpace.LineGap)) {
                    Text(text(R.string.files_assign), style = typography.titleLarge)
                    Text("${row.file.name} · ${formatSize(row.file.sizeBytes, text)}", style = typography.bodySmall,
                        color = PlasmaColors.TextSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(text(R.string.files_multi_hint),
                        style = typography.bodySmall, color = PlasmaColors.TextTertiary)
                }

                FocusRow(state = seasonList, contentPadding = PaddingValues(horizontal = PlasmaSpace.x2, vertical = PlasmaSpace.x2),
                    horizontalArrangement = Arrangement.spacedBy(PlasmaSpace.MinorGap)) {
                    items(seasons, key = { it }) { item ->
                        MappingSeason(item, item == season, selection.any { it.season == item },
                            modifier = if (item == season) Modifier.focusRequester(firstSeason) else Modifier) { season = item }
                    }
                }
                LazyColumn(Modifier.weight(1f).fillMaxWidth(), state = episodeList,
                    verticalArrangement = Arrangement.spacedBy(PlasmaSpace.LineGap)) {
                    items(entries, key = { it.episode }) { ref ->
                        MappingEpisode(ref, activeEpisodes?.get(ref), ref in selection, ref in occupied,
                            modifier = if (ref == initialEpisode) Modifier.focusRequester(firstEpisode) else Modifier,
                            onClick = {
                                if (!saving) selection = if (ref in selection) selection - ref else selection + ref
                            })
                    }
                    // The cards of the answer in their own size, until it comes (A59-P1-FIX 7): a card is at least
                    // [PlasmaSize.MappingRow] high, the skeleton of the answer is bars of the same size and gap.
                    if (activeEpisodes == null && !failed) item(key = "skeleton") {
                        SkeletonList(mappingSkeletonRows(entries.size), PlasmaSize.MappingRow, spacing = PlasmaSpace.LineGap)
                    }
                    if (activeEpisodes == null && failed || activeEpisodes != null && activeEpisodes.isEmpty()) {
                        item(key = "status") {
                            Column(Modifier.padding(PlasmaSpace.x2), verticalArrangement = Arrangement.spacedBy(PlasmaSpace.x2)) {
                                Text(if (failed) text(R.string.files_load_failed) else text(R.string.files_no_catalog_episodes),
                                    style = typography.bodySmall, color = PlasmaColors.TextSecondary)
                                if (failed) GhostButton(onClick = { retry++ }) { Text(text(R.string.state_retry)) }
                                if (failed || activeEpisodes != null) {
                                    ManualEpisodeNumber(series, season, selection, saving) { ref ->
                                        selection = if (ref in selection) selection - ref else selection + ref
                                    }
                                }
                            }
                        }
                    }
                }

                Spacer(Modifier.padding(horizontal = PlasmaSpace.x2).fillMaxWidth().height(PlasmaSize.MenuBorder)
                    .background(PlasmaColors.Surface3))
                Text(if (summary.isEmpty()) text(R.string.files_select)
                    else text(R.string.files_selected, summary.joinToString { text(R.string.home_episode_number, it.season, it.episode) }),
                    Modifier.padding(horizontal = PlasmaSpace.x2, vertical = PlasmaSpace.x2),
                    style = typography.bodySmall, color = PlasmaColors.TextSecondary, maxLines = 2,
                    overflow = TextOverflow.Ellipsis)
                if (saveFailed) Text(text(R.string.files_mapping_failed), Modifier.padding(horizontal = PlasmaSpace.x2),
                    style = typography.bodySmall, color = PlasmaColors.Warning)
                Row(Modifier.padding(horizontal = PlasmaSpace.x2), horizontalArrangement = Arrangement.spacedBy(PlasmaSpace.x2)) {
                    Button(onClick = { onSave(summary) }, enabled = summary.isNotEmpty() && !saving) {
                        PlasmaIconImage(PlasmaIcon.Check)
                        Spacer(Modifier.width(PlasmaSpace.x2))
                        Text(text(R.string.files_assign_action))
                    }
                    OutlinedButton(onClick = onPlayFile, enabled = !saving) {
                        PlasmaIconImage(PlasmaIcon.Play)
                        Spacer(Modifier.width(PlasmaSpace.x2))
                        Text(text(R.string.files_play_file))
                    }
                }
                if (row.manual.isNotEmpty() || row.confirmed != null) {
                    GhostButton(onClick = { if (!saving) onSave(null) }, modifier = Modifier.padding(horizontal = PlasmaSpace.x2)) {
                        Text(text(R.string.files_unassign))
                    }
                }
            }
        }
        LaunchedEffect(Unit) {
            if (initialEpisode == null || !firstEpisode.requestFocus()) firstSeason.requestFocus()
        }
    }
}

private const val MAPPING_VISIBLE_ROWS = 5

/** Bars still needed under the [known] cards (the ones of the file's own suggestion) to fill the list. */
internal fun mappingSkeletonRows(known: Int): Int = (MAPPING_VISIBLE_ROWS - known).coerceAtLeast(1)

@Composable
private fun MappingSeason(season: Int, selected: Boolean, marked: Boolean, modifier: Modifier, onClick: () -> Unit) {
    val text = rememberProfileText()
    androidx.tv.material3.Button(onClick = onClick, modifier = modifier.height(PlasmaSize.SeasonTab)
        .border(PlasmaSize.MenuBorder, if (selected) Color.Transparent else PlasmaColors.Surface3, CircleShape),
        colors = ButtonDefaults.colors(containerColor = if (selected) PlasmaColors.PlasmaContainer else PlasmaColors.Surface1,
            contentColor = if (selected) PlasmaColors.PlasmaText else PlasmaColors.TextSecondary,
            focusedContainerColor = PlasmaColors.Focus, focusedContentColor = PlasmaColors.OnFocus),
        scale = ButtonDefaults.scale(focusedScale = 1f), contentPadding = PaddingValues(horizontal = PlasmaSpace.SeasonTabPadding)) {
        Text(seasonTabLabel(season, text), style = MaterialTheme.typography.labelMedium, maxLines = 1)
        if (marked) Spacer(Modifier.padding(start = PlasmaSpace.MinorGap).size(PlasmaSpace.MinorGap).background(PlasmaColors.Plasma, CircleShape))
    }
}

@Composable
private fun MappingEpisode(ref: EpisodeRef, episode: EpisodeSummary?, checked: Boolean, occupied: Boolean,
                           modifier: Modifier, onClick: () -> Unit) {
    val text = rememberProfileText()
    val language = LocalUiLanguage.current
    var focused by remember { mutableStateOf(false) }
    val typography = MaterialTheme.typography
    val muted = if (focused) PlasmaColors.OnFocusSecondary else PlasmaColors.TextSecondary
    val checkColor = if (focused) PlasmaColors.Bg else PlasmaColors.Plasma
    val checkShape = RoundedCornerShape(PlasmaShape.Badge)
    androidx.tv.material3.Button(onClick = onClick, modifier = modifier.fillMaxWidth().heightIn(min = PlasmaSize.MappingRow)
        .onFocusChanged { focused = it.isFocused }.semantics {
            role = Role.Checkbox
            toggleableState = ToggleableState(checked)
        }, contentPadding = PaddingValues(horizontal = PlasmaSpace.RowPadding, vertical = PlasmaSpace.MinorGap),
        shape = ButtonDefaults.shape(RoundedCornerShape(PlasmaShape.Sm)),
        scale = ButtonDefaults.scale(focusedScale = 1f),
        colors = ButtonDefaults.colors(containerColor = Color.Transparent, contentColor = PlasmaColors.TextPrimary,
            focusedContainerColor = PlasmaColors.Focus, focusedContentColor = PlasmaColors.OnFocus)) {
        Box(Modifier.size(PlasmaSize.RailIcon).then(if (checked) Modifier.background(checkColor, checkShape)
            else Modifier.border(PlasmaOnboarding.RadioStroke, if (focused) muted else PlasmaColors.Surface4, checkShape)),
            contentAlignment = Alignment.Center) {
            if (checked) PlasmaIconImage(PlasmaIcon.Check, size = PlasmaSize.StatIcon, tint = if (focused) PlasmaColors.Focus else PlasmaColors.Bg)
        }
        Text(ref.episode.toString(), Modifier.padding(start = PlasmaSpace.RowPadding).width(PlasmaSize.FileNumber),
            style = typography.titleMedium.copy(fontFeatureSettings = "tnum"), color = muted)
        Column(Modifier.weight(1f)) {
            Text(episode?.name ?: text(R.string.files_episode_number, ref.episode), style = typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            val details = episodeCaption(episode?.runtimeMinutes, episode?.airDate, language)
            if (details.isNotEmpty()) Text(details, style = typography.bodySmall, color = muted)
            if (occupied) Text(text(R.string.files_existing_file, String.format(Locale.ROOT, "S%02dE%02d", ref.season, ref.episode)),
                style = typography.bodySmall, color = if (focused) muted else PlasmaColors.TextTertiary)
        }
    }
}

@Composable
private fun ManualEpisodeNumber(series: app.plasmatv.core.model.media.MediaId, season: Int, selection: Set<EpisodeRef>,
                                saving: Boolean, onSelect: (EpisodeRef) -> Unit) {
    val text = rememberProfileText()
    var number by remember(season) { mutableIntStateOf(selection.firstOrNull { it.season == season }?.episode ?: 1) }
    val ref = EpisodeRef(series, season, number)
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(PlasmaSpace.x2)) {
        GhostButton(onClick = { if (number > 1) number-- }) { Text("−") }
        Text(text(R.string.files_episode_number, number), style = MaterialTheme.typography.bodyMedium)
        GhostButton(onClick = { if (number < 999) number++ }) { Text("+") }
        OutlinedButton(onClick = { onSelect(ref) }, enabled = !saving) {
            Text(if (ref in selection) text(R.string.files_uncheck) else text(R.string.files_check))
        }
    }
}
