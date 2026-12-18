package app.plasmatv.tv.ui.sources

import app.plasmatv.tv.ui.localized
import app.plasmatv.design.OutlinedButton
import app.plasmatv.design.Button
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.runtime.*
import app.plasmatv.design.*
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.unit.dp
import androidx.compose.ui.focus.*
import androidx.compose.ui.input.key.*
import androidx.compose.ui.text.style.TextOverflow
import androidx.tv.material3.*
import app.plasmatv.core.model.source.*
import app.plasmatv.tv.R
import app.plasmatv.tv.data.AppSettings
import app.plasmatv.tv.data.DiscoveredServer
import app.plasmatv.tv.data.SettingKeys
import app.plasmatv.tv.ui.profile.rememberProfileText
import app.plasmatv.tv.data.history.SourceKey
import app.plasmatv.tv.data.history.WatchHistory
import app.plasmatv.tv.playback.PlaybackScreen
import app.plasmatv.tv.playback.ExternalPlayback
import app.plasmatv.tv.playback.ExternalPlayerHistory
import app.plasmatv.tv.playback.ExternalPlayerProtocol
import app.plasmatv.tv.playback.OTHER_PLAYER
import app.plasmatv.tv.data.history.Viewing
import app.plasmatv.tv.playback.PlaybackTarget
import app.plasmatv.tv.playback.TorrentSessionHolder
import app.plasmatv.core.model.media.MediaType
import app.plasmatv.core.model.media.MediaDetails
import app.plasmatv.tv.ui.details.DetailsDescription
import app.plasmatv.tv.ui.details.localizedReason
import app.plasmatv.tv.playback.PlaybackLibrary
import app.plasmatv.tv.playback.PreparePhase
import app.plasmatv.tv.playback.PreparingView
import app.plasmatv.tv.playback.NextSourceOffer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import app.plasmatv.tv.ui.*
import app.plasmatv.tv.ui.components.*
import app.plasmatv.tv.ui.files.*
import app.plasmatv.tv.ui.navigation.PlayerOrigin

