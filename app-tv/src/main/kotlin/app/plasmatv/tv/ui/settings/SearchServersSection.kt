package app.plasmatv.tv.ui.settings

import app.plasmatv.tv.ui.profile.UiText
import app.plasmatv.tv.ui.profile.rememberProfileText
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.tv.material3.LocalContentColor
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import app.plasmatv.core.model.source.*
import app.plasmatv.design.*
import app.plasmatv.tv.R
import app.plasmatv.tv.data.*
import app.plasmatv.tv.di.AppContainer
import app.plasmatv.tv.ui.SourcesViewModel
import app.plasmatv.tv.ui.sources.SearchSourceSheet
import app.plasmatv.tv.ui.sources.ServerStatusLine
import app.plasmatv.tv.ui.sources.label
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

@Composable
internal fun ColumnScope.SearchServersSection(
    config: SearchServerSettings,
    container: AppContainer,
    first: FocusRequester,
    searchRuntime: StateFlow<SearchRuntimeState>,
) {
    val scope = rememberCoroutineScope()
    val runtime by searchRuntime.collectAsState()
    var checks by remember { mutableStateOf<Map<SearchServerId, ServerStatus>>(emptyMap()) }
    var checking by remember { mutableStateOf<Job?>(null) }
    var selected by remember { mutableStateOf<SearchServerId?>(null) }
    var pin by remember { mutableStateOf(false) }
    var reset by remember { mutableStateOf(false) }
    var adding by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf(false) }
    var removing by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val rowFocus = remember { mutableMapOf<SearchServerId, FocusRequester>() }
    val addFocus = remember { FocusRequester() }

    val text = rememberProfileText()
    fun change(update: (SearchServerSettings) -> SearchServerSettings, secret: Pair<SearchServerId, String?>? = null,
               done: () -> Unit = {}) {
        scope.launch {
            try {
                container.settings.updateSearchServers(update, secret)
                error = null
                done()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                error = text(R.string.search_servers_save_error)
            }
        }
    }
    fun closeServer() {
        val id = selected
        selected = null
        scope.launch {
            withFrameNanos { }
            rowFocus[id]?.requestFocus()
        }
    }
    fun closeForm() {
        adding = false
        editing = false
        scope.launch { withFrameNanos { }; if (selected == null) addFocus.requestFocus() }
    }
    val pinned = (config.mode as? SearchMode.Pinned)?.serverId
    val pinnedName = config.servers.firstOrNull { it.id == pinned }?.name
    val last = config.servers.firstOrNull { it.id == runtime.lastSuccessful }?.name
    val server = config.servers.firstOrNull { it.id == selected }
    val lastFailure = config.servers.filter { runtime.servers[it.id]?.failure != null }
        .maxByOrNull { runtime.servers[it.id]?.checkedAtMs ?: Long.MIN_VALUE }
    val title = text(R.string.settings_section_search)
    if (adding || editing && server != null) {
        // Back closes the form like «Отмена»; otherwise it left the form open behind the menu (REV-A59-P2 F3).
        androidx.activity.compose.BackHandler(adding || editing) { closeForm() }
        OverscanFocus(bottom = PlasmaSpace.SafeTop) {
        Column(Modifier.weight(1f).scrollOverscan(bottom = PlasmaSpace.SafeTop).verticalScroll(rememberScrollState())
            .padding(bottom = PlasmaSpace.SafeTop), verticalArrangement = Arrangement.spacedBy(PlasmaSpace.x2)) {
        SearchServerForm(server.takeIf { editing }, container, first, onDismiss = ::closeForm) { candidate, apiKey ->
            val isEdit = editing
            change({ previous ->
                if (isEdit) previous.copy(servers = previous.servers.map { if (it.id == candidate.id) candidate.copy(position = it.position) else it })
                    .setEnabled(candidate.id, candidate.enabled)
                else previous.prepend(listOf(candidate))
            }, candidate.id to apiKey, done = {
                adding = false
                editing = false
                selected = candidate.id
            })
        }
        }
        }
        return
    }

    SettingsPageTitle(title)
    StatusCard(if (last == null && pinnedName == null) StatusLevel.Neutral else StatusLevel.Ok,
        pinnedName?.let { text(R.string.search_servers_always_name, it) } ?: last?.let { text(R.string.search_servers_using, it) } ?: text(R.string.search_servers_auto),
        if (pinned == null) lastFailure?.let { "${it.name} · ${runtime.servers[it.id]?.failure?.description(text)}" }
            ?: text(R.string.search_servers_fallback) else null) {
        Row(horizontalArrangement = Arrangement.spacedBy(PlasmaSpace.x2)) {
            FilterChip(text(R.string.search_servers_auto), pinned == null, Modifier.focusRequester(first)) { change({ it.copy(mode = SearchMode.Auto) }) }
            FilterChip(text(R.string.search_servers_single), pinned != null) { pin = true }
        }
    }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(PlasmaSpace.x2)) {
        Text(text(R.string.search_servers_queue), Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
        OutlinedButton(onClick = {
            if (checking?.isActive == true) return@OutlinedButton
            checking = scope.launch {
                try {
                    container.searchCoordinator.checkAll().collect { check ->
                        checks = checks + (check.server.id to check.observation.status)
                    }
                } finally { checks = emptyMap() }
            }
        }) { Text(text(R.string.search_servers_check_all)) }
        OutlinedButton(onClick = { adding = true }, modifier = Modifier.focusRequester(addFocus)) { Text(text(R.string.search_servers_add)) }
    }
    OverscanFocus(bottom = PlasmaSpace.SafeTop) {
    Column(Modifier.weight(1f).scrollOverscan(bottom = PlasmaSpace.SafeTop)
        .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
        .drawWithContent {
            drawContent()
            val fade = PlasmaSpace.x3.toPx()
            drawRect(Brush.verticalGradient(0f to Color.Transparent, 1f to Color.Black, endY = fade),
                size = androidx.compose.ui.geometry.Size(size.width, fade), blendMode = BlendMode.DstIn)
        }
        .verticalScroll(rememberScrollState())
        .padding(top = PlasmaSpace.x2, bottom = PlasmaSpace.SafeTop), verticalArrangement = Arrangement.spacedBy(PlasmaSpace.x1)) {
    config.servers.forEach { entry ->
        val status = if (!entry.enabled) ServerStatus.Off else checks[entry.id] ?: runtime.servers[entry.id]?.status ?: ServerStatus.Unknown
        val badge = when {
            pinned == entry.id -> text(R.string.search_servers_always)
            pinned == null && runtime.lastSuccessful == entry.id -> text(R.string.search_servers_active)
            else -> null
        }
        key(entry.id) {
            val focus = remember { FocusRequester() }
            DisposableEffect(entry.id) {
                rowFocus[entry.id] = focus
                onDispose { rowFocus.remove(entry.id) }
            }
            SettingRow("${entry.position + 1}   ${entry.name}", null,
                { selected = entry.id }, Modifier.focusRequester(focus), height = PlasmaSize.ServerRowHeight, trailing = {
                    if (badge != null) {
                        ServerBadge(badge, PlasmaIcon.Pin.takeIf { pinned == entry.id })
                        Spacer(Modifier.width(PlasmaSpace.x2))
                    }
                    Text(entry.type.title() + if (entry.isBuiltin) "" else " · " + text(R.string.search_servers_custom), style = MaterialTheme.typography.bodySmall)
                    Spacer(Modifier.width(PlasmaSpace.x3))
                    ServerStatusLine(status)
                    Spacer(Modifier.width(PlasmaSpace.x2))
                    PlasmaIconImage(PlasmaIcon.Chevron)
                })
        }
    }
    GhostButton(onClick = { reset = true }) { Text(text(R.string.search_servers_reset)) }
    }
    }
    error?.let { Text(it, color = PlasmaColors.Danger) }

    if (pin) SearchSourceSheet(config.servers, runtime, pinned?.value ?: SourcesViewModel.AUTO_SOURCE,
        onDismiss = { pin = false }, includeAuto = false, allowRemember = false, width = PlasmaSize.SettingsSheet) { id, _ ->
        change({ it.copy(mode = SearchMode.Pinned(SearchServerId(id))) }, done = { pin = false })
    }
    if (reset) ConfirmSearchAction(text(R.string.search_servers_reset_confirm), { reset = false }) {
        // The built-in list comes from the verified manifest when present (owner 2026-12-19).
        change({ it.restoreBuiltins(container.builtinSearchServers()) }, done = { reset = false })
    }
    if (server != null && !removing) {
        var probe by remember(server.id) { mutableStateOf<SearchProbeResult?>(null) }
        var busy by remember(server.id) { mutableStateOf(false) }
        val keyTail by produceState<String?>(null, server.id, server.baseUrl) {
            if (!server.isBuiltin) value = container.settings.searchServerKeysFor(listOf(server))[server.id]?.takeIf { it.isNotEmpty() }?.takeLast(4)
        }
        val observation = runtime.servers[server.id]
        val status = if (!server.enabled) ServerStatus.Off else observation?.status ?: ServerStatus.Unknown
        val checked = observation?.checkedAtMs?.let { CHECKED_TIME.format(Instant.ofEpochMilli(it).atZone(ZoneId.systemDefault())) }
        val actionFocus = remember(server.id) { FocusRequester() }
        OptionSheet(server.name, ::closeServer, subtitle = text(R.string.search_servers_queue_position,
            server.type.title(), text(if (server.isBuiltin) R.string.search_servers_builtin else R.string.search_servers_custom),
            server.position + 1, config.servers.size),
            width = PlasmaSize.SettingsSheet) {
            StatusCard(StatusLevel.Neutral, if (busy) text(R.string.rel_st_checking) else probe?.summary(text) ?: status.label(text),
                listOfNotNull(observation?.failure?.description(text), checked?.let { text(R.string.search_servers_checked, it) },
                    server.baseUrl, keyTail?.let { "•••• $it" }).joinToString(" · "))
            if (!server.isBuiltin) {
                SettingRow(text(R.string.search_servers_edit), null, { editing = true },
                    if (status == ServerStatus.WrongKey) Modifier.focusRequester(actionFocus) else Modifier, height = PlasmaSize.ServerActionRow)
            }
            SettingRow(text(R.string.search_servers_check_now), null, {
                if (!busy) {
                    busy = true
                    scope.launch {
                        try {
                            probe = container.searchCoordinator.check(server.id)?.result ?: SearchProbeResult.NetworkError
                        } finally { busy = false }
                    }
                }
            }, if (server.isBuiltin || status != ServerStatus.WrongKey) Modifier.focusRequester(actionFocus) else Modifier, height = PlasmaSize.ServerActionRow)
            SettingRow(if (pinned == server.id) text(R.string.search_servers_unpin) else text(R.string.search_servers_pin), null, {
                change({ it.copy(mode = if (it.mode == SearchMode.Pinned(server.id)) SearchMode.Auto else SearchMode.Pinned(server.id)) })
            }, enabled = server.enabled, height = PlasmaSize.ServerActionRow)
            SettingRow(text(R.string.search_servers_move_up), if (server.position == 0) text(R.string.search_servers_first) else null,
                { change({ it.move(server.id, -1) }) }, enabled = server.position > 0, height = PlasmaSize.ServerActionRow)
            SettingRow(text(R.string.search_servers_move_down), if (server.position == config.servers.lastIndex) text(R.string.search_servers_last) else null,
                { change({ it.move(server.id, 1) }) }, enabled = server.position < config.servers.lastIndex, height = PlasmaSize.ServerActionRow)
            SwitchRow(text(R.string.search_servers_enabled), null, server.enabled, { enabled -> change({ it.setEnabled(server.id, enabled) }) })
            if (!server.isBuiltin) SettingRow(text(R.string.search_servers_remove), null, { removing = true }, icon = PlasmaIcon.Delete, height = PlasmaSize.ServerActionRow)
            LaunchedEffect(server.id) { withFrameNanos { }; actionFocus.requestFocus() }
        }
    }
    if (removing && server != null) ConfirmSearchAction(text(R.string.search_servers_remove_confirm, server.name), { removing = false }) {
        change({ it.removeOwn(server.id) }, server.id to null, done = { removing = false; closeServer() })
    }
}

