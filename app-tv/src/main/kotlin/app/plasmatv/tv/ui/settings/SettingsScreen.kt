package app.plasmatv.tv.ui.settings

import androidx.annotation.StringRes
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.*
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.input.key.*
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.input.*
import androidx.compose.ui.text.style.TextOverflow
import androidx.tv.material3.*
import app.plasmatv.core.model.media.MediaId
import app.plasmatv.design.*
import app.plasmatv.design.Button
import app.plasmatv.design.OutlinedButton
import app.plasmatv.providers.sync.objectstore.ProviderAuthPhase
import app.plasmatv.providers.sync.plasmasync.PlasmaSyncAuthState
import app.plasmatv.tv.R
import app.plasmatv.tv.data.*
import app.plasmatv.tv.data.services.checkTmdbSource
import app.plasmatv.tv.di.AppContainer
import app.plasmatv.tv.playback.ExternalPlayer
import app.plasmatv.tv.playback.installedExternalPlayers
import app.plasmatv.tv.playback.supportedPlayers
import app.plasmatv.tv.playback.ExternalPlayerProtocol
import app.plasmatv.tv.playback.OTHER_PLAYER
import app.plasmatv.tv.ui.profile.rememberProfileText
import app.plasmatv.tv.ui.toUserMessage
import app.plasmatv.tv.ui.localized
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import app.plasmatv.core.model.source.AutoPick
import app.plasmatv.core.model.source.AutoPickPreferences
import app.plasmatv.core.model.source.SearchRuntimeState
import app.plasmatv.core.model.source.DynamicRange
import app.plasmatv.core.model.source.VideoResolution
import app.plasmatv.core.model.source.VoiceKind
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

internal enum class Section(@StringRes val title: Int, val icon: PlasmaIcon) {
    PROFILES(R.string.profile_profiles, PlasmaIcon.Person),
    CATALOG(R.string.settings_section_catalog, PlasmaIcon.Catalog),
    SEARCH(R.string.settings_section_search, PlasmaIcon.Search),
    TORRSERVER(R.string.settings_section_torrent, PlasmaIcon.Server), PLAYBACK(R.string.settings_section_playback, PlasmaIcon.Play),
    SYNC(R.string.settings_section_sync, PlasmaIcon.Sync), REMOTE(R.string.remote_section_title, PlasmaIcon.Phone),
    INTERFACE(R.string.settings_section_interface, PlasmaIcon.Display), ABOUT(R.string.settings_section_about, PlasmaIcon.Info),
}

/** Where Right from the section list goes. */
internal enum class EntryTarget { DETAILS, ENGINE_PARAMS, NEAREST }

/**
 * ДС 8.5: Right from the list lands on the first control of the open page, in every section. Two pages of «Торрент»
 * bring their own: the engine parameters take the focus themselves, the TorrServer parameters keep the geometric choice
 * of their first row.
 */
internal fun entryTarget(section: Section, enginePage: Boolean, serverParams: Boolean): EntryTarget = when {
    section == Section.TORRSERVER && serverParams -> EntryTarget.NEAREST
    section == Section.TORRSERVER && enginePage -> EntryTarget.ENGINE_PARAMS
    else -> EntryTarget.DETAILS
}

/** Section names other screens may open (route [app.plasmatv.tv.ui.navigation.SettingsAt]). */
object SettingsSection {
    const val PLAYBACK = "PLAYBACK"
    const val SEARCH = "SEARCH"
    const val REMOTE = "REMOTE"
}

/** Result of the last TorrServer check; it belongs to exactly one address + credentials. */
internal sealed interface Probe {
    data object NotConfigured : Probe
    data object Checking : Probe
    data class Ok(val version: String, val at: LocalTime) : Probe
    data class Failed(val reason: app.plasmatv.tv.ui.UserMessage) : Probe
}

/**
 * Settings (18-design-system.md 8.5): title, then two columns starting on one line — sections on
 * the left, the chosen section on the right. Every change is saved at once; there is no separate
 * "save" step to forget.
 */
