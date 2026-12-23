package app.plasmatv.tv.ui.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import app.plasmatv.core.model.source.ServerStatus
import app.plasmatv.design.*
import app.plasmatv.providers.catalog.tmdb.TmdbSourceMode
import app.plasmatv.tv.R
import app.plasmatv.tv.data.*
import app.plasmatv.tv.data.services.tmdbImageRouteFrom
import app.plasmatv.tv.di.AppContainer
import app.plasmatv.tv.ui.profile.rememberProfileText
import app.plasmatv.tv.ui.sources.label
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import okhttp3.HttpUrl

internal data class TmdbSourcesNav(val open: Boolean = false, val focusRow: Boolean = false) {
    fun show() = copy(open = true)
    /** «Назад» closes the page and the focus returns to the row it was opened from. */
    fun back() = TmdbSourcesNav(open = false, focusRow = true)
    fun focused() = copy(focusRow = false)
    /** Moving to another section forgets the page and the debt. */
    fun otherSection() = TmdbSourcesNav()

    companion object {
        val Saver = androidx.compose.runtime.saveable.listSaver<TmdbSourcesNav, Boolean>(
            save = { listOf(it.open, it.focusRow) },
            restore = { TmdbSourcesNav(it[0], it[1]) },
        )
    }
}

/** What the «Назад» key does while the TMDB proxy page is open. */
internal fun backFromTmdbSources(nav: TmdbSourcesNav): TmdbSourcesNav = nav.back()
internal val TmdbSourceMode.titleRes: Int get() = when (this) {
    TmdbSourceMode.AUTO -> R.string.search_servers_auto
    TmdbSourceMode.DIRECT -> R.string.tmdb_source_direct
    TmdbSourceMode.CHOSEN -> R.string.tmdb_source_chosen
}

private val TmdbKind.titleRes: Int get() = when (this) {
    TmdbKind.DATA -> R.string.tmdb_source_data
    TmdbKind.IMAGE -> R.string.tmdb_source_image
}

