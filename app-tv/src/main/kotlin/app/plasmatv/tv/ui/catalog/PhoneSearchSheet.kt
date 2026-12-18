package app.plasmatv.tv.ui.catalog

import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.em
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import app.plasmatv.design.*
import app.plasmatv.tv.R
import app.plasmatv.tv.remote.RemoteDevice
import app.plasmatv.tv.remote.RemoteServerController
import app.plasmatv.tv.remote.RemoteServerStatus
import app.plasmatv.tv.ui.components.BlockScreensaver
import app.plasmatv.tv.ui.profile.ProfileText
import app.plasmatv.tv.ui.profile.rememberProfileText
import app.plasmatv.tv.ui.settings.CODE_SPACING
import app.plasmatv.tv.ui.settings.PairingQr
import app.plasmatv.tv.ui.settings.PairingTimer
import app.plasmatv.tv.ui.settings.PairingView
import app.plasmatv.tv.ui.settings.RemoteSectionView
import app.plasmatv.tv.ui.settings.RetryButton
import app.plasmatv.tv.ui.settings.sectionView
import app.plasmatv.tv.ui.settings.shownAddress
import app.plasmatv.tv.ui.settings.spacedCode
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch

/** What «Ввести с телефона» has to say; only [Ready] has an address a phone can open. */
internal sealed interface PhoneSheetState {
    data object Off : PhoneSheetState
    data object NoNetwork : PhoneSheetState
    data object Starting : PhoneSheetState
    data object BindError : PhoneSheetState
    data object StorageError : PhoneSheetState
    data class Ready(val address: String, val pairing: PairingView?) : PhoneSheetState
}

/** [enabled] is the stored switch: the controller reports «Disabled» also before it has read it. */
internal fun phoneSheetState(enabled: Boolean, view: RemoteSectionView): PhoneSheetState = when {
    view.status == RemoteServerStatus.StorageError -> PhoneSheetState.StorageError
    !enabled -> PhoneSheetState.Off
    view.status == RemoteServerStatus.NoNetwork -> PhoneSheetState.NoNetwork
    view.status == RemoteServerStatus.BindError -> PhoneSheetState.BindError
    view.status == RemoteServerStatus.Listening && view.address != null -> PhoneSheetState.Ready(view.address, view.pairing)
    else -> PhoneSheetState.Starting
}

/** The same buttons stay on screen: Compose keeps their focus across the change. */
internal fun PhoneSheetState.sameButtons(other: PhoneSheetState): Boolean =
    if (this is PhoneSheetState.Ready && other is PhoneSheetState.Ready) (pairing == null) == (other.pairing == null)
    else this == other

/**
 * The search tab of the phone web app. While pairing is open the one-time token goes in the fragment,
 * so a new phone gets in by the scan alone; without it a paired phone lands on the search at once.
 */
internal fun phoneSearchUrl(address: String, token: String?): String =
    "${address.removeSuffix("/")}/search" + token?.let { "#pair=$it" }.orEmpty()

/**
 * «Ввести с телефона» of the search screen (18-design-system.md 8.4, owner 2026-12-01): a QR code that
 * opens the search of the phone web app. There is no separate live input (owner 2026-11-30).
 */