@Composable
fun SettingsScreen(
    container: AppContainer,
    s: AppSettings?,
    initialSection: String? = null,
    checkTmdbSource: suspend (TmdbKind, okhttp3.HttpUrl) -> app.plasmatv.core.model.source.ServerStatus =
        container::checkTmdbSource,
    resolveRoute: suspend (TmdbKind, AppSettings) -> okhttp3.HttpUrl? = { kind, settings ->
        container.resolveTmdbRoute(kind, settings)
    },
) {
    val text = rememberProfileText()
    val opened = Section.entries.firstOrNull { it.name == initialSection }
    var sectionName by rememberSaveable { mutableStateOf((opened ?: Section.PROFILES).name) }
    val section = Section.valueOf(sectionName)
    var pageSection by remember { mutableStateOf(section) }
    var committedSection by remember { mutableStateOf(pageSection) }
    var pendingEntry by remember { mutableStateOf<Section?>(null) }
    // «Параметры движка» replaces the details of the engine section; Back returns to the row that opened it.
    var engineParams by rememberSaveable { mutableStateOf(false) }
    var returnToParamsRow by remember { mutableStateOf(false) }
    val paramsPage = engineParams && pageSection == Section.TORRSERVER && s != null && s.engineMode != "external"
    val paramsFocus = remember { FocusRequester() }
    // «Автовыбор раздачи» is a page of its own under «Воспроизведение»; Back returns to the row that opened it.
    var autoPickNav by rememberSaveable(stateSaver = AutoPickNav.Saver) { mutableStateOf(AutoPickNav()) }
    val autoPickPage = autoPickNav.open && pageSection == Section.PLAYBACK && s != null
    // «Источники TMDB» — страница шелла под «Каталог» (владелец 2026-12-20): отдельного раздела нет,
    // пункт живёт внутри настроек выбранного провайдера и виден, только пока провайдер — TMDB.
    var tmdbSourcesNav by rememberSaveable(stateSaver = TmdbSourcesNav.Saver) { mutableStateOf(TmdbSourcesNav()) }
    val tmdbSourcesPage = tmdbSourcesNav.open && pageSection == Section.CATALOG && s != null
    // Entry focus: the section asked for, or the one restored after process death.
    val initial = remember { section }
    var error by remember { mutableStateOf<Int?>(null) }
    var sourceNotice by remember { mutableStateOf<Int?>(null) }
    val scope = rememberCoroutineScope()
    // Start on the first search page visit and reuse its latest status on subsequent visits.
    val searchRuntime = remember(container, scope) {
        container.settings.searchDeviceState.stateIn(scope, SharingStarted.Lazily, SearchRuntimeState())
    }
    fun save(values: Map<SettingDefinition, String>) {
        scope.launch {
            try { container.settings.setAll(values); error = null }
            catch (e: CancellationException) { throw e } catch (_: Exception) { error = R.string.tv_settings_save_failed }
        }
    }

    // The status is shown in the section list too, so the check does not depend on the open section.
    var probe by remember { mutableStateOf<Probe>(Probe.NotConfigured) }
    var probeRun by remember { mutableIntStateOf(0) }
    LaunchedEffect(s?.engineMode, s?.torrServerUrl, s?.torrServerUser, s?.torrServerPassword, probeRun) {
        val current = s ?: return@LaunchedEffect
        val url = validServerUrl(current.torrServerUrl)
        if (url == null && current.engineMode == "external") { probe = Probe.NotConfigured; return@LaunchedEffect }
        probe = Probe.Checking
        probe = try {
            Probe.Ok(app.plasmatv.tv.remote.settings.SettingsConnectionChecks.torrServer(container, current), LocalTime.now())
        } catch (e: CancellationException) { throw e } catch (e: Exception) { Probe.Failed(e.toUserMessage()) }
    }

    val first = remember { FocusRequester() }
    val sectionFocus = remember { FocusRequester() }
    var inDetails by remember { mutableStateOf(false) }
    // «Изменить профиль» — страница шелла: меню остаётся слева (A59-P4 3, макет profile-edit.html).
    val profiles by container.profiles.profiles.collectAsState(initial = emptyList())
    var editProfileId by rememberSaveable { mutableStateOf<String?>(null) }
    var addProfile by rememberSaveable { mutableStateOf(false) }
    var profileFocusId by rememberSaveable { mutableStateOf<String?>(null) }
    var returningToProfiles by remember { mutableStateOf(false) }
    // «Параметры TorrServer» — вложенная страница: меню разделов остаётся, колонка деталей заменяется.
    var paramsOpen by rememberSaveable { mutableStateOf(false) }
    var returnToEntry by remember { mutableStateOf(false) }
    val paramsEntryFocus = remember { FocusRequester() }
    // REV-PQ1 P2-4: «Изменить адрес» на странице ошибки закрывает страницу и возвращает фокус к
    // строке «Адрес сервера» — как Back из параметров возвращает его к строке «Параметры».
    var returnToAddress by remember { mutableStateOf(false) }
    val addressFocus = remember { FocusRequester() }
    // Ушли из раздела «Торрент-движок» или с внешнего режима — страница параметров закрыта.
    LaunchedEffect(pageSection, s?.engineMode) {
        if (pageSection != Section.TORRSERVER || s?.engineMode != "external") paramsOpen = false
    }
    val view = LocalView.current
    DisposableEffect(section, view) {
        // Apply the page change after the traversal that committed the menu focus.
        val showPage = Runnable {
            if (section.name == sectionName) {
                engineParams = false
                returnToParamsRow = false
                paramsOpen = false
                autoPickNav = autoPickNav.otherSection()
                tmdbSourcesNav = tmdbSourcesNav.otherSection()
                pageSection = section
            }
        }
        if (section != pageSection) view.post(showPage)
        onDispose { view.removeCallbacks(showPage) }
    }
    // Back from the details returns to the chosen section (explicit: requestFocus skips restorers);
    // из параметров — назад к строке «Параметры», фокус возвращается на неё.REV-PQ1 P1-1: пока
    // страница параметров открыта, Back закрывает её и на скелетоне загрузки: фокусу там нечего
    // держать (его держит якорь шелла, inDetails=false), а без этого условия Back открывал рейку.
    androidx.activity.compose.BackHandler(paramsOpen || inDetails) {
        if (paramsOpen) { paramsOpen = false; returnToEntry = true } else sectionFocus.requestFocus()
    }
    LaunchedEffect(returnToEntry) {
        if (returnToEntry) {
            withFrameNanos { }
            // Сброс в конце тела: раньше он менял ключ эффекта, и корутина отменялась на
            // withFrameNanos до requestFocus — фокус не возвращался на строку «Параметры».
            runCatching { paramsEntryFocus.requestFocus() }
            returnToEntry = false
        }
    }
    LaunchedEffect(returnToAddress) {
        if (returnToAddress) {
            withFrameNanos { }
            runCatching { addressFocus.requestFocus() }
            returnToAddress = false
        }
    }
    val detailsFocus = remember { FocusRequester() }
    SideEffect { committedSection = pageSection }
    LaunchedEffect(pageSection, pendingEntry, s != null) {
        if (s != null && pendingEntry == pageSection) {
            withFrameNanos { }
            if (pendingEntry == committedSection && sectionName == committedSection.name) {
                // A page still loading may have no first control yet: the next Right enters it.
                runCatching { detailsFocus.requestFocus() }
                pendingEntry = null
            }
        }
    }
    // Registered after the handler above, so it wins while the focus is on the page.
    androidx.activity.compose.BackHandler(paramsPage && inDetails) { returnToParamsRow = true; engineParams = false }
    androidx.activity.compose.BackHandler(autoPickPage && inDetails) { autoPickNav = backFromAutoPick(autoPickNav) }
    androidx.activity.compose.BackHandler(tmdbSourcesPage && inDetails) { tmdbSourcesNav = backFromTmdbSources(tmdbSourcesNav) }
    val detailsScroll = rememberScrollState()
    LaunchedEffect(autoPickPage) {
        if (autoPickPage) { detailsScroll.scrollTo(0); withFrameNanos { }; runCatching { detailsFocus.requestFocus() } }
    }
    LaunchedEffect(tmdbSourcesPage) {
        if (tmdbSourcesPage) { detailsScroll.scrollTo(0); withFrameNanos { }; runCatching { detailsFocus.requestFocus() } }
    }
    LaunchedEffect(paramsPage) {
        if (paramsPage) { detailsScroll.scrollTo(0); withFrameNanos { }; runCatching { paramsFocus.requestFocus() } }
    }
    // Opened for one section («Изменить предпочтения»): focus starts in its details, Back leaves the page.
    LaunchedEffect(s != null) {
        if (s != null) { withFrameNanos { }; runCatching { (if (opened != null) detailsFocus else first).requestFocus() } }
    }

    // The edit page replaces the whole settings column; the shell keeps the menu on the left (A59-P4 3).
    if (editProfileId != null || addProfile) {
        LaunchedEffect(Unit) { inDetails = false }
        val profile = editProfileId?.let { id -> profiles.firstOrNull { it.id.value == id } }
        app.plasmatv.tv.ui.profile.ProfileScreen(container, root = false, direct = profile, add = addProfile,
            onCancel = { editProfileId = null; addProfile = false; returningToProfiles = true },
            onSelected = { editProfileId = null; addProfile = false; returningToProfiles = true })
        return
    }
    Box(Modifier.fillMaxSize()) {
    Column(Modifier.fillMaxSize().padding(start = PlasmaSpace.ContentStart, end = PlasmaSpace.SafeEnd, top = PlasmaSpace.SafeTop)) {
        Text(if (paramsOpen) text(R.string.tv_settings_ts_params) else text(R.string.state_settings), style = MaterialTheme.typography.headlineLarge)
        if (paramsOpen) {
            // Макет: host:port · версия под заголовком; без адреса или версии строка опущена.
            val host = validServerUrl(s?.torrServerUrl.orEmpty())?.let { url ->
                if (url.port == okhttp3.HttpUrl.defaultPort(url.scheme)) url.host else "${url.host}:${url.port}"
            }
            val subtitle = listOfNotNull(host, (probe as? Probe.Ok)?.version).joinToString(" · ")
            if (subtitle.isNotEmpty()) {
                Text(subtitle, style = MaterialTheme.typography.bodyMedium, color = PlasmaColors.TextSecondary)
            }
        }
        Spacer(Modifier.height(PlasmaSpace.x6))
        // Both columns start on this line.
        Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(PlasmaSpace.x8)) {
            // Nine rows of 44 dp with a hairline gap (8.5) fit the screen without scrolling.
            Column(Modifier.width(PlasmaSize.SettingsMenu).focusBlock(first), verticalArrangement = Arrangement.spacedBy(PlasmaSpace.x1 / 4)) {
                val menuText = rememberProfileText()
                val googleOn by container.googleSync.enabled.collectAsState()
                val oneDriveOn by container.oneDriveSync.enabled.collectAsState()
                val yandexOn by container.yandexSync.enabled.collectAsState()
                val plasmaOn by container.plasmaSync.enabled.collectAsState()
                val googleAuth by container.googleSync.authState.collectAsState()
                val oneDriveAuth by container.oneDriveSync.authState.collectAsState()
                val yandexAuth by container.yandexSync.authState.collectAsState()
                val plasmaAuth by container.plasmaSync.authState.collectAsState()
                val sync = syncMenuStatus(googleOn || oneDriveOn || yandexOn || plasmaOn,
                    listOf(googleAuth, oneDriveAuth, yandexAuth).any { it.phase == ProviderAuthPhase.REAUTH_REQUIRED } ||
                        plasmaAuth == PlasmaSyncAuthState.REAUTH_REQUIRED, menuText::invoke)
                val profileCount = profiles.size
                Section.entries.forEach { item ->
                    val (status, level) = if (item == Section.SYNC) sync
                        else s?.let { menuStatus(item, it, probe, catalogChoiceLabel(CatalogChoice.fromStored(it.catalogAdapter), menuText::invoke), profileCount, menuText::invoke) } ?: (null to null)
                    SettingsNavItem(item.icon, menuText(item.title), item == section,
                        onClick = { sectionName = item.name },
                        modifier = Modifier.then(if (item == initial) Modifier.focusRequester(first) else Modifier)
                            .then(if (item == section) Modifier.focusRequester(sectionFocus) else Modifier)
                            // Right goes to the first control of the page, not to the nearest row (ДС 8.5).
                            .then(if (s == null) Modifier else when (entryTarget(item, paramsPage, paramsOpen)) {
                                EntryTarget.DETAILS -> Modifier.focusProperties { right = detailsFocus }
                                EntryTarget.ENGINE_PARAMS -> Modifier.focusProperties { right = paramsFocus }
                                EntryTarget.NEAREST -> Modifier
                            })
                            .onPreviewKeyEvent { event ->
                                if (s != null && event.type == KeyEventType.KeyDown &&
                                    event.key == Key.DirectionRight && committedSection != item) {
                                    pendingEntry = item
                                    true
                                } else false
                            }
                            // Moving through the list shows each section; OK is not needed to look inside.
                            .onFocusChanged {
                                if (it.isFocused) sectionName = item.name
                                else if (pendingEntry == item) pendingEntry = null
                            },
                        status = status, level = level)
                }
            }
            // Страница параметров TorrServer и «Поиск раздач» скроллят своя колонка; остальные — detailsScroll.
            val scrolls = !(pageSection == Section.SEARCH || paramsOpen || tmdbSourcesPage)
            // The page bleeds up to the screen edge: rows and the focus frame are not cut by a line under the title (A59-P2 6).
            val titleLine = with(LocalDensity.current) { MaterialTheme.typography.headlineLarge.lineHeight.toDp() }
            val bleed = if (scrolls) PlasmaSpace.SafeTop + titleLine + PlasmaSpace.x6 else PlasmaSpace.Zero
            OverscanFocus(top = bleed) {
            Column(Modifier.weight(1f).fillMaxHeight().onFocusChanged { inDetails = it.hasFocus }
                .then(if (scrolls) Modifier.scrollOverscan(top = bleed).verticalScroll(detailsScroll)
                    else if (tmdbSourcesPage) Modifier.focusGroup() else Modifier)
                // A nested page starts with its crumb on the line of the section list (settings-engine.html).
                .padding(top = bleed + if (paramsPage || tmdbSourcesPage) PlasmaSpace.Zero else PlasmaSpace.x1, bottom = if (tmdbSourcesPage) PlasmaSpace.x5 else PlasmaSpace.SafeTop),
                verticalArrangement = Arrangement.spacedBy(PlasmaSpace.x3)) {
                // The rows' own height until the settings are read: no word in the middle of the column (A59-P1 L6).
                if (s == null) SkeletonList(rows = 5, rowHeight = PlasmaSize.SettingRow)
                else when (pageSection) {
                    Section.PROFILES -> app.plasmatv.tv.ui.profile.ProfileSettings(container, detailsFocus,
                        onEdit = { profileId, add -> editProfileId = profileId; addProfile = add },
                        lastAnchor = profileFocusId,
                        onAnchorChanged = { profileFocusId = it },
                        returning = returningToProfiles,
                        onReturned = { returningToProfiles = false })
                    Section.CATALOG -> if (tmdbSourcesPage) TmdbSourcesSection(s, container, detailsFocus, checkTmdbSource, resolveRoute) { sourceNotice = it }
                        else CatalogSection(s, container, detailsFocus, ::save,
                            onOpenTmdbSources = { tmdbSourcesNav = tmdbSourcesNav.show() },
                            returnToTmdbSources = tmdbSourcesNav.focusRow,
                            onReturned = { tmdbSourcesNav = tmdbSourcesNav.focused() })
                    Section.SEARCH -> SearchServersSection(s.searchServers, container, detailsFocus, searchRuntime)
                    Section.TORRSERVER -> if (paramsOpen) {
                        // REV-PQ1 P2-4: закрытие по «Изменить адрес» (onClose) ведёт фокус к строке
                        // адреса; Back из параметров обрабатывается выше и ведёт к строке «Параметры».
                        TorrServerParamsPage(container, s, (probe as? Probe.Ok)?.version,
                            onClose = { paramsOpen = false; returnToAddress = true })
                    } else if (paramsPage) {
                        val busy by container.torrentSessions.busy.collectAsState()
                        val playing by container.activePlayback.active.collectAsState()
                        EngineParamsPage(s, busy, playing?.title, paramsFocus, detailsScroll, ::save)
                    } else {
                        TorrServerSection(s, probe, container, { probeRun++ }, ::save, detailsFocus, paramsEntryFocus, addressFocus, { paramsOpen = true },
                            onParams = { engineParams = true }, returnToParams = returnToParamsRow,
                            onReturned = { returnToParamsRow = false })
                    }
                    Section.PLAYBACK -> if (autoPickPage) AutoPickPage(s.autoPick, container, ::save, detailsFocus)
                        else PlaybackSection(container, s, detailsFocus, ::save, onOpenAutoPick = { autoPickNav = autoPickNav.show() },
                            returnToAutoPick = autoPickNav.focusRow, onReturned = { autoPickNav = autoPickNav.focused() },
                            onError = { error = R.string.tv_settings_save_failed })
                    Section.SYNC -> SyncSettings(container, s, detailsFocus)
                    Section.REMOTE -> RemoteSection(container, detailsFocus)
                    Section.INTERFACE -> InterfaceSection(container, s, detailsFocus, ::save)
                    Section.ABOUT -> AboutSection(container, detailsFocus)
                }
                error?.let { Text(text(it), color = PlasmaColors.Danger) }
            }
            }
        }
    }
    sourceNotice?.let { message -> key(message) {
        Toast(text(message), onTimeout = { sourceNotice = null })
    } }
    }
}

