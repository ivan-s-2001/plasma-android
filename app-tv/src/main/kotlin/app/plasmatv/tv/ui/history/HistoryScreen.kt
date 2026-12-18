package app.plasmatv.tv.ui.history

import app.plasmatv.design.LocalUiLanguage
import app.plasmatv.tv.ui.profile.UiText
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import app.plasmatv.core.model.media.MediaId
import app.plasmatv.core.model.media.MediaSummary
import app.plasmatv.core.model.media.MediaType
import app.plasmatv.design.*
import app.plasmatv.tv.R
import app.plasmatv.tv.data.history.HistoryEntry
import app.plasmatv.tv.di.AppContainer
import app.plasmatv.tv.ui.profile.rememberProfileText
import app.plasmatv.tv.ui.LoadState
import app.plasmatv.tv.ui.loadState
import app.plasmatv.tv.ui.components.TitleList
import app.plasmatv.tv.ui.components.titleMenu
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

/** Filters of 18-design-system.md 8.8. */
enum class HistoryFilter(val label: Int) {
    ALL(R.string.history_all), IN_PROGRESS(R.string.history_in_progress), WATCHED(R.string.history_watched), MOVIES(R.string.history_movies), SERIES(R.string.history_series);

    fun accepts(entry: HistoryEntry): Boolean = when (this) {
        ALL -> true
        IN_PROGRESS -> entry.state is WatchState.InProgress
        WATCHED -> entry.state is WatchState.Watched
        MOVIES -> entry.media.type == MediaType.MOVIE
        SERIES -> entry.media.type == MediaType.SERIES
    }
}

/** Date groups of the history, newest first. */
enum class HistoryGroup(val title: Int) { TODAY(R.string.history_today_group), YESTERDAY(R.string.history_yesterday_group), WEEK(R.string.history_week), EARLIER(R.string.history_earlier) }

internal fun groupOf(atMs: Long, today: LocalDate, zone: ZoneId): HistoryGroup {
    val day = Instant.ofEpochMilli(atMs).atZone(zone).toLocalDate()
    return when {
        !day.isBefore(today) -> HistoryGroup.TODAY
        day == today.minusDays(1) -> HistoryGroup.YESTERDAY
        !day.isBefore(today.minusDays(today.dayOfWeek.value - 1L)) -> HistoryGroup.WEEK
        else -> HistoryGroup.EARLIER
    }
}

private val TIME = DateTimeFormatter.ofPattern("H:mm")

/** «сегодня в 18:49», «вчера в 22:15», «12 ноября в 00:12». */
internal fun whenText(atMs: Long, today: LocalDate, zone: ZoneId, copy: UiText, language: String): String {
    val at = Instant.ofEpochMilli(atMs).atZone(zone)
    val day = when (at.toLocalDate()) {
        today -> copy(R.string.history_today)
        today.minusDays(1) -> copy(R.string.history_yesterday)
        else -> DateTimeFormatter.ofPattern("d MMMM", Locale.forLanguageTag(language)).format(at)
    }
    return copy(R.string.history_date_time, day, TIME.format(at))
}

class HistoryViewModel(private val container: AppContainer) : ViewModel() {
    private var lastConfig: Pair<String, String>? = null
    private var currentSettings: app.plasmatv.tv.data.AppSettings? = null

    init {
        container.cancelWithProfile(checkNotNull(viewModelScope.coroutineContext[kotlinx.coroutines.Job]))
        viewModelScope.launch {
            container.settings.settings.map { it to container.catalogConfiguration(it) }
                .distinctUntilChanged { a, b -> a.second == b.second }
                .collect { (settings, config) ->
                    if (lastConfig != null && lastConfig != config) _summaries.value = emptyMap()
                    lastConfig = config
                    currentSettings = settings
                }
        }
    }

