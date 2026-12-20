package app.plasmatv.tv.ui.settings

import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import app.plasmatv.core.model.source.ServerStatus
import app.plasmatv.design.*
import app.plasmatv.providers.catalog.tmdb.TmdbSourceMode
import app.plasmatv.tv.R
import app.plasmatv.tv.data.*
import app.plasmatv.tv.di.AppContainer
import app.plasmatv.tv.ui.profile.rememberProfileText
import app.plasmatv.tv.ui.sources.ServerStatusLine
import kotlinx.coroutines.launch
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/**
 * «Настройки → Каталог › Прокси TMDB» (задача 202, владелец 2026-12-20; размещение — владелец
 * 2026-12-20: отдельного раздела нет, пункт живёт внутри настроек выбранного провайдера каталога):
 * система экрана JacRed — режимы «Авто / Только напрямую / Один источник» отдельно для API и для
 * изображений, строки-кандидаты с бейджами, свой URL изображений с той же проверкой, что у прокси.
 * AUTO сохраняет прежний порядок (свой прокси → прямой TMDB → зеркала манифеста), DIRECT и CHOSEN
 * не переключаются на зеркала; ключ TMDB уходит только на API-хост.
 */

/** The «Прокси TMDB» page opened from the «Каталог» row, and the focus Back owes to that row. */
internal data class TmdbProxyNav(val open: Boolean = false, val focusRow: Boolean = false) {
    fun show() = copy(open = true)
    /** «Назад» closes the page and the focus returns to the row it was opened from. */
    fun back() = TmdbProxyNav(open = false, focusRow = true)
    fun focused() = copy(focusRow = false)
    /** Moving to another section forgets the page and the debt. */
    fun otherSection() = TmdbProxyNav()

    companion object {
        val Saver = androidx.compose.runtime.saveable.listSaver<TmdbProxyNav, Boolean>(
            save = { listOf(it.open, it.focusRow) },
            restore = { TmdbProxyNav(it[0], it[1]) },
        )
    }
}