/**
 * Debug builds only: what the recommendations are made of, so the starting weights can be tuned by looking at a real
 * history (docs/29-recommendations.md). Never shown in release; titles stay on the screen, nothing is logged.
 */
@Composable
internal fun RecoDebugBlock(container: AppContainer) {
    val d by container.recommendations.debug.collectAsState()
    val info = d ?: return
    val copy = rememberProfileText()
    val language = app.plasmatv.design.LocalUiLanguage.current
    val time = DateTimeFormatter.ofPattern("d MMM HH:mm", java.util.Locale.forLanguageTag(language))
    val missing = copy(R.string.tv_settings_reco_none)
    val text = buildString {
        appendLine(copy(R.string.tv_settings_reco_profile, copy(
            if (info.profileExists) R.string.tv_settings_reco_yes else R.string.tv_settings_reco_none), info.seenCount))
        appendLine(copy(R.string.tv_settings_reco_anchors))
        info.anchors.forEach { (name, weight) -> appendLine("  $name · ${"%.2f".format(java.util.Locale.ROOT, weight)}") }
        if (info.anchors.isEmpty()) appendLine("  $missing")
        appendLine(copy(R.string.tv_settings_reco_genres, info.genreTop.joinToString { (g, share) ->
            "$g ${(share * 100).toInt()} %"
        }.ifEmpty { missing }))
        appendLine(copy(R.string.tv_settings_reco_pool, info.shownCount, info.poolCount))
        appendLine(copy(R.string.tv_settings_reco_collections, info.collectionsKnown) +
            if (info.collectionsPending) " · " + copy(R.string.tv_settings_reco_pending) else "")
        val computed = info.computedAtMs?.let {
            java.time.Instant.ofEpochMilli(it).atZone(java.time.ZoneId.systemDefault()).format(time)
        } ?: copy(R.string.tv_settings_reco_never)
        append(listOfNotNull(copy(R.string.tv_settings_reco_computed, computed),
            info.lastDurationMs?.let { copy(R.string.search_servers_millis, it) },
            info.lastRequests?.let { copy(R.string.tv_settings_reco_requests, it) }).joinToString(" · "))
        if (info.playing) {
            appendLine()
            append(copy(R.string.tv_settings_reco_paused))
        }
    }
    StatusCard(StatusLevel.Neutral, copy(R.string.tv_settings_reco_debug), text)
}