@Composable
internal fun ColumnScope.TmdbSourcesSection(
    settings: AppSettings,
    container: AppContainer,
    first: FocusRequester,
    checkSource: suspend (TmdbKind, HttpUrl) -> ServerStatus,
    resolveRoute: suspend (TmdbKind, AppSettings) -> HttpUrl? = { kind, s -> container.resolveTmdbRoute(kind, s) },
    notify: (Int) -> Unit,
) {
    val text = rememberProfileText()
    val scope = rememberCoroutineScope()
    val config = settings.tmdbSources
    val mode = config.mode
    val rows = remember(config, settings.serviceManifest) { settings.tmdbSourceRows() }
    val addFocus = remember { FocusRequester() }
    val removeFocus = remember { FocusRequester() }
    val rowFocus = remember { mutableMapOf<String, FocusRequester>() }
    var focusAfter by remember { mutableStateOf<String?>(null) }
    var adding by remember { mutableStateOf(false) }
    var opened by remember { mutableStateOf<String?>(null) }
    var removing by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }

    val credential = container.tmdbCredentials.effective(settings.tmdbKey)
    val routeKey = tmdbConfigurationKey(settings, credential)
    val catalogRevision by container.catalogCacheReset.revisions.collectAsState()
    val dataRoute = remember(routeKey, settings.profileId, catalogRevision) { container.tmdbDataRoute(settings) }
        ?.collectAsState()?.value
    val imageRouting by container.tmdbImageRoutingState.collectAsState()
    val imageObservation by container.tmdbImages.lastRequestedRoute.collectAsState()
    // By value, not by reference: the routing state is recreated on every settings emission, and a
    // reference check would discard the observation and stick the card on «Проверяем…» (206).
    val imageRoute = tmdbImageRouteFrom(imageObservation, imageRouting, config)
    val routes = mapOf(TmdbKind.DATA to dataRoute, TmdbKind.IMAGE to imageRoute)

    // 206: the settings screen makes no catalog requests, so a passive observation never fills the
    // card. While no route is known, resolve it actively — the same enumeration the app's own
    // requests use — and record the winner into the observed state; the card shows the observed
    // route, else the probe result, else «Не отвечает» instead of checking forever. The probe dies
    // with the screen.
    var dataDown by remember(routeKey) { mutableStateOf(false) }
    var imageDown by remember(routeKey) { mutableStateOf(false) }
    var dataResolved by remember(routeKey) { mutableStateOf<HttpUrl?>(null) }
    var imageResolved by remember(routeKey) { mutableStateOf<HttpUrl?>(null) }
    LaunchedEffect(routeKey, dataRoute) {
        if (dataRoute != null) { dataDown = false; return@LaunchedEffect }
        val resolved = resolveRoute(TmdbKind.DATA, settings)
        dataResolved = resolved
        dataDown = resolved == null
    }
    LaunchedEffect(routeKey, imageRoute) {
        if (imageRoute != null) { imageDown = false; return@LaunchedEffect }
        val resolved = resolveRoute(TmdbKind.IMAGE, settings)
        imageResolved = resolved
        imageDown = resolved == null
    }

    fun update(change: (TmdbSources) -> TmdbSources, done: () -> Unit = {}) {
        if (busy) return
        busy = true
        scope.launch {
            try {
                container.settings.updateTmdbSources(change)
                done()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                notify(R.string.search_servers_save_error)
            } finally {
                busy = false
            }
        }
    }

    LaunchedEffect(focusAfter, rows, adding, opened) {
        val id = focusAfter ?: return@LaunchedEffect
        if (adding || opened != null) return@LaunchedEffect
        val target = if (id.isEmpty()) addFocus else rowFocus[id] ?: return@LaunchedEffect
        withFrameNanos { }
        runCatching { target.requestFocus() }
        focusAfter = null
    }

    SettingsPageTitle(text(R.string.settings_section_tmdb_proxy), parent = text(R.string.settings_section_catalog),
        bottomGap = PlasmaSpace.x1 / 4)
    fun routeText(route: HttpUrl?, resolved: HttpUrl?, down: Boolean): String = route?.host ?: resolved?.host
        ?: if (down) text(R.string.rel_st_down) else text(R.string.rel_st_checking)
    TmdbRouteCard(text(if (mode == TmdbSourceMode.CHOSEN) R.string.tmdb_routes_chosen else R.string.tmdb_routes_current),
        mapOf(TmdbKind.DATA to routeText(dataRoute, dataResolved, dataDown),
            TmdbKind.IMAGE to routeText(imageRoute, imageResolved, imageDown)))
    SegmentedTabs(TmdbSourceMode.entries.map { text(it.titleRes) }, mode.ordinal,
        { index -> update({ it.withMode(TmdbSourceMode.entries[index]) }) },
        itemHeight = PlasmaSpace.x8, inset = PlasmaSpace.BadgeVertical, horizontalPadding = PlasmaSpace.x3,
        selectedFocus = first, downFocus = addFocus.takeIf { mode != TmdbSourceMode.DIRECT })

    if (mode == TmdbSourceMode.DIRECT) {
        Column(Modifier.fillMaxWidth().background(PlasmaColors.Surface1, RoundedCornerShape(PlasmaShape.Md))
            .padding(PlasmaSpace.x3 + PlasmaSpace.BadgeVertical),
            verticalArrangement = Arrangement.spacedBy(PlasmaSpace.x2)) {
            Text(text(R.string.tmdb_mirrors_off), style = MaterialTheme.typography.titleLarge)
            Text(text(R.string.tmdb_source_direct_notice), color = PlasmaColors.TextSecondary,
                style = MaterialTheme.typography.bodySmall)
        }
    } else {
        val officialBadge = text(R.string.tmdb_source_official)
        val manifestBadge = text(R.string.tmdb_source_manifest)
        val customBadge = text(R.string.tmdb_source_custom)
        val chosenBadge = text(R.string.tmdb_source_chosen_badge)
        val currentBadge = text(R.string.tmdb_source_current)
        val measure = rememberTextMeasurer()
        val badgeStyle = MaterialTheme.typography.bodySmall
        val density = LocalDensity.current
        fun badgeWidth(label: String) = with(density) {
            measure.measure(label, badgeStyle, maxLines = 1, softWrap = false).size.width.toDp() + PlasmaSpace.x1 * 2
        }
        val typeBadgeWidth = maxOf(PlasmaSpace.x16 + PlasmaSpace.x1,
            badgeWidth(officialBadge), badgeWidth(manifestBadge), badgeWidth(customBadge))
        val routeBadgeWidth = maxOf(PlasmaSpace.x16 + PlasmaSpace.NoteVertical, badgeWidth(currentBadge),
            badgeWidth(chosenBadge) + PlasmaSize.WatchCheck + PlasmaSpace.x1)
        val focusOutset = PlasmaSize.FocusOutset
        Column(Modifier.weight(1f, fill = false), verticalArrangement = Arrangement.spacedBy(PlasmaSpace.SheetGap)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Text(text(R.string.tmdb_sources_list), style = MaterialTheme.typography.titleLarge)
                OutlinedButton({ adding = true },
                    Modifier.focusProperties { up = first }.focusRequester(addFocus),
                    height = PlasmaSpace.x8) {
                    PlasmaIconImage(PlasmaIcon.Add, size = PlasmaSize.WatchCheck)
                    Spacer(Modifier.width(PlasmaSpace.x2))
                    Text(text(R.string.tmdb_source_add))
                }
            }
            Column(Modifier.weight(1f, fill = false).scrollOverscan(top = focusOutset, bottom = focusOutset)
                .verticalScroll(rememberScrollState()).padding(vertical = focusOutset),
                verticalArrangement = Arrangement.spacedBy(PlasmaSpace.x1)) {
                rows.forEachIndexed { index, row ->
                    key(row.id) {
                        val focus = remember { FocusRequester() }
                        DisposableEffect(row.id) {
                            rowFocus[row.id] = focus
                            onDispose { rowFocus.remove(row.id) }
                        }
                        val selected = mode == TmdbSourceMode.CHOSEN && config.selectedId(row.kind) == row.id
                        val current = mode == TmdbSourceMode.AUTO && routes[row.kind] == row.base
                        val actions = if (mode == TmdbSourceMode.CHOSEN && row.custom)
                            Modifier.longPressOk { opened = row.id; true } else Modifier
                        SettingRow(row.base.host, null, {
                            if (mode == TmdbSourceMode.CHOSEN) update({ it.select(row.kind, row.id) })
                            else opened = row.id
                        }, Modifier.height(PlasmaSize.ServerRowHeight)
                            .focusProperties { if (index == 0) up = addFocus }.focusRequester(focus).then(actions),
                            height = PlasmaSize.ServerRowHeight, labelMaxLines = 1,
                            horizontalPadding = PlasmaSpace.NoteVertical, trailing = {
                                Text(text(row.kind.titleRes), Modifier.width(PlasmaSpace.x16 + PlasmaSpace.x1),
                                    style = MaterialTheme.typography.bodySmall)
                                Spacer(Modifier.width(PlasmaSpace.SheetGap))
                                Box(Modifier.width(typeBadgeWidth)) {
                                    ServerBadge(when {
                                        row.custom -> customBadge
                                        row.official -> officialBadge
                                        else -> manifestBadge
                                    }, active = false, invertOnFocus = true)
                                }
                                Spacer(Modifier.width(PlasmaSpace.SheetGap))
                                Box(Modifier.width(routeBadgeWidth)) {
                                    if (selected || current) ServerBadge(
                                        if (selected) chosenBadge else currentBadge,
                                        icon = PlasmaIcon.Check.takeIf { selected }, invertOnFocus = true)
                                }
                                Spacer(Modifier.width(PlasmaSpace.SheetGap))
                                Box(Modifier.width(PlasmaSize.WatchCheck), contentAlignment = Alignment.CenterEnd) {
                                    when {
                                        row.custom -> Text(text(R.string.tmdb_source_more), style = MaterialTheme.typography.bodyMedium)
                                        mode == TmdbSourceMode.AUTO -> PlasmaIconImage(PlasmaIcon.Chevron, size = PlasmaSize.WatchCheck)
                                    }
                                }
                            })
                    }
                }
            }
            Text(text(if (mode == TmdbSourceMode.AUTO) R.string.tmdb_source_auto_notice else R.string.tmdb_source_chosen_notice),
                color = PlasmaColors.TextSecondary, style = MaterialTheme.typography.bodySmall)
        }
    }

    if (adding) TmdbSourceForm(checkSource, busy, onDismiss = { adding = false; focusAfter = "" }) { candidate ->
        update({
            val base = candidate.kind.base(candidate.baseUrl)
            require(it.mode != TmdbSourceMode.DIRECT && settings.copy(tmdbSources = it).permitsTmdbProbe(candidate.kind, base))
            require(it.customSources.none { source -> source.kind == candidate.kind && source.kind.base(source.baseUrl) == base })
            it.copy(customSources = it.customSources + candidate)
        }, done = { focusAfter = candidate.id; adding = false })
    }

    rows.firstOrNull { it.id == opened }?.let { row ->
        if (removing) ConfirmSearchAction(text(R.string.search_servers_remove_confirm, row.base.host),
            { removing = false }) {
            val index = rows.indexOf(row)
            val neighbor = (rows.getOrNull(index + 1) ?: rows.getOrNull(index - 1))?.id.orEmpty()
            var restoredOfficial = false
            update({
                restoredOfficial = it.selectedByKind[row.kind] == row.id
                it.remove(row.id)
            }, done = {
                if (restoredOfficial) notify(R.string.tmdb_source_removed_selected)
                removing = false
                opened = null
                focusAfter = neighbor
            })
        } else TmdbSourceActions(row, checkSource, removeFocus, onDismiss = { opened = null; focusAfter = row.id },
            onRemove = { removing = true })
    }

}

