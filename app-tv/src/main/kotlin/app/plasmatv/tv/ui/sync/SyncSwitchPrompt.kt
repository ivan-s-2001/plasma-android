package app.plasmatv.tv.ui.sync

import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import app.plasmatv.core.sync.SyncError
import app.plasmatv.core.sync.TransferProgress
import app.plasmatv.design.Button
import app.plasmatv.design.GhostButton
import app.plasmatv.design.OutlinedButton
import app.plasmatv.design.PlasmaColors
import app.plasmatv.design.PlasmaScrim
import app.plasmatv.design.PlasmaShape
import app.plasmatv.design.PlasmaSize
import app.plasmatv.design.PlasmaSpace
import app.plasmatv.design.RegisterModal
import app.plasmatv.tv.R
import app.plasmatv.tv.data.sync.CloudSyncController
import app.plasmatv.tv.data.sync.DatasetSwitchPrompt
import app.plasmatv.tv.data.sync.DebugSwitchScenario
import app.plasmatv.tv.data.sync.syncErrorReason
import app.plasmatv.tv.di.AppContainer
import app.plasmatv.tv.ui.profile.ProfileText
import app.plasmatv.tv.ui.profile.rememberProfileText
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

/**
 * Pure UI state adapter for [DatasetChoiceSheet] inside the mandatory dataset-switch modal.
 * Returns null only while [DatasetSignInRecovery] is awaiting user sign-in (before loading or error).
 */
internal data class SwitchModalSheetModel(
    val provider: ChoiceProvider,
    val choice: PendingChoice?,
    val busy: Boolean,
    val error: SyncError?,
    val serverOld: Boolean,
    val progress: TransferProgress?,
    val dismissible: Boolean,
    val showRetryWithChoice: Boolean,
    val focusRetry: Boolean,
    val showContinueOffline: Boolean,
)

internal fun switchModalSheetModel(
    state: DatasetSwitchPrompt.State,
    recovery: DataChoiceState.State?,
    routeProgress: TransferProgress?,
    debugProgress: TransferProgress? = null,
): SwitchModalSheetModel? {
    val question = state.question ?: return null
    val provider = switchChoiceProvider(question.route)
    if (state.needsSignIn) {
        val busy = (recovery?.busy == true) || state.busy
        val error = recovery?.error
        if (!busy && error == null) return null
        val progress = recovery?.progress ?: routeProgress ?: debugProgress
        val canContinue = state.offline || error in setOf(SyncError.OFFLINE, SyncError.TIMEOUT, SyncError.AUTHORIZATION)
        return SwitchModalSheetModel(
            provider = provider,
            choice = null,
            busy = busy,
            error = error,
            serverOld = false,
            progress = progress,
            dismissible = true,
            showRetryWithChoice = false,
            focusRetry = error != null && !busy,
            showContinueOffline = canContinue && !busy,
        )
    }
    val busy = state.busy
    return SwitchModalSheetModel(
        provider = provider,
        choice = PendingChoice(state.localDateMs, state.cloudDateMs) {},
        busy = busy,
        error = state.error,
        serverOld = state.serverOld,
        progress = routeProgress ?: debugProgress,
        dismissible = false,
        showRetryWithChoice = state.phase == DatasetSwitchPrompt.Phase.FAILED,
        focusRetry = state.phase == DatasetSwitchPrompt.Phase.FAILED,
        showContinueOffline = state.offline && !busy,
    )
}

/** Reuses [DataChoiceState] for post-login comparison in the mandatory modal (progress, error, retry, cancel). */
internal fun switchRecoveryDataChoice(
    scope: CoroutineScope,
    prompt: DatasetSwitchPrompt,
    question: DatasetSwitchPrompt.QuestionId,
    controller: CloudSyncController,
    progress: StateFlow<TransferProgress?> = controller.downloadProgress,
    connect: suspend () -> PendingChoice? = { controller.connectAutomatically()?.pending(controller) },
): DataChoiceState = DataChoiceState(
    scope = scope,
    connect = {
        prompt.beginLoading(question)
        var failure: SyncError? = null
        try {
            connect()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            failure = syncErrorReason(e)
            throw e
        } finally {
            prompt.endLoading(question, failure)
        }
    },
    linked = {},
    progress = progress,
    onCancel = {
        controller.cancelPostLoginConnect()
        controller.cancelSignIn()
        scope.launch { prompt.endLoading(question) }
    },
)

/**
 * 8b (owner decisions 2026-12-10, 2026-12-15): the mandatory dataset-switch question over any screen.
 * Uses the exact same [DatasetChoiceSheet] and [DataChoiceState] as Settings (aligned [Alignment.Center]
 * instead of [Alignment.CenterEnd]): connecting/counted progress («Загружаем данные N из M»), two-set
 * choice with dates and consequences, error and «Повторить». When re-authorization is required,
 * [DatasetSignInRecovery] runs first with `waitForNewGrant = true` and hands straight into [DatasetChoiceSheet].
 */
