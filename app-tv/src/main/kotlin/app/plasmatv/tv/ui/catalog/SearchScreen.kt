package app.plasmatv.tv.ui.catalog

import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.*
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.tv.material3.ButtonDefaults
import androidx.tv.material3.LocalContentColor
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import app.plasmatv.core.model.media.MediaId
import app.plasmatv.design.*
import app.plasmatv.tv.R
import app.plasmatv.tv.remote.RemoteServerController
import app.plasmatv.tv.ui.profile.UiText
import app.plasmatv.tv.ui.profile.rememberProfileText
import app.plasmatv.tv.ui.components.ErrorView
import app.plasmatv.tv.ui.components.LocalTitleMenu
import app.plasmatv.tv.ui.components.PosterCard
import app.plasmatv.tv.ui.components.TitleMenuActions
import kotlinx.coroutines.flow.Flow

@Stable
private class SearchFocus {
    val microphone = FocusRequester()
    val field = FocusRequester()
    val phone = FocusRequester()
    val history = FocusRequester()
    val results = FocusRequester()
    var inTopRow by mutableStateOf(false)
    var submitted by mutableStateOf<String?>(null)
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SearchScreen(
    vm: SearchViewModel,
    onDetails: (MediaId) -> Unit,
    onBack: () -> Unit,
    onSettings: (() -> Unit)? = null,
    active: Boolean = true,
    remote: RemoteServerController,
    remoteEnabled: Flow<Boolean>,
    /** «Настройки → Пульт с телефона», from the «Ввести с телефона» sheet. */
    onRemoteSettings: () -> Unit,
) {
    val focus = remember { SearchFocus() }
    val context = LocalContext.current
    val voiceText = rememberProfileText()
    val keyboard = LocalSoftwareKeyboardController.current
    var editing by remember { mutableStateOf(false) }
    var showPhone by remember { mutableStateOf(false) }
    // Back from the remote settings returns to the button they were opened with.
    var returnToPhone by rememberSaveable { mutableStateOf(false) }
    val voice = rememberVoiceSession { vm.setQuery(it, now = true) }
    val voiceState = voice?.state?.collectAsState()
    val toggleVoice = rememberVoiceToggle(voice)
    val imeVisible = WindowInsets.isImeVisible
    LaunchedEffect(imeVisible) {
        // Android handles the first Back while the IME window is open.
        if (!imeVisible && editing) editing = false
    }
    LaunchedEffect(active) {
        if (active && vm.openedId == null) {
            withFrameNanos { }
            if (returnToPhone) focus.phone.requestFocus() else focus.microphone.requestFocus()
            returnToPhone = false
        }
    }

    val atStart = {
        focus.inTopRow && !editing && voiceState?.value !is VoiceState.Listening && focus.submitted == null
    }
    val toStart: () -> Unit = {
        editing = false
        keyboard?.hide()
        voice?.cancel()
        focus.submitted = null
        focus.field.requestFocus()
    }
    if (active) RegisterRootStart(atStart, toStart)
    BackHandler(active && LocalFocusShell.current == null && !showPhone) {
        if (atStart()) onBack() else toStart()
    }

    Column(
        Modifier.fillMaxSize().padding(start = PlasmaSpace.ContentStart, end = PlasmaSpace.SafeEnd, top = PlasmaSpace.SafeTop),
    ) {
        // Recents are independent of pagination and detail/asset updates.
        val recents by vm.recents.collectAsState(initial = emptyList())
        SearchTopRow(
            vm, focus, recents.isNotEmpty(), voiceState, editing,
            onEditingChange = {
                if (it) {
                    focus.submitted = null
                    voice?.cancel()
                }
                editing = it
            },
            onVoice = {
                focus.submitted = null
                if (toggleVoice != null) toggleVoice() else voiceUnavailableToast(context, voiceText)
            },
            onPhone = {
                focus.submitted = null
                voice?.cancel()
                showPhone = true
            },
            onSubmit = {
                editing = false
                keyboard?.hide()
                vm.submit()
                focus.submitted = vm.query.value.trim()
            },
        )
        Spacer(Modifier.height(PlasmaSpace.SearchGap))
        if (recents.isNotEmpty()) {
            SearchHistory(recents, focus, onSelect = {
                focus.field.requestFocus()
                vm.setQuery(it, now = true)
            }, onClear = {
                focus.field.requestFocus()
                vm.clearRecents()
            })
            Spacer(Modifier.height(PlasmaSpace.x5))
        }
        SearchResults(vm, focus, active, onDetails, onSettings)
    }
    if (showPhone) {
        PhoneSearchSheet(remote, remoteEnabled, onSettings = {
            showPhone = false
            returnToPhone = true
            onRemoteSettings()
        }, onDismiss = { showPhone = false })
    }
}

private fun voiceUnavailableToast(context: android.content.Context, text: UiText) {
    Toast.makeText(context, text(VoiceError.Unavailable.text), Toast.LENGTH_SHORT).show()
}

@Composable
private fun SearchTopRow(
    vm: SearchViewModel,
    focus: SearchFocus,
    hasHistory: Boolean,
    voiceState: State<VoiceState>?,
    editing: Boolean,
    onEditingChange: (Boolean) -> Unit,
    onVoice: () -> Unit,
    onPhone: () -> Unit,
    onSubmit: () -> Unit,
) {
    val text = rememberProfileText()
    val query by vm.query.collectAsState()
    val state = voiceState?.value ?: VoiceState.Idle
    val listening = state as? VoiceState.Listening
    val below = if (hasHistory) focus.history else focus.results
    Row(
        Modifier.onFocusChanged { focus.inTopRow = it.hasFocus }.focusRow(restoreOnEnter = false),
        horizontalArrangement = Arrangement.spacedBy(PlasmaSpace.x3),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(text(R.string.search_voice), PlasmaIcon.Mic, Modifier.focusRequester(focus.microphone)
            .focusProperties { right = focus.field; down = below },
            showFocusLabel = true, listening = listening != null, onClick = onVoice)
        SearchField(
            keyboardActionLabel = text(R.string.profile_onb_open_keyboard),
            query = listening?.partial ?: query,
            onQueryChange = { vm.setQuery(it) },
            placeholder = if (listening != null) text(R.string.search_listening) else text(R.string.search_placeholder),
            editing = editing,
            onEditingChange = onEditingChange,
            onSubmit = onSubmit,
            modifier = Modifier.weight(1f).focusRequester(focus.field)
                .focusProperties { left = focus.microphone; right = focus.phone; down = below }
                .onFocusChanged { if (!it.hasFocus) focus.submitted = null },
        )
        IconButton(text(R.string.search_from_phone), PlasmaIcon.Phone, Modifier.focusRequester(focus.phone)
            .focusProperties { left = focus.field; down = below },
            showFocusLabel = true, onClick = onPhone)
    }
    if (state is VoiceState.Failed) Text(
        text(state.error.text),
        Modifier.padding(start = PlasmaSize.Button + PlasmaSpace.x3, top = PlasmaSpace.x1),
        color = PlasmaColors.TextSecondary,
        style = MaterialTheme.typography.bodySmall,
    )
}

@Composable
private fun SearchHistory(recents: List<String>, focus: SearchFocus, onSelect: (String) -> Unit, onClear: () -> Unit) {
    val clearLabel = rememberProfileText()(R.string.search_clear)
    val gap = PlasmaSpace.x2
    val padding = PlasmaSpace.x3
    val icon = PlasmaSize.WatchRing
    val label = MaterialTheme.typography.labelLarge
    val measure = rememberTextMeasurer()
    val (paddingPx, iconPx, gapPx) = with(LocalDensity.current) {
        Triple(padding.roundToPx(), icon.roundToPx(), gap.roundToPx())
    }
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val availableWidth = constraints.maxWidth
        val shown = remember(recents, availableWidth, label, measure, paddingPx, iconPx, gapPx, clearLabel) {
            fun width(text: String) = measure.measure(text, label, maxLines = 1, softWrap = false).size.width
            var remaining = availableWidth - width(clearLabel) - paddingPx * 2
            recents.takeWhile {
                remaining -= width(it) + paddingPx * 2 + iconPx + gapPx * 2
                remaining >= 0
            }
        }
        val direction = Modifier.focusProperties { up = focus.field; down = focus.results }
        Row(
            Modifier.focusRow(restoreOnEnter = false),
            horizontalArrangement = Arrangement.spacedBy(gap),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            shown.forEachIndexed { index, recent ->
                key(recent) {
                    val modifier = if (index == 0) direction.focusRequester(focus.history) else direction
                    SearchHistoryButton(recent, { onSelect(recent) }, modifier, iconSize = icon)
                }
            }
            SearchHistoryButton(clearLabel, onClear,
                if (shown.isEmpty()) direction.focusRequester(focus.history) else direction)
        }
    }
}

