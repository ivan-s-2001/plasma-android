package app.plasmatv.tv.ui.profile

import app.plasmatv.tv.R
import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import app.plasmatv.core.sync.MigrationState
import app.plasmatv.core.sync.ProviderPhase
import app.plasmatv.core.sync.SyncError
import app.plasmatv.design.*
import app.plasmatv.providers.sync.objectstore.ProviderAuthPhase
import app.plasmatv.tv.data.sync.CloudSyncController
import app.plasmatv.tv.data.sync.awaitsDatasetChoice
import app.plasmatv.tv.ui.sync.CloudAuthStyle
import app.plasmatv.tv.ui.sync.CloudAuthorizationPanel
import app.plasmatv.tv.ui.sync.CloudCardState
import app.plasmatv.tv.ui.sync.CloudService
import app.plasmatv.tv.ui.sync.SyncSheetHost
import app.plasmatv.tv.ui.sync.cloudSyncErrorRes
import app.plasmatv.tv.di.AppContainer
import app.plasmatv.tv.ui.sync.AppPlasmaSyncActions
import app.plasmatv.tv.ui.sync.CloudDataChoiceSheet
import app.plasmatv.tv.ui.sync.cloudDataChoice
import app.plasmatv.tv.ui.sync.PlasmaProblem
import app.plasmatv.tv.ui.sync.PlasmaSyncPanel
import app.plasmatv.tv.ui.sync.rememberCloudCardState
import app.plasmatv.tv.ui.sync.rememberPlasmaSyncStatus
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale

private enum class OnboardingSheet { CONNECTED, SIGN_IN, DATA, SIGN_OUT, PLASMA }

/** One cloud storage card of step 2; the collected state is shared with Settings (A48). */
private class CloudCard(val service: CloudService, val state: CloudCardState) {
    val controller get() = state.controller
    val auth get() = state.auth
    val enabled get() = state.enabled
    val status get() = state.status
    val setupError get() = state.setupError
    /** Dataset migration of this storage while another route's set is being chosen (SYNC-MULTI 2026-12-10). */
    val migration get() = state.migration
    val authorized get() = state.authorized
    val needsChoice get() = setupError == SyncError.INITIAL_CHOICE_REQUIRED || status.awaitsDatasetChoice()

    @get:StringRes val hint: Int get() {
        val failure = status?.error ?: setupError
        return when {
            auth.phase == ProviderAuthPhase.REAUTH_REQUIRED -> service.reauth
            // Before the question: a storage being moved says «Обновляем данные…» or offers the retry.
            migration == MigrationState.PENDING -> R.string.sync_migrating
            migration == MigrationState.FAILED -> R.string.sync_migration_failed
            needsChoice -> R.string.profile_onb_sync_choose
            enabled && status?.phase == ProviderPhase.RUNNING -> R.string.profile_onb_sync_running
            enabled && failure != null -> syncErrorText(failure, service)
            enabled -> R.string.profile_onb_sync_ready
            else -> R.string.profile_onb_code_hint
        }
    }
}

@Composable
private fun rememberCloudCard(service: CloudService, controller: CloudSyncController): CloudCard =
    CloudCard(service, rememberCloudCardState(controller))

/**
 * Step 2 (8.13): four provider cards. Sign-in, the data choice and sign-out are the same as in
 * Settings → Synchronization.
 */
