package app.plasmatv.tv.ui.settings

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.em
import androidx.tv.material3.*
import app.plasmatv.design.*
import app.plasmatv.design.OutlinedButton
import app.plasmatv.tv.R
import app.plasmatv.tv.di.AppContainer
import app.plasmatv.tv.remote.RemoteDevice
import app.plasmatv.tv.remote.RemoteServerState
import app.plasmatv.tv.remote.RemoteServerStatus
import app.plasmatv.tv.ui.components.BlockScreensaver
import app.plasmatv.tv.ui.profile.ProfileText
import app.plasmatv.tv.ui.profile.rememberProfileText
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** The open pairing as the screen needs it. Not a data class: token and code never reach `toString`. */
internal class PairingView(val token: String, val code: String) {
    override fun equals(other: Any?) = other is PairingView && other.token == token && other.code == code
    override fun hashCode() = token.hashCode()
}

/**
 * Everything of [RemoteServerState] except the countdown. Equal views are not redrawn, so the
 * once-a-second pairing timer repaints only its own line.
 */
internal data class RemoteSectionView(
    val status: RemoteServerStatus,
    val address: String?,
    val pairing: PairingView?,
    val devices: List<RemoteDevice>,
    val online: Set<String>,
)

internal fun RemoteServerState.sectionView() = RemoteSectionView(status, addresses.firstOrNull(),
    pairing?.let { PairingView(it.token, it.code) }, devices, connectedDeviceIds)

/** "4:32" */
internal fun pairingTime(seconds: Long): String {
    val left = seconds.coerceAtLeast(0)
    return "%d:%02d".format(Locale.ROOT, left / 60, left % 60)
}

/** "472 913": read from the sofa and typed in two halves. */
internal fun spacedCode(code: String): String = code.chunked(3).joinToString(" ")

/** The address a person types: without the scheme the browser adds itself. */
internal fun shownAddress(address: String): String = address.removePrefix("http://").removeSuffix("/")

/** The token travels in the fragment only: it never reaches the server's request line or logs. */
internal fun pairingUrl(address: String, token: String): String = "${address.removeSuffix("/")}/#pair=$token"

/** After «Отключить»: the next row; the last row has none, so the switch (null). */
internal fun focusAfterRevoke(ids: List<String>, revoked: String): String? =
    ids.indexOf(revoked).takeIf { it >= 0 }?.let { ids.getOrNull(it + 1) }

internal sealed interface DeviceStatus {
    data class Online(val since: String) : DeviceStatus
    data class SeenToday(val time: String) : DeviceStatus
    data class SeenYesterday(val time: String) : DeviceStatus
    data class SeenOn(val date: String, val time: String) : DeviceStatus
}

internal fun deviceStatus(device: RemoteDevice, online: Boolean, nowMs: Long, zone: ZoneId, locale: Locale): DeviceStatus {
    val today = Instant.ofEpochMilli(nowMs).atZone(zone).toLocalDate()
    fun date(value: java.time.LocalDate) = DateTimeFormatter
        .ofPattern(if (value.year == today.year) "d MMMM" else "d MMMM yyyy", locale).format(value)
    if (online) return DeviceStatus.Online(date(Instant.ofEpochMilli(device.createdAtMs).atZone(zone).toLocalDate()))
    val seen = Instant.ofEpochMilli(device.lastAccessMs).atZone(zone)
    val time = DateTimeFormatter.ofPattern("H:mm", locale).format(seen)
    return when (seen.toLocalDate()) {
        today -> DeviceStatus.SeenToday(time)
        today.minusDays(1) -> DeviceStatus.SeenYesterday(time)
        else -> DeviceStatus.SeenOn(date(seen.toLocalDate()), time)
    }
}

/**
 * The switch under rapid presses: writes run one at a time and the last requested value wins, so the
 * stored setting never ends up behind the switch. [pending] is what the switch shows; a failed write
 * drops it, and the stored value is shown again.
 */
internal class LatestSwitchWriter(private val scope: CoroutineScope, private val write: suspend (Boolean) -> Unit) {
    private val mutex = Mutex()
    private val latest = java.util.concurrent.atomic.AtomicLong()
    var pending by mutableStateOf<Boolean?>(null)
        private set
    var failed by mutableStateOf(false)
        private set

    fun request(value: Boolean) {
        val ticket = latest.incrementAndGet()
        pending = value
        failed = false
        scope.launch {
            mutex.withLock {
                // A newer press is waiting behind this one: its value is the one to store.
                if (ticket != latest.get()) return@withLock
                try { write(value) }
                catch (e: CancellationException) { throw e }
                catch (_: Exception) {
                    if (ticket == latest.get()) { pending = null; failed = true }
                }
            }
        }
    }
}

private const val SWITCH_KEY = "switch"