    /** Null until the first read of the database. */
    val entries: StateFlow<List<HistoryEntry>?> = container.history.observeHistory()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)
    private val _summaries = MutableStateFlow<Map<MediaId, MediaSummary>>(emptyMap())
    /** Title, year and artwork from the catalog; missing ones fall back to the history's title cache. */
    val summaries = _summaries.asStateFlow()
    val googleSync = container.googleSync.enabled
    val oneDriveSync = container.oneDriveSync.enabled
    val yandexSync = container.yandexSync.enabled
    val plasmaSync = container.plasmaSync.enabled
    private val gate = Semaphore(SUMMARY_PARALLELISM)

    suspend fun loadSummary(id: MediaId) {
        if (id in _summaries.value) return
        val config = lastConfig
        val settings = currentSettings
        val summary = gate.withPermit {
            (loadState {
                val catalog = if (settings != null) container.catalog(settings) else container.catalog()
                catalog.details(id).summary
            } as? LoadState.Content)?.value
        }
        if (summary != null && lastConfig == config) _summaries.update { it + (id to summary) }
    }

    private val _error = MutableStateFlow<Int?>(null)
    /** Why the last removal failed, in plain words; null when it worked. */
    val error = _error.asStateFlow()
    fun dismissError() { _error.value = null }

    fun remove(entry: HistoryEntry) = removal { container.history.removeFromHistory(entry.media) }
    fun clear() = removal { container.history.clearHistory() }

    private fun removal(block: suspend () -> Unit) {
        viewModelScope.launch {
            try { block() }
            catch (e: kotlinx.coroutines.CancellationException) { throw e }
            catch (e: app.plasmatv.core.sync.SyncFailure) {
                _error.value = if (e.reason == app.plasmatv.core.sync.SyncError.STALE_CHOICE)
                    R.string.history_clock
                else R.string.history_update_failed
            }
            catch (_: Exception) { _error.value = R.string.history_update_failed }
        }
    }

    private companion object { const val SUMMARY_PARALLELISM = 4 }
}

/** Card data when the catalog has not answered yet: the history's own title cache. */
private fun placeholderSummary(id: MediaId, title: String) =
    MediaSummary(id, title, null, null, null, emptyList(), null, app.plasmatv.core.model.media.Artwork(null, null))

