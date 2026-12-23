package app.plasmatv.tv.ui.sync

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.tv.material3.LocalContentColor
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import app.plasmatv.design.*
import app.plasmatv.tv.R
import app.plasmatv.tv.data.sync.PlasmaSyncDevice
import app.plasmatv.tv.ui.profile.InputField
import app.plasmatv.tv.ui.profile.OnboardingInputDialog
import app.plasmatv.tv.ui.profile.ProfileText
import app.plasmatv.tv.ui.profile.rememberProfileText
import app.plasmatv.tv.ui.settings.SyncDisconnectDialog
import app.plasmatv.tv.ui.settings.wrappableName

/** The exchange of the linked route, as the connected panel shows it. */
internal data class PlasmaRoute(
    val enabled: Boolean = false,
    val switchRejected: Boolean = false,
    val needsChoice: Boolean = false,
    val running: Boolean = false,
    val lastSuccessMs: Long? = null,
    val problem: PlasmaProblem? = null,
    val retryComparison: Boolean = false,
)

private enum class PlasmaEditor { ADDRESS, PASSWORD, DEVICE_NAME }

/**
 * Right panel of Plasma Sync (18-design-system 8.12, `settings-sync-server*.html`), the same in Settings and
 * onboarding. [reauth]: the server revoked this TV.
 */