/** What the «Назад» key does while the TMDB proxy page is open. */
internal fun backFromTmdbProxy(nav: TmdbProxyNav): TmdbProxyNav = nav.back()
@Composable
internal fun ColumnScope.TmdbProxySection(
    s: AppSettings,
    container: AppContainer,
    first: FocusRequester,
    save: (Map<SettingDefinition, String>) -> Unit,
) {
    val text = rememberProfileText()
    val scope = rememberCoroutineScope()
    var checks by remember { mutableStateOf<Map<String, ServerStatus>>(emptyMap()) }
    var checking by remember { mutableStateOf(false) }
    var pickingApi by remember { mutableStateOf(false) }
    var pickingImage by remember { mutableStateOf(false) }
    var apiSheetHost by remember { mutableStateOf<HttpUrl?>(null) }
    var imageSheetHost by remember { mutableStateOf<HttpUrl?>(null) }
    val manifest = container.serviceManifests.snapshot.collectAsState().value?.manifest
    val credential = container.tmdbCredentials.effective(s.tmdbKey)
    val config = tmdbConfigFrom(s, credential)
    val choices = tmdbConfigFrom(s.copy(tmdbApiMode = TmdbSourceMode.AUTO, tmdbImageMode = TmdbSourceMode.AUTO), "")
    val userProxyBase = config.customApiBase
    val imageStatuses by container.tmdbImages.statuses.collectAsState()

    fun probe(host: HttpUrl) {
        if (checking) return
        checking = true
        checks = checks + (host.toString() to ServerStatus.Checking)
        scope.launch {
            try {
                val current = container.settings.current()
                val active = tmdbConfigFrom(current, container.tmdbCredentials.effective(current.tmdbKey))
                if (host in active.apiCandidates) {
                    checks = checks + (host.toString() to TmdbProxyChecks.probe(container.httpClient, host, active.credential))
                } else {
                    checks = checks - host.toString()
                }
            } finally { checking = false }
        }
    }
    fun probeAll() {
        if (checking) return
        checking = true
        checks = emptyMap()
        scope.launch {
            try {
                for (host in config.apiCandidates) {
                    checks = checks + (host.toString() to ServerStatus.Checking)
                    val current = container.settings.current()
                    val active = tmdbConfigFrom(current, container.tmdbCredentials.effective(current.tmdbKey))
                    if (host !in active.apiCandidates) {
                        checks = checks - host.toString()
                        break
                    }
                    checks = checks + (host.toString() to TmdbProxyChecks.probe(container.httpClient, host, active.credential))
                }
            } finally { checking = false }
        }
    }
    fun setApiMode(mode: TmdbSourceMode) = save(mapOf(SettingKeys.TMDB_API_MODE to mode.name.lowercase()))
    fun setImageMode(mode: TmdbSourceMode) = save(mapOf(SettingKeys.TMDB_IMAGE_MODE to mode.name.lowercase()))
    fun chooseApi(host: HttpUrl) = save(mapOf(SettingKeys.TMDB_API_MODE to "chosen",
        SettingKeys.TMDB_API_HOST to host.toString()))
    fun chooseImage(host: HttpUrl) = save(mapOf(SettingKeys.TMDB_IMAGE_MODE to "chosen",
        SettingKeys.TMDB_IMAGE_HOST to host.toString()))

    val apiMode = s.tmdbApiMode
    val imageMode = s.tmdbImageMode
    SettingsPage(text(R.string.settings_section_tmdb_proxy), parent = text(R.string.settings_section_catalog)) {
        // --- API: режимы и кандидаты ---
        StatusCard(
            if (apiMode == TmdbSourceMode.AUTO && userProxyBase == null) StatusLevel.Neutral else StatusLevel.Ok,
            when (apiMode) {
                TmdbSourceMode.DIRECT -> text(R.string.tmdb_source_direct)
                TmdbSourceMode.CHOSEN -> text(R.string.tmdb_source_chosen)
                TmdbSourceMode.AUTO -> if (userProxyBase == null) text(R.string.tmdb_proxy_route_direct)
                    else text(R.string.tmdb_proxy_route_custom)
            },
            when (apiMode) {
                TmdbSourceMode.DIRECT -> text(R.string.tmdb_source_direct_notice)
                TmdbSourceMode.CHOSEN -> s.tmdbApiHost.ifEmpty { null }
                    ?.let { text(R.string.tmdb_source_chosen_notice, it) } ?: text(R.string.tmdb_source_pick)
                TmdbSourceMode.AUTO -> null
            }) {
            Row(horizontalArrangement = Arrangement.spacedBy(PlasmaSpace.x2)) {
                FilterChip(text(R.string.search_servers_auto), apiMode == TmdbSourceMode.AUTO,
                    Modifier.focusRequester(first)) { setApiMode(TmdbSourceMode.AUTO) }
                FilterChip(text(R.string.tmdb_source_direct), apiMode == TmdbSourceMode.DIRECT) {
                    setApiMode(TmdbSourceMode.DIRECT)
                }
                FilterChip(text(R.string.tmdb_source_chosen), apiMode == TmdbSourceMode.CHOSEN) { pickingApi = true }
            }
        }
        SettingField(text(R.string.tv_settings_tmdb_proxy), s.tmdbProxyUrl,
            { save(mapOf(SettingKeys.TMDB_PROXY_URL to it)) }, icon = PlasmaIcon.Route,
            empty = text(R.string.tv_settings_direct), hint = text(R.string.tv_settings_proxy_hint),
            validate = { raw ->
                val clean = cleanTmdbProxy(raw)
                if (clean == null || (clean.isNotEmpty() && clean.toHttpUrlOrNull()?.host in config.imageCandidates.map { it.host }))
                    text(R.string.tv_settings_proxy_invalid) else null
            })
        Footnote(text(R.string.tmdb_proxy_key_notice))
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(PlasmaSpace.x2)) {
            Text(text(R.string.tmdb_proxy_api_hosts), Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
            OutlinedButton(onClick = { probeAll() }) { Text(text(R.string.search_servers_check_all)) }
        }
        config.apiCandidates.forEach { host ->
            key(host) {
                val badge = when {
                    apiMode == TmdbSourceMode.DIRECT -> null
                    apiMode == TmdbSourceMode.CHOSEN && host.toString() == s.tmdbApiHost -> text(R.string.tmdb_source_chosen_badge)
                    host == userProxyBase -> text(R.string.search_servers_custom)
                    manifest?.tmdbApi?.any { it.url.toHttpUrlOrNull() == host } == true -> text(R.string.tmdb_proxy_manifest)
                    else -> null
                }
                SettingRow(host.host, null, { apiSheetHost = host }, height = PlasmaSize.ServerRowHeight, trailing = {
                    if (badge != null) {
                        Text(badge, style = MaterialTheme.typography.bodySmall, color = PlasmaColors.TextSecondary)
                        Spacer(Modifier.width(PlasmaSpace.x3))
                    }
                    ServerStatusLine(checks[host.toString()] ?: ServerStatus.Unknown)
                })
            }
        }
        // --- Изображения: режимы, свой URL и кандидаты; ключ TMDB сюда не идёт ---
        StatusCard(
            if (imageMode == TmdbSourceMode.AUTO && s.tmdbImageUrl.isEmpty()) StatusLevel.Neutral else StatusLevel.Ok,
            when (imageMode) {
                TmdbSourceMode.DIRECT -> text(R.string.tmdb_source_direct)
                TmdbSourceMode.CHOSEN -> text(R.string.tmdb_source_chosen)
                TmdbSourceMode.AUTO -> text(R.string.tmdb_proxy_image_hosts)
            },
            when (imageMode) {
                TmdbSourceMode.DIRECT -> text(R.string.tmdb_source_direct_notice)
                TmdbSourceMode.CHOSEN -> s.tmdbImageHost.ifEmpty { null }
                    ?.let { text(R.string.tmdb_source_chosen_notice, it) } ?: text(R.string.tmdb_source_pick)
                TmdbSourceMode.AUTO -> text(R.string.tmdb_image_key_notice)
            }) {
            Row(horizontalArrangement = Arrangement.spacedBy(PlasmaSpace.x2)) {
                FilterChip(text(R.string.search_servers_auto), imageMode == TmdbSourceMode.AUTO) { setImageMode(TmdbSourceMode.AUTO) }
                FilterChip(text(R.string.tmdb_source_direct), imageMode == TmdbSourceMode.DIRECT) {
                    setImageMode(TmdbSourceMode.DIRECT)
                }
                FilterChip(text(R.string.tmdb_source_chosen), imageMode == TmdbSourceMode.CHOSEN) { pickingImage = true }
            }
        }
        SettingField(text(R.string.tmdb_image_url), s.tmdbImageUrl,
            { save(mapOf(SettingKeys.TMDB_IMAGE_URL to it)) }, icon = PlasmaIcon.Route,
            empty = text(R.string.tv_settings_direct), hint = text(R.string.tmdb_image_key_notice),
            validate = { raw -> if (cleanTmdbProxy(raw) == null) text(R.string.tv_settings_proxy_invalid) else null })
        Text(text(R.string.tmdb_proxy_image_hosts), style = MaterialTheme.typography.titleMedium)
        config.imageCandidates.forEach { host ->
            key(host) {
                val badge = when {
                    imageMode == TmdbSourceMode.DIRECT -> null
                    imageMode == TmdbSourceMode.CHOSEN && host.toString() == s.tmdbImageHost -> text(R.string.tmdb_source_chosen_badge)
                    host == config.customImageBase -> text(R.string.search_servers_custom)
                    manifest?.tmdbImage?.any { it.url.toHttpUrlOrNull() == host } == true -> text(R.string.tmdb_proxy_manifest)
                    else -> null
                }
                SettingRow(host.host, null, { imageSheetHost = host }, height = PlasmaSize.ServerRowHeight, trailing = {
                    if (badge != null) {
                        Text(badge, style = MaterialTheme.typography.bodySmall, color = PlasmaColors.TextSecondary)
                        Spacer(Modifier.width(PlasmaSpace.x3))
                    }
                    ServerStatusLine(imageStatuses[host] ?: ServerStatus.Unknown)
                })
            }
        }
    }

    // --- Шиты: выбор кандидата, проверка и закрепление ---
    if (pickingApi) OptionSheet(text(R.string.tmdb_source_pick), { pickingApi = false },
        closeLabel = text(R.string.settings_cancel), width = PlasmaSize.SettingsSheet) {
        choices.apiCandidates.forEach { host ->
            OptionRow(host.host, null, host.toString() == s.tmdbApiHost, {
                chooseApi(host); pickingApi = false
            })
        }
    }
    if (pickingImage) OptionSheet(text(R.string.tmdb_source_pick), { pickingImage = false },
        closeLabel = text(R.string.settings_cancel), width = PlasmaSize.SettingsSheet) {
        choices.imageCandidates.forEach { host ->
            OptionRow(host.host, null, host.toString() == s.tmdbImageHost, {
                chooseImage(host); pickingImage = false
            })
        }
    }
    apiSheetHost?.let { host ->
        OptionSheet(host.host, { apiSheetHost = null }, closeLabel = text(R.string.settings_cancel),
            width = PlasmaSize.SettingsSheet) {
            SettingRow(text(R.string.search_servers_check_now), null, { probe(host) }, height = PlasmaSize.ServerActionRow)
            if (s.tmdbApiHost != host.toString()) {
                SettingRow(text(R.string.search_servers_pin), null, { chooseApi(host); apiSheetHost = null },
                    height = PlasmaSize.ServerActionRow)
            } else if (apiMode == TmdbSourceMode.CHOSEN) {
                SettingRow(text(R.string.search_servers_unpin), null, { setApiMode(TmdbSourceMode.AUTO); apiSheetHost = null },
                    height = PlasmaSize.ServerActionRow)
            }
        }
    }
    imageSheetHost?.let { host ->
        OptionSheet(host.host, { imageSheetHost = null }, closeLabel = text(R.string.settings_cancel),
            width = PlasmaSize.SettingsSheet) {
            if (s.tmdbImageHost != host.toString()) {
                SettingRow(text(R.string.search_servers_pin), null, { chooseImage(host); imageSheetHost = null },
                    height = PlasmaSize.ServerActionRow)
            } else if (imageMode == TmdbSourceMode.CHOSEN) {
                SettingRow(text(R.string.search_servers_unpin), null, { setImageMode(TmdbSourceMode.AUTO); imageSheetHost = null },
                    height = PlasmaSize.ServerActionRow)
            }
        }
    }
}