@Composable
internal fun SyncStep(container: AppContainer, first: FocusRequester) {
    val plasma = rememberPlasmaSyncStatus(container.plasmaSync)
    val plasmaActions = remember(container) { AppPlasmaSyncActions(container) }
    val oneDriveCard = remember { FocusRequester() }
    val yandexCard = remember { FocusRequester() }
    val plasmaCard = remember { FocusRequester() }
    val copy = rememberProfileText()
    val google = rememberCloudCard(CloudService.GOOGLE_DRIVE, container.googleSync)
    val oneDrive = rememberCloudCard(CloudService.ONEDRIVE, container.oneDriveSync)
    val yandex = rememberCloudCard(CloudService.YANDEX_DISK, container.yandexSync)
    val clouds = listOf(google, oneDrive, yandex)
    // The cloud storage the open sheet belongs to.
    var service by remember { mutableStateOf(CloudService.GOOGLE_DRIVE) }
    val cloud = clouds.first { it.service == service }
    val scope = rememberCoroutineScope()
    // A48: the operation plumbing is shared with Settings — one busy guard, one job, one mapping.
    val host = remember(scope) { SyncSheetHost(scope) }
    var sheet by remember { mutableStateOf<OnboardingSheet?>(null) }
    var restoreFocus by remember { mutableIntStateOf(0) }
    var origin by remember { mutableStateOf(first) }

    fun finish() {
        sheet = null
        restoreFocus++
    }
    val choices = remember(container) { clouds.associate { it.service to cloudDataChoice(scope, it.controller, ::finish) } }
    val data = choices.getValue(service)
    fun close() {
        if (sheet == OnboardingSheet.DATA) host.error.value = data.state.value.error
        data.cancel()
        host.cancel()
        finish()
    }
    LaunchedEffect(restoreFocus) {
        if (restoreFocus > 0) {
            withFrameNanos { }
            runCatching { origin.requestFocus() }
        }
    }
    fun openCloud(card: CloudCard, next: OnboardingSheet) {
        service = card.service
        origin = when (card.service) {
            CloudService.GOOGLE_DRIVE -> first
            CloudService.ONEDRIVE -> oneDriveCard
            CloudService.YANDEX_DISK -> yandexCard
        }
        host.error.value = null
        sheet = next
    }
    fun compare(card: CloudCard) {
        openCloud(card, OnboardingSheet.DATA)
        choices.getValue(card.service).compare()
    }
    fun select(card: CloudCard) {
        when {
            card.needsChoice && card.authorized -> compare(card)
            card.enabled && card.authorized -> openCloud(card, OnboardingSheet.CONNECTED)
            card.authorized -> compare(card)
            else -> {
                openCloud(card, OnboardingSheet.SIGN_IN)
                if (card.auth.phase != ProviderAuthPhase.CONFIGURATION_REQUIRED) card.controller.beginSignIn()
            }
        }
    }
    val linked = copy(R.string.profile_onb_sync_linked)
    val unavailable = copy(R.string.sync_cloud_unavailable)
    val oneDriveAvailable = oneDrive.controller.configured
    val yandexAvailable = yandex.controller.configured

    // The arrows are spelled out: a card without a registration in the build cannot be focused.
    Column(verticalArrangement = Arrangement.spacedBy(PlasmaSpace.x3)) {
        Row(horizontalArrangement = Arrangement.spacedBy(PlasmaSpace.x3)) {
            ProviderCard(PlasmaIcon.Cloud, copy(google.service.label), copy(google.hint), { select(google) },
                Modifier.weight(1f).focusRequester(first).focusProperties {
                    right = if (oneDriveAvailable) oneDriveCard else plasmaCard
                    down = if (yandexAvailable) yandexCard else plasmaCard
                }, badge = if (google.enabled) linked else null)
            ProviderCard(PlasmaIcon.Cloud, copy(oneDrive.service.label), copy(oneDrive.hint), { select(oneDrive) },
                Modifier.weight(1f).focusRequester(oneDriveCard).focusProperties {
                    left = first
                    down = plasmaCard
                    right = FocusRequester.Cancel
                }, enabled = oneDriveAvailable,
                badge = if (!oneDriveAvailable) unavailable else if (oneDrive.enabled) linked else null)
        }
        Row(horizontalArrangement = Arrangement.spacedBy(PlasmaSpace.x3)) {
            ProviderCard(PlasmaIcon.Cloud, copy(yandex.service.label), copy(yandex.hint), { select(yandex) },
                Modifier.weight(1f).focusRequester(yandexCard).focusProperties {
                    up = first
                    right = plasmaCard
                    left = FocusRequester.Cancel
                }, enabled = yandexAvailable,
                badge = if (!yandexAvailable) unavailable else if (yandex.enabled) linked else null)
            ProviderCard(PlasmaIcon.Server, copy(R.string.profile_onb_own_server), copy(when {
                plasma.reauth -> R.string.sync_plasma_revoked
                // REV-SYNC P1-5: the migration state in the cloud cards' words, before the question.
                plasma.migrating -> R.string.sync_migrating
                plasma.migrationFailed -> R.string.sync_migration_failed
                plasma.route.needsChoice -> R.string.profile_onb_sync_choose
                plasma.route.running -> R.string.profile_onb_sync_running
                plasma.route.problem == PlasmaProblem.OFFLINE -> R.string.sync_plasma_offline
                plasma.route.enabled -> R.string.profile_onb_sync_ready
                else -> R.string.profile_onb_own_server_hint
            }), { origin = plasmaCard; sheet = OnboardingSheet.PLASMA },
                Modifier.weight(1f).focusRequester(plasmaCard).focusProperties {
                    left = if (yandexAvailable) yandexCard else first
                    up = if (oneDriveAvailable) oneDriveCard else first
                    right = FocusRequester.Cancel
                },
                // The route stays enabled after the token is gone: no «Подключён» beside «Нужен вход».
                badge = if (plasma.route.enabled && !plasma.reauth) linked else null)
        }
        if (sheet == null) (host.error.value?.let { syncErrorText(it, service) }
            ?: clouds.firstNotNullOfOrNull { card -> card.setupError?.takeIf { !card.needsChoice }?.let { syncErrorText(it, card.service) } })?.let {
            Text(copy(it), style = MaterialTheme.typography.bodyMedium, color = PlasmaColors.Warning)
        }
    }

    val cancel = copy(R.string.profile_cancel)
    when (sheet) {
        OnboardingSheet.CONNECTED -> OptionSheet(copy(service.label), ::close, subtitle = copy(cloud.hint),
            closeLabel = copy(R.string.profile_done)) {
            SettingRow(copy(R.string.profile_onb_sync_now), null, { cloud.controller.syncNow(); close() },
                enabled = cloud.status?.phase != ProviderPhase.RUNNING)
            SettingRow(copy(R.string.profile_onb_sign_out), copy(R.string.profile_onb_sign_out_hint),
                { sheet = OnboardingSheet.SIGN_OUT }, enabled = !host.busy.value)
        }
        OnboardingSheet.SIGN_IN -> OptionSheet(copy(service.signInTitle), ::close, closeLabel = cancel,
            subtitle = copy(R.string.profile_onb_signin_hint)) {
            // A48: the shared panel of Settings, in the plain look of the onboarding mockup.
            CloudAuthorizationPanel(cloud.controller, service, CloudAuthStyle.ONBOARDING) { compare(cloud) }
            cloud.setupError?.let { Text(copy(syncErrorText(it, service)), color = PlasmaColors.Danger) }
        }
        OnboardingSheet.DATA -> CloudDataChoiceSheet(service, data, { copy(syncErrorText(it, service)) }, ::close)
        OnboardingSheet.PLASMA -> PlasmaSyncPanel(plasmaActions, plasma.route, plasma.reauth, ::finish)
        OnboardingSheet.SIGN_OUT -> OptionSheet(copy(R.string.profile_onb_sign_out_title), ::close, closeLabel = cancel,
            focusClose = true) {
            Text(copy(service.signOutText), style = MaterialTheme.typography.bodyLarge, color = PlasmaColors.TextSecondary)
            OutlinedButton(onClick = {
                host.run {
                    cloud.controller.signOut()
                    finish()
                }
            }, enabled = !host.busy.value) { Text(copy(R.string.profile_onb_sign_out_confirm)) }
            Footnote(copy(service.signOutFootnote))
            host.error.value?.let { Text(copy(syncErrorText(it, service)), color = PlasmaColors.Danger) }
        }
        null -> Unit
    }
}

@Composable
private fun ProviderCard(icon: PlasmaIcon, title: String, hint: String, onClick: () -> Unit, modifier: Modifier,
                         enabled: Boolean = true, badge: String? = null) {
    ChoiceCard(title, hint, onClick, modifier, enabled = enabled, badge = badge, height = PlasmaOnboarding.CompactCardHeight) {
        Box(Modifier.size(PlasmaOnboarding.ProviderPlate)
            .background(PlasmaColors.Surface4, RoundedCornerShape(PlasmaOnboarding.ProviderRadius)),
            contentAlignment = Alignment.Center) { PlasmaIconImage(icon) }
    }
}

internal fun formatDate(ms: Long, language: String): String =
    DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM, FormatStyle.SHORT).withLocale(Locale.forLanguageTag(language))
        .format(Instant.ofEpochMilli(ms).atZone(ZoneId.systemDefault()))

@StringRes
private fun syncErrorText(reason: SyncError, service: CloudService): Int = cloudSyncErrorRes(reason, service)
