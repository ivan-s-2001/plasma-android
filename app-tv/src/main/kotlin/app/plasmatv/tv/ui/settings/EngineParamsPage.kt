package app.plasmatv.tv.ui.settings

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.tv.material3.*
import app.plasmatv.design.*
import app.plasmatv.engine.embedded.EmbeddedEngineOptions
import app.plasmatv.engine.embedded.EmbeddedTorrentProfile
import app.plasmatv.tv.R
import app.plasmatv.tv.data.AppSettings
import app.plasmatv.tv.data.SettingDefinition
import app.plasmatv.tv.data.SettingKeys
import app.plasmatv.tv.ui.profile.rememberProfileText
import kotlinx.coroutines.launch

/** Names of the libtorrent presets, the same in every language (settings-engine.html). */
internal fun profileName(profile: EmbeddedTorrentProfile) = when (profile) {
    EmbeddedTorrentProfile.SOFT -> "Soft"
    EmbeddedTorrentProfile.BALANCED -> "Balanced"
    EmbeddedTorrentProfile.FAST -> "Fast"
}

/**
 * «Торрент-движок › Параметры движка» (18-design-system.md 8.5, settings-engine.html): the built-in engine only.
 * Every change is saved at once and read by the engine when it is next created.
 *
 * [busy]: a torrent is open now, so the running engine keeps its values; [busyTitle] names what plays, if known.
 * [first] is the chosen cache size: the page opens on it.
 */
@Composable
internal fun EngineParamsPage(s: AppSettings, busy: Boolean, busyTitle: String?, first: FocusRequester, scroll: ScrollState,
                              save: (Map<SettingDefinition, String>) -> Unit) {
    val scope = rememberCoroutineScope()
    val text = rememberProfileText()
    val section = text(R.string.torrent_engine)
    val page = text(R.string.engine_params)
    SettingsPage(page, Modifier.focusBlock(first), parent = section) {
        if (busy) InlineNotice(PlasmaIcon.Start, text(R.string.engine_notice_busy),
            busyTitle?.let { text(R.string.engine_notice_busy_title, it) } ?: text(R.string.engine_notice_busy_detail),
            tint = PlasmaColors.PlasmaText)
        else InlineNotice(PlasmaIcon.Info, text(R.string.engine_notice_idle), text(R.string.engine_notice_idle_detail))
        SettingGroupLabel(text(R.string.engine_group_cache))
        val sizes = EmbeddedEngineOptions.MEMORY_CHOICES_MIB
        SegmentedSetting(PlasmaIcon.Cache, text(R.string.engine_cache_size), text(R.string.engine_cache_size_detail),
            sizes.map { text(R.string.engine_cache_mib, it) }, sizes.indexOf(s.engine.cacheMiB),
            { save(mapOf(SettingKeys.ENGINE_CACHE to sizes[it].toString())) }, focus = first,
            // Focus relocation stops at the card: back on the first one, the crumb and the note return too.
            modifier = Modifier.onFocusChanged {
                if (it.hasFocus) scope.launch { withFrameNanos { }; scroll.animateScrollTo(0) }
            })
        SettingGroupLabel(text(R.string.engine_group_network))
        val profiles = EmbeddedTorrentProfile.entries
        SegmentedSetting(PlasmaIcon.Tune, text(R.string.engine_profile), text(R.string.engine_profile_detail),
            profiles.map(::profileName), profiles.indexOf(s.engine.profile),
            { save(mapOf(SettingKeys.ENGINE_PROFILE to profiles[it].name)) })
        SwitchRow(text(R.string.engine_upload),
            text(if (s.engine.upload) R.string.engine_upload_on else R.string.engine_upload_off), s.engine.upload,
            { save(mapOf(SettingKeys.ENGINE_UPLOAD to it.toString())) }, icon = PlasmaIcon.Upload)
        SettingField(text(R.string.torrent_engine_port), s.enginePort.takeIf { it > 0 }?.toString().orEmpty(),
            { save(mapOf(SettingKeys.ENGINE_PORT to it)) }, icon = PlasmaIcon.Server, hint = text(R.string.engine_port_detail),
            empty = text(R.string.engine_port_auto), description = text(R.string.engine_port_detail),
            validate = { if (it.toIntOrNull() in 1..65535) null else "1–65535" })
        SwitchRow(text(R.string.torrent_engine_mapping), text(R.string.engine_mapping_detail), s.enginePortMapping,
            { save(mapOf(SettingKeys.ENGINE_MAPPING to it.toString())) }, icon = PlasmaIcon.Gauge)
    }
}