@Composable
private fun SearchHistoryButton(label: String, onClick: () -> Unit, modifier: Modifier, iconSize: androidx.compose.ui.unit.Dp? = null) {
    val shape = RoundedCornerShape(50)
    androidx.tv.material3.Button(
        onClick = onClick,
        modifier = modifier.height(PlasmaSize.PanelSourceRow).plasmaFocus(shape, 1f),
        shape = ButtonDefaults.shape(shape),
        contentPadding = PaddingValues(horizontal = PlasmaSpace.x3),
        scale = ButtonDefaults.scale(focusedScale = 1f),
        colors = ButtonDefaults.colors(
            containerColor = if (iconSize == null) Color.Transparent else PlasmaColors.Surface3,
            contentColor = if (iconSize == null) PlasmaColors.TextTertiary else PlasmaColors.TextPrimary,
            focusedContainerColor = PlasmaColors.Focus,
            focusedContentColor = PlasmaColors.OnFocus,
        ),
    ) {
        if (iconSize != null) {
            PlasmaIconImage(PlasmaIcon.History, size = iconSize, tint = LocalContentColor.current)
            Spacer(Modifier.width(PlasmaSpace.x2))
        }
        Text(label, maxLines = 1, style = MaterialTheme.typography.labelLarge)
    }
}

