package app.plasmatv.tv.ui.settings

import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import app.plasmatv.providers.sync.objectstore.ProviderAuthPhase
import app.plasmatv.core.sync.MigrationState
import app.plasmatv.core.sync.ProviderPhase
import app.plasmatv.core.sync.ProviderStatus
import app.plasmatv.core.sync.SyncError
import app.plasmatv.design.Button
import app.plasmatv.design.Footnote
import app.plasmatv.design.OptionSheet
import app.plasmatv.design.OutlinedButton
import app.plasmatv.design.PlasmaColors
import app.plasmatv.design.PlasmaIcon
import app.plasmatv.design.SettingRow
import app.plasmatv.design.SettingsPage
import app.plasmatv.design.StatusCard
import app.plasmatv.design.StatusLevel
import app.plasmatv.design.ProviderRow
import app.plasmatv.design.PlasmaIconImage
import app.plasmatv.design.PlasmaSpace
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.width
import app.plasmatv.providers.sync.plasmasync.PlasmaSyncAuthState
import app.plasmatv.tv.R
import app.plasmatv.tv.data.AppSettings
import app.plasmatv.tv.data.plasmaServer
import app.plasmatv.tv.di.AppContainer
import app.plasmatv.tv.ui.profile.rememberProfileText
import app.plasmatv.tv.ui.sync.AppPlasmaSyncActions
import app.plasmatv.tv.ui.sync.CloudDataChoiceSheet
import app.plasmatv.tv.ui.sync.CloudAuthorizationPanel
import app.plasmatv.tv.ui.sync.DatasetChoiceSheet
import app.plasmatv.tv.ui.sync.PendingChoice
import app.plasmatv.tv.ui.sync.SyncSheetHost
import app.plasmatv.tv.ui.sync.cloudDataChoice
import app.plasmatv.tv.ui.sync.rememberCloudCardState
import app.plasmatv.tv.ui.sync.CloudService
import app.plasmatv.tv.data.sync.CloudSyncController
import app.plasmatv.tv.data.sync.needsDatasetChoice
import app.plasmatv.tv.ui.profile.UiText
import app.plasmatv.tv.ui.profile.ProfileText
import app.plasmatv.providers.sync.objectstore.ProviderAuthState
import app.plasmatv.tv.ui.sync.DebugCloudView
import app.plasmatv.tv.ui.sync.DebugPlasmaActions
import app.plasmatv.tv.ui.sync.DebugProviderState
import app.plasmatv.tv.ui.sync.DebugSyncFixture
import app.plasmatv.tv.ui.sync.PlasmaProblem
import app.plasmatv.tv.ui.sync.PlasmaSyncPanel
import app.plasmatv.tv.ui.sync.PlasmaSyncStatus
import app.plasmatv.tv.ui.sync.displayAddress
import app.plasmatv.tv.ui.sync.relativeSyncDate
import app.plasmatv.tv.ui.sync.rememberPlasmaSyncStatus

private enum class SyncSheet { ADD, CLOUD, SIGN_IN, DATA, SIGN_OUT, PLASMA }

/** Where the focus returns after a sheet: the provider's row, or «Добавить провайдера» while it has none. */
private enum class SyncAnchor { CLOUD, PLASMA, ADD }

/** What the status card and the provider row say about one connected provider (8.12). */
internal data class ProviderSummary(val level: StatusLevel, val title: String, val detail: String?,
                                    val rowLevel: StatusLevel, val rowStatus: String)


/** One cloud storage as this screen sees it. */
private class CloudState(
    val service: CloudService,
    val controller: CloudSyncController,
    val auth: ProviderAuthState,
    val enabled: Boolean,
    val setupError: SyncError?,
    val needsChoice: Boolean,
    val needsSignIn: Boolean,
    val running: Boolean,
    val ago: String?,
    val summary: ProviderSummary,
) {
    val authorized get() = auth.phase == ProviderAuthPhase.AUTHORIZED
    val linked get() = authorized || enabled || needsSignIn
}