@Composable
private fun TmdbRouteCard(title: String, routes: Map<TmdbKind, String>) {
    val text = rememberProfileText()
    Column(Modifier.fillMaxWidth().background(PlasmaColors.Surface2, RoundedCornerShape(PlasmaShape.Lg))
        .padding(horizontal = PlasmaSpace.x3 + PlasmaSpace.BadgeVertical, vertical = PlasmaSpace.x3),
        verticalArrangement = Arrangement.spacedBy(PlasmaSpace.x2)) {
        Text(title, style = MaterialTheme.typography.titleMedium)
        Row {
            TmdbKind.entries.forEach { kind ->
                if (kind == TmdbKind.IMAGE) {
                    Box(Modifier.width(PlasmaSpace.x1 / 4).height(PlasmaSize.Chip).background(PlasmaColors.Stroke))
                    Spacer(Modifier.width(PlasmaSpace.x3))
                }
                Column(Modifier.weight(1f)) {
                    Text(text(kind.titleRes), style = MaterialTheme.typography.bodySmall, color = PlasmaColors.TextSecondary)
                    Text(checkNotNull(routes[kind]), style = MaterialTheme.typography.titleMedium,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
}

@Composable
private fun TmdbSourceActions(
    row: TmdbSourceRow,
    checkSource: suspend (TmdbKind, HttpUrl) -> ServerStatus,
    removeFocus: FocusRequester,
    onDismiss: () -> Unit,
    onRemove: () -> Unit,
) {
    val text = rememberProfileText()
    val scope = rememberCoroutineScope()
    var status by remember { mutableStateOf<ServerStatus?>(null) }
    OptionSheet(row.base.host, onDismiss, subtitle = text(row.kind.titleRes), width = PlasmaSize.SettingsSheet,
        closeLabel = text(R.string.sync_settings_cancel),
        initialFocus = removeFocus.takeIf { row.custom }) {
        StatusCard(StatusLevel.Neutral, status?.label(text) ?: text(R.string.tmdb_sources_list), row.base.toString())
        SettingRow(text(R.string.search_servers_check_now), null, {
            status = ServerStatus.Checking
            scope.launch { status = checkSource(row.kind, row.base) }
        }, enabled = status != ServerStatus.Checking, height = PlasmaSize.ServerActionRow)
        if (row.custom) SettingRow(text(R.string.search_servers_remove), null, onRemove,
            Modifier.focusRequester(removeFocus), icon = PlasmaIcon.Delete, height = PlasmaSize.ServerActionRow)
    }
}

@Composable
private fun TmdbSourceForm(
    checkSource: suspend (TmdbKind, HttpUrl) -> ServerStatus,
    saving: Boolean,
    onDismiss: () -> Unit,
    onSave: (TmdbCustomSource) -> Unit,
) {
    val scope = rememberCoroutineScope()
    val text = rememberProfileText()
    val addressFocus = remember { FocusRequester() }
    val kindFocus = remember { FocusRequester() }
    val addFocus = remember { FocusRequester() }
    val checkFocus = remember { FocusRequester() }
    val cancelFocus = remember { FocusRequester() }
    val id = remember { "own:${UUID.randomUUID()}" }
    var address by remember { mutableStateOf("") }
    var kind by remember { mutableStateOf(TmdbKind.DATA) }
    var status by remember { mutableStateOf<ServerStatus?>(null) }
    var request by remember { mutableStateOf<Job?>(null) }
    val candidate = TmdbCustomSource(id, kind, address)
    val verified = status is ServerStatus.Ok || status is ServerStatus.Slow

    fun invalidate() {
        request?.cancel()
        status = null
    }

    OptionSheet(text(R.string.tmdb_source_add_title), onDismiss, width = PlasmaSize.TmdbSourceForm,
        alignment = Alignment.Center, compact = true, initialFocus = addressFocus, actions = {
            Button({ onSave(candidate) }, Modifier.height(PlasmaSize.Chip).focusRequester(addFocus),
                enabled = verified && !saving, contentPadding = PaddingValues(horizontal = PlasmaSpace.x3)) { Text(text(R.string.tmdb_source_add_commit)) }
            OutlinedButton({
                if (status != ServerStatus.Checking) {
                    status = ServerStatus.Checking
                    request = scope.launch { status = checkSource(candidate.kind, candidate.kind.base(candidate.baseUrl)) }
                }
            }, Modifier.focusRequester(checkFocus), enabled = address.isNotEmpty() && !saving,
                height = PlasmaSize.Chip, contentPadding = PaddingValues(horizontal = PlasmaSpace.x3)) {
                Text(text(R.string.search_servers_check))
            }
            GhostButton(onDismiss, Modifier.height(PlasmaSize.Chip).focusRequester(cancelFocus)) { Text(text(R.string.sync_settings_cancel)) }
        }) {
        CompositionLocalProvider(LocalSettingRowHeight provides PlasmaSize.SettingsPageRow) {
            SettingField(text(R.string.tmdb_source_address), address, { raw ->
                address = normalizeTmdbInput(raw).orEmpty()
                invalidate()
            }, Modifier.focusProperties { down = kindFocus }.focusRequester(addressFocus),
                validate = { if (normalizeTmdbInput(it) == null) text(R.string.tmdb_source_invalid) else null },
                displayValue = { it.removePrefix("https://").trimEnd('/') }, labelAsCaption = true)
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(PlasmaSpace.x3)) {
            Text(text(R.string.tmdb_source_kind), style = MaterialTheme.typography.titleMedium)
            SegmentedTabs(TmdbKind.entries.map { text(it.titleRes) }, kind.ordinal, { index ->
                val next = TmdbKind.entries[index]
                if (next != kind) { kind = next; invalidate() }
            }, selectedFocus = kindFocus, itemHeight = PlasmaSpace.x8, inset = PlasmaSpace.BadgeVertical,
                horizontalPadding = PlasmaSpace.x3,
                downFocus = when {
                    verified && !saving -> addFocus
                    address.isNotEmpty() && !saving -> checkFocus
                    else -> cancelFocus
                })
        }
        val report = status
        if (report != null) {
            val message = if (verified) text(if (kind == TmdbKind.DATA) R.string.tmdb_source_data_ok else R.string.tmdb_source_image_ok)
                else report.label(text)
            Row(horizontalArrangement = Arrangement.spacedBy(PlasmaSpace.SheetGap), verticalAlignment = Alignment.CenterVertically) {
                if (verified) PlasmaIconImage(PlasmaIcon.Check, size = PlasmaSize.WatchCheck, tint = PlasmaColors.Success)
                Text(message, color = PlasmaColors.TextPrimary, style = MaterialTheme.typography.bodyMedium)
            }
        }
    }
}

internal fun normalizeTmdbInput(raw: String): String? {
    val trimmed = raw.trim()
    if (trimmed.isEmpty()) return ""
    return cleanTmdbProxy(if ("://" in trimmed) trimmed else "https://$trimmed")
}