/** The menu row of «Синхронизация»: a provider that waits for a sign-in outweighs the enabled ones (ДС 8.12). */
internal fun syncMenuStatus(enabled: Boolean, needsSignIn: Boolean, text: (Int) -> String): Pair<String?, StatusLevel?> = when {
    needsSignIn -> text(R.string.settings_status_sync_sign_in) to StatusLevel.Warning
    enabled -> text(R.string.settings_status_sync_on) to StatusLevel.Ok
    else -> null to null
}

/**
 * The short word and dot at the right of a menu row (`settings.html`). «Профили» carry the number of profiles, not a state;
 * a section whose state is not worth a word has none. [text] is the profile-language lookup, so the menu follows the profile.
 */
internal fun menuStatus(section: Section, s: AppSettings, probe: Probe, catalogTitle: String, profileCount: Int,
                        text: (Int) -> String): Pair<String?, StatusLevel?> = when (section) {
    Section.PROFILES -> (if (profileCount > 0) profileCount.toString() else null) to null
    Section.CATALOG -> catalogTitle to null
    Section.SEARCH -> ((s.searchServers.mode as? app.plasmatv.core.model.source.SearchMode.Pinned)?.let { mode ->
        s.searchServers.servers.firstOrNull { it.id == mode.serverId }?.name
    } ?: text(R.string.settings_status_search_auto)) to null
    // The built-in engine needs no connection: the list names it, unless it cannot start.
    Section.TORRSERVER -> if (s.engineMode != "external" && probe !is Probe.Failed) text(R.string.torrent_engine_embedded) to null else when (probe) {
        Probe.NotConfigured -> text(R.string.settings_status_not_configured) to StatusLevel.Warning
        Probe.Checking -> text(R.string.settings_status_checking) to StatusLevel.Busy
        is Probe.Ok -> text(R.string.settings_status_connected) to StatusLevel.Ok
        is Probe.Failed -> text(R.string.settings_status_no_link) to StatusLevel.Error
    }
    Section.ABOUT -> app.plasmatv.tv.BuildConfig.VERSION_NAME to null
    else -> null to null
}