/** «Настройки → Пульт с телефона» (18-design-system.md 8.16, mockup settings-remote). */
@Composable
internal fun RemoteSection(container: AppContainer, focus: FocusRequester) {
    val controller = container.remoteServer
    val text = rememberProfileText()
    val state = controller.state.collectAsState()
    // Redrawn only when something besides the countdown changes.
    val view by remember(state) { derivedStateOf { state.value.sectionView() } }
    val stored by container.settings.remoteEnabled.collectAsState(initial = null)
    // Writes and revocations belong to the application: leaving the section must not cancel them halfway.
    val writer = remember(controller) { LatestSwitchWriter(container.appScope, controller::setEnabled) }
    val enabled = writer.pending ?: stored ?: false
    val listening = view.status == RemoteServerStatus.Listening
    // Entering the section or switching the remote on opens pairing once; later only «Обновить код» does.
    // The flag is saved, so a screen restored after process death stays closed until asked.
    var offered by rememberSaveable { mutableStateOf(false) }
    val switchedOff = writer.pending == false || writer.pending == null && stored == false
    LaunchedEffect(controller, listening, enabled, switchedOff) {
        if (switchedOff) offered = false
        else if (listening && enabled && !offered) {
            offered = true
            if (controller.state.value.pairing == null) controller.openPairing()
        }
    }
    BlockScreensaver(view.pairing != null && enabled)

    val devices = if (enabled && listening) view.devices else emptyList()
    val showCard = enabled || view.status == RemoteServerStatus.StorageError
    val hasAction = showCard && when (view.status) {
        RemoteServerStatus.Listening -> view.pairing == null
        RemoteServerStatus.BindError, RemoteServerStatus.StorageError -> true
        else -> false
    }

    // A focused row or button can disappear (server restarted, session expired): focus goes to the switch.
    var focused by remember { mutableStateOf<String?>(null) }
    // One key per state: the button of one card is not the button of the next one.
    val actionKey = "action:${view.status}"
    val present = buildSet {
        add(SWITCH_KEY)
        if (hasAction) add(actionKey)
        devices.forEach { add(it.id) }
    }
    val currentPresent by rememberUpdatedState(present)
    fun Modifier.tracked(key: String) = onFocusChanged {
        if (it.isFocused) focused = key else if (focused == key && key in currentPresent) focused = null
    }
    LaunchedEffect(present) {
        val gone = focused
        if (gone != null && gone !in present) {
            withFrameNanos { }
            runCatching { focus.requestFocus() }
        }
    }

    // Entering from the section list lands on the switch (later: where the user was), never by geometry on a
    // phone row, where OK disconnects.
    Column(Modifier.focusBlock(focus), verticalArrangement = Arrangement.spacedBy(PlasmaSpace.x2 - PlasmaSpace.x1 / 4)) {
        SettingsPageTitle(text(R.string.remote_section_title))
        SwitchRow(text(R.string.remote_enable_title), text(R.string.remote_enable_description), enabled,
            { writer.request(!enabled) }, Modifier.focusRequester(focus).tracked(SWITCH_KEY).semantics {
                role = Role.Switch
                toggleableState = ToggleableState(enabled)
            }, icon = PlasmaIcon.Phone)
        if (writer.failed) Text(text(R.string.remote_save_error), style = MaterialTheme.typography.bodyMedium, color = PlasmaColors.Danger)
        if (showCard) {
            val action = Modifier.tracked(actionKey)
            // The pressed button goes away with its card: the switch takes the focus first.
            fun press(run: () -> Unit) {
                runCatching { focus.requestFocus() }
                run()
            }
            when (view.status) {
                RemoteServerStatus.Listening -> {
                    val pairing = view.pairing
                    val address = view.address
                    if (pairing != null && address != null) PairingCard(text, address, pairing) {
                        PairingTimer(text, remember(state) { derivedStateOf { state.value.pairingRemainingSeconds } })
                    } else ClosedPairingCard(text, { press { container.appScope.launch { controller.openPairing() } } }, action)
                }
                RemoteServerStatus.NoNetwork -> StatusCard(StatusLevel.Warning, text(R.string.remote_no_network_title),
                    text(R.string.remote_no_network_detail))
                RemoteServerStatus.BindError -> StatusCard(StatusLevel.Error, text(R.string.remote_bind_error_title),
                    text(R.string.remote_bind_error_detail)) { RetryButton(text, { press(controller::retry) }, action) }
                RemoteServerStatus.StorageError -> StatusCard(StatusLevel.Error, text(R.string.remote_storage_title),
                    text(R.string.remote_storage_detail)) { RetryButton(text, { press(controller::retry) }, action) }
                RemoteServerStatus.Starting, RemoteServerStatus.Disabled ->
                    StatusCard(StatusLevel.Busy, text(R.string.remote_starting), null)
            }
        }
        val footnote = remember { BringIntoViewRequester() }
        if (devices.isNotEmpty()) DeviceList(text, devices, view.online, focus,
            rowModifier = { Modifier.tracked(it) },
            revoke = { id -> container.appScope.launch { controller.revoke(id) } }, footnote = footnote)
        Footnote(text(R.string.remote_home_network_only), Modifier.bringIntoViewRequester(footnote))
    }
}