@Composable
internal fun ServerBadge(label: String, icon: PlasmaIcon? = null, active: Boolean = true, invertOnFocus: Boolean = false) {
    val focused = invertOnFocus && LocalContentColor.current == PlasmaColors.OnFocus
    val background = if (focused) PlasmaColors.Bg else if (active) PlasmaColors.PlasmaContainer else PlasmaColors.Surface3
    val foreground = if (focused) PlasmaColors.Focus else if (active) PlasmaColors.PlasmaText else PlasmaColors.TextSecondary
    Row(Modifier.background(background, (if (invertOnFocus) RoundedCornerShape(PlasmaShape.Xs) else RoundedCornerShape(50)))
        .padding(horizontal = if (invertOnFocus) PlasmaSpace.x1 else PlasmaSpace.x2, vertical = PlasmaSpace.BadgeVertical),
        horizontalArrangement = Arrangement.spacedBy(PlasmaSpace.x1), verticalAlignment = Alignment.CenterVertically) {
        icon?.let { PlasmaIconImage(it, size = PlasmaSize.WatchCheck, tint = foreground) }
        Text(label, style = MaterialTheme.typography.bodySmall, color = foreground, maxLines = 1)
    }
}

@Composable
internal fun ConfirmSearchAction(title: String, dismiss: () -> Unit, confirm: () -> Unit) {
    val text = rememberProfileText()
    OptionSheet(title, dismiss, closeLabel = text(R.string.sync_settings_cancel), focusClose = true) {
        Button(onClick = confirm) { Text(text(R.string.search_servers_confirm)) }
    }
}