internal fun tmdbSourcesSummary(s: AppSettings, text: (Int) -> String): String =
    text(s.tmdbSources.mode.titleRes)

private fun catalogChoiceLabel(choice: CatalogChoice, text: (Int) -> String) = when (choice) {
    CatalogChoice.AUTO -> text(R.string.tv_settings_catalog_both)
    CatalogChoice.TMDB -> "TMDB"
    CatalogChoice.KINOPOISK -> text(R.string.tv_settings_catalog_kp)
}

private fun isKinopoiskKey(value: String) = value.matches(Regex("[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}"))
private fun isTmdbKey(value: String) = value.matches(Regex("[0-9a-fA-F]{32}")) || value.startsWith("eyJ")

@Composable
private fun CatalogSection(s: AppSettings, container: AppContainer, first: FocusRequester,
                            save: (Map<SettingDefinition, String>) -> Unit,
                            onOpenTmdbSources: () -> Unit, returnToTmdbSources: Boolean, onReturned: () -> Unit) {
    val text = rememberProfileText()
    val selected = CatalogChoice.fromStored(s.catalogAdapter)
    var choosing by remember { mutableStateOf(false) }
    val proxyRow = remember { FocusRequester() }
    LaunchedEffect(returnToTmdbSources) {
        if (returnToTmdbSources) { withFrameNanos { }; runCatching { proxyRow.requestFocus() }; onReturned() }
    }
    SettingsPage(text(R.string.settings_section_catalog)) {
        SettingRow(text(R.string.tv_settings_catalog_source), null, { choosing = true },
            Modifier.focusRequester(first), icon = PlasmaIcon.Catalog) {
            Text(catalogChoiceLabel(selected, text::invoke), style = MaterialTheme.typography.bodyMedium)
            Spacer(Modifier.width(PlasmaSpace.x2))
            PlasmaIconImage(PlasmaIcon.Chevron)
        }
        if (choosing) OptionSheet(text(R.string.tv_settings_catalog_source), { choosing = false }) {
            CatalogChoice.entries.forEach { option ->
                OptionRow(catalogChoiceLabel(option, text::invoke), null, option == selected, {
                    save(mapOf(SettingKeys.CATALOG_ADAPTER to option.stored))
                    choosing = false
                })
            }
        }
        val credentials = container.tmdbCredentials
        when (credentials.source(s.tmdbKey)) {
            TmdbKeySource.APP -> StatusCard(StatusLevel.Ok, text(R.string.tv_settings_app_key), text(R.string.tv_settings_app_key_hint))
            TmdbKeySource.PERSONAL -> StatusCard(StatusLevel.Ok, text(R.string.tv_settings_own_key), text(R.string.tv_settings_own_key_hint))
            TmdbKeySource.NONE -> StatusCard(StatusLevel.Warning, text(R.string.tv_settings_no_key), text(R.string.tv_settings_no_key_hint))
        }
        SettingField(text(R.string.tv_settings_personal_key), s.tmdbKey, { save(mapOf(SettingKeys.TMDB_KEY to it.trim())) },
            icon = PlasmaIcon.SearchKey, secret = true, empty = text(R.string.tv_settings_unused), hint = text(R.string.tv_settings_key_hint),
            validate = { if (isKinopoiskKey(it.trim())) text(R.string.tv_settings_wrong_tmdb_key) else null })
        if (s.tmdbKey.isNotBlank() && credentials.hasAppKey) Row {
            GhostButton(onClick = { save(mapOf(SettingKeys.TMDB_KEY to "")) }) { Text(text(R.string.tv_settings_use_app_key)) }
        }
        Footnote(text(R.string.tv_settings_key_storage))
        SettingField(text(R.string.tv_settings_kinopoisk_key), s.kinopoiskKey,
            { save(mapOf(SettingKeys.KINOPOISK_KEY to it.trim())) },
            icon = PlasmaIcon.SearchKey, secret = true, empty = text(R.string.tv_settings_unused),
            hint = text(R.string.tv_settings_kinopoisk_hint),
            validate = { if (isTmdbKey(it.trim())) text(R.string.tv_settings_wrong_kp_key) else null })
        Footnote(text(R.string.tv_settings_kinopoisk_note))
        SettingRow(text(R.string.settings_section_tmdb_proxy), null, onOpenTmdbSources,
            Modifier.focusRequester(proxyRow)) {
            Text(tmdbSourcesSummary(s, text::invoke), style = MaterialTheme.typography.bodyMedium)
            Spacer(Modifier.width(PlasmaSpace.x2))
            PlasmaIconImage(PlasmaIcon.Chevron)
        }

    }
}