@Composable
private fun CardRow(content: @Composable RowScope.() -> Unit) {
    Row(Modifier.fillMaxWidth().background(PlasmaColors.Surface2, RoundedCornerShape(PlasmaShape.Panel))
        .padding(PlasmaSpace.x3 + PlasmaSpace.x1 / 2),
        horizontalArrangement = Arrangement.spacedBy(PlasmaSpace.x4), verticalAlignment = Alignment.CenterVertically,
        content = content)
}

private val QrTile = PlasmaRemote.PairingQr + PlasmaSpace.x3 * 2

@Composable
private fun PairingCard(text: ProfileText, address: String, pairing: PairingView, timer: @Composable () -> Unit) {
    CardRow {
        PairingQr(pairingUrl(address, pairing.token), text(R.string.remote_qr_description))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(PlasmaSpace.x1 + PlasmaSpace.x1 / 2)) {
            Text(text(R.string.remote_pair_title), style = MaterialTheme.typography.titleMedium)
            Text(text(R.string.remote_pair_hint), style = MaterialTheme.typography.bodySmall, color = PlasmaColors.TextSecondary)
            Text(shownAddress(address), style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold),
                maxLines = 1, softWrap = false)
            Text(spacedCode(pairing.code), style = MaterialTheme.typography.headlineLarge.copy(fontWeight = FontWeight.Bold,
                letterSpacing = CODE_SPACING.em), maxLines = 1, softWrap = false)
            timer()
        }
    }
}

internal const val CODE_SPACING = .2f

/** Reads the countdown itself: nothing around it recomposes once a second. The ring does not spin (27-ui-performance). */
@Composable
internal fun PairingTimer(text: ProfileText, seconds: State<Long>) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(PlasmaSpace.x2)) {
        WaitingSpinner(spinning = false)
        Text(text(R.string.remote_pair_open, pairingTime(seconds.value)), style = MaterialTheme.typography.bodySmall,
            color = PlasmaColors.TextTertiary)
    }
}

/** Expired or already used code: the card keeps its size, so the list below does not jump. */
@Composable
private fun ClosedPairingCard(text: ProfileText, refresh: () -> Unit, modifier: Modifier) {
    CardRow {
        Box(Modifier.size(QrTile).background(PlasmaColors.Surface3, RoundedCornerShape(PlasmaShape.Md)),
            contentAlignment = Alignment.Center) {
            PlasmaIconImage(PlasmaIcon.Phone, size = PlasmaSize.StateIcon, tint = PlasmaColors.TextTertiary)
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(PlasmaSpace.x2)) {
            Text(text(R.string.remote_pair_closed_title), style = MaterialTheme.typography.titleMedium)
            Text(text(R.string.remote_pair_closed_detail), style = MaterialTheme.typography.bodySmall, color = PlasmaColors.TextSecondary)
            OutlinedButton(onClick = refresh, modifier = modifier) { Text(text(R.string.remote_pair_refresh)) }
        }
    }
}

@Composable
internal fun RetryButton(text: ProfileText, retry: () -> Unit, modifier: Modifier) {
    OutlinedButton(onClick = retry, modifier = modifier) { Text(text(R.string.remote_retry)) }
}

/** Built off the main thread, once per content; one bitmap pixel per module, scaled without smoothing. */
@Composable
internal fun PairingQr(content: String, description: String) {
    val bitmap by produceState<Bitmap?>(null, content) {
        value = null // An older code must never stay under a newer one.
        value = withContext(Dispatchers.Default) { qrBitmap(content) }
    }
    Box(Modifier.size(QrTile).background(Color.White, RoundedCornerShape(PlasmaShape.Md)).padding(PlasmaSpace.x3)) {
        bitmap?.let {
            Image(remember(it) { it.asImageBitmap() }, description, Modifier.fillMaxSize(),
                contentScale = ContentScale.FillBounds, filterQuality = FilterQuality.None)
        }
    }
}

private fun qrBitmap(content: String): Bitmap? = runCatching {
    val matrix = QRCodeWriter().encode(content, BarcodeFormat.QR_CODE, 0, 0, mapOf(EncodeHintType.MARGIN to 0))
    val dark = PlasmaColors.Bg.toArgb()
    val light = android.graphics.Color.WHITE
    val pixels = IntArray(matrix.width * matrix.height) { i ->
        if (matrix[i % matrix.width, i / matrix.width]) dark else light
    }
    Bitmap.createBitmap(pixels, matrix.width, matrix.height, Bitmap.Config.ARGB_8888)
}.getOrNull()