/** «История» (18-design-system.md 8.8). Long OK: the shared title menu with «Убрать из истории» (8.15). */
@Composable
fun HistoryScreen(vm: HistoryViewModel, onDetails: (MediaId) -> Unit, onContinue: (MediaId) -> Unit) {
    val entries by vm.entries.collectAsState()
    val summaries by vm.summaries.collectAsState()
    val googleSync by vm.googleSync.collectAsState()
    val oneDriveSync by vm.oneDriveSync.collectAsState()
    val yandexSync by vm.yandexSync.collectAsState()
    val plasmaSync by vm.plasmaSync.collectAsState()
    var filterName by rememberSaveable { mutableStateOf(HistoryFilter.ALL.name) }
    val filter = HistoryFilter.valueOf(filterName)
    var confirmClear by remember { mutableStateOf(false) }
    val copy = rememberProfileText()
    val language = LocalUiLanguage.current
    val zone = remember { ZoneId.systemDefault() }
    val today = remember(entries) { LocalDate.now(zone) }
    val cards = remember { mutableMapOf<String, FocusRequester>() }
    fun card(key: String) = cards.getOrPut(key) { FocusRequester() }
    val firstTab = remember { FocusRequester() }
    val list = entries
    val shown = list.orEmpty().filter(filter::accepts)
    val groups = shown.groupBy { groupOf(it.updatedAtMs, today, zone) }.toSortedMap()
    // Focus lands on the newest card once the list is read; on the filters when it is empty.
    var focusPlaced by remember { mutableStateOf(false) }
    LaunchedEffect(list != null) {
        if (list == null || focusPlaced) return@LaunchedEffect
        withFrameNanos { }
        focusPlaced = runCatching { if (shown.isNotEmpty()) card(shown.first().media.key).requestFocus() else firstTab.requestFocus() }.getOrDefault(false)
    }

    Column(Modifier.fillMaxSize().padding(start = PlasmaSpace.ContentStart, top = PlasmaSpace.x6)) {
        Row(Modifier.padding(end = PlasmaSpace.SafeEnd).height(PlasmaSpace.x12), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(PlasmaSpace.x4)) {
            Text(copy(R.string.history_title), style = MaterialTheme.typography.headlineLarge)
            Text(listOfNotNull(copy(R.string.profile_onb_google).takeIf { googleSync }, copy(R.string.profile_onb_onedrive).takeIf { oneDriveSync }, copy(R.string.profile_onb_yandex).takeIf { yandexSync },
                "Plasma Sync".takeIf { plasmaSync })
                .takeIf { it.isNotEmpty() }?.let { copy(R.string.history_sync_via, it.joinToString()) }
                ?: copy(R.string.sync_settings_local), style = MaterialTheme.typography.bodySmall, color = PlasmaColors.TextTertiary)
            Spacer(Modifier.weight(1f))
            if (!list.isNullOrEmpty()) GhostButton(onClick = { confirmClear = true }) { Text(copy(R.string.history_clear)) }
        }
        Row(Modifier.offset(x = -PlasmaSpace.x3).focusRow().padding(top = PlasmaSpace.x1), horizontalArrangement = Arrangement.spacedBy(PlasmaSpace.x1)) {
            HistoryFilter.entries.forEach { f ->
                GenreTab(copy(f.label), f == filter, onClick = { filterName = f.name },
                    modifier = if (f == HistoryFilter.ALL) Modifier.focusRequester(firstTab) else Modifier)
            }
        }
        when {
            list == null -> SkeletonGrid(columns = 4, width = PlasmaSize.HistoryWidth, height = PlasmaSize.HistoryHeight,
                modifier = Modifier.padding(top = PlasmaSpace.x6))
            list.isEmpty() -> Box(Modifier.fillMaxSize().padding(end = PlasmaSpace.SafeEnd), contentAlignment = Alignment.Center) {
                StateBlock(copy(R.string.history_empty))
            }
            shown.isEmpty() -> Box(Modifier.fillMaxWidth().padding(top = PlasmaSpace.x10, end = PlasmaSpace.SafeEnd), contentAlignment = Alignment.Center) {
                Text(copy(R.string.history_filter_empty), style = MaterialTheme.typography.bodyLarge, color = PlasmaColors.TextSecondary)
            }
            else -> LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(top = PlasmaSpace.x4, bottom = PlasmaSpace.x10),
                verticalArrangement = Arrangement.spacedBy(PlasmaSpace.x6)) {
                items(groups.entries.toList(), key = { it.key.name }) { (group, items) ->
                    Column(verticalArrangement = Arrangement.spacedBy(PlasmaSpace.x3)) {
                        Text(copy(group.title), style = MaterialTheme.typography.titleLarge)
                        // The scaled focus frame needs room on the left; the offset keeps cards aligned with the titles.
                        FocusRow(Modifier.offset(x = -PlasmaSpace.x3), contentPadding = PaddingValues(start = PlasmaSpace.x3, top = PlasmaSpace.x2,
                            bottom = PlasmaSpace.x2, end = PlasmaSpace.SafeEnd),
                            horizontalArrangement = Arrangement.spacedBy(PlasmaSpace.x4)) {
                            items(items, key = { it.media.key }) { entry ->
                                val summary = summaries[entry.media]
                                LaunchedEffect(entry.media, summary == null) { if (summary == null) vm.loadSummary(entry.media) }
                                val title = summary?.title ?: entry.title ?: copy(R.string.history_untitled)
                                val subtitle = entry.episode?.let { copy(R.string.home_episode_number, it.season, it.episode) }
                                    ?: if (entry.media.type == MediaType.MOVIE) listOfNotNull(copy(R.string.home_type_movie), summary?.year?.toString()).joinToString(" · ")
                                    else copy(R.string.home_type_series)
                                HistoryCard(title, subtitle, whenText(entry.updatedAtMs, today, zone, copy, language),
                                    summary?.artwork?.backdropUrl ?: summary?.artwork?.posterUrl, entry.state,
                                    onClick = { onDetails(entry.media) },
                                    modifier = Modifier.focusRequester(card(entry.media.key))
                                        .titleMenu(summary ?: placeholderSummary(entry.media, title), TitleList.HISTORY, entry.episode,
                                            watch = entry.state, onRemove = { vm.remove(entry) }))
                            }
                        }
                    }
                }
            }
        }
    }

    val error by vm.error.collectAsState()
    error?.let { message ->
        val ok = remember { FocusRequester() }
        ModalLayer(vm::dismissError, ok, Modifier.fillMaxSize().background(PlasmaColors.Bg.copy(alpha = PlasmaScrim.ErrorDim)),
            contentAlignment = Alignment.Center) {
            StateBlock(copy(R.string.history_error_title), body = copy(message), icon = PlayerIcon.Error) {
                Button(onClick = vm::dismissError, modifier = Modifier.focusRequester(ok)) { Text(copy(R.string.search_servers_ok)) }
            }
        }
    }

    if (confirmClear) {
        // Irreversible and synced (8.15): the safe action has the focus, the destructive one is red.
        DangerDialog(copy(R.string.history_clear_title), copy(R.string.history_clear_body),
            copy(R.string.history_clear_confirm), copy(R.string.history_clear_cancel),
            onCancel = { confirmClear = false },
            onConfirm = { vm.clear(); confirmClear = false },
            icon = PlasmaIcon.Info)
    }
}