@Composable
internal fun PlasmaSyncPanel(actions: PlasmaSyncActions, route: PlasmaRoute, reauth: Boolean, onClose: () -> Unit) {
    val scope = rememberCoroutineScope()
    val close by rememberUpdatedState(onClose)
    val flow = remember(actions) { PlasmaSyncFlow(scope, actions) { close() } }
    DisposableEffect(flow) {
        flow.open(reauth)
        onDispose { flow.dispose() }
    }
    val state by flow.state.collectAsState()
    val downloadProgress by actions.downloadProgress.collectAsState()
    LaunchedEffect(reauth, state.step) { if (reauth) flow.serverRevoked() }
    val copy = rememberProfileText()
    var editor by remember { mutableStateOf<PlasmaEditor?>(null) }
    var revoking by remember { mutableStateOf<PlasmaSyncDevice?>(null) }
    var disconnecting by remember { mutableStateOf(false) }
    val requesters = remember { mutableMapOf<PlasmaFocus, FocusRequester>() }
    fun requester(target: PlasmaFocus) = requesters.getOrPut(target) { FocusRequester() }

    LaunchedEffect(state.focusRevision, state.step) {
        // The row may appear a frame later (a new step, a reloaded list).
        repeat(FOCUS_ATTEMPTS) {
            withFrameNanos { }
            if (runCatching { requester(state.focus).requestFocus() }.getOrDefault(false)) return@LaunchedEffect
        }
    }

    when (state.step) {
        PlasmaStep.CHOICE -> DatasetChoiceSheet(ChoiceProvider.PLASMA_SYNC, state.choice, state.busy,
            when {
                state.switchRejected -> copy(R.string.sync_switch_server_old)
                state.staleChoice -> copy(R.string.profile_onb_error_stale)
                else -> state.problem?.let { problemText(copy, it, state) }
            },
            progress = downloadProgress,
            onChoose = flow::choose, onRetry = flow::enable, onDismiss = flow::back)
        PlasmaStep.SIGN_OUT -> OptionSheet(copy(R.string.sync_plasma_sign_out_title), flow::back,
            closeLabel = copy(R.string.profile_cancel), focusClose = true) {
            Text(copy(R.string.sync_plasma_sign_out_text), style = MaterialTheme.typography.bodyLarge,
                color = PlasmaColors.TextSecondary)
            OutlinedButton(onClick = flow::signOut, enabled = !state.busy) { Text(copy(R.string.sync_plasma_sign_out_confirm)) }
            Footnote(copy(R.string.sync_plasma_sign_out_footnote))
            state.problem?.let { Text(problemText(copy, it, state), color = PlasmaColors.Danger) }
        }
        else -> OptionSheet(copy(R.string.sync_plasma_name), flow::back,
            subtitle = when (state.step) {
                PlasmaStep.SELECT -> copy(R.string.sync_plasma_select_hint)
                PlasmaStep.LOGIN -> state.serverName?.let(::wrappableName)
                PlasmaStep.CONNECTED -> listOfNotNull(state.serverName?.let(::wrappableName), listOfNotNull(
                    displayAddress(state.address).takeIf(String::isNotEmpty),
                    copy(R.string.sync_plasma_unencrypted_inline).takeIf { state.address.startsWith("http://") },
                ).joinToString(" · ").takeIf(String::isNotEmpty)).joinToString("\n")
                else -> null
            },
            closeLabel = copy(R.string.profile_cancel).takeIf { state.step == PlasmaStep.SELECT || state.step == PlasmaStep.LOADING },
            bodySpacing = PlasmaSpace.SheetGap,
            headerGap = PlasmaSpace.x2,
            secondaryClose = true,
            initialFocus = requester(state.focus),
            actions = if (state.step != PlasmaStep.LOGIN) null else {
                {
                    Button(flow::connect, Modifier.focusRequester(requester(PlasmaFocus.Connect)), enabled = state.connectEnabled) {
                        Text(copy(R.string.sync_plasma_connect))
                    }
                    OutlinedButton({ flow.check() }, Modifier.focusRequester(requester(PlasmaFocus.Check)),
                        enabled = state.checkEnabled) { Text(copy(R.string.sync_plasma_check)) }
                }
            }) {
            when (state.step) {
                PlasmaStep.SELECT -> ServerList(state, copy, flow, ::requester) { editor = PlasmaEditor.ADDRESS }
                PlasmaStep.LOGIN -> SignInRows(state, copy, flow, ::requester) { editor = it }
                PlasmaStep.CONNECTED -> ConnectedRows(state, route, copy, flow, ::requester,
                    revoke = { revoking = it }, disconnect = { disconnecting = true })
                else -> Unit
            }
        }
    }

    when (editor) {
        PlasmaEditor.ADDRESS -> {
            val label = copy(R.string.sync_plasma_address)
            OnboardingInputDialog(label, listOf(InputField(label, flow.knownAddress())), {
                editor = null
                flow.returnTo(if (state.step == PlasmaStep.SELECT) PlasmaFocus.Manual else PlasmaFocus.Address)
            }, validate = { if (plasmaAddress(it.single()) == null) copy(R.string.sync_plasma_address_invalid) else null }) {
                editor = null
                flow.enterAddress(it.single())
            }
        }
        // Never prefilled: the stored value is not shown again, not even masked.
        PlasmaEditor.PASSWORD -> {
            val label = copy(R.string.sync_plasma_password)
            OnboardingInputDialog(label, listOf(InputField(label, "", secret = true)), {
                editor = null
                flow.returnTo(PlasmaFocus.Password)
            }) {
                editor = null
                flow.setPassword(it.single())
            }
        }
        PlasmaEditor.DEVICE_NAME -> {
            val label = copy(R.string.sync_plasma_device_name)
            OnboardingInputDialog(label, listOf(InputField(label, state.deviceName,
                keyboard = androidx.compose.ui.text.input.KeyboardType.Text)), {
                editor = null
                flow.returnTo(PlasmaFocus.DeviceName)
            }) {
                editor = null
                flow.setDeviceName(it.single())
            }
        }
        null -> Unit
    }
    revoking?.let { device ->
        DangerDialog(copy(R.string.sync_plasma_revoke_title, wrappableName(device.name)), copy(R.string.sync_plasma_revoke_body),
            copy(R.string.sync_plasma_revoke), copy(R.string.sync_disconnect_cancel),
            onCancel = { revoking = null; flow.returnTo(PlasmaFocus.Device(device.id)) },
            onConfirm = {
                if (revoking != null) {
                    revoking = null
                    flow.returnTo(PlasmaFocus.Device(device.id))
                    flow.revoke(device)
                }
            })
    }
    if (disconnecting) SyncDisconnectDialog(copy(R.string.sync_plasma_name),
        onCancel = { disconnecting = false; flow.returnTo(PlasmaFocus.Disconnect) },
        onConfirm = {
            if (disconnecting) {
                disconnecting = false
                flow.returnTo(PlasmaFocus.Disconnect)
                flow.pause()
            }
        },
        body = R.string.sync_plasma_disconnect_body)
}