private const val SEARCH_COLUMNS = 7

@Composable
private fun SearchResults(
    vm: SearchViewModel,
    focus: SearchFocus,
    active: Boolean,
    onDetails: (MediaId) -> Unit,
    onSettings: (() -> Unit)?,
) {
    val text = rememberProfileText()
    val query by vm.query.collectAsState()
    val resultsQuery by vm.resultsQuery.collectAsState()
    val paged by vm.pager.state.collectAsState()
    val term = query.trim()
    val matches = resultsQuery == term && !paged.stale
    val ready = matches && (!paged.loading || paged.items.isNotEmpty())
    val grid = rememberLazyGridState()
    val gridFocus = rememberGridFocus(grid, SEARCH_COLUMNS)
    val first = remember { FocusRequester() }
    val restored = remember { FocusRequester() }
    val empty = remember { FocusRequester() }
    val error = paged.error
    val waiting = paged.items.isEmpty() && error == null && !ready
    val nearEnd by remember { derivedStateOf {
        (grid.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0) >= grid.layoutInfo.totalItemsCount - SEARCH_COLUMNS
    } }
    LaunchedEffect(nearEnd, paged.items.size, paged.page, matches) {
        if (active && matches && nearEnd && paged.items.isNotEmpty() && paged.error == null) vm.pager.loadMore()
    }
    LaunchedEffect(active, paged.items.isNotEmpty()) {
        if (!active) return@LaunchedEffect
        val id = vm.openedId ?: return@LaunchedEffect
        val index = paged.items.indexOfFirst { it.id.key == id }
        if (index >= 0) {
            if (grid.layoutInfo.visibleItemsInfo.none { it.index == index }) grid.scrollToItem(index)
            withFrameNanos { }
            restored.requestFocus()
        } else {
            withFrameNanos { }
            focus.field.requestFocus()
        }
        vm.openedId = null
    }
    LaunchedEffect(active, resultsQuery, matches) {
        if (active && matches && focus.inTopRow && focus.submitted == null) grid.requestScrollToItem(0)
    }
    val submitted = focus.submitted
    LaunchedEffect(active, submitted, ready, error) {
        if (!active || submitted == null || submitted != term) return@LaunchedEffect
        if (resultsQuery == term && error != null && paged.items.isEmpty()) {
            focus.submitted = null
        } else if (ready) {
            if (paged.items.isNotEmpty()) grid.scrollToItem(0)
            withFrameNanos { }
            if (focus.submitted != submitted) return@LaunchedEffect
            if (paged.items.isNotEmpty()) first.requestFocus() else empty.requestFocus()
            focus.submitted = null
        }
    }

    Column(Modifier.fillMaxSize().focusRequester(focus.results).focusRow(restoreOnEnter = false)) {
        if (query.isEmpty() || paged.items.isNotEmpty() || waiting) {
            val count = paged.total ?: paged.items.size
            Text(
                if (query.isEmpty()) text(R.string.search_popular_now) else if (matches && !waiting) text(R.string.search_results_count, count) else text(R.string.search_results),
                style = MaterialTheme.typography.titleMedium,
            )
            Spacer(Modifier.height(PlasmaSpace.x1))
        }
        Box(Modifier.fillMaxSize()) {
            if (paged.items.isNotEmpty()) {
                val currentOnDetails by rememberUpdatedState(onDetails)
                val openResult = remember(vm) {
                    { id: MediaId ->
                        vm.recordResult(id.key)
                        currentOnDetails(id)
                    }
                }
                val menu = LocalTitleMenu.current
                val searchMenu = remember(menu, openResult) {
                    menu?.let {
                        TitleMenuActions(openResult, { id ->
                            vm.recordResult(id.key)
                            it.resume(id)
                        }, it.toggleFavorite, it.setWatched, it.favorites, it.removeProgress, it.resetSeries, it.seriesWithViewing)
                    }
                }
                CompositionLocalProvider(LocalTitleMenu provides searchMenu) {
                    BoxWithConstraints {
                        val gap = ((maxWidth - PlasmaSize.SearchPosterWidth * SEARCH_COLUMNS) / (SEARCH_COLUMNS - 1))
                            .coerceAtLeast(PlasmaSpace.Zero)
                        LazyVerticalGrid(
                            columns = GridCells.Fixed(SEARCH_COLUMNS),
                            state = grid,
                            contentPadding = PaddingValues(vertical = PlasmaSpace.x3),
                            horizontalArrangement = Arrangement.spacedBy(gap),
                            verticalArrangement = Arrangement.spacedBy(PlasmaSpace.x5),
                        ) {
                            items(paged.items.size, key = { paged.items[it].id.key }) { index ->
                                val item = paged.items[index]
                                PosterCard(
                                    item, onClick = { openResult(item.id) }, search = true, expandOnFocus = false,
                                    modifier = Modifier
                                        .then(if (index == 0) Modifier.focusRequester(first) else Modifier)
                                        .then(if (item.id.key == vm.openedId) Modifier.focusRequester(restored) else Modifier)
                                        .focusProperties { if (index < SEARCH_COLUMNS) up = focus.field }
                                        .then(gridFocus.item(index, paged.items.size)),
                                )
                            }
                        }
                    }
                }
                if (error != null) Row(
                    Modifier.align(Alignment.BottomCenter).padding(PlasmaSpace.x4),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(PlasmaSpace.x3),
                ) {
                    Text(error.text, modifier = Modifier.weight(1f, fill = false), color = PlasmaColors.TextSecondary)
                    OutlinedButton(vm::retry) { Text(text(R.string.search_retry)) }
                }
            } else if (error != null) {
                ErrorView(error, vm::retry, onSettings, takeFocus = false)
            } else if (waiting) {
                SkeletonGrid(SEARCH_COLUMNS, PlasmaSize.SearchPosterWidth, PlasmaSize.SearchPosterHeight)
            } else {
                val corrected = remember(term) { switchLayout(term) }
                val clear = {
                    focus.field.requestFocus()
                    vm.setQuery("")
                }
                val message = if (term.isEmpty()) text(R.string.search_none_popular) else
                    text(R.string.search_none_query, term) +
                        if (corrected == null) text(R.string.search_try_rephrase) else text(R.string.search_try_layout)
                ContentState(
                    text(R.string.search_nothing), Modifier.align(Alignment.Center),
                    body = message,
                    icon = PlasmaIcon.Find,
                ) {
                    OutlinedButton(
                        onClick = {
                            focus.field.requestFocus()
                            if (term.isEmpty()) vm.retry() else vm.setQuery(corrected.orEmpty(), now = corrected != null)
                        },
                        modifier = Modifier.focusRequester(empty).focusProperties { up = focus.field },
                    ) {
                        val label = when {
                            corrected != null -> text(R.string.search_try_corrected, corrected)
                            term.isEmpty() -> text(R.string.search_retry)
                            else -> text(R.string.search_clear)
                        }
                        Text(label, Modifier.widthIn(max = PlasmaSize.SearchLabelMax), maxLines = 1,
                            overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                    }
                    if (corrected != null) GhostButton(clear, Modifier.focusProperties { up = focus.field }) { Text(text(R.string.search_clear)) }
                }
            }
        }
    }
}