private val CHECKED_AT = DateTimeFormatter.ofPattern("H:mm")

@Composable
private fun TorrServerSection(s: AppSettings, probe: Probe, container: AppContainer, recheck: () -> Unit,
                              save: (Map<SettingDefinition, String>) -> Unit, first: FocusRequester, entryFocus: FocusRequester,
                              addressFocus: FocusRequester,
                              onOpenParams: () -> Unit,
                              onParams: () -> Unit, returnToParams: Boolean, onReturned: () -> Unit) {
    val text = rememberProfileText()
    var enginePicker by remember { mutableStateOf(false) }
    val engineTitle = text(app.plasmatv.tv.R.string.torrent_engine)
    val embeddedTitle = text(app.plasmatv.tv.R.string.torrent_engine_embedded)
    val externalTitle = text(app.plasmatv.tv.R.string.torrent_engine_external)
    val engineRow: @Composable () -> Unit = {
        SettingRow(engineTitle, if (s.engineMode == "external") externalTitle else embeddedTitle, { enginePicker = true },
            Modifier.focusRequester(first), icon = PlasmaIcon.Server)
    }
    if (enginePicker) OptionSheet(engineTitle, { enginePicker = false }) {
        OptionRow(embeddedTitle, null, s.engineMode != "external", { save(mapOf(SettingKeys.ENGINE_MODE to "embedded")); enginePicker = false })
        OptionRow(externalTitle, null, s.engineMode == "external", { save(mapOf(SettingKeys.ENGINE_MODE to "external")); enginePicker = false })
    }
    // One heading in both modes: the first row does not move when the mode changes.
    SettingsPage(engineTitle) {
        if (s.engineMode != "external") {
            val row = remember { FocusRequester() }
            LaunchedEffect(returnToParams) {
                if (returnToParams) { withFrameNanos { }; runCatching { row.requestFocus() }; onReturned() }
            }
            // The two rows of settings-engine.html, state 3, under the same heading as the external mode.
            engineRow()
            SettingRow(text(R.string.engine_params), text(
                if (s.engine.upload) R.string.engine_params_summary_upload else R.string.engine_params_summary_no_upload,
                s.engine.cacheMiB), onParams, Modifier.focusRequester(row), icon = PlasmaIcon.Tune)
            return@SettingsPage
        }
        engineRow()
        val scope = rememberCoroutineScope()
        var auth by remember { mutableStateOf(false) }
        var discovering by remember { mutableStateOf(false) }
        var discovered by remember { mutableStateOf<List<DiscoveredServer>?>(null) }
        // The card states the connection; the address itself is only in its row below (no duplicate).
        when (probe) {
            Probe.NotConfigured -> StatusCard(StatusLevel.Warning, text(R.string.tv_settings_server_unset), text(R.string.tv_settings_server_unset_hint))
            Probe.Checking -> StatusCard(StatusLevel.Busy, text(R.string.tv_settings_checking), text(R.string.tv_settings_checking_hint))
            is Probe.Ok -> StatusCard(StatusLevel.Ok, text(R.string.sync_settings_connected_title), text(R.string.tv_settings_checked, probe.version, probe.at.format(CHECKED_AT)))
            is Probe.Failed -> StatusCard(StatusLevel.Error, text(R.string.settings_status_no_link), probe.reason.localized(app.plasmatv.design.LocalUiLanguage.current).text)
        }
        SettingField(text(R.string.tv_settings_address), s.torrServerUrl, { save(mapOf(SettingKeys.TORRSERVER_URL to withScheme(it))) }, icon = PlasmaIcon.Server,
            modifier = Modifier.focusRequester(addressFocus),
            empty = text(R.string.tv_settings_address_unset), hint = text(R.string.tv_settings_address_hint),
            validate = { if (validServerUrl(withScheme(it)) == null) text(R.string.tv_settings_address_invalid) else null })
        SettingRow(text(R.string.tv_settings_auth), if (s.torrServerUser.isBlank()) text(R.string.tv_settings_unused) else text(R.string.tv_settings_username_value, s.torrServerUser), { auth = true }, icon = PlasmaIcon.Tune)
        SettingRow(text(R.string.tv_settings_params), null, onOpenParams, modifier = Modifier.focusRequester(entryFocus), icon = PlasmaIcon.Tune)
        Row(Modifier.padding(top = PlasmaSpace.x2).focusRow(), horizontalArrangement = Arrangement.spacedBy(PlasmaSpace.x3)) {
            OutlinedButton(onClick = recheck, enabled = probe != Probe.NotConfigured && probe != Probe.Checking) {
                PlasmaIconImage(PlasmaIcon.Check); Spacer(Modifier.width(PlasmaSpace.x2)); Text(text(R.string.tv_settings_check))
            }
            GhostButton(onClick = {
                if (discovering) return@GhostButton
                discovering = true; discovered = null
                scope.launch {
                    try { discovered = container.torrServerDiscovery.discover() }
                    catch (e: CancellationException) { throw e } catch (_: Exception) { discovered = emptyList() }
                    finally { discovering = false }
                }
            }) {
                val find = text(R.string.settings_discover)
                val finding = text(R.string.settings_discovering)
                FixedWidthText(if (discovering) finding else find, finding, find)
            } // one width in both states (A59-P1 L10)
        }
        if (auth) OptionSheet(text(R.string.tv_settings_auth), { auth = false }) {
            Footnote(text(R.string.tv_settings_auth_hint))
            SettingField(text(R.string.tv_settings_username), s.torrServerUser, { save(mapOf(SettingKeys.TORRSERVER_USER to it)) }, empty = text(R.string.search_servers_not_set))
            SettingField(text(R.string.tv_settings_password), s.torrServerPassword, { save(mapOf(SettingKeys.TORRSERVER_PASSWORD to it)) }, secret = true,
                empty = if (s.torrServerPasswordNeedsReentry) text(R.string.search_servers_reenter) else text(R.string.search_servers_not_set), revealTail = false)
            if (s.torrServerUser.isNotBlank() || s.torrServerPassword.isNotBlank()) GhostButton(onClick = {
                save(mapOf(SettingKeys.TORRSERVER_USER to "", SettingKeys.TORRSERVER_PASSWORD to "")); auth = false
            }) { Text(text(R.string.tv_settings_clear_auth)) }
        }
        discovered?.let { list ->
            OptionSheet(text(R.string.settings_discovered_title), { discovered = null }) {
                if (list.isEmpty()) Footnote(text(R.string.settings_discovered_empty))
                list.forEach { server ->
                    OptionRow(server.name, listOfNotNull(server.url, server.version).joinToString(" · "), server.url == s.torrServerUrl, {
                        save(mapOf(SettingKeys.TORRSERVER_URL to server.url)); discovered = null
                    })
                }
            }
        }
    }
}