@Composable
private fun ServerList(state: PlasmaUiState, copy: ProfileText, flow: PlasmaSyncFlow,
                       requester: (PlasmaFocus) -> FocusRequester, manual: () -> Unit) {
    val servers = state.servers
    // Keys keep the focused row in place while results arrive above it.
    key("note") {
        when {
            servers == null -> StatusNote(PlasmaIcon.Sync, copy(R.string.sync_plasma_searching),
                copy(R.string.sync_plasma_searching_hint), PlasmaColors.Plasma)
            servers.isEmpty() -> StatusNote(PlasmaIcon.Server, copy(R.string.sync_plasma_none),
                copy(R.string.sync_plasma_none_hint), PlasmaColors.TextSecondary)
            else -> Column(verticalArrangement = Arrangement.spacedBy(PlasmaSpace.SheetGap)) {
                SheetLabel(copy(R.string.sync_plasma_found))
                servers.forEach { server ->
                    key(server.url) {
                        ProviderRow(PlasmaIcon.Server, wrappableName(server.name),
                            listOfNotNull(displayAddress(server.url), server.version).joinToString(" · "), null, null,
                            { flow.choose(server) },
                            Modifier.focusRequester(requester(PlasmaFocus.Server(server.url))),
                            inSheet = true, titleMaxLines = Int.MAX_VALUE)
                    }
                }
                SheetLabel(copy(R.string.sync_plasma_other))
            }
        }
    }
    key("manual") {
        SettingRow(copy(R.string.sync_plasma_manual), copy(R.string.sync_plasma_manual_hint), manual,
            Modifier.focusRequester(requester(PlasmaFocus.Manual)))
    }
    if (servers != null) key("again") { SettingRow(copy(R.string.sync_plasma_search_again), null, flow::startSearch, trailing = {}) }
}

@Composable
private fun SignInRows(state: PlasmaUiState, copy: ProfileText, flow: PlasmaSyncFlow,
                       requester: (PlasmaFocus) -> FocusRequester,
                       edit: (PlasmaEditor) -> Unit) {
    val idle = state.check != PlasmaCheck.Connecting
    SettingRow(copy(R.string.sync_plasma_address), state.address.trimEnd('/'), { edit(PlasmaEditor.ADDRESS) },
        Modifier.focusRequester(requester(PlasmaFocus.Address)), enabled = idle, valueMaxLines = Int.MAX_VALUE)
    if (state.address.startsWith("http://") && state.check != PlasmaCheck.Failed(PlasmaProblem.HTTPS_REQUIRED))
        Text(copy(R.string.sync_plasma_unencrypted), style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
            color = PlasmaColors.Warning, modifier = Modifier.padding(horizontal = PlasmaSpace.x2))
    // Dots of a fixed length: not even the length of the password is shown.
    val password = if (!state.password.isEmpty) PASSWORD_DOTS else copy(when (state.passwordNote) {
        PasswordNote.EMPTY -> R.string.sync_plasma_password_empty
        PasswordNote.REJECTED -> R.string.sync_plasma_password_rejected
        PasswordNote.NOT_SENT -> R.string.sync_plasma_password_not_sent
    })
    SettingRow(copy(R.string.sync_plasma_password), password + "\n" + copy(R.string.sync_plasma_password_phone),
        { edit(PlasmaEditor.PASSWORD) }, Modifier.focusRequester(requester(PlasmaFocus.Password)), enabled = idle,
        valueMaxLines = Int.MAX_VALUE)
    SettingRow(copy(R.string.sync_plasma_device_name), state.deviceName, { edit(PlasmaEditor.DEVICE_NAME) },
        // Down from the last row goes to the primary button, not to whichever is geometrically nearest.
        Modifier.focusRequester(requester(PlasmaFocus.DeviceName))
            .focusProperties { down = requester(if (state.revoked) PlasmaFocus.SignOut else PlasmaFocus.Connect) },
        enabled = idle, valueMaxLines = Int.MAX_VALUE)
    when (val check = state.check) {
        PlasmaCheck.None -> Unit
        PlasmaCheck.Checking -> StatusNote(PlasmaIcon.Sync, copy(R.string.sync_plasma_checking), null, PlasmaColors.Plasma)
        PlasmaCheck.Connecting -> StatusNote(PlasmaIcon.Sync, copy(R.string.sync_plasma_connecting),
            copy(R.string.sync_plasma_connecting_hint), PlasmaColors.Plasma)
        is PlasmaCheck.Reachable -> StatusNote(PlasmaIcon.Check, copy(R.string.sync_plasma_reachable),
            copy(R.string.sync_plasma_reachable_version, check.version), PlasmaColors.Success)
        is PlasmaCheck.Failed -> ProblemNote(check.problem, state, copy)
    }
    // A revoked TV has no connected panel: this is its only way to drop «Нужен вход» without signing in.
    if (state.revoked) SettingRow(copy(R.string.sync_plasma_sign_out), copy(R.string.sync_plasma_sign_out_hint), flow::askSignOut,
        Modifier.focusRequester(requester(PlasmaFocus.SignOut))
            .focusProperties { down = requester(PlasmaFocus.Connect) }, enabled = idle)
}

/** Blocks of the connected panel, top to bottom. */
internal enum class ConnectedBlock { PRIMARY, PROBLEM, DISCONNECT, SIGN_OUT, DEVICES }