@Composable
internal fun PhoneSearchSheet(
    controller: RemoteServerController,
    enabled: Flow<Boolean>,
    onSettings: () -> Unit,
    onDismiss: () -> Unit,
) {
    val stored by enabled.collectAsState(initial = null)
    // The sheet appears with the switch known: its first focus must not jump from «Закрыть».
    val on = stored ?: return
    val text = rememberProfileText()
    val state = controller.state.collectAsState()
    // Redrawn only when something besides the countdown changes.
    val view by remember(state) { derivedStateOf { state.value.sectionView() } }
    val content = phoneSheetState(on, view)
    // Opening the sheet opens pairing once, as the settings section does; later only «Обновить код».
    var offered by remember { mutableStateOf(false) }
    val listening = content is PhoneSheetState.Ready
    LaunchedEffect(controller, listening) {
        if (listening && !offered) {
            if (controller.state.value.pairing == null) controller.openPairing()
            offered = true
        }
    }
    // The toast of the shell stays under this window, so the sheet says who has just connected.
    val connected by produceState<RemoteDevice?>(null, controller) { controller.phoneConnected.collect { value = it } }
    val ready = content as? PhoneSheetState.Ready
    // Until the first pairing arrives there is nothing to scan and no button that would vanish under the focus.
    val target = if (ready != null && ready.pairing == null && !offered) PhoneSheetState.Starting else content
    val pairing = (target as? PhoneSheetState.Ready)?.pairing
    OptionSheet(
        title = text(R.string.remote_search_title),
        onDismiss = onDismiss,
        subtitle = if (target is PhoneSheetState.Ready) text(R.string.remote_search_scan) else null,
        closeLabel = text(R.string.remote_close),
        footer = if (target is PhoneSheetState.Ready) text(R.string.remote_home_network_only) else null,
        slideIn = true,
    ) {
        BlockScreensaver(pairing != null)
        // A focused button must not vanish with the focus on it: «Закрыть» takes it first, then the body changes.
        val focusManager = LocalFocusManager.current
        var shown by remember { mutableStateOf(target) }
        var onButton by remember { mutableStateOf(false) }
        LaunchedEffect(target) {
            if (onButton && !target.sameButtons(shown)) focusManager.moveFocus(FocusDirection.Down)
            shown = target
        }
        val button = Modifier.onFocusChanged { onButton = it.isFocused }
        val scope = rememberCoroutineScope()
        when (val body = shown) {
            PhoneSheetState.Off -> {
                Message(text(R.string.remote_search_off))
                OutlinedButton(onClick = onSettings, modifier = button.fillMaxWidth()) {
                    Text(text(R.string.remote_search_enable), Modifier.fillMaxWidth(), textAlign = TextAlign.Center)
                }
            }
            PhoneSheetState.NoNetwork -> StatusCard(StatusLevel.Warning, text(R.string.remote_no_network_title),
                text(R.string.remote_no_network_detail))
            PhoneSheetState.Starting -> StatusCard(StatusLevel.Busy, text(R.string.remote_starting), null)
            PhoneSheetState.BindError -> StatusCard(StatusLevel.Error, text(R.string.remote_bind_error_title),
                text(R.string.remote_bind_error_detail)) { RetryButton(text, controller::retry, button) }
            PhoneSheetState.StorageError -> StatusCard(StatusLevel.Error, text(R.string.remote_storage_title),
                text(R.string.remote_storage_detail)) { RetryButton(text, controller::retry, button) }
            is PhoneSheetState.Ready -> Address(text, body, connected) {
                if (body.pairing != null) {
                    Text(spacedCode(body.pairing.code), style = MaterialTheme.typography.headlineLarge.copy(
                        fontWeight = FontWeight.Bold, letterSpacing = CODE_SPACING.em), maxLines = 1, softWrap = false)
                    PairingTimer(text, remember(state) { derivedStateOf { state.value.pairingRemainingSeconds } })
                } else {
                    Message(text(R.string.remote_pair_closed_detail))
                    OutlinedButton(onClick = { scope.launch { controller.openPairing() } }, modifier = button) {
                        Text(text(R.string.remote_pair_refresh))
                    }
                }
            }
        }
    }
}

@Composable
private fun Message(value: String) {
    Text(value, Modifier.fillMaxWidth(), style = MaterialTheme.typography.bodyMedium, color = PlasmaColors.TextSecondary,
        textAlign = TextAlign.Center)
}

/** QR, the same address in words, then [pairing]: the code while it is open. */
@Composable
private fun Address(text: ProfileText, ready: PhoneSheetState.Ready, connected: RemoteDevice?,
                    pairing: @Composable ColumnScope.() -> Unit) {
    // The top inset puts the QR where the mockup search-phone has it under a one-line subtitle.
    Column(Modifier.fillMaxWidth().padding(top = PlasmaSpace.x2 + PlasmaSpace.x1 / 2),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(PlasmaSpace.x1 + PlasmaSpace.x1 / 2)) {
        PairingQr(phoneSearchUrl(ready.address, ready.pairing?.token), text(R.string.remote_search_qr_description))
        Spacer(Modifier.height(PlasmaSpace.x1))
        if (connected != null && ready.pairing == null) {
            Text(text(R.string.remote_connected_toast, connected.name), style = MaterialTheme.typography.titleMedium,
                textAlign = TextAlign.Center)
        } else {
            Message(text(if (ready.pairing != null) R.string.remote_pair_hint else R.string.remote_search_open))
        }
        Text(shownAddress(ready.address), style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold),
            maxLines = 1, softWrap = false)
        pairing()
    }
}