@Composable
private fun SearchServerForm(
    server: SearchServer?,
    container: AppContainer,
    entry: FocusRequester,
    onDismiss: () -> Unit,
    onSave: (SearchServer, String) -> Unit,
) {
    val scope = rememberCoroutineScope()
    val addressFocus = remember { FocusRequester() }
    val id = remember(server?.id) { server?.id ?: SearchServerId.own() }
    var type by remember { mutableStateOf(server?.type ?: SearchServerType.JACRED) }
    var address by remember { mutableStateOf(server?.baseUrl.orEmpty()) }
    var name by remember { mutableStateOf(server?.name.orEmpty()) }
    var apiKey by remember { mutableStateOf("") }
    var keyLoaded by remember { mutableStateOf(server == null) }
    var needsReentry by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf<SearchProbeResult?>(null) }
    var request by remember { mutableStateOf<Job?>(null) }
    var confirm by remember { mutableStateOf(false) }
    var phone by remember { mutableStateOf(false) }
    var checking by remember { mutableStateOf(false) }
    LaunchedEffect(server?.id) {
        if (server != null) apiKey = container.settings.searchServerKeysFor(listOf(server))[server.id].orEmpty()
        needsReentry = server?.id in container.settings.current().searchKeysNeedReentry
        keyLoaded = true
        withFrameNanos { }
        addressFocus.requestFocus()
    }
    val text = rememberProfileText()
    fun invalidate() { request?.cancel(); checking = false; result = null }
    fun save(enabled: Boolean) {
        val url = cleanSearchAddress(address) ?: return
        onSave(ownServer(id, url, type, name.trim()).copy(enabled = enabled),
            if (container.searchServerAcceptsApiKey(type)) apiKey else "")
    }
    SettingsPageTitle(if (server == null) text(R.string.search_servers_add_server) else text(R.string.search_servers_edit_server), parent = text(R.string.settings_section_search))
    Row(horizontalArrangement = Arrangement.spacedBy(PlasmaSpace.x2)) {
        SearchServerType.entries.forEach { option ->
            FilterChip(option.title(), type == option) { type = option; invalidate() }
        }
    }
    SettingField(text(R.string.search_servers_address), address, { if (secretOrigin(address) != secretOrigin(it)) { needsReentry = apiKey.isNotEmpty() || needsReentry; apiKey = "" }; address = cleanSearchAddress(it).orEmpty(); invalidate() }, Modifier.focusRequester(entry).focusRequester(addressFocus),
        validate = { if (cleanSearchAddress(it) == null) text(R.string.search_servers_invalid_address) else null })
    if (container.searchServerAcceptsApiKey(type)) {
        SettingField(text(R.string.search_servers_api_key), apiKey, { apiKey = it.trim(); needsReentry = false; invalidate() }, secret = true, secureEditor = true, empty = if (needsReentry) text(R.string.search_servers_reenter) else text(R.string.search_servers_not_set))
    }
    SettingField(text(R.string.search_servers_name), name, { name = it })
    val report = result
    if (checking) Text(text(R.string.search_servers_checking)) else if (report != null) Text(report.summary(text))
    Row(horizontalArrangement = Arrangement.spacedBy(PlasmaSpace.x2)) {
        Button(onClick = { if (result is SearchProbeResult.Ok) save(true) else confirm = true }, enabled = keyLoaded && cleanSearchAddress(address) != null) {
            Text(text(R.string.search_servers_save))
        }
        OutlinedButton(onClick = {
            val url = cleanSearchAddress(address) ?: return@OutlinedButton
            checking = true
            request = scope.launch {
                try { result = container.probeSearchServer(ownServer(id, url, type, name), if (container.searchServerAcceptsApiKey(type)) apiKey else "") }
                finally { checking = false }
            }
        }, enabled = keyLoaded && !checking && cleanSearchAddress(address) != null) { Text(text(R.string.search_servers_check)) }
        GhostButton(onClick = onDismiss) { Text(text(R.string.sync_settings_cancel)) }
    }
    SettingRow(text(R.string.search_servers_phone), null, { phone = true }, icon = PlasmaIcon.Phone)
    if (confirm) ConfirmSearchAction(text(R.string.search_servers_save_disabled), { confirm = false }) {
        confirm = false
        save(false)
    }
    if (phone) OptionSheet(text(R.string.search_servers_phone_hint), { phone = false }, closeLabel = text(R.string.search_servers_ok)) {}
}