@Composable
internal fun DatasetSwitchModal(prompt: DatasetSwitchPrompt, scope: CoroutineScope, container: AppContainer) {
    val state = prompt.state.collectAsState().value
    val question = state.question ?: return
    val copy = rememberProfileText()
    val cloud = if (state.needsSignIn) when (question.route) {
        "google" -> container.googleSync to CloudService.GOOGLE_DRIVE
        "onedrive" -> container.oneDriveSync to CloudService.ONEDRIVE
        "yandex" -> container.yandexSync to CloudService.YANDEX_DISK
        else -> null
    } else null
    val emptyProgress = remember { MutableStateFlow<TransferProgress?>(null) }
    val routeProgressFlow = when (question.route) {
        "google" -> container.googleSync.downloadProgress
        "onedrive" -> container.oneDriveSync.downloadProgress
        "yandex" -> container.yandexSync.downloadProgress
        "plasma-sync" -> container.plasmaSync.downloadProgress
        else -> emptyProgress
    }
    val routeProgress by routeProgressFlow.collectAsState()
    val debugProgress by container.debugTransferProgress.collectAsState()

    var signingIn by remember(question, cloud) { mutableStateOf(false) }
    val recovery = remember(question, cloud) {
        cloud?.let { switchRecoveryDataChoice(scope, prompt, question, it.first) }
    }
    DisposableEffect(recovery) { onDispose { recovery?.dispose() } }
    val emptyRecovery = remember { MutableStateFlow(DataChoiceState.State()) }
    val recoveryState by (recovery?.state ?: emptyRecovery).collectAsState()

    val model = switchModalSheetModel(state, if (cloud != null) recoveryState else null, routeProgress, debugProgress)
    if (model == null && cloud != null) {
        RegisterModal()
        Dialog(onDismissRequest = { signingIn = false }, properties = DialogProperties(usePlatformDefaultWidth = false)) {
            val window = (LocalView.current.parent as? DialogWindowProvider)?.window
            SideEffect {
                window?.setWindowAnimations(0)
                window?.setDimAmount(0f)
            }
            Box(Modifier.fillMaxSize().background(PlasmaColors.Bg.copy(alpha = PlasmaScrim.DialogDim)),
                contentAlignment = Alignment.Center) {
                val shape = RoundedCornerShape(PlasmaShape.Lg)
                Column(Modifier.width(PlasmaSize.Dialog).background(PlasmaColors.Surface1, shape)
                    .border(PlasmaSize.FocusWidth / 2, PlasmaColors.Surface3, shape).padding(PlasmaSpace.x6),
                    verticalArrangement = Arrangement.spacedBy(PlasmaSpace.x2)) {
                    key(question.route) {
                        DatasetSignInRecovery(
                            controller = cloud.first,
                            service = cloud.second,
                            scope = scope,
                            copy = copy,
                            signingIn = signingIn,
                            setSigningIn = { signingIn = it },
                            recoveryError = state.recoveryError,
                            showContinueOffline = state.recoveryError != null || state.offline,
                            onContinueOffline = {
                                scope.launch { prompt.dispatch(DatasetSwitchPrompt.Action.ContinueOffline(question)) }
                            },
                            onSignedIn = { recovery?.compare() },
                        )
                    }
                }
            }
        }
        return
    }
    val sheet = model ?: return
    val subtitleOverride = if (sheet.choice != null && state.titles.size > 1) {
        val names = state.titles.mapIndexed { index, title ->
            state.routes.getOrNull(index)?.let(::switchTitleRes)?.let { copy(it) } ?: title
        }.joinToString(" · ")
        "$names\n${copy(sheet.provider.hint)}"
    } else null
    DatasetChoiceSheet(
        provider = sheet.provider,
        choice = sheet.choice,
        busy = sheet.busy,
        error = sheet.error?.let { err ->
            if (cloud != null) copy(cloudSyncErrorRes(err, cloud.second))
            else copy(if (sheet.serverOld) R.string.sync_switch_server_old else R.string.sync_switch_error)
        },
        progress = sheet.progress,
        onChoose = { useCloud -> scope.launch { prompt.dispatch(DatasetSwitchPrompt.Action.Choose(question, useCloud)) } },
        onRetry = {
            if (cloud != null) recovery?.compare()
            else scope.launch { prompt.dispatch(DatasetSwitchPrompt.Action.Retry(question)) }
        },
        onDismiss = if (sheet.dismissible) {
            {
                signingIn = false
                recovery?.cancel()
            }
        } else null,
        alignment = Alignment.Center,
        subtitleOverride = subtitleOverride,
        showRetryWithChoice = sheet.showRetryWithChoice,
        focusRetry = sheet.focusRetry,
        extraActionLabel = copy(R.string.sync_switch_continue).takeIf { sheet.showContinueOffline },
        onExtraAction = {
            recovery?.cancel()
            scope.launch { prompt.dispatch(DatasetSwitchPrompt.Action.ContinueOffline(question)) }
        },
    )
}

