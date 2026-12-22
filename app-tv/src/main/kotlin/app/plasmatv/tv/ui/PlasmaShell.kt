package app.plasmatv.tv.ui

import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import app.plasmatv.tv.ui.profile.ProfileAvatar
import app.plasmatv.tv.ui.profile.ProfileOverlay
import app.plasmatv.tv.ui.profile.rememberProfileText
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.navigation3.rememberViewModelStoreNavEntryDecorator
import androidx.lifecycle.viewmodel.viewModelFactory
import androidx.navigation3.runtime.entryProvider
import androidx.navigation3.runtime.rememberNavBackStack
import androidx.navigation3.runtime.rememberSaveableStateHolderNavEntryDecorator
import androidx.navigation3.ui.NavDisplay
import app.plasmatv.core.model.media.EpisodeRef
import app.plasmatv.core.model.media.MediaId
import app.plasmatv.design.IdleTimer
import app.plasmatv.design.LocalReducedMotion
import app.plasmatv.design.Screensaver
import app.plasmatv.design.Toast
import app.plasmatv.tv.ui.components.*
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import app.plasmatv.design.NavRail
import app.plasmatv.design.PlasmaMotion
import app.plasmatv.design.PlasmaSize
import app.plasmatv.design.PlasmaSpace
import app.plasmatv.tv.R
import app.plasmatv.tv.data.AppSettings
import app.plasmatv.tv.di.AppContainer
import app.plasmatv.tv.ui.catalog.CatalogBrowseViewModel
import app.plasmatv.tv.ui.catalog.CatalogScreen
import app.plasmatv.tv.ui.catalog.SearchScreen
import app.plasmatv.tv.ui.catalog.SearchViewModel
import app.plasmatv.tv.ui.components.ScreenBackground
import app.plasmatv.tv.ui.details.DetailsScreen
import app.plasmatv.tv.ui.home.HomeScreen
import app.plasmatv.tv.ui.navigation.*
import app.plasmatv.tv.ui.settings.SettingsScreen
import app.plasmatv.tv.ui.settings.SettingsSection
import app.plasmatv.tv.ui.sources.SourcesScreen
import kotlinx.coroutines.launch

/**
 * A `plasma://` link from an intent. Identity matters: the same link sent twice is two requests.
 * [cold]: this link started the activity, there is no app screen to go back to.
 */
class LinkRequest(val uri: String?, val cold: Boolean = false)

/**
 * Shell: menu + current page. Pages are addressed by typed routes on an app-owned back stack
 * (Navigation 3, docs/25-navigation.md); only [Navigator] changes it.
 * [link]: the latest deep link (cold start or onNewIntent); [onLinkHandled] consumes it.
 */
