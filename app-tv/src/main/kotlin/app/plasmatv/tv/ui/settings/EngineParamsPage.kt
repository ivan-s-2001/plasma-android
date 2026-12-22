package app.plasmatv.tv.ui.settings

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.tv.material3.*
import app.plasmatv.design.*
import app.plasmatv.engine.embedded.EmbeddedEngineOptions
import app.plasmatv.engine.embedded.availableUsbCacheBytes
import app.plasmatv.tv.R
import app.plasmatv.tv.data.AppSettings
import app.plasmatv.tv.data.SettingDefinition
import app.plasmatv.tv.data.SettingKeys
import app.plasmatv.tv.ui.profile.rememberProfileText
import kotlinx.coroutines.launch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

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
    val context = LocalContext.current.applicationContext
    val usbFree by produceState<Long?>(null, context) {
        while (true) {
            value = withContext(Dispatchers.IO) { availableUsbCacheBytes(context) }
            delay(3_000)
        }
    }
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
        val usbSizes = EmbeddedEngineOptions.USB_CHOICES_GIB
        SegmentedSetting(PlasmaIcon.Cache, text(R.string.engine_usb_cache), text(R.string.engine_usb_cache_detail),
            usbSizes.map { if (it == 0) text(R.string.engine_usb_off) else text(R.string.engine_usb_gib, it) },
            usbSizes.indexOf(s.engine.usbCacheGiB), { save(mapOf(SettingKeys.ENGINE_USB_CACHE to usbSizes[it].toString())) })
        val free = usbFree
        val usbReady = free != null && (s.engine.usbCacheGiB == 0 || free >= (s.engine.usbCacheGiB + 1L) * 1024 * 1024 * 1024)
        InlineNotice(PlasmaIcon.Info, text(if (usbReady) R.string.engine_usb_detected else R.string.engine_usb_unavailable),
            if (usbReady) text(R.string.engine_usb_free, free!! / (1024L * 1024 * 1024)) else text(R.string.engine_usb_unavailable_detail))
        // No profile row: the engine always runs the fixed Balanced configuration (owner decision 2026-12-20).
        SettingGroupLabel(text(R.string.engine_group_network))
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