@Composable
fun SourcesScreen(
    vm: SourcesViewModel,
    holder: TorrentSessionHolder,
    history: WatchHistory,
    subtitleFetcher: app.plasmatv.tv.playback.SubtitleFetcher,
    appScope: CoroutineScope,
    onBack: () -> Unit,
    onSettings: () -> Unit,
    onRailVisibility: (Boolean) -> Unit = {},
    settings: AppSettings?,
    active: Boolean,
    onPreferences: () -> Unit = onSettings,
    /** A stream being prepared or played keeps the recommendations quiet (docs/29-recommendations.md). */
    playbackActivity: app.plasmatv.tv.data.recommendations.PlaybackActivity? = null,
    onSearchSettings: () -> Unit = onSettings,
    playerOrigin: PlayerOrigin = PlayerOrigin.Releases,
    onPlayerExit: (PlayerOrigin) -> Unit = {},
    onFileLaunch: () -> Unit = {},
    remoteRoute: app.plasmatv.tv.ui.navigation.Sources? = null,
) {
    val remoteContainer = (androidx.compose.ui.platform.LocalContext.current.applicationContext as app.plasmatv.tv.PlasmaApp).container
    val text = rememberProfileText()
    LaunchedEffect(vm, remoteRoute?.remoteOperationId) {
        val route = remoteRoute ?: return@LaunchedEffect
        val operation = route.remoteOperationId ?: return@LaunchedEffect
        remoteContainer.remoteBackend.observePreparation(operation, vm, route)
    }
    DisposableEffect(vm, active) {
        val release: () -> Unit = { vm.selection.detach() }
        if (active) remoteContainer.releaseSources = release
        onDispose { if (remoteContainer.releaseSources === release) remoteContainer.releaseSources = null }
    }
    val selection by vm.selection.state.collectAsState()
    var launchedFromFiles by rememberSaveable { mutableStateOf(false) }
    var manuallyPicked by rememberSaveable { mutableStateOf(false) }
    var lastReleaseId by rememberSaveable { mutableStateOf<String?>(null) }
    var builtInLaunched by remember { mutableStateOf(false) }
    var launchFiles by remember { mutableStateOf<TorrentSelectionState.Files?>(null) }
    // Keep the releases list unrendered while NavDisplay fades this screen out to PlayerOrigin.Screen.
    var leavingToScreen by remember { mutableStateOf(false) }
    // Read through state: a back callback kept from an earlier composition must not see old settings.
    val latestSettings by rememberUpdatedState(settings)
    fun external() = latestSettings?.playerPackage != null
    fun launch() = PlayerLaunch(playerOrigin, launchedFromFiles, manuallyPicked)
    /** Every way back goes through here; the decision itself is [sourcesBack] (unit-tested). */
    fun perform(back: SourcesBack) {
        val current = vm.selection.state.value
        val files = (current as? TorrentSelectionState.Preparing)?.files ?: launchFiles
        if (back == SourcesBack.ReleaseList || back == SourcesBack.StepBack && current is TorrentSelectionState.Files) {
            launchedFromFiles = false
        }
        if (back is SourcesBack.LeavePlayer && back.origin.leavesSourcesScreen()) {
            leavingToScreen = true
        }
        back.perform(vm.selection, files, vm::showAllSources.takeIf { vm.auto.value != null }, onBack, onPlayerExit)
    }
    fun stepBack() = perform(sourcesBack(vm.selection.state.value, vm.auto.value, external(), launch()))
    val toList: () -> Unit = { perform(SourcesBack.ReleaseList) }
    val streaming = selection is TorrentSelectionState.Preparing || selection is TorrentSelectionState.Ready
    DisposableEffect(playbackActivity, streaming) {
        if (streaming) playbackActivity?.enter()
        onDispose { if (streaming) playbackActivity?.leave() }
    }
    val autoRun by vm.auto.collectAsState()
    // Above the branches and returns below: the player and the file list must not reset the list's filter and order.
    var filter by rememberSaveable(stateSaver = releaseFiltersSaver) { mutableStateOf(ReleaseFilters()) }
    var sort by rememberSaveable { mutableStateOf("rules") }
    val showingResults = active && !leavingToScreen && selection == TorrentSelectionState.Idle && autoRun == null
    DisposableEffect(vm, showingResults) {
        onDispose { if (showingResults) vm.hideResults() }
    }
    LaunchedEffect(vm, showingResults, settings?.searchServers) {
        if (showingResults && settings != null) vm.showResults(settings)
    }
    // The menu stays on the error too (8.14, state-torrserver-error.html): the error sits in the content area.
    val showRail = active && !leavingToScreen && (selection is TorrentSelectionState.Files || selection is TorrentSelectionState.Failed ||
        (selection == TorrentSelectionState.Idle && autoRun == null))
    DisposableEffect(showRail) {
        onRailVisibility(showRail)
        onDispose { onRailVisibility(false) }
    }
    // «Смотреть» (8.10): the search starts here; the list only on request. Back returns to the card.
    val auto = autoRun
    // Back from «Изменить предпочтения»: the rules run again on the same search results.
    LaunchedEffect(vm, settings?.autoPick) { settings?.autoPick?.let(vm::preferencesChanged) }
    if (leavingToScreen) return
    if (auto != null && selection == TorrentSelectionState.Idle) {
        when (auto) {
            AutoRun.Waiting -> {
                BackHandler(onBack = onBack)
                val title by vm.title.collectAsState()
                val artwork by vm.artwork.collectAsState()
                val searchState by vm.releaseSearch.collectAsState()
                val details by vm.loadedDetails.collectAsState()
                PreparingView(title, vm.preferredEpisode?.let { text(R.string.rel_season_episode, it.season, it.episode) }, PreparePhase.PICKING,
                    null, null, artwork?.backdropUrl, onCancel = onBack, onSources = null,
                    cancelHint = cancelHint(selection, auto, external(), launch(), text),
                    searchProgress = (searchState as? SearchState.Trying)?.searchProgress(text),
                    titleLogoUrl = details?.titleLogoUrl)
            }
            // Only the page on top reacts: after an explicit exit this screen is already popped, and
            // acting during its transition would pop the launch screen a second time.
            is AutoRun.Running -> if (active && settings != null) LaunchedEffect(Unit) {
                // Re-read: the flows may have moved on since this composition.
                if (vm.selection.state.value == TorrentSelectionState.Idle && vm.auto.value is AutoRun.Running) {
                    perform(lostStream(settings.playerPackage != null && !builtInLaunched, launch()))
                }
            }
            is AutoRun.Failed -> {
                val artwork by vm.artwork.collectAsState()
                val details by vm.loadedDetails.collectAsState()
                val searchState by vm.releaseSearch.collectAsState()
                if (auto.searchFailed) {
                    BackHandler(onBack = onBack)
                    Box(Modifier.fillMaxSize()) {
                        Backdrop(artwork?.backdropUrl, Modifier.fillMaxSize(), imageAlpha = RELEASES_BACKDROP)
                        ErrorView(searchState.failureMessage(text)?.copy(title = text(R.string.rel_search_failed_title), fixInSettings = false)
                            ?: auto.message?.localized(app.plasmatv.design.LocalUiLanguage.current)
                                ?.copy(title = text(R.string.rel_search_failed_title), fixInSettings = false)
                            ?: UserMessage(auto.reason, title = text(R.string.rel_search_failed_title)),
                            vm::retryWatchSearch, onSearchSettings, modifier = Modifier.align(Alignment.Center))
                    }
                } else AutoPickFailed(auto, artwork?.backdropUrl, details, vm::showAllSources, onPreferences, onBack)
            }
        }
        return
    }
    val offer = if (auto != null) NextSourceOffer(vm.nextAuto, vm::showAllSources) else null
    val cleanupFailed by holder.cleanupFailed.collectAsState()
    val saved = rememberSaveableStateHolder()
    BackHandler(selection != TorrentSelectionState.Idle, ::stepBack)
    val series = vm.mediaId.takeIf { it.type == MediaType.SERIES }
    val confirmed by remember(series) { series?.let(history::observeEpisodeFiles) ?: flowOf(emptyMap()) }.collectAsState(initial = emptyMap())
    val torrentHash = when (val current = selection) {
        is TorrentSelectionState.Files -> current.metadata.infoHash
        is TorrentSelectionState.Ready -> current.files.metadata.infoHash
        else -> null
    }
    val manualFlow = remember(series, torrentHash) {
        if (series != null && torrentHash != null) history.observeManualEpisodeFiles(series, torrentHash)
        else flowOf(emptyMap())
    }
    val manual by key(torrentHash) { manualFlow.collectAsState(initial = null) }
    val watchedEpisodes by remember(series) { series?.let(history::observeWatchedEpisodes) ?: flowOf(emptyMap()) }.collectAsState(initial = emptyMap())
    when (val selected = selection) {
        is TorrentSelectionState.Files -> saved.SaveableStateProvider("files:${selected.metadata.infoHash}") {
            val progress by remember(selected.metadata.infoHash) { history.observeTorrent(selected.metadata.infoHash.hex) }
                .collectAsState(initial = emptyMap())
            val title by vm.title.collectAsState()
            val artwork by vm.artwork.collectAsState()
            val details by vm.loadedDetails.collectAsState()
            val catalogSeasons = remember(details) { details?.seasons.orEmpty().map { it.number }.toSet() }
            val seriesFiles = series?.let { id ->
                SeriesFiles(id, confirmed, watchedEpisodes, catalogSeasons, vm::fileEpisodes, manual,
                    onConfirm = { row, episode -> history.confirmEpisodeFiles(id, mapOf(row.source to episode)) },
                    onBind = { row, episodes -> history.saveManualEpisodeFile(id, selected.metadata.infoHash, row.file, episodes) })
            }
            TorrentFilesScreen(selected, progress, seriesFiles, toList, { file, episodes ->
                    launchedFromFiles = true
                    launchFiles = selected
                    lastReleaseId = selected.source.sourceId
                    if (settings?.playerPackage == null) onFileLaunch()
                    vm.selection.prepare(file, episodes)
                },
                vm.preferredEpisode, title, artwork?.backdropUrl,
                loadLatestViewing = if (series != null) ({ history.latestFor(series) }) else null)
        }
        is TorrentSelectionState.Ready -> {
            val currentSettings = settings ?: return
            var useBuiltIn by rememberSaveable(selected) { mutableStateOf(false) }
            val protocol = currentSettings.playerPackage?.let(ExternalPlayerProtocol::forPackage)
            // A stored app without a known protocol counts as «Другой».
            val externalPackage = currentSettings.playerPackage?.let { if (protocol == null) OTHER_PLAYER else it }
            if (!useBuiltIn && externalPackage != null && protocol == null) {
                key(selected, externalPackage) {
                    ExternalPlayback(selected.handle, externalPackage, active,
                        onReturn = { if (vm.selection.state.value === selected) vm.selection.back() },
                        onBuiltIn = { useBuiltIn = true })
                }
                return
            }
            if (series != null && manual == null) return
            val title by vm.title.collectAsState()
            val source = SourceKey.torrent(selected.files.metadata.infoHash, selected.file.id)
            val library = remember(vm, history) {
                PlaybackLibrary(vm.mediaId, history, vm::playbackDetails, vm::fileEpisodes, vm::playbackReleases, vm::releaseCapabilities, vm.playerSearchSources(currentSettings), text, vm::measuredSpeedMbps)
            }
            val details by vm.loadedDetails.collectAsState()
            val initialTarget by produceState<PlaybackTarget?>(null, selected) {
                val refs = selected.playbackEpisodes ?: if (series == null) null else {
                    val row = if (manual.orEmpty().isEmpty()) null else
                        library.rows(selected.files, details).firstOrNull { it.source == source }
                    when {
                        row?.displaced == true -> emptyList()
                        row?.manual?.isNotEmpty() == true -> row.manual
                        selected.file.isSample || EpisodeTags.isBonus(selected.file.path) -> emptyList()
                        else -> null
                    }
                }
                val episode = refs?.firstOrNull() ?: confirmed[source]
                val auto = if (series != null && refs == null && selected.skippedFileList && episode == null) {
                    singleFileEpisode(series, selected.files.metadata.videoFiles.filterNot { it.isSample }, vm.preferredEpisode)
                } else null
                if (auto != null && series != null) {
                    try { history.confirmEpisodeFiles(series, mapOf(source to auto)) }
                    catch (e: CancellationException) { throw e } catch (_: Exception) { }
                }
                value = PlaybackTarget(vm.mediaId, title, source,
                    (selected.files.source.locator as? TorrentLocator.Magnet)?.uri,
                    fromStart = vm.fromStart && (episode == null || episode == vm.preferredEpisode),
                    episodes = refs ?: auto?.let(::listOf),
                    titleLogoUrl = details?.titleLogoUrl)
            }
            val target = initialTarget ?: return
            val artwork by vm.artwork.collectAsState()
            val playbackHistory = remember(history, selected) { history.forPlayback() }
            if (!useBuiltIn && externalPackage != null && protocol != null) {
                val viewing by produceState<Viewing?>(null, selected, target, playbackHistory) {
                    value = try { target.viewing(playbackHistory, selected) }
                    catch (e: CancellationException) { throw e }
                    catch (_: Exception) { series?.let { Viewing.SeriesFile(it) } }
                }
                val currentViewing = viewing ?: return
                val externalHistory = remember(selected, target, playbackHistory, currentViewing, protocol) {
                    ExternalPlayerHistory(protocol, playbackHistory, target, currentViewing, selected.file.path,
                        (target.episodes ?: selected.playbackEpisodes).orEmpty().drop(1), appScope)
                }
                key(selected, externalPackage) {
                    ExternalPlayback(selected.handle, externalPackage, active,
                        onReturn = { if (vm.selection.state.value === selected) vm.selection.back() },
                        onBuiltIn = { useBuiltIn = true }, playbackHistory = externalHistory)
                }
                return
            }
            SideEffect { builtInLaunched = true }
            PlaybackScreen(selected, target, playbackHistory, subtitleFetcher, appScope, vm.selection, library,
                currentSettings.autoPick, artwork?.backdropUrl,
                vm.selection::showFiles, toList, onExit = {
                    val origin = launch().origin
                    if (origin.leavesSourcesScreen()) leavingToScreen = true
                    onPlayerExit(origin)
                },
                returnToFiles = launchedFromFiles,
                // The built-in player is on screen, also as a fallback from another app: its Back leaves playback.
                nextSource = offer, cancelHint = cancelHint(selected, auto, false, launch(), text),
                audioLanguage = currentSettings.language.substringBefore('-'), subtitleDefault = currentSettings.subtitleDefault,
                buffer = currentSettings.buffer,
                engineLabel = app.plasmatv.tv.playback.playbackEngineLabel(currentSettings.engineMode, text))
        }
        is TorrentSelectionState.Opening -> {
            val title by vm.title.collectAsState()
            val artwork by vm.artwork.collectAsState()
            val details by vm.loadedDetails.collectAsState()
            val picked = (auto as? AutoRun.Running)?.takeIf { it.index == 0 }?.let { running ->
                running.preferences?.let { preferences ->
                    text(R.string.rel_picked, app.plasmatv.tv.ui.details.pickSummary(running.ranked.first(), preferences, text))
                }
            }
            PreparingView(title, picked ?: selected.source.title, PreparePhase.METADATA, null, null, artwork?.backdropUrl,
                onCancel = ::stepBack, onSources = toList, nextSource = offer,
                cancelHint = cancelHint(selected, auto, external(), launch(), text),
                titleLogoUrl = details?.titleLogoUrl)
        }
        is TorrentSelectionState.Preparing -> {
            val title by vm.title.collectAsState()
            val artwork by vm.artwork.collectAsState()
            val details by vm.loadedDetails.collectAsState()
            PreparingView(title, vm.preferredEpisode?.let { text(R.string.rel_season_episode, it.season, it.episode) }, PreparePhase.FILE,
                selected.files.metadata, selected.file, artwork?.backdropUrl, onCancel = ::stepBack, onSources = toList,
                nextSource = offer, cancelHint = cancelHint(selected, auto, external(), launch(), text),
                titleLogoUrl = details?.titleLogoUrl)
        }
        is TorrentSelectionState.Failed -> {
            // «Найти в сети» (8.14, state-torrserver-error.html): the server is off — look for it in the home network.
            var discovering by remember { mutableStateOf(false) }
            var discovered by remember { mutableStateOf<List<DiscoveredServer>?>(null) }
            val scope = rememberCoroutineScope()
            ErrorView(selected.message.namingServer(settings?.torrServerUrl),
                onRetry = { vm.selection.select(selected.source) },
                onOpenSettings = onSettings.takeIf { offer == null },
                onDiscover = if (offer == null && settings?.engineMode == "external") ({
                    if (!discovering) {
                        discovering = true; discovered = null
                        scope.launch {
                            try { discovered = remoteContainer.torrServerDiscovery.discover() }
                            catch (e: CancellationException) { throw e }
                            catch (_: Exception) { discovered = emptyList() }
                            finally { discovering = false }
                        }
                    }
                }) else null,
                discoverLabel = if (offer == null && settings?.engineMode == "external") text(if (discovering) R.string.settings_discovering else R.string.settings_discover) else null,
                nextLabel = offer?.onNext?.let { text(R.string.rel_next_source) },
                onNext = offer?.onNext,
                secondaryLabel = offer?.let { text(R.string.rel_to_releases) },
                onSecondary = offer?.onAll,
                modifier = Modifier.fillMaxSize().padding(start = PlasmaSpace.ContentStart, end = PlasmaSpace.SafeEnd))
            discovered?.let { list ->
                OptionSheet(text(R.string.settings_discovered_title), { discovered = null }) {
                    if (list.isEmpty()) Footnote(text(R.string.settings_discovered_empty))
                    list.forEach { server ->
                        OptionRow(server.name, listOfNotNull(server.url, server.version).joinToString(" · "),
                            server.url == settings?.torrServerUrl, {
                                discovered = null
                                scope.launch {
                                    remoteContainer.settings.set(SettingKeys.TORRSERVER_URL, server.url)
                                    vm.selection.select(selected.source)
                                }
                            })
                    }
                }
            }
        }
        TorrentSelectionState.Idle -> {
            val tab by vm.sources.tab.collectAsState()
            val title by vm.title.collectAsState()
            val artwork by vm.artwork.collectAsState()
            val details by vm.loadedDetails.collectAsState()
            val sourceFocus = remember { FocusRequester() }
            val sourceChoices = remember(settings?.searchServers) { settings?.let(vm::sourceOptions).orEmpty() }
            val selectedId = tab?.adapterId
            val searchState by vm.releaseSearch.collectAsState()
            val result = searchState as? SearchState.Results
            val replacement = result?.replaced
            var showFallback by remember(replacement) { mutableStateOf(replacement != null) }
            val autoSource = selectedId == SourcesViewModel.AUTO_SOURCE
            val answer = result?.server?.name
            val sourceLabel = if (autoSource) listOfNotNull(text(R.string.rel_auto), answer?.let(::clipServerName)).joinToString(" · ")
                else sourceChoices[selectedId]?.label.orEmpty()
            val deviceState by vm.searchDeviceState.collectAsState(initial = SearchRuntimeState())
            var choosing by remember { mutableStateOf(false) }
            var userSelectedSource by rememberSaveable { mutableStateOf(false) }
            var cancelled by remember(selectedId) { mutableStateOf(false) }
            val headerText = remember(text) {
                ReleaseHeaderText({ n, server, ms -> text(R.string.sources_found, n, server, ms) },
                    { n -> text(R.string.sources_found_cached, n) }, { server -> text(R.string.sources_server_failed, server) })
            }
            val noticeFocus = remember { FocusRequester() }
            var noticeFocused by remember(selectedId) { mutableStateOf(false) }
            val firstSource = remember(selectedId == null) { selectedId }
            var options by remember { mutableStateOf<String?>(null) }
            val filtersFocus = remember { FocusRequester() }
            val sortFocus = remember { FocusRequester() }
            val scope = rememberCoroutineScope()
            fun closeOptions() {
                val focus = if (options == "sort") sortFocus else filtersFocus
                options = null
                scope.launch { withFrameNanos { }; focus.requestFocus() }
            }
            val currentTab = tab
            val terminal = currentTab?.let { searchState.takeUnless { _ -> it.results == LoadState.Loading } }
            val showHeaderControls = selectedId != null && !cancelled &&
                terminal !is SearchState.PinnedFailed && terminal !is SearchState.AllFailed &&
                terminal !is SearchState.Offline && terminal !is SearchState.Empty
            fun closeChooser() {
                choosing = false
            }
            LaunchedEffect(choosing, active, selectedId != null) {
                if (active && selectedId != null && !choosing) {
                    withFrameNanos { }
                    sourceFocus.requestFocus()
                }
            }
            Box(Modifier.fillMaxSize()) {
                Backdrop(artwork?.backdropUrl, Modifier.fillMaxSize(), imageAlpha = RELEASES_BACKDROP)
                Column(
                    Modifier.fillMaxSize().padding(start = PlasmaSpace.ContentStart, end = PlasmaSpace.SafeEnd,
                        top = PlasmaSpace.x6, bottom = PlasmaSpace.SafeTop),
                    verticalArrangement = Arrangement.spacedBy(PlasmaSpace.x2),
                ) {
                    if (cleanupFailed) Row(horizontalArrangement = Arrangement.spacedBy(PlasmaSpace.x3)) {
                        Text(text(R.string.rel_cleanup_failed), modifier = Modifier.weight(1f))
                        Button(onClick = { holder.retryCleanup() }) { Text(text(R.string.rel_cleanup_retry)) }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(PlasmaSpace.x4),
                        verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                        Text(text(R.string.rel_title), style = MaterialTheme.typography.headlineLarge)
                        // Both lines are always there (a skeleton or a blank line while the answer is awaited), so the
                        // header keeps its height and the list below does not move when the answer comes (A59-P1 L2).
                        Column(Modifier.weight(1f)) {
                            if (title != null) Text(title!!, style = MaterialTheme.typography.titleMedium, maxLines = 1,
                                overflow = TextOverflow.Ellipsis)
                            else SkeletonTextLine(PlasmaSize.HeroTextWidth * .5f, MaterialTheme.typography.titleMedium)
                            val cached = (tab?.results as? LoadState.Content)?.value?.size
                            val line = releaseHeaderLine(result, cached, headerText)
                            if (line != null) Text(line, style = MaterialTheme.typography.bodySmall, color = PlasmaColors.TextSecondary,
                                maxLines = 1, overflow = TextOverflow.Ellipsis)
                            else if (searchState == null || searchState is SearchState.Trying) {
                                SkeletonTextLine(PlasmaSize.HeroTextWidth * .7f, MaterialTheme.typography.bodySmall)
                            } else Text("\u00A0", style = MaterialTheme.typography.bodySmall, maxLines = 1)
                        }
                        vm.preferredEpisode?.let {
                            Text(text(R.string.rel_se_short, it.season, it.episode), style = MaterialTheme.typography.bodySmall)
                        }
                        // The fallback answer lives in the header (one row, one height): the list below never moves for it (A59-P1 L2).
                        if (replacement != null && showFallback) {
                            OptionChip(text(R.string.sources_retry_server, clipServerName(replacement.server.name)), PlasmaIcon.Sync, false,
                                { vm.selectSource(replacement.server.id.value, false) },
                                Modifier.onFocusChanged { noticeFocused = it.isFocused }, expand = false,
                                maxWidth = PlasmaSize.NoticeChipMax)
                        }
                        if (selectedId != null) {
                            OptionChip(text(R.string.sources_source_chip, sourceLabel), if (autoSource) PlasmaIcon.Server else PlasmaIcon.Pin,
                                !autoSource, { choosing = true }, Modifier.focusRequester(sourceFocus), maxWidth = PlasmaSize.SourceChipMax)
                        }
                        if (showHeaderControls) {
                            val count = filter.values.size
                            OptionChip(text(R.string.rel_filters) + if (count > 0) " · " + count else "", PlasmaIcon.Tune, count > 0,
                                { options = "filters" }, Modifier.focusRequester(filtersFocus), expand = false)
                            OptionChip(text(releaseSortLabels.getValue(sort)), PlasmaIcon.Sort, sort != "rules",
                                { options = "sort" }, Modifier.focusRequester(sortFocus), expand = false)
                        }
                    }
                    if (selectedId != null) {
                        val current = checkNotNull(tab)
                        val trying = searchState as? SearchState.Trying
                        val retry = {
                            cancelled = false
                            vm.reloadReleaseSearch()
                        }
                        val terminal = searchState.takeUnless { current.results == LoadState.Loading }
                        val terminalFocus = remember { FocusRequester() }
                        val focusError = cancelled || terminal is SearchState.PinnedFailed || terminal is SearchState.Empty
                        LaunchedEffect(focusError) {
                            if (focusError) { withFrameNanos { }; terminalFocus.requestFocus() }
                        }
                        when {
                            cancelled -> Box(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) {
                                StateBlock(text(R.string.rel_search_stopped)) {
                                    Button(onClick = retry, modifier = Modifier.focusRequester(terminalFocus)) { Text(text(R.string.rel_retry)) }
                                    OutlinedButton(onClick = { choosing = true }) { Text(text(R.string.rel_choose_server)) }
                                }
                            }
                            terminal is SearchState.PinnedFailed -> Box(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) {
                                val failure = terminal.failureMessage(text)
                                StateBlock(failure?.title.orEmpty(), body = failure?.text) {
                                    Button(onClick = retry, modifier = Modifier.focusRequester(terminalFocus)) { Text(text(R.string.rel_retry)) }
                                    OutlinedButton(onClick = { vm.selectSource(SourcesViewModel.AUTO_SOURCE, false) }) { Text(text(R.string.rel_switch_auto)) }
                                    OutlinedButton(onClick = { choosing = true }) { Text(text(R.string.rel_choose_other)) }
                                }
                            }
                            terminal is SearchState.AllFailed || terminal is SearchState.Offline -> Box(Modifier.fillMaxWidth().weight(1f)) {
                                terminal.failureMessage(text)?.let { ErrorView(it.copy(fixInSettings = false), retry, onSearchSettings) }
                            }
                            terminal is SearchState.Empty -> Box(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) {
                                val detail = terminal.recheckedOn?.let { text(R.string.rel_empty_two, terminal.server.name, it.name) }
                                    ?: text(R.string.rel_empty_one, terminal.server.name)
                                StateBlock(text(R.string.rel_none_found), body = detail) {
                                    Button(onClick = { choosing = true }, modifier = Modifier.focusRequester(terminalFocus)) { Text(text(R.string.rel_search_elsewhere)) }
                                    OutlinedButton(onClick = onBack) { Text(text(R.string.rel_to_card)) }
                                }
                            }
                            else -> {
                                LaunchedEffect(replacement, noticeFocused) {
                                    if (replacement != null && !noticeFocused) {
                                        kotlinx.coroutines.delay(8_000)
                                        showFallback = false
                                    }
                                }
                                val initialTryingFocus = rememberSaveable { mutableStateOf(true) }
                                LaunchedEffect(trying != null, current.results == LoadState.Loading) {
                                    if (!userSelectedSource && initialTryingFocus.value && trying != null && current.results == LoadState.Loading) {
                                        withFrameNanos { }
                                        noticeFocus.requestFocus()
                                        initialTryingFocus.value = false
                                    }
                                }
                                val focusFirst = noticeFocused || replacement != null && !userSelectedSource
                                val placement = searchNoticePlacement(searchState, current.results, replacement != null && showFallback)
                                val tryingNotice: @Composable () -> Unit = {
                                    if (trying != null) {
                                        val previous = trying.failedBefore.lastOrNull()?.server?.name
                                        SearchNotice(if (previous == null) text(R.string.rel_trying, trying.server.name) else text(R.string.rel_trying_after, previous, trying.server.name),
                                            text(R.string.rel_trying_detail), text(R.string.rel_of, trying.index, trying.total), PlasmaIcon.Sync,
                                            text(R.string.rel_cancel), { vm.stopReleaseSearch(); cancelled = true },
                                            actionModifier = Modifier.focusRequester(noticeFocus).onFocusChanged { if (it.isFocused) noticeFocused = true })
                                    }
                                }
                                saved.SaveableStateProvider("results:${current.adapterId}") {
                                    ReleaseResults(current.results, details, vm.resumedHash,
                                        onSearchSettings, retry, { launchedFromFiles = false; manuallyPicked = true; lastReleaseId = it.sourceId; vm.selection.select(it) },
                                        restoreRow = firstSource == selectedId || focusFirst, modifier = Modifier.weight(1f),
                                        preferences = settings?.autoPick ?: AutoPickPreferences(), loadCapabilities = vm::releaseCapabilities,
                                        loadMeasuredSpeed = vm::measuredSpeedMbps,
                                        season = vm.preferredEpisode?.season, episode = vm.preferredEpisode?.episode,
                                        sourceFocus = sourceFocus, focusFirst = focusFirst,
                                        initialSourceId = lastReleaseId,
                                        searchProgress = { if (placement == NoticePlacement.Overlay) tryingNotice() },
                                        filter = filter, onFilterChange = { filter = it },
                                        sort = sort, onSortChange = { sort = it },
                                        options = options, onCloseOptions = ::closeOptions)
                                }
                            }
                        }
                        if (choosing && settings != null) {
                            SearchSourceSheet(settings.searchServers.servers, deviceState, selectedId,
                                onDismiss = ::closeChooser) { id, remember ->
                                userSelectedSource = true
                                if (id != selectedId) cancelled = false
                                vm.selectSource(id, remember)
                                closeChooser()
                            }
                        }
                    } else {
                        SkeletonList(rows = 5, rowHeight = PlasmaSize.SettingRow * 2)
                    }
                }
            }
        }
    }
}