@Composable
fun PlasmaShell(container: AppContainer, settings: AppSettings?, idle: IdleTimer? = null,
                link: LinkRequest? = null, onLinkHandled: (LinkRequest) -> Unit = {}) {
    val scope = rememberCoroutineScope()
    val menuText = rememberProfileText()
    var bookmarkError by remember { mutableStateOf(false) }
    var toast by remember { mutableStateOf<String?>(null) }
    val remoteStorageError = rememberProfileText()(app.plasmatv.tv.R.string.remote_storage_error)
    LaunchedEffect(container, remoteStorageError) {
        container.remoteServer.state.map { it.status }.distinctUntilChanged().collect { status ->
            if (status == app.plasmatv.tv.remote.RemoteServerStatus.StorageError) toast = remoteStorageError
        }
    }
    @Suppress("UNCHECKED_CAST")
    val backStack = rememberNavBackStack(Home) as MutableList<Route>
    val activity = androidx.activity.compose.LocalActivity.current
    val nav = remember(backStack) { Navigator(backStack) }
    LaunchedEffect(container, nav) {
        container.remoteNavigation.requests.collect { request ->
            if (request != null) {
                if (container.currentProfile.id.value?.value == request.profileId) {
                    container.closePlayback?.invoke()
                    val release = container.releaseSources
                    if (nav.openFromRemote(request.route)) release?.invoke()
                }
                container.remoteNavigation.handled(request)
            }
        }
    }
    var showSourcesRail by remember { mutableStateOf(false) }
    val shell = app.plasmatv.design.rememberFocusShell()
    val reduced = LocalReducedMotion.current
    val top = nav.top
    // Индикатор синхронизации в rail (ДС 7.8): вне плеера; на тяжёлых экранах дуга статична (6.1 п. 6).
    val playerOnScreen by remember(container) { container.activePlayback.active.map { it != null }.distinctUntilChanged() }
        .collectAsState(false)
    val syncPhase by container.syncIndicator.state.collectAsState()
    val profiles by container.profiles.profiles.collectAsState(initial = emptyList())
    val activeId by container.currentProfile.id.collectAsState()
    val activeProfile = profiles.firstOrNull { it.id == activeId }
    var picker by remember { mutableStateOf(false) }
    val openSettings = { nav.open(Settings) }
    val openCatalogSettings = { nav.open(SettingsAt(SettingsSection.CATALOG)) }
    val goBack: () -> Unit = { if (nav.exitsApp) activity?.finish() else nav.back() }
    val watchStates by container.watchStates.collectAsState()
    // Deep link (docs/25-navigation.md): only a title card opens. Back from it leads to Главная,
    // or out of the app when the link started it.
    // The link itself is never logged or shown: any app can send one.
    LaunchedEffect(link) {
        val request = link ?: return@LaunchedEffect
        when (val parsed = DeepLink.parse(request.uri)) {
            is DeepLink.Result.Title -> nav.openFromLink(Details(parsed.id), request.cold)
            DeepLink.Result.Invalid -> { nav.section(Home); toast = menuText(R.string.shell_invalid_link) }
        }
        onLinkHandled(request)
    }
    val favoriteKeys by remember(container) { container.favorites.memberKeys }
        .collectAsState(initial = emptySet())
    val toggleFavorite: (app.plasmatv.core.model.media.MediaSummary) -> Unit = { item -> scope.launch {
        try { container.favorites.toggle(item) }
        catch (e: kotlinx.coroutines.CancellationException) { throw e }
        catch (_: Exception) { bookmarkError = true }
    } }
    val seriesWithViewing by remember(container) { container.history.observeAll().combine(container.mediaIdentity.identities) { (progress, marks), ids ->
        app.plasmatv.tv.data.history.WatchStates.seriesWithViewing(progress, marks).flatMap { ids.aliases(it) }.toSet()
    }.distinctUntilChanged() }.collectAsState(initial = emptySet())
    val markError = menuText(R.string.shell_mark_error)
    val resetError = menuText(R.string.title_menu_reset_error)
    val titleMenu = remember(favoriteKeys, seriesWithViewing, resetError, markError, activeId) { TitleMenuActions(
        open = { nav.open(Details(it)) },
        resume = { nav.open(Sources.resume(it, nav.top)) },
        toggleFavorite = toggleFavorite,
        setWatched = { key, watched -> scope.launch {
            try { container.history.setWatched(key, watched) }
            catch (e: kotlinx.coroutines.CancellationException) { throw e }
            catch (_: Exception) { toast = markError }
        } },
        favorites = favoriteKeys,
        removeProgress = { id -> scope.launch {
            try { container.history.removeFromHistory(id) }
            catch (e: kotlinx.coroutines.CancellationException) { throw e }
            catch (_: Exception) { toast = resetError }
        } },
        resetSeries = { id -> scope.launch {
            try { container.history.resetSeriesViewing(id) }
            catch (e: kotlinx.coroutines.CancellationException) { throw e }
            catch (_: Exception) { toast = resetError }
        } },
        seriesWithViewing = seriesWithViewing,
    ) }
    val screensaverArt = remember { ScreensaverArt() }
    val imdbValues = container.imdbRatings.values.collectAsState()
    val titleRatings = remember(container) { TitleRatings(imdbValues) { id, known ->
        container.imdbRatings.request(id) { known ?: container.catalog().imdbId(id) }
    } }
    Box(Modifier.fillMaxSize().background(ScreenBackground)) {
      CompositionLocalProvider(app.plasmatv.tv.ui.components.LocalWatchStates provides watchStates,
          app.plasmatv.tv.ui.components.LocalPosterWatchStatus provides (settings?.posterWatchStatus != false),
          LocalTitleMenu provides titleMenu, LocalIdleTimer provides idle, LocalScreensaverArt provides screensaverArt,
          LocalTitleRatings provides titleRatings) {
      app.plasmatv.design.ContextMenuHost(shell) {
      app.plasmatv.design.ContentZone(shell) {
        NavDisplay(
            backStack = backStack,
            onBack = goBack,
            entryDecorators = listOf(rememberSaveableStateHolderNavEntryDecorator(), rememberViewModelStoreNavEntryDecorator()),
            transitionSpec = { pageTransition(reduced) },
            popTransitionSpec = { pageTransition(reduced) },
            predictivePopTransitionSpec = { pageTransition(reduced) },
            entryProvider = entryProvider {
                entry<Home> {
                    val vm: HomeViewModel = viewModel(factory = viewModelFactory { initializer { HomeViewModel(container) } })
                    // Reload only when configuration changes, preserving rows on ordinary detail/back navigation.
                    val configuration = settings?.let(container::catalogConfiguration)
                    LaunchedEffect(vm, configuration) { configuration?.let(vm::configure) }
                    HomeScreen(vm, { nav.open(Details(it)) }, openCatalogSettings,
                        onContinue = { nav.open(Sources.resume(it, nav.top)) },
                        onUpNext = { ref -> nav.open(Sources.upNext(ref)) },
                        onCatalog = { nav.section(Catalog) }, onSearch = { nav.section(Search) })
                }
                entry<Favorites> {
                    val vm: app.plasmatv.tv.ui.favorites.FavoritesViewModel = viewModel(factory = viewModelFactory { initializer { app.plasmatv.tv.ui.favorites.FavoritesViewModel(container) } })
                    app.plasmatv.tv.ui.favorites.FavoritesScreen(vm, onDetails = { nav.open(Details(it)) },
                        onEpisode = { ref -> nav.open(Sources(ref)) }, onCatalog = { nav.section(Catalog) })
                }
                entry<History> {
                    val vm: app.plasmatv.tv.ui.history.HistoryViewModel = viewModel(factory = viewModelFactory { initializer { app.plasmatv.tv.ui.history.HistoryViewModel(container) } })
                    app.plasmatv.tv.ui.history.HistoryScreen(vm, onDetails = { nav.open(Details(it)) }, onContinue = { nav.open(Sources.resume(it, nav.top)) })
                }
                entry<Catalog> {
                    val vm: CatalogBrowseViewModel = viewModel(factory = viewModelFactory { initializer { CatalogBrowseViewModel(container) } })
                    val configuration = settings?.let(container::catalogConfiguration)
                    LaunchedEffect(vm, configuration) { settings?.let(vm::configure) }
                    CatalogScreen(vm, { nav.open(Details(it)) }, { nav.back() }, openCatalogSettings, settings)
                }
                entry<Search> {
                    val vm: SearchViewModel = viewModel(factory = viewModelFactory { initializer { SearchViewModel(container) } })
                    val configuration = settings?.let(container::catalogConfiguration)
                    LaunchedEffect(vm, configuration) { settings?.let(vm::configure) }
                    SearchScreen(vm, { nav.open(Details(it)) }, { nav.back() }, openCatalogSettings, active = top == Search,
                        remote = container.remoteServer, remoteEnabled = container.settings.remoteEnabled,
                        onRemoteSettings = { nav.open(SettingsAt(SettingsSection.REMOTE)) })
                }
                entry<Details> { route ->
                    val favorites by container.favorites.memberKeys.collectAsState(initial = emptySet())
                    val id = MediaId.parse(route.mediaKey) ?: return@entry
                    val vm: DetailsViewModel = viewModel(factory = viewModelFactory { initializer { DetailsViewModel(container, id) } })
                    DetailsScreen(vm, goBack, { nav.open(Sources(id)) }, openCatalogSettings,
                        onContinue = { nav.open(Sources.resume(id, route)) },
                        onRelated = { related -> nav.open(Details(related)) },
                        onEpisode = { ref -> nav.open(Sources(ref)) },
                        onWatch = { episode, fromStart, auto -> nav.open(Sources.watch(route, episode, fromStart, auto)) },
                        isFavorite = id.key in favorites, onFavorite = toggleFavorite)
                }
                entry<Sources> { route ->
                    val id = MediaId.parse(route.mediaKey) ?: return@entry
                    val preferred = runCatching { EpisodeRef(id, route.season, route.episode) }.getOrNull()
                    // After process death Files falls back to releases, without repeating auto-play.
                    var filesLaunched by rememberSaveable { mutableStateOf(false) }
                    val vm: SourcesViewModel = viewModel(factory = viewModelFactory { initializer { SourcesViewModel(container, id, route.resume && !filesLaunched, preferred, route.auto && !filesLaunched, route.next && !filesLaunched, route.fromStart) } })
                    SourcesScreen(vm, container.torrentSessions, container.history, container.subtitleFetcher, container.appScope,
                        { nav.back() }, openSettings, { showSourcesRail = it }, settings = settings, active = top == route,
                        onPreferences = { nav.open(SettingsAt(SettingsSection.PLAYBACK)) }, playbackActivity = container.playbackActivity,
                        onSearchSettings = { nav.open(SettingsAt(SettingsSection.SEARCH)) },
                        playerOrigin = route.playerOrigin, onFileLaunch = { filesLaunched = true },
                        onPlayerExit = nav::returnFromPlayer, remoteRoute = route)
                }
                entry<Settings> { SettingsScreen(container, settings) }
                entry<SettingsAt> { route -> SettingsScreen(container, settings, initialSection = route.section) }
            },
        )
      }
      // After NavDisplay: handlers registered later win, and its own Back must not pop a root section.
      app.plasmatv.design.RootBackHandler(shell, enabled = nav.atRootSection)
        if (top !is Sources || showSourcesRail) NavRail(shell,
            current = nav.currentSection.id,
            onHome = { nav.section(Home) }, onCatalog = { nav.section(Catalog) },
            onSearch = { nav.section(Search) }, onSettings = { nav.section(Settings) },
            onFavorites = { nav.section(Favorites) }, onHistory = { nav.section(History) },
            onBack = if (nav.atRootSection && top == Home) null else ({ nav.section(Home) }),
            profileName = activeProfile?.name?.takeIf { profiles.size > 1 },
            onProfile = { picker = true },
            profileAvatar = { expanded -> activeProfile?.let {
                // Rail avatar: same-value tokens reused, no new near-duplicates (A59-P6).
                ProfileAvatar(it.name, it.color, if (expanded) PlasmaSpace.SafeTop else PlasmaSize.Brand)
            } },
            syncPhase = if (playerOnScreen) app.plasmatv.design.SyncIndicatorPhase.Hidden else syncPhase,
            syncAnimate = top !is Home && top !is Catalog && top !is Details && top !is Sources,
        )
      }
        if (bookmarkError) app.plasmatv.design.OptionSheet(menuText(R.string.shell_favorite_error), { bookmarkError = false }, closeLabel = menuText(R.string.search_servers_ok)) {
            androidx.tv.material3.Text(menuText(R.string.shell_favorite_error_hint))
        }
      }
      if (picker) ProfileOverlay(container, manage = false) { picker = false }
      toast?.let { message -> Toast(message, onTimeout = { if (toast == message) toast = null }) }
      PhoneConnectedToast(container.remoteServer.phoneConnected, overPlayer = playerOnScreen)
      // 8b (owner decision 2026-12-10): the mandatory dataset-switch question over any screen;
      // suppressed over the player (shown after it exits), durable across launches.
      app.plasmatv.tv.ui.sync.SyncSwitchPromptHost(container, playerOnScreen)
      // Screensaver (8.18) over everything; keys never reach it: the activity swallows the waking press.
      val screensaverOn = idle?.visible?.collectAsState()?.value == true
      if (screensaverOn) Screensaver(screensaverArt.url)
    }
}

private fun pageTransition(reduced: Boolean) =
    if (reduced) EnterTransition.None togetherWith ExitTransition.None
    else fadeIn(tween(PlasmaMotion.Medium)) togetherWith fadeOut(tween(PlasmaMotion.Medium))