private fun SearchServerType.title() = if (this == SearchServerType.JACRED) "JacRed" else "Jackett"

private fun SearchProbeResult.summary(text: UiText): String = when (this) {
    is SearchProbeResult.Ok -> listOfNotNull(text(R.string.search_servers_responding), details.version?.let { "Jackett $it" },
        details.indexerCount?.let { text(R.string.search_servers_indexers, it) }, text(R.string.search_servers_millis, ms)).joinToString(" · ")
    SearchProbeResult.WrongKey -> text(R.string.search_servers_wrong_key)
    is SearchProbeResult.RateLimited -> text(R.string.search_servers_rate_limited)
    SearchProbeResult.BadFormat -> text(R.string.search_servers_bad_format_probe)
    SearchProbeResult.Timeout -> text(R.string.search_servers_timeout_probe)
    SearchProbeResult.NetworkError -> text(R.string.search_servers_unavailable)
    is SearchProbeResult.HttpError -> text(R.string.search_servers_http, code)
}


private val CHECKED_TIME = DateTimeFormatter.ofPattern("HH:mm")

private fun SearchFailureReason.description(text: UiText): String = when (this) {
    SearchFailureReason.Timeout -> text(R.string.search_servers_timeout)
    SearchFailureReason.NetworkError -> text(R.string.search_servers_offline)
    SearchFailureReason.WrongKey -> text(R.string.search_servers_rejected_key)
    SearchFailureReason.BadFormat -> text(R.string.search_servers_bad_format)
    is SearchFailureReason.RateLimited -> text(R.string.search_servers_wait)
    is SearchFailureReason.Http5xx -> text(R.string.search_servers_http, code)
    is SearchFailureReason.HttpError -> text(R.string.search_servers_http, code)
    SearchFailureReason.Disabled -> text(R.string.search_servers_disabled)
    SearchFailureReason.Paused -> text(R.string.search_servers_paused)
}
