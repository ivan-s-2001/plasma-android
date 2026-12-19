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
import app.plasmatv.providers.catalog.tmdb.TmdbConfig
import app.plasmatv.tv.R
import app.plasmatv.tv.data.*
import app.plasmatv.tv.di.AppContainer
import app.plasmatv.tv.ui.profile.rememberProfileText
import app.plasmatv.tv.ui.sources.ServerStatusLine
import kotlinx.coroutines.launch
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/**
 * «Настройки → Прокси TMDB» (owner 2026-12-19): the JacRed screen's system and look reused whole —
 * a status card, the same rows with the same status indicators, a custom URL field with its validation,
 * and the same focus behaviour (Right enters the first control, Back returns to the menu). API candidates
 * are ordered user proxy first, then the verified manifest; images never take the key.
 */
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
    val manifest = container.serviceManifests.snapshot.collectAsState().value?.manifest
    val credential = container.tmdbCredentials.effective(s.tmdbKey)
    val config = TmdbConfig(credential, language = s.language, proxyUrl = s.tmdbProxyUrl,
        apiHosts = manifest?.tmdbApi?.mapNotNull { it.url.toHttpUrlOrNull() }.orEmpty(),
        imageHosts = manifest?.tmdbImage?.mapNotNull { it.url.toHttpUrlOrNull() }.orEmpty())
    val userProxyBase = config.customApiBase
    val imageStatuses by container.tmdbImages.statuses.collectAsState()

    fun probe(host: HttpUrl) {
        if (checking) return
        checking = true
        checks = checks + (host.toString() to ServerStatus.Checking)
        scope.launch {
            try {
                checks = checks + (host.toString() to TmdbProxyChecks.probe(container.httpClient, host, credential))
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
                    checks = checks + (host.toString() to TmdbProxyChecks.probe(container.httpClient, host, credential))
                }
            } finally { checking = false }
        }
    }

    SettingsPage(text(R.string.settings_section_tmdb_proxy)) {
        StatusCard(if (userProxyBase == null) StatusLevel.Neutral else StatusLevel.Ok,
            if (userProxyBase == null) text(R.string.tmdb_proxy_route_direct) else text(R.string.tmdb_proxy_route_custom), null)
        SettingField(text(R.string.tv_settings_tmdb_proxy), s.tmdbProxyUrl,
            { save(mapOf(SettingKeys.TMDB_PROXY_URL to it)) }, Modifier.focusRequester(first), icon = PlasmaIcon.Route,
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
                val inManifest = manifest?.tmdbApi?.any { it.url.toHttpUrlOrNull() == host } == true
                SettingRow(host.host, null, { probe(host) }, height = PlasmaSize.ServerRowHeight, trailing = {
                    val badge = when {
                        host == userProxyBase -> text(R.string.search_servers_custom)
                        inManifest -> text(R.string.tmdb_proxy_manifest)
                        else -> null
                    }
                    if (badge != null) {
                        Text(badge, style = MaterialTheme.typography.bodySmall, color = PlasmaColors.TextSecondary)
                        Spacer(Modifier.width(PlasmaSpace.x3))
                    }
                    ServerStatusLine(checks[host.toString()] ?: ServerStatus.Unknown)
                })
            }
        }
        Text(text(R.string.tmdb_proxy_image_hosts), style = MaterialTheme.typography.titleMedium)
        config.imageCandidates.forEach { host ->
            Row(Modifier.fillMaxWidth().height(PlasmaSize.ServerRowHeight), verticalAlignment = Alignment.CenterVertically) {
                Text(host.host, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
                if (manifest?.tmdbImage?.any { it.url.toHttpUrlOrNull() == host } == true) {
                    Text(text(R.string.tmdb_proxy_manifest), style = MaterialTheme.typography.bodySmall, color = PlasmaColors.TextSecondary)
                    Spacer(Modifier.width(PlasmaSpace.x3))
                }
                ServerStatusLine(imageStatuses[host] ?: ServerStatus.Unknown)
            }
        }
    }
}