internal fun cloudNeedsSignIn(auth: ProviderAuthPhase, error: SyncError?, status: ProviderStatus?): Boolean =
    auth == ProviderAuthPhase.REAUTH_REQUIRED || error == SyncError.AUTHORIZATION ||
        (error == null && status?.phase == ProviderPhase.PAUSED && status.error == SyncError.AUTHORIZATION)

@Composable
private fun rememberCloudState(service: CloudService, controller: CloudSyncController, copy: ProfileText,
                               fixture: DebugCloudView? = null): CloudState {
    // Debug-only (SYNC-EMU): a fixture replaces the controller's flows; everything below is production mapping.
    // A48: the collection itself is shared with onboarding — one rememberCloudCardState, the fixture only overlays.
    val card = rememberCloudCardState(controller)
    val auth = fixture?.auth ?: card.auth
    val enabled = fixture?.enabled ?: card.enabled
    val status = fixture?.status?.let { it[controller.providerId] } ?: card.status
    val setupError = if (fixture != null) fixture.error else card.setupError
    // SYNC-MULTI шаг 2: пока другой набор переносится в это хранилище, карточка говорит «Обновляем
    // данные…» или «Не удалось обновить» — вместо вопроса о данных; повтор — «Синхронизировать сейчас».
    val migration = if (fixture != null) fixture.migration else card.migration
    val syncFailure = status?.error
    val needsSignIn = cloudNeedsSignIn(auth.phase, setupError, status)
    val needsChoice = needsDatasetChoice(setupError, status)
    val running = status?.phase == ProviderPhase.RUNNING
    val ago = status?.lastSuccessMs?.let { relativeSyncDate(copy, it) }
    val (level, title, detail) = when {
        needsSignIn -> Triple(StatusLevel.Warning, copy(service.reauth), copy(service.signInAgain))
        migration == MigrationState.PENDING -> Triple(StatusLevel.Busy, copy(R.string.sync_migrating), null)
        migration == MigrationState.FAILED -> Triple(StatusLevel.Warning, copy(R.string.sync_migration_failed), copy(R.string.sync_migration_failed_hint))
        needsChoice -> Triple(StatusLevel.Warning, copy(R.string.sync_settings_choose_title), copy(R.string.sync_settings_both, copy(service.within)))
        setupError != null -> Triple(StatusLevel.Warning, syncError(copy, setupError, service), null)
        !enabled -> Triple(StatusLevel.Neutral, copy(R.string.sync_settings_off), copy(R.string.sync_settings_retained, copy(service.within)))
        running -> Triple(StatusLevel.Busy, copy(R.string.sync_settings_syncing), copy(R.string.sync_settings_data))
        status?.phase == ProviderPhase.WAITING_NETWORK -> Triple(StatusLevel.Warning, copy(R.string.sync_settings_no_internet), copy(R.string.sync_settings_queued))
        syncFailure != null -> Triple(StatusLevel.Warning, syncError(copy, syncFailure, service,
            retryAutomatically = status.phase == ProviderPhase.WAITING_RETRY), ago?.let { copy(R.string.sync_settings_last, it) })
        ago != null -> Triple(StatusLevel.Ok, copy(R.string.sync_settings_up_to_date), listOf(ago, copy(R.string.sync_settings_data)).joinToString(" · "))
        else -> Triple(StatusLevel.Busy, copy(R.string.sync_settings_connected_title), copy(R.string.sync_settings_data))
    }
    val (rowLevel, rowStatus) = when {
        needsSignIn -> StatusLevel.Warning to copy(R.string.sync_sign_in_needed)
        migration == MigrationState.PENDING -> StatusLevel.Busy to copy(R.string.sync_migrating)
        migration == MigrationState.FAILED -> StatusLevel.Warning to copy(R.string.sync_migration_failed)
        needsChoice -> StatusLevel.Warning to copy(R.string.sync_settings_choose)
        setupError != null -> StatusLevel.Warning to copy(R.string.sync_settings_error)
        !enabled -> StatusLevel.Neutral to copy(R.string.sync_settings_disabled)
        running -> StatusLevel.Busy to copy(R.string.sync_settings_running)
        syncFailure != null || status?.phase == ProviderPhase.WAITING_NETWORK -> StatusLevel.Warning to copy(R.string.sync_settings_error)
        else -> StatusLevel.Ok to (ago ?: copy(R.string.sync_settings_connected))
    }
    return CloudState(service, controller, auth, enabled, setupError, needsChoice, needsSignIn, running, ago,
        ProviderSummary(level, title, detail, rowLevel, rowStatus))
}