@Composable
private fun DeviceList(
    text: ProfileText, devices: List<RemoteDevice>, online: Set<String>, switch: FocusRequester,
    rowModifier: (String) -> Modifier, revoke: (String) -> kotlinx.coroutines.Job, footnote: BringIntoViewRequester,
) {
    val locale = Locale.forLanguageTag(LocalUiLanguage.current)
    val scope = rememberCoroutineScope()
    val requesters = remember { mutableMapOf<String, FocusRequester>() }
    var revoking by remember { mutableStateOf<String?>(null) }
    Text(text(R.string.remote_devices), style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.SemiBold),
        color = PlasmaColors.TextSecondary, modifier = Modifier.padding(start = PlasmaSpace.x1 / 2, top = PlasmaSpace.x1 + PlasmaSpace.x1 / 2))
    devices.forEachIndexed { index, device ->
        key(device.id) {
            val requester = remember { FocusRequester() }
            DisposableEffect(Unit) {
                requesters[device.id] = requester
                onDispose { requesters.remove(device.id) }
            }
            val status = deviceStatus(device, device.id in online, System.currentTimeMillis(), ZoneId.systemDefault(), locale)
            DeviceRow(device.name, when (status) {
                is DeviceStatus.Online -> text(R.string.remote_device_online, status.since)
                is DeviceStatus.SeenToday -> text(R.string.remote_device_seen_today, status.time)
                is DeviceStatus.SeenYesterday -> text(R.string.remote_device_seen_yesterday, status.time)
                is DeviceStatus.SeenOn -> text(R.string.remote_device_seen_date, status.date, status.time)
            }, text(R.string.remote_disconnect), onClick = {
                // One at a time: a double OK must not also revoke the row that takes the focus.
                if (revoking != null && devices.any { it.id == revoking }) return@DeviceRow
                revoking = device.id
                val next = focusAfterRevoke(devices.map { it.id }, device.id)
                runCatching { (next?.let(requesters::get) ?: switch).requestFocus() }
                revoke(device.id)
            }, rowModifier(device.id).focusRequester(requester)
                // The notice under the last phone stays on screen together with it.
                .onFocusChanged { if (it.isFocused && index == devices.lastIndex) scope.launch { footnote.bringIntoView() } })
        }
    }
}

/** The whole row is the button: OK disconnects (mockup settings-remote). */
@Composable
private fun DeviceRow(name: String, status: String, action: String, onClick: () -> Unit, modifier: Modifier) {
    val shape = RoundedCornerShape(PlasmaShape.Sm)
    androidx.tv.material3.Button(onClick = onClick, modifier = modifier.fillMaxWidth().plasmaFocus(shape, 1f),
        shape = ButtonDefaults.shape(shape), scale = ButtonDefaults.scale(focusedScale = 1f),
        // Two text lines with 14 dp above and below make the 60 dp row of the mockup with the content centred.
        contentPadding = PaddingValues(start = PlasmaSpace.x3 + PlasmaSpace.x1 / 2, end = PlasmaSpace.x2,
            top = PlasmaSpace.x3 + PlasmaSpace.x1 / 2, bottom = PlasmaSpace.x3 + PlasmaSpace.x1 / 2),
        colors = ButtonDefaults.colors(containerColor = PlasmaColors.Surface2, contentColor = PlasmaColors.TextPrimary,
            focusedContainerColor = PlasmaColors.Focus, focusedContentColor = PlasmaColors.OnFocus)) {
        val focused = LocalContentColor.current == PlasmaColors.OnFocus
        PlasmaIconImage(PlasmaIcon.Phone)
        Spacer(Modifier.width(PlasmaSpace.x3))
        Column(Modifier.weight(1f)) {
            Text(name, style = MaterialTheme.typography.titleMedium, maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis)
            Text(status, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis,
                color = LocalContentColor.current.copy(alpha = .72f))
        }
        Spacer(Modifier.width(PlasmaSpace.x3))
        Box(Modifier.height(PlasmaSpace.x8)
            .background(if (focused) PlasmaColors.OnFocus.copy(alpha = .08f) else PlasmaColors.Surface4, CircleShape)
            .padding(horizontal = PlasmaSpace.x3), contentAlignment = Alignment.Center) {
            // Dangerous item on the white focus fill is drawn dark, as in the context menu (8.15).
            Text(action, style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.SemiBold), maxLines = 1,
                color = if (focused) PlasmaColors.OnFocus else PlasmaColors.Danger)
        }
    }
}