private val releaseSortLabels = linkedMapOf("rules" to R.string.rel_sort_rules, "seeders" to R.string.rel_sort_seeders, "size" to R.string.rel_sort_size, "date" to R.string.rel_sort_date)
private val releaseFiltersSaver = listSaver<ReleaseFilters, String>(
    save = { filter -> filter.values.flatMap { (field, value) -> listOf(field.name, value) } },
    restore = { values ->
        ReleaseFilters(values.chunked(2).filter { it.size == 2 }.associate { ReleaseFilterField.valueOf(it[0]) to it[1] })
    },
)

private data class ReleaseFilterSnapshot(
    val rows: Map<String, ReleaseFilterResult>,
    val choices: Map<ReleaseFilterField, List<String>>,
)

@Composable
internal fun ReleaseResults(
    state: LoadState<List<SourceCandidate>>,
    details: MediaDetails?,
    resumedHash: InfoHash?,
    onSettings: () -> Unit,
    onRetry: () -> Unit,
    onSelect: (SourceCandidate) -> Unit,
    restoreRow: Boolean,
    modifier: Modifier,
    preferences: AutoPickPreferences = AutoPickPreferences(),
    loadCapabilities: suspend () -> TvCapabilities? = { null },
    loadMeasuredSpeed: suspend () -> Double? = { null },
    season: Int? = null,
    episode: Int? = null,
    sourceFocus: FocusRequester? = null,
    focusFirst: Boolean = false,
    initialSourceId: String? = null,
    /** The banner of a running search, drawn over the skeleton list: it comes and goes without moving a row (A59-P1 L2). */
    searchProgress: @Composable () -> Unit = {},
    filter: ReleaseFilters = ReleaseFilters(),
    onFilterChange: (ReleaseFilters) -> Unit = {},
    sort: String = "rules",
    onSortChange: (String) -> Unit = {},
    options: String? = null,
    onCloseOptions: () -> Unit = {},
) {
    val text = rememberProfileText()
    var selectedId by rememberSaveable { mutableStateOf(initialSourceId) }
    val list = rememberLazyListState()
    val target = remember { FocusRequester() }
    var restored by remember { mutableStateOf(false) }
    val candidates = (state as? LoadState.Content)?.value.orEmpty()
    val metadata by key(candidates, details) {
        produceState<ReleaseFilterSnapshot?>(null) {
            value = withContext(Dispatchers.Default) {
                val rows = candidates.associate { source ->
                    val presentation = releasePresentation(source, details, text)
                    source.sourceId to ReleaseFilterResult(presentation, releaseFacets(source, presentation, text))
                }
                ReleaseFilterSnapshot(rows, releaseFilterChoices(rows.values))
            }
        }
    }
    val filteredItems by key(candidates, metadata, filter, sort, preferences, season, episode, details) {
        val current = filter
        val order = sort
        produceState<List<SourceCandidate>?>(initialValue = null) {
            val snapshot = metadata
            value = if (candidates.isEmpty()) emptyList() else if (snapshot == null) null else withContext(Dispatchers.Default) {
                val filtered = candidates.filter { item -> current.matches(item, snapshot.rows.getValue(item.sourceId).facets) }
                when (order) {
                    "size" -> filtered.sortedByDescending { it.sizeBytes ?: 0 }
                    "date" -> filtered.sortedByDescending { it.publishDate }
                    "rules" -> {
                        val visible = filtered.toHashSet()
                        AutoPick.rankForSelection(
                            candidates,
                            preferences,
                            loadCapabilities(),
                            season,
                            app.plasmatv.tv.ui.details.autoPickContext(details, episode, loadMeasuredSpeed(), season),
                        ) { it !in visible }
                    }
                    else -> filtered.sortedByDescending { it.seeders ?: -1 }
                }
            }
        }
    }
    val resultItems = filteredItems.orEmpty()
    // The row to return to matters only until a row gets focus. Reading [selectedId] here after that would
    // recompose the whole list on every arrow press.
    val returning = restoreRow && !restored
    val resumed = resumedHash?.takeIf { returning && selectedId == null }
        ?.let { hash -> resultItems.firstOrNull { it.locator.infoHash == hash } }
    val targetItem = if (!returning) null
        else resultItems.firstOrNull { it.sourceId == selectedId } ?: resumed ?: resultItems.firstOrNull()
    LaunchedEffect(filteredItems, focusFirst) {
        if (returning && (selectedId != null || resumed != null || focusFirst) && targetItem != null) {
            val index = resultItems.indexOf(targetItem)
            if (index !in list.layoutInfo.visibleItemsInfo.map { it.index }) list.scrollToItem(index)
            withFrameNanos { }
            target.requestFocus()
            restored = true
        }
    }
    Box(modifier.fillMaxWidth()) {
        Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(PlasmaSpace.x2)) {
            Row(Modifier.offset(x = -PlasmaSpace.x3).focusRow(), horizontalArrangement = Arrangement.spacedBy(PlasmaSpace.x2),
                verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                listOf(null to text(R.string.rel_all), 2160 to "4K", 1080 to "1080p", 720 to "720p", 480 to "SD").forEach { (lines, label) ->
                    val value = lines?.toString()
                    GenreTab(label, filter[ReleaseFilterField.QUALITY] == value,
                        onClick = { onFilterChange(filter.with(ReleaseFilterField.QUALITY, value)) },
                        modifier = if (sourceFocus == null) Modifier else Modifier.focusProperties { up = sourceFocus })
                }
            }
            when (val result = if (filteredItems == null && state is LoadState.Content) LoadState.Loading else state) {
                LoadState.Loading -> Column(
                    Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(PlasmaSpace.x3),
                ) {
                    searchProgress()
                    SkeletonList(rows = 5, rowHeight = PlasmaSize.SettingRow * 2, modifier = Modifier.padding(horizontal = PlasmaSpace.x2))
                }
                is LoadState.Failed -> ErrorView(result.message, onRetry, onSettings, takeFocus = false)
                is LoadState.Content -> {
                    val total = result.value.size
                    if (resultItems.isEmpty()) {
                        if (total > 0) EmptyView(text(R.string.rel_filtered_none), text(R.string.rel_filtered_hint, total),
                            actionLabel = text(R.string.rel_reset_filters), onAction = { onFilterChange(ReleaseFilters()) })
                        else EmptyView(text(R.string.rel_not_found), text(R.string.rel_check_search), actionLabel = text(R.string.rel_search_settings), onAction = onSettings)
                    }
                    else {
                        LazyColumn(state = list, modifier = Modifier.weight(1f).focusBlock(), verticalArrangement = Arrangement.spacedBy(PlasmaSpace.x3), contentPadding = PaddingValues(PlasmaSpace.x2)) {
                            items(resultItems, key = { it.sourceId }) { source ->
                                ReleaseRow(source.title,
                                    listOfNotNull(source.trackers.joinToString(", ").ifBlank { text(R.string.rel_tracker_unknown) }, source.publishDate?.toString()).joinToString(" · "),
                                    releaseChips(source, metadata?.rows?.get(source.sourceId)?.presentation, text = text), formatSize(source.sizeBytes, text), source.seeders, source.peers,
                                    onClick = { selectedId = source.sourceId; onSelect(source) }, noSeeders = noSeedersLabel(text),
                                    modifier = Modifier.then(if (source == targetItem) Modifier.focusRequester(target) else Modifier)
                                        .onFocusChanged { if (it.isFocused) { selectedId = source.sourceId; restored = true } })
                            }
                        }
                    }
                }
            }
        }
        when (options) {
            "filters" -> ReleaseFilterPanel(filter, metadata?.choices.orEmpty(), filteredItems?.size, onFilterChange, onCloseOptions)
            "sort" -> OptionSheet(text(R.string.rel_sort), onCloseOptions) {
                releaseSortLabels.forEach { (value, label) ->
                    SettingRow(text(label), null, { onSortChange(value); onCloseOptions() },
                        trailing = { if (value == sort) PlasmaIconImage(PlasmaIcon.Check) })
                }
            }
        }
    }
}