/**
 * The order of the connected panel (ДС 8.12): every action stands above the list of devices, so the place of an action never
 * depends on the number of devices or the length of their names; the list is the last block and may grow downwards (the panel scrolls).
 */
internal fun connectedBlocks(enabled: Boolean, problem: Boolean): List<ConnectedBlock> = buildList {
    add(ConnectedBlock.PRIMARY)
    if (problem) add(ConnectedBlock.PROBLEM)
    if (enabled) add(ConnectedBlock.DISCONNECT)
    add(ConnectedBlock.SIGN_OUT)
    add(ConnectedBlock.DEVICES)
}

@Composable
private fun ConnectedRows(state: PlasmaUiState, route: PlasmaRoute, copy: ProfileText, flow: PlasmaSyncFlow,
                          requester: (PlasmaFocus) -> FocusRequester, revoke: (PlasmaSyncDevice) -> Unit,
                          disconnect: () -> Unit) {
    val rejected = route.switchRejected || state.switchRejected
    val problem = state.problem ?: route.problem
    connectedBlocks(route.enabled, rejected || problem != null).forEach { block ->
        when (block) {
            ConnectedBlock.PRIMARY -> {
                val primary = Modifier.focusRequester(requester(PlasmaFocus.Primary))
                when {
                    rejected || route.retryComparison -> SettingRow(copy(R.string.sync_retry), null, flow::enable, primary, enabled = !state.busy)
                    route.needsChoice -> SettingRow(copy(R.string.sync_plasma_choose), copy(R.string.sync_plasma_choose_hint),
                        flow::enable, primary, enabled = !state.busy)
                    !route.enabled -> SettingRow(copy(R.string.sync_plasma_enable), null, flow::enable, primary, enabled = !state.busy)
                    else -> SettingRow(copy(R.string.sync_plasma_sync_now),
                        route.lastSuccessMs?.let { copy(R.string.sync_plasma_last_exchange, relativeSyncDate(copy, it)) }
                            ?: copy(R.string.sync_plasma_never),
                        flow::syncNow, primary, enabled = !route.running && !state.busy, trailing = {})
                }
            }
            ConnectedBlock.PROBLEM -> if (rejected) {
                Text(copy(R.string.sync_switch_server_old), style = MaterialTheme.typography.bodyMedium, color = PlasmaColors.Warning)
            } else {
                problem?.let { ProblemNote(it, state, copy) }
            }
            ConnectedBlock.DISCONNECT -> SettingRow(copy(R.string.sync_plasma_disconnect), copy(R.string.sync_plasma_disconnect_hint),
                disconnect, Modifier.focusRequester(requester(PlasmaFocus.Disconnect)), enabled = !state.busy)
            ConnectedBlock.SIGN_OUT -> SettingRow(copy(R.string.sync_plasma_sign_out), copy(R.string.sync_plasma_sign_out_hint), flow::askSignOut,
                Modifier.focusRequester(requester(PlasmaFocus.SignOut)), enabled = !state.busy)
            ConnectedBlock.DEVICES -> DevicesArea(state, copy, requester, revoke)
        }
    }
}

/** Rows of skeleton while the list of devices is asked for: this TV and one more, the usual small household. */
private const val DEVICES_SKELETON_ROWS = 2

/**
 * The devices of the account (A59-P1-FIX 4). The last block of the panel, under every action: a skeleton while the list is
 * asked for, then the rows, which grow the panel downwards and move nothing above them (the panel scrolls).
 */
@Composable
private fun DevicesArea(state: PlasmaUiState, copy: ProfileText, requester: (PlasmaFocus) -> FocusRequester,
                        revoke: (PlasmaSyncDevice) -> Unit) {
    val devices = state.devices
    val problem = state.devicesProblem
    when {
        problem != null -> ProblemNote(problem, state, copy)
        devices == null -> Column(verticalArrangement = Arrangement.spacedBy(PlasmaSpace.SheetGap)) {
            SheetLabel("\u00A0")
            SkeletonList(rows = DEVICES_SKELETON_ROWS, rowHeight = PlasmaSize.DeviceRowReserve, spacing = PlasmaSpace.SheetGap)
        }
        devices.isNotEmpty() -> Column(verticalArrangement = Arrangement.spacedBy(PlasmaSpace.SheetGap)) {
            SheetLabel(copy(R.string.sync_plasma_devices, devices.size))
            // This TV first: it is the reference point of the list and has no action.
            devices.sortedByDescending { it.current }.forEach { device ->
                key(device.id) {
                    if (device.current) Column(Modifier.fillMaxWidth().heightIn(min = PlasmaSize.SettingRow)
                        .padding(horizontal = PlasmaSpace.x4, vertical = PlasmaSpace.x2).semantics(mergeDescendants = true) {},
                        verticalArrangement = Arrangement.Center) {
                        Text(wrappableName(device.name), style = MaterialTheme.typography.titleMedium)
                        Text(copy(R.string.sync_plasma_this_tv), style = MaterialTheme.typography.bodyMedium,
                            color = PlasmaColors.TextSecondary)
                    } else SettingRow(wrappableName(device.name),
                        device.lastSeenMs?.let { copy(R.string.sync_plasma_seen, relativeSyncDate(copy, it)) }
                            ?: copy(R.string.sync_plasma_never_seen),
                        { revoke(device) }, Modifier.focusRequester(requester(PlasmaFocus.Device(device.id))),
                        enabled = !state.busy, trailing = {
                            val focused = LocalContentColor.current == PlasmaColors.OnFocus
                            Text(copy(R.string.sync_plasma_revoke),
                                style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                                color = if (focused) PlasmaColors.OnFocus else PlasmaColors.Danger)
                        })
                }
            }
        }
    }
}