@Composable
private fun DatasetSignInRecovery(
    controller: CloudSyncController,
    service: CloudService,
    scope: CoroutineScope,
    copy: ProfileText,
    signingIn: Boolean,
    setSigningIn: (Boolean) -> Unit,
    recoveryError: SyncError?,
    showContinueOffline: Boolean,
    onContinueOffline: () -> Unit,
    onSignedIn: () -> Unit,
) {
    val focus = remember { FocusRequester() }
    var disconnecting by remember { mutableStateOf(false) }
    var disconnectFailed by remember { mutableStateOf(false) }
    Text(copy(service.reauth), style = MaterialTheme.typography.titleLarge)
    recoveryError?.let {
        Text(copy(cloudSyncErrorRes(it, service)), style = MaterialTheme.typography.bodyMedium, color = PlasmaColors.Danger)
    }
    if (signingIn) {
        CloudAuthorizationPanel(controller, service, waitForNewGrant = true) {
            onSignedIn()
        }
        GhostButton(onClick = { setSigningIn(false) }, modifier = Modifier.fillMaxWidth().focusRequester(focus)) {
            Text(copy(R.string.settings_cancel))
        }
    } else {
        Button(onClick = {
            setSigningIn(true)
            controller.beginReauthentication()
        }, modifier = Modifier.fillMaxWidth().focusRequester(focus), enabled = !disconnecting) {
            Text(copy(R.string.sync_switch_sign_in))
        }
    }
    OutlinedButton(onClick = {
        disconnecting = true
        disconnectFailed = false
        scope.launch {
            try {
                controller.signOut()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                disconnectFailed = true
            } finally {
                disconnecting = false
            }
        }
    }, modifier = Modifier.fillMaxWidth(), enabled = !disconnecting) {
        Text(copy(R.string.sync_switch_disconnect))
    }
    if (showContinueOffline && !signingIn && !disconnecting) {
        GhostButton(onClick = onContinueOffline, modifier = Modifier.fillMaxWidth()) {
            Text(copy(R.string.sync_switch_continue))
        }
    }
    if (disconnectFailed) Text(copy(R.string.sync_switch_disconnect_failed), color = PlasmaColors.Danger)
    LaunchedEffect(signingIn) {
        recoveryFocusTarget(signingIn, loadingAfterSignIn = false)
        withFrameNanos { }
        runCatching { focus.requestFocus() }
    }
}

/**
 * The root-level host of the 8b question (owner decision 2026-12-10): placed in [app.plasmatv.tv.ui.PlasmaShell],
 * over any screen. It feeds [DatasetSwitchPrompt] from the watcher's waiting clouds, the player
 * (shown only after it exits — playback is never interrupted) and the settings sheet (the modal
 * does not duplicate a question the sheet already asks). Onboarding lives outside the shell: a
 * pending question waits for it and shows as soon as the shell appears. The state is durable — the
 * route stays paused — so a killed process asks again at the next launch.
 */
@Composable
internal fun SyncSwitchPromptHost(container: AppContainer, playerOnScreen: Boolean) {
    val prompt = container.datasetSwitchPrompt
    val waiting by container.switchWatcher.waiting.collectAsState()
    val online by container.syncConnections.networkAvailable.collectAsState(initial = true)
    val sheetOpen by container.dataChoiceSheetSuppression.open.collectAsState(initial = false)
    val scope = rememberCoroutineScope()
    // Debug-only (SYNC-EMU): the scenario replaces a real cloud wait; answered, it leaves the debug
    // preferences, so the next launch does not ask again. The flow stays null in release.
    val scenario by container.debugSwitchScenario.collectAsState()
    val debugPlayer by container.debugPlayerOnScreen.collectAsState()
    val context = LocalContext.current
    val copy = rememberProfileText()
    val injected = remember(scenario, copy) {
        scenario?.let { injection ->
            DebugSwitchScenario.waitings(injection.spec, mapOf(
                "gd" to copy(CloudService.GOOGLE_DRIVE.label),
                "od" to copy(CloudService.ONEDRIVE.label),
                "yd" to copy(CloudService.YANDEX_DISK.label),
                "plasma" to copy(R.string.sync_plasma_name),
            )) {
                context.getSharedPreferences(DebugSwitchScenario.PREFS, Context.MODE_PRIVATE).edit().remove(DebugSwitchScenario.PREF_KEY).apply()
            }
        }.orEmpty()
    }
    val overPlayer = playerOnScreen || debugPlayer
    LaunchedEffect(waiting, overPlayer, sheetOpen, online, injected) {
        prompt.update(waiting + injected, overPlayer || sheetOpen, online)
        if (scenario?.spec?.failure == DebugSwitchScenario.Failure.AUTH_LOADING) {
            prompt.state.value.question?.let { prompt.beginLoading(it) }
        } else if (scenario?.spec?.failure == DebugSwitchScenario.Failure.AUTH_ERROR) {
            prompt.state.value.question?.let { prompt.endLoading(it, SyncError.AUTHORIZATION) }
        }
    }
    val state by prompt.state.collectAsState()
    if (!overPlayer && !sheetOpen && state.phase != DatasetSwitchPrompt.Phase.HIDDEN) {
        DatasetSwitchModal(prompt, scope, container)
    }
}