/**
 * «Не нашли раздачу под ваши настройки» (8.10) on the pick screen: artwork behind, an opaque
 * `surface1` block (6.1) with the reason and the ways out; «Показать все раздачи» is focused.
 */
@Composable
internal fun AutoPickFailed(failed: AutoRun.Failed, backdropUrl: String?, details: MediaDetails?, onAll: () -> Unit, onPreferences: () -> Unit, onBack: () -> Unit) {
    val text = rememberProfileText()
    BackHandler(onBack = onBack)
    val all = remember { FocusRequester() }
    val preferences = remember { FocusRequester() }
    val description = remember { FocusRequester() }
    Box(Modifier.fillMaxSize()) {
        Backdrop(backdropUrl, Modifier.fillMaxSize(), imageAlpha = RELEASES_BACKDROP)
        Column(Modifier.align(androidx.compose.ui.Alignment.Center).widthIn(max = PlasmaSize.HeroTextWidth)
            .background(PlasmaColors.Surface1, androidx.compose.foundation.shape.RoundedCornerShape(PlasmaShape.Lg))
            .padding(PlasmaSpace.x6), verticalArrangement = Arrangement.spacedBy(PlasmaSpace.x3)) {
            Row(horizontalArrangement = Arrangement.spacedBy(PlasmaSpace.x3), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                PlasmaIconImage(PlasmaIcon.Info, tint = PlasmaColors.Warning)
                Text(if (failed.searchFailed) text(R.string.rel_pick_failed) else text(R.string.rel_pick_none),
                    style = MaterialTheme.typography.titleLarge)
            }
            Text(failed.pick?.localizedReason(text) ?: failed.reason,
                style = MaterialTheme.typography.bodyLarge, color = PlasmaColors.TextSecondary)
            Row(
                Modifier.onPreviewKeyEvent { event ->
                    event.key == Key.DirectionDown && event.type == KeyEventType.KeyDown &&
                        !details?.summary?.overview.isNullOrBlank() && description.requestFocus()
                }.focusRow(restoreOnEnter = false).padding(top = PlasmaSpace.x2),
                horizontalArrangement = Arrangement.spacedBy(PlasmaSpace.x3),
            ) {
                OutlinedButton(onClick = onAll, modifier = Modifier.focusRequester(all)) { Text(text(R.string.rel_show_all)) }
                OutlinedButton(onClick = onPreferences, modifier = Modifier.focusRequester(preferences)) { Text(text(R.string.rel_change_prefs)) }
            }
            if (details != null && !details.summary.overview.isNullOrBlank()) {
                DetailsDescription(details, maxLines = 2, focus = description, up = preferences)
            }
        }
    }
    LaunchedEffect(Unit) { withFrameNanos { }; runCatching { all.requestFocus() } }
}

/** Artwork behind the release list (8.6). */
private const val RELEASES_BACKDROP = .35f