@Composable
private fun ProblemNote(problem: PlasmaProblem, state: PlasmaUiState, copy: ProfileText) {
    val (icon, tint) = when (problem) {
        PlasmaProblem.PASSWORD -> PlasmaIcon.SearchKey to PlasmaColors.Danger
        PlasmaProblem.HTTPS_REQUIRED -> PlasmaIcon.Block to PlasmaColors.Danger
        PlasmaProblem.RATE_LIMIT -> PlasmaIcon.SearchSlow to PlasmaColors.Warning
        PlasmaProblem.UPDATE_REQUIRED -> PlasmaIcon.Sync to PlasmaColors.Warning
        PlasmaProblem.REVOKED -> PlasmaIcon.SearchKey to PlasmaColors.Warning
        else -> PlasmaIcon.Close to PlasmaColors.Danger
    }
    StatusNote(icon, copy(problemTitle(problem)), problemHint(copy, problem, state), tint)
}

private fun problemTitle(problem: PlasmaProblem) = when (problem) {
    PlasmaProblem.PASSWORD -> R.string.sync_plasma_wrong_password
    PlasmaProblem.OFFLINE -> R.string.sync_plasma_offline
    PlasmaProblem.HTTPS_REQUIRED -> R.string.sync_plasma_https
    PlasmaProblem.RATE_LIMIT -> R.string.sync_plasma_limit
    PlasmaProblem.UPDATE_REQUIRED -> R.string.sync_plasma_update
    PlasmaProblem.NOT_PLASMA -> R.string.sync_plasma_not_plasma
    PlasmaProblem.SERVER_FULL -> R.string.sync_plasma_full
    PlasmaProblem.REVOKED -> R.string.sync_plasma_revoked
    PlasmaProblem.OTHER -> R.string.sync_plasma_failed
}

private fun problemHint(copy: ProfileText, problem: PlasmaProblem, state: PlasmaUiState): String = when (problem) {
    PlasmaProblem.PASSWORD -> copy(R.string.sync_plasma_wrong_password_hint)
    PlasmaProblem.OFFLINE -> copy(R.string.sync_plasma_offline_hint)
    PlasmaProblem.HTTPS_REQUIRED -> copy(R.string.sync_plasma_https_hint)
    PlasmaProblem.RATE_LIMIT -> copy(R.string.sync_plasma_limit_hint, countdownText(state.retrySeconds))
    PlasmaProblem.UPDATE_REQUIRED -> copy(R.string.sync_plasma_update_hint)
    PlasmaProblem.NOT_PLASMA -> copy(R.string.sync_plasma_not_plasma_hint)
    PlasmaProblem.SERVER_FULL -> copy(R.string.sync_plasma_full_hint)
    PlasmaProblem.REVOKED -> copy(R.string.sync_plasma_revoked_hint)
    PlasmaProblem.OTHER -> copy(R.string.sync_plasma_failed_hint)
}

private fun problemText(copy: ProfileText, problem: PlasmaProblem, state: PlasmaUiState): String =
    copy(problemTitle(problem)) + ". " + problemHint(copy, problem, state)

/** `4:32`; hours only when the server asks for that long. */
internal fun countdownText(seconds: Long): String {
    val hours = seconds / 3600
    val tail = "%02d".format(seconds % 60)
    return if (hours > 0) "$hours:%02d:$tail".format(seconds % 3600 / 60) else "${seconds / 60}:$tail"
}

private const val PASSWORD_DOTS = "••••••••••"
private const val FOCUS_ATTEMPTS = 5