private fun debugCloud(name: String, controller: CloudSyncController, fixture: Map<String, DebugProviderState>?): DebugCloudView? =
    fixture?.get(name)?.let { DebugSyncFixture.cloud(controller.providerId, it, System.currentTimeMillis()) }

/** The control of the sync page that takes the focus from the section list (ДС 8.5): a busy or missing one passes it on. */
internal enum class SyncFirst { SYNC_NOW, CLOUD, PLASMA, ADD }

internal fun syncFirstControl(syncShown: Boolean, syncEnabled: Boolean, cloudRows: Boolean, plasmaRow: Boolean): SyncFirst = when {
    syncShown && syncEnabled -> SyncFirst.SYNC_NOW
    cloudRows -> SyncFirst.CLOUD
    plasmaRow -> SyncFirst.PLASMA
    else -> SyncFirst.ADD
}

@Composable
internal fun SyncSettings(container: AppContainer, settings: AppSettings, first: FocusRequester) {
    val debugFixture by container.debugSyncFixture.collectAsState()
    val debugProgress by container.debugTransferProgress.collectAsState()
    val debugChoice by container.debugChoicePreview.collectAsState()
    val realPlasma = rememberPlasmaSyncStatus(container.plasmaSync)
    val plasma = debugFixture?.get("plasma")?.let { DebugSyncFixture.plasma(it, System.currentTimeMillis()) } ?: realPlasma
    val realPlasmaActions = remember(container) { AppPlasmaSyncActions(container) }
    val plasmaActions = if (debugFixture?.containsKey("plasma") == true) remember(realPlasmaActions, plasma.auth) { DebugPlasmaActions(realPlasmaActions, plasma) }
        else realPlasmaActions
    val copy = rememberProfileText()
    val clouds = listOf(
        rememberCloudState(CloudService.GOOGLE_DRIVE, container.googleSync, copy, debugCloud("gd", container.googleSync, debugFixture)),
        rememberCloudState(CloudService.ONEDRIVE, container.oneDriveSync, copy, debugCloud("od", container.oneDriveSync, debugFixture)),
        rememberCloudState(CloudService.YANDEX_DISK, container.yandexSync, copy, debugCloud("yd", container.yandexSync, debugFixture)),
    )
    // The cloud storage the open sheet belongs to.
    var service by remember { mutableStateOf(CloudService.GOOGLE_DRIVE) }
    val cloud = clouds.first { it.service == service }
    val scope = rememberCoroutineScope()
    // A48: the operation plumbing is shared with onboarding — one busy guard, one job, one mapping.
    val host = remember(scope) { SyncSheetHost(scope) }
    val cloudRows = remember { CloudService.entries.associateWith { FocusRequester() } }
    val plasmaRow = remember { FocusRequester() }
    val addButton = remember { FocusRequester() }
    var anchor by remember { mutableStateOf(SyncAnchor.ADD) }
    var sheet by remember { mutableStateOf<SyncSheet?>(null) }
    // 8b (owner decision 2026-12-10): the root modal does not duplicate the question this screen's
    // data sheet already asks; when the sheet closes without an answer, the modal takes over.
    // REV-SYNC P1-2в: suppression ends WITH the sheet — disposing this screen (mid-sheet) clears it, so
    // a bare flow written only on sheet change does not leak `true` when the screen is destroyed.
    LaunchedEffect(sheet) { container.dataChoiceSheetSuppression.report(sheet == SyncSheet.DATA || sheet == SyncSheet.SIGN_IN) }
    DisposableEffect(container) { onDispose { container.dataChoiceSheetSuppression.dispose() } }
    var restoreFocus by remember { mutableIntStateOf(0) }
    val choices = remember(container) {
        clouds.associate { it.service to cloudDataChoice(scope, it.controller) { sheet = null; restoreFocus++ } }
    }
    val data = choices.getValue(service)
    val disconnect = remember { SyncDisconnectState() }
    val disconnectRow = remember { FocusRequester() }
    var returnToDisconnectRow by remember { mutableStateOf(false) }

    fun close() {
        // A failed comparison stays visible under the providers.
        if (sheet == SyncSheet.DATA) host.error.value = data.state.value.error
        data.cancel()
        host.cancel()
        disconnect.cancel()
        sheet = null
        restoreFocus++
    }
    LaunchedEffect(restoreFocus) {
        if (restoreFocus > 0) {
            withFrameNanos { }
            val target = when {
                anchor == SyncAnchor.CLOUD && cloud.linked -> cloudRows.getValue(service)
                anchor == SyncAnchor.PLASMA && plasma.linked -> plasmaRow
                else -> addButton
            }
            runCatching { target.requestFocus() }
        }
    }
    // After «Отмена», Back or a failed disconnect the sheet stays: focus returns to the row that asked.
    LaunchedEffect(returnToDisconnectRow, host.busy.value) {
        if (returnToDisconnectRow && !host.busy.value) {
            withFrameNanos { }
            if (sheet == SyncSheet.CLOUD) runCatching { disconnectRow.requestFocus() }
            returnToDisconnectRow = false
        }
    }

    fun openCloud(state: CloudState, next: SyncSheet) {
        service = state.service
        anchor = SyncAnchor.CLOUD
        host.error.value = null
        sheet = next
    }
    fun compare(state: CloudState) {
        openCloud(state, SyncSheet.DATA)
        choices.getValue(state.service).compare()
    }
    fun signIn(state: CloudState) {
        if (state.authorized && !state.needsSignIn) compare(state)
        else {
            openCloud(state, SyncSheet.SIGN_IN)
            when {
                state.auth.phase == ProviderAuthPhase.CONFIGURATION_REQUIRED -> Unit
                state.needsSignIn -> state.controller.beginReauthentication()
                else -> state.controller.beginSignIn()
            }
        }
    }
    val own = plasmaSummary(plasma, plasma.route.lastSuccessMs?.let { relativeSyncDate(copy, it) }, copy)
        .takeIf { plasma.linked }
    val linkedClouds = clouds.filter { it.linked }
    // One card for all providers: the one that needs attention speaks first.
    val shown = (linkedClouds.map { it.summary } + listOfNotNull(own)).minByOrNull {
        listOf(StatusLevel.Warning, StatusLevel.Busy, StatusLevel.Ok, StatusLevel.Neutral).indexOf(it.level)
    }
    val cloudsOn = clouds.filter { it.enabled && it.authorized && !it.needsSignIn && it.setupError == null }
    val plasmaOn = plasma.route.enabled && !plasma.route.retryComparison && plasma.auth == PlasmaSyncAuthState.AUTHORIZED
    val syncShown = cloudsOn.isNotEmpty() || plasmaOn
    val syncEnabled = !(clouds.any { it.running } || plasma.route.running)
    // Right from the section list lands here (ДС 8.5): the first control that works.
    val entry = syncFirstControl(syncShown, syncEnabled, linkedClouds.isNotEmpty(), own != null)
    fun Modifier.entryFor(target: SyncFirst) = if (entry == target) focusRequester(first) else this
    fun openPlasma() {
        anchor = SyncAnchor.PLASMA
        host.error.value = null
        sheet = SyncSheet.PLASMA
    }
    SettingsPage(copy(R.string.settings_section_sync)) {
        StatusCard(shown?.level ?: StatusLevel.Neutral, shown?.title ?: copy(R.string.sync_settings_local),
            if (shown != null) shown.detail
            else copy(R.string.sync_settings_local_hint)) {
            if (syncShown) OutlinedButton(onClick = {
                cloudsOn.forEach { it.controller.syncNow() }
                if (plasmaOn) container.plasmaSync.syncNow()
            }, modifier = Modifier.entryFor(SyncFirst.SYNC_NOW), enabled = syncEnabled) {
                PlasmaIconImage(PlasmaIcon.Sync)
                Spacer(Modifier.width(PlasmaSpace.x2))
                Text(copy(R.string.sync_settings_sync))
            }
        }
        if (linkedClouds.isNotEmpty() || own != null) Text(copy(R.string.sync_settings_providers), style = MaterialTheme.typography.titleMedium, color = PlasmaColors.TextSecondary)
        linkedClouds.forEachIndexed { index, state ->
            ProviderRow(PlasmaIcon.Cloud, copy(state.service.label), copy(state.service.location), state.summary.rowStatus, state.summary.rowLevel,
                { openCloud(state, SyncSheet.CLOUD) }, modifier = Modifier.focusRequester(cloudRows.getValue(state.service))
                    .then(if (index == 0) Modifier.entryFor(SyncFirst.CLOUD) else Modifier))
        }
        own?.let {
            ProviderRow(PlasmaIcon.Server, copy(R.string.sync_settings_self_hosted),
                listOfNotNull(displayAddress(settings.plasmaServer(container.plasmaSyncProvider.authenticatedAddress()).url)
                    .takeIf(String::isNotEmpty), copy(R.string.sync_settings_live)).joinToString(" · "),
                it.rowStatus, it.rowLevel, ::openPlasma, modifier = Modifier.focusRequester(plasmaRow).entryFor(SyncFirst.PLASMA))
        }
        Row(horizontalArrangement = Arrangement.spacedBy(PlasmaSpace.x4)) {
            OutlinedButton(onClick = { anchor = SyncAnchor.ADD; host.error.value = null; sheet = SyncSheet.ADD },
                modifier = Modifier.focusRequester(addButton).entryFor(SyncFirst.ADD)) {
                PlasmaIconImage(PlasmaIcon.Add)
                Spacer(Modifier.width(PlasmaSpace.x2))
                Text(copy(R.string.sync_settings_add))
            }
        }
        Footnote(copy(R.string.sync_settings_footnote))
        if (sheet == null) host.error.value?.let { Text(syncError(copy, it, service), color = PlasmaColors.Danger) }
    }

    when (sheet) {
        SyncSheet.ADD -> OptionSheet(copy(R.string.sync_settings_add), ::close, subtitle = copy(R.string.sync_settings_add_hint)) {
            Text(copy(R.string.sync_settings_cloud), style = MaterialTheme.typography.bodyMedium, color = PlasmaColors.TextSecondary)
            clouds.forEach { state ->
                // Without a client registration in the build a code cannot even be asked for. Google keeps its row
                // and explains inside the sign-in sheet.
                val available = state.service == CloudService.GOOGLE_DRIVE || state.controller.configured
                val detail = when {
                    state.enabled -> R.string.sync_settings_connected
                    available -> R.string.sync_settings_scan
                    else -> R.string.sync_settings_unavailable
                }
                ProviderRow(PlasmaIcon.Cloud, copy(state.service.label), copy(detail), null, null,
                    { if (state.enabled) openCloud(state, SyncSheet.CLOUD) else signIn(state) },
                    enabled = available, inSheet = true, titleMaxLines = 2)
            }
            Text(copy(R.string.sync_settings_own_server), style = MaterialTheme.typography.bodyMedium, color = PlasmaColors.TextSecondary)
            ProviderRow(PlasmaIcon.Server, "Plasma Sync",
                copy(if (plasma.linked) R.string.sync_settings_connected else R.string.sync_settings_docker),
                null, null, ::openPlasma, inSheet = true, titleMaxLines = 2)
        }
        SyncSheet.PLASMA -> PlasmaSyncPanel(plasmaActions, plasma.route, plasma.reauth, ::close)
        SyncSheet.CLOUD -> OptionSheet(copy(service.label), ::close, subtitle = when {
            cloud.needsSignIn -> cloud.summary.rowStatus
            cloud.ago != null -> copy(R.string.sync_settings_last, cloud.ago)
            else -> cloud.summary.rowStatus
        }) {
            if (cloud.needsSignIn) SettingRow(copy(R.string.sync_switch_sign_in), null, { signIn(cloud) }, enabled = !host.busy.value)
            else if (cloud.needsChoice && cloud.authorized) SettingRow(copy(R.string.sync_settings_choose), copy(R.string.sync_settings_both, copy(service.within)),
                { compare(cloud) }, enabled = !host.busy.value)
            else if (cloud.setupError != null && cloud.authorized) SettingRow(copy(R.string.sync_retry), syncError(copy, cloud.setupError, service),
                { host.run { cloud.controller.connectAutomatically() } }, enabled = !host.busy.value)
            else if (!cloud.enabled || !cloud.authorized) SettingRow(
                if (cloud.authorized) copy(R.string.sync_settings_enable) else copy(service.signInTitle), null, { signIn(cloud) }, enabled = !host.busy.value)
            if (cloud.enabled && cloud.authorized && !cloud.needsSignIn) {
                if (cloud.setupError == null)
                    SettingRow(copy(R.string.sync_plasma_sync_now), null, { cloud.controller.syncNow(); close() }, enabled = !cloud.running)
                SettingRow(copy(R.string.sync_settings_disable), copy(R.string.sync_settings_retained_future, copy(service.within)), disconnect::request,
                    Modifier.focusRequester(disconnectRow), enabled = !host.busy.value)
            }
            if (cloud.authorized || cloud.needsSignIn)
                SettingRow(copy(R.string.sync_settings_sign_out), copy(R.string.sync_settings_others_continue), { sheet = SyncSheet.SIGN_OUT }, enabled = !host.busy.value)
            host.error.value?.let { Text(syncError(copy, it, service), color = PlasmaColors.Danger) }
        }
        SyncSheet.SIGN_IN -> OptionSheet(copy(service.signInTitle), ::close, closeLabel = copy(R.string.sync_settings_cancel),
            subtitle = copy(R.string.sync_settings_code)) {
            CloudAuthorizationPanel(cloud.controller, service, waitForNewGrant = cloud.needsSignIn) { compare(cloud) }
            cloud.setupError?.let { Text(syncError(copy, it, service), color = PlasmaColors.Danger) }
        }
        SyncSheet.DATA -> if (debugFixture != null && (debugProgress != null || debugChoice)) {
            DatasetChoiceSheet(service.choice, if (debugChoice) PendingChoice(null, null) {} else null,
                busy = !debugChoice, error = null, progress = debugProgress, onChoose = {}, onRetry = {}, onDismiss = ::close)
        } else {
            CloudDataChoiceSheet(service, data, { syncError(copy, it, service) }, ::close)
        }
        SyncSheet.SIGN_OUT -> OptionSheet(copy(R.string.sync_settings_sign_out_confirm), ::close, closeLabel = copy(R.string.sync_settings_cancel), focusClose = true) {
            Text(copy(service.signOutText),
                style = MaterialTheme.typography.bodyLarge, color = PlasmaColors.TextSecondary)
            OutlinedButton(onClick = {
                host.run {
                    cloud.controller.signOut()
                    sheet = null
                    restoreFocus++
                }
            }, enabled = !host.busy.value) { Text(copy(R.string.sync_settings_sign_out_action)) }
            Footnote(copy(service.signOutFootnote))
            host.error.value?.let { Text(syncError(copy, it, service), color = PlasmaColors.Danger) }
        }
        null -> Unit
    }
    if (disconnect.isOpen) SyncDisconnectDialog(copy(service.label), onCancel = {
        disconnect.cancel()
        returnToDisconnectRow = true
    }, onConfirm = {
        disconnect.confirm {
            returnToDisconnectRow = true
            host.run {
                cloud.controller.pause()
                sheet = null
                restoreFocus++
            }
        }
    })
}

