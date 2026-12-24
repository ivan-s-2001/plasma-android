package app.plasmatv.tv.ui.sync

import android.os.Build
import androidx.compose.runtime.*
import app.plasmatv.core.sync.MigrationState
import app.plasmatv.core.sync.ProviderPhase
import app.plasmatv.core.sync.SyncError
import app.plasmatv.providers.sync.plasmasync.PlasmaSyncAuthState
import app.plasmatv.tv.data.SettingKeys
import app.plasmatv.tv.data.plasmaServer
import app.plasmatv.tv.data.sync.PlasmaSyncController
import app.plasmatv.tv.data.sync.awaitsDatasetChoice
import app.plasmatv.tv.data.sync.needsDatasetChoice
import app.plasmatv.tv.di.AppContainer

/** The panel's view of the application: controller, discovery and the two settings it edits. */
internal class AppPlasmaSyncActions(private val app: AppContainer) : PlasmaSyncActions {
    private val controller: PlasmaSyncController = app.plasmaSync

    override val signedIn get() = controller.authState.value == PlasmaSyncAuthState.AUTHORIZED
    override val downloadProgress get() = controller.downloadProgress

    override suspend fun saved(): SavedPlasmaServer = app.settings.current().let {
        val server = it.plasmaServer(app.plasmaSyncProvider.authenticatedAddress())
        SavedPlasmaServer(server.url, server.name, it.plasmaSyncDeviceName ?: Build.MODEL)
    }

    override suspend fun discover() = app.plasmaSyncDiscovery.discover()

    override suspend fun check(address: String) = app.plasmaSyncProvider.check(address)

    override suspend fun login(address: String, serverName: String?, password: String, deviceName: String): PendingChoice? =
        controller.login(address, password, deviceName) {
            app.settings.setPlasmaSyncRoute(address, serverName)
        }?.pending(controller)

    override suspend fun saveDeviceName(name: String) = app.settings.set(SettingKeys.PLASMA_DEVICE_NAME, name)

    override suspend fun connect(): PendingChoice? = controller.connect()?.pending(controller)

    override suspend fun devices() = controller.devices()
    override suspend fun revoke(deviceId: String) = controller.revoke(deviceId)
    override suspend fun pause() = controller.pause()
    override suspend fun signOut() = controller.signOut()
    override fun syncNow() = controller.syncNow()
}

/** What Settings and onboarding show about the Plasma Sync route. */
internal data class PlasmaSyncStatus(
    val auth: PlasmaSyncAuthState,
    val route: PlasmaRoute,
    /** Dataset migration of this server's route (REV-SYNC P1-5): the list shows it like the cloud
      *  cards — «Обновляем данные…» while the transfer runs, «Не удалось обновить» with the retry
      *  hint after a failure (SYNC-MULTI шаг 2). */
    val migration: MigrationState? = null,
) {
    val reauth get() = auth == PlasmaSyncAuthState.REAUTH_REQUIRED
    val linked get() = auth != PlasmaSyncAuthState.DISCONNECTED
    val migrating get() = migration == MigrationState.PENDING
    val migrationFailed get() = migration == MigrationState.FAILED
}

@Composable
internal fun rememberPlasmaSyncStatus(controller: PlasmaSyncController): PlasmaSyncStatus {
    val auth by controller.authState.collectAsState()
    val enabled by controller.enabled.collectAsState()
    val error by controller.error.collectAsState()
    val statuses by controller.status.collectAsState()
    // REV-SYNC P1-5: the migration state the cloud cards already read — a background transfer that
    // failed names itself in the list instead of staying silent.
    val migration by controller.migration.collectAsState()
    return PlasmaSyncStatus(auth, plasmaRoute(enabled, error, statuses[controller.providerId]), migration)
}

internal fun plasmaRoute(enabled: Boolean, setupError: SyncError?, status: app.plasmatv.core.sync.ProviderStatus?): PlasmaRoute {
    val needsChoice = needsDatasetChoice(setupError, status)
    val rejected = setupError == SyncError.GENERATION_CONFLICT
    val error = setupError ?: status?.error?.takeIf { enabled }
    return PlasmaRoute(
        enabled = enabled,
        needsChoice = needsChoice && !rejected,
        retryComparison = setupError != null && !needsChoice && status.awaitsDatasetChoice(),
        switchRejected = rejected,
        running = status?.phase == ProviderPhase.RUNNING,
        lastSuccessMs = status?.lastSuccessMs,
        problem = if (rejected) PlasmaProblem.UPDATE_REQUIRED else if (needsChoice) null else when (error) {
            null -> null
            SyncError.OFFLINE, SyncError.TIMEOUT -> PlasmaProblem.OFFLINE
            SyncError.AUTHORIZATION -> PlasmaProblem.REVOKED
            SyncError.UPDATE_REQUIRED -> PlasmaProblem.UPDATE_REQUIRED
            SyncError.QUOTA -> PlasmaProblem.SERVER_FULL
            SyncError.HTTPS_REQUIRED -> PlasmaProblem.HTTPS_REQUIRED
            else -> PlasmaProblem.OTHER
        },
    )
}