internal val VOICE_LANGUAGES = linkedMapOf("ru" to "Русский", "uk" to "Украинский", "en" to "Английский")

/**
 * Row + editor dialog. The value is applied (and saved by the caller) only by text(R.string.tv_settings_apply); an
 * invalid value keeps the dialog open with the reason instead of being stored.
 */
@Composable
internal fun SettingField(label: String, value: String, onValue: (String) -> Unit, modifier: Modifier = Modifier,
                         icon: PlasmaIcon? = null, secret: Boolean = false, empty: String? = null, hint: String? = null,
                         revealTail: Boolean = true, secureEditor: Boolean = false,
                         /** With it the row explains the setting and shows the value on the right. */
                         description: String? = null, validate: (String) -> String? = { null },
                         /** Test seam (REV-Q3B-TAILS P1): the value's real [TextLayoutResult] as the row lays it out. */
                         onValueLayout: (TextLayoutResult) -> Unit = {},
                         displayValue: (String) -> String = { it },
                         labelAsCaption: Boolean = false) {
    val text = rememberProfileText()
    var editing by remember { mutableStateOf(false) }
    var draft by remember { mutableStateOf("") }
    var problem by remember { mutableStateOf<String?>(null) }
    val editor = remember { FocusRequester() }
    val applyFocus = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    val shown = when {
        value.isEmpty() -> empty ?: text(R.string.search_servers_not_set)
        secret -> if (revealTail) maskSecret(value) else "••••••••"
        else -> displayValue(value)
    }
    val edit = { draft = value; problem = null; editing = true }
    if (description == null) SettingRow(label, shown, edit, modifier, icon, labelAsCaption = labelAsCaption,
        trailing = if (labelAsCaption) ({}) else null)
    else SettingRow(label, description, edit, modifier, icon) {
        // A server path can be arbitrarily long (REV-Q3B-TAILS P1): one line within its token share,
        // so the title and the description keep their width and the row keeps its normal height.
        Text(shown, style = MaterialTheme.typography.labelLarge.copy(fontFeatureSettings = "tnum"),
            modifier = Modifier.widthIn(max = PlasmaSize.SettingValueMax),
            maxLines = 1, overflow = TextOverflow.Ellipsis, onTextLayout = onValueLayout)
        Spacer(Modifier.width(PlasmaSpace.x3))
        PlasmaIconImage(PlasmaIcon.Chevron)
    }
    fun apply() {
        val reason = draft.takeIf { it.isNotBlank() }?.let(validate)
        if (reason != null) { problem = reason; return }
        onValue(draft); draft = ""; keyboard?.hide(); editing = false
    }
    if (editing) {
        RegisterModal()
        // The window is the whole screen and the card sits in what the on-screen keyboard leaves: the buttons are never under it (A59-P2 7).
        androidx.compose.ui.window.Dialog(onDismissRequest = { editing = false }, properties =
            androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false,
                securePolicy = if (secureEditor) androidx.compose.ui.window.SecureFlagPolicy.SecureOn
                else androidx.compose.ui.window.SecureFlagPolicy.Inherit)) {
            Box(Modifier.fillMaxSize().imePadding(), contentAlignment = Alignment.Center) {
            Column(Modifier.width(PlasmaSize.Dialog).background(PlasmaColors.Surface1, RoundedCornerShape(PlasmaShape.Lg)).padding(PlasmaSpace.x6),
                verticalArrangement = Arrangement.spacedBy(PlasmaSpace.x3)) {
                Text(label, style = MaterialTheme.typography.titleLarge)
                hint?.let { Footnote(it) }
                BasicTextField(value = draft, onValueChange = { draft = it; problem = null }, singleLine = true,
                    textStyle = MaterialTheme.typography.bodyLarge.copy(color = PlasmaColors.TextPrimary),
                    cursorBrush = SolidColor(PlasmaColors.Plasma),
                    visualTransformation = if (secret) PasswordVisualTransformation() else VisualTransformation.None,
                    keyboardOptions = KeyboardOptions(keyboardType = if (secret) KeyboardType.Password else KeyboardType.Uri, imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = { apply() }),
                    // A single-line field keeps D-pad Down for its cursor; leave to the buttons instead (Google TV, 4K HDR check).
                    modifier = Modifier.fillMaxWidth().focusRequester(editor)
                        .onPreviewKeyEvent {
                            if (it.key == Key.DirectionDown && it.type == KeyEventType.KeyDown) {
                                keyboard?.hide(); runCatching { applyFocus.requestFocus() }; true
                            } else false
                        }
                        .background(PlasmaColors.Surface2, RoundedCornerShape(PlasmaShape.Sm))
                        .border(BorderStroke(PlasmaSize.FocusWidth, if (problem != null) PlasmaColors.Danger else PlasmaColors.Plasma), RoundedCornerShape(PlasmaShape.Sm))
                        .padding(PlasmaSpace.x4))
                problem?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = PlasmaColors.Danger) }
                Row(Modifier.padding(top = PlasmaSpace.x2), horizontalArrangement = Arrangement.spacedBy(PlasmaSpace.x3)) {
                    // Secondary style: the white focus fill shows where the focus is, like the error actions.
                    OutlinedButton(onClick = ::apply, modifier = Modifier.focusRequester(applyFocus)) { Text(text(R.string.tv_settings_apply)) }
                    GhostButton(onClick = { keyboard?.hide(); editing = false }) { Text(text(R.string.settings_cancel)) }
                }
            }
            }
            LaunchedEffect(Unit) { withFrameNanos { }; editor.requestFocus() }
        }
    }
}

/** "203.0.113.20:8090" is what people type; the scheme is added for them (http on a home network). */
internal fun withScheme(value: String): String = app.plasmatv.tv.remote.settings.SettingsValidation.withScheme(value)

/** Secrets belong in dedicated fields, never in a displayable URL. Path prefixes are supported. */
internal fun validServerUrl(value: String): okhttp3.HttpUrl? = app.plasmatv.tv.remote.settings.SettingsValidation.serverUrl(value)