// REV-SYNC P1-5: the migration strings come from localized resources, like the cloud cards; the
// rest of the list keeps its own words. Migration outranks the data question and the exchange.
internal fun plasmaSummary(status: PlasmaSyncStatus, ago: String?, copy: UiText): ProviderSummary {
    val route = status.route
    fun summary(level: StatusLevel, title: String, detail: String?, row: String, rowLevel: StatusLevel = level) =
        ProviderSummary(level, title, detail, rowLevel, row)
    return when {
        status.reauth -> summary(StatusLevel.Warning, copy(R.string.sync_settings_plasma_reauth), copy(R.string.sync_settings_plasma_reauth_hint), copy(R.string.sync_sign_in_needed))
        status.migrating -> summary(StatusLevel.Busy, copy(R.string.sync_migrating), null, copy(R.string.sync_migrating))
        status.migrationFailed -> summary(StatusLevel.Warning, copy(R.string.sync_migration_failed),
            copy(R.string.sync_migration_failed_hint), copy(R.string.sync_migration_failed))
        route.switchRejected -> summary(StatusLevel.Warning, copy(R.string.sync_switch_server_old), null, copy(R.string.sync_retry))
        route.needsChoice -> summary(StatusLevel.Warning, copy(R.string.sync_settings_choose_title), copy(R.string.sync_settings_plasma_both), copy(R.string.sync_settings_choose))
        !route.enabled && route.problem != null -> summary(StatusLevel.Warning, copy(R.string.sync_settings_plasma_unlinked), copy(R.string.sync_settings_plasma_retry), copy(R.string.sync_settings_error))
        !route.enabled -> summary(StatusLevel.Neutral, copy(R.string.sync_settings_off), copy(R.string.sync_settings_plasma_retained), copy(R.string.sync_settings_disabled))
        route.running -> summary(StatusLevel.Busy, copy(R.string.sync_settings_syncing), copy(R.string.sync_settings_data), copy(R.string.sync_settings_running))
        route.problem == PlasmaProblem.OFFLINE -> summary(StatusLevel.Warning, copy(R.string.sync_settings_plasma_offline), copy(R.string.sync_settings_queued), copy(R.string.sync_settings_offline))
        route.problem != null -> summary(StatusLevel.Warning, copy(R.string.sync_settings_plasma_failure), ago?.let { copy(R.string.sync_settings_last, it) }, copy(R.string.sync_settings_error))
        ago != null -> summary(StatusLevel.Ok, copy(R.string.sync_settings_up_to_date), listOf(ago, copy(R.string.sync_settings_data)).joinToString(" · "), copy(R.string.sync_settings_online))
        else -> summary(StatusLevel.Busy, copy(R.string.sync_settings_connected_title), copy(R.string.sync_settings_data), copy(R.string.sync_settings_online), StatusLevel.Ok)
    }
}

private fun syncError(copy: UiText, reason: SyncError, service: CloudService, retryAutomatically: Boolean = false): String = when (reason) {
    SyncError.OFFLINE, SyncError.TIMEOUT -> copy(service.errorNetwork)
    SyncError.QUOTA -> copy(service.errorQuota)
    SyncError.AUTHORIZATION -> copy(service.errorAuth)
    SyncError.UPDATE_REQUIRED -> copy(R.string.sync_settings_requires_update)
    SyncError.STALE_CHOICE -> copy(R.string.sync_settings_stale)
    SyncError.INITIAL_CHOICE_REQUIRED, SyncError.BOOTSTRAP_REQUIRED -> copy(R.string.sync_settings_choose_error)
    SyncError.GENERATION_CONFLICT -> copy(service.errorConflict)
    SyncError.INVALID_DATA, SyncError.PENDING_LIMIT -> copy(service.errorInvalid)
    SyncError.HTTPS_REQUIRED -> copy(R.string.sync_settings_requires_https)
    SyncError.TEMPORARY_FAILURE -> if (retryAutomatically) copy(R.string.sync_settings_retry_auto)
        else copy(R.string.sync_settings_temporary)
    SyncError.STORAGE -> copy(R.string.sync_settings_storage)
}
