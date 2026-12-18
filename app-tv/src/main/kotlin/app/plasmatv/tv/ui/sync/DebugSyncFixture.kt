package app.plasmatv.tv.ui.sync

import app.plasmatv.core.sync.DeliveryScope
import app.plasmatv.core.sync.MigrationState
import app.plasmatv.core.sync.ProviderPhase
import app.plasmatv.core.sync.ProviderStatus
import app.plasmatv.core.sync.SyncError
import app.plasmatv.providers.sync.objectstore.ProviderAuthPhase
import app.plasmatv.providers.sync.objectstore.ProviderAuthState
import app.plasmatv.providers.sync.plasmasync.PlasmaSyncAuthState

/** One state of one provider for the debug page fixture. */
internal enum class DebugProviderState { OFF, OK, RUNNING, CHOICE, OFFLINE, ERROR, REAUTH, MIGRATING, MIGRATION_FAILED, REJECTED }

/** What a cloud controller would publish for [DebugProviderState]; the page maps it as it maps the real flows. */
internal class DebugCloudView(val auth: ProviderAuthState, val enabled: Boolean, val error: SyncError?,
                              val status: Map<String, ProviderStatus>, val migration: MigrationState?)

/**
 * Debug-only (SYNC-EMU): provider states for the «Синхронизация» settings page on the emulator,
 * without a real cloud. The launch extra `plasmatv.debug.sync_fixture` is a list `gd:ok,od:choice,
 * yd:offline,plasma:rejected` (providers `gd`, `od`, `yd`, `plasma`; states are [DebugProviderState]
 * in lowercase, `migration-failed` with a dash). The caller gates on `BuildConfig.DEBUG`. The fixture
 * replaces only the flows the page reads; the mapping from flows to rows, cards and the Plasma Sync
 * sheet is the production code.
 */
internal object DebugSyncFixture {
    private val providers = setOf("gd", "od", "yd", "plasma")

    fun parse(raw: String?): Map<String, DebugProviderState>? {
        if (raw.isNullOrBlank()) return null
        val entries = raw.split(',').map { it.split(':') }
        if (entries.any { it.size != 2 || it[0] !in providers }) return null
        val states = entries.map { (name, state) ->
            DebugProviderState.entries.firstOrNull { it.name.lowercase().replace('_', '-') == state } ?: return null
        }
        return entries.map { it[0] }.zip(states).toMap()
    }

    private fun status(id: String, phase: ProviderPhase, now: Long, error: SyncError? = null, success: Boolean = true) =
        ProviderStatus(id, DeliveryScope.STORAGE, phase, lastAttemptMs = now, lastSuccessMs = if (success) now - AGO_MS else null, error = error)

    fun cloud(providerId: String, state: DebugProviderState, now: Long): DebugCloudView {
        val authorized = ProviderAuthState(ProviderAuthPhase.AUTHORIZED, credentialId = "debug")
        val signedOut = ProviderAuthState(ProviderAuthPhase.SIGNED_OUT)
        fun view(auth: ProviderAuthState = authorized, enabled: Boolean = true, error: SyncError? = null,
                 status: ProviderStatus? = null, migration: MigrationState? = null) =
            DebugCloudView(auth, enabled, error, status?.let { mapOf(providerId to it) }.orEmpty(), migration)
        return when (state) {
            DebugProviderState.OFF -> view(auth = signedOut, enabled = false)
            DebugProviderState.OK -> view(status = status(providerId, ProviderPhase.IDLE, now))
            DebugProviderState.RUNNING -> view(status = status(providerId, ProviderPhase.RUNNING, now))
            DebugProviderState.CHOICE -> view(enabled = false, error = SyncError.INITIAL_CHOICE_REQUIRED)
            DebugProviderState.OFFLINE -> view(status = status(providerId, ProviderPhase.WAITING_NETWORK, now))
            DebugProviderState.ERROR -> view(status = status(providerId, ProviderPhase.WAITING_RETRY, now, SyncError.QUOTA))
            DebugProviderState.REAUTH -> view(auth = ProviderAuthState(ProviderAuthPhase.REAUTH_REQUIRED), enabled = false)
            DebugProviderState.MIGRATING -> view(status = status(providerId, ProviderPhase.IDLE, now), migration = MigrationState.PENDING)
            DebugProviderState.MIGRATION_FAILED -> view(status = status(providerId, ProviderPhase.IDLE, now), migration = MigrationState.FAILED)
            // A 409 is a Plasma Sync notion; a cloud shows the same two versions of data it would.
            DebugProviderState.REJECTED -> view(enabled = false, error = SyncError.GENERATION_CONFLICT)
        }
    }

    fun plasma(state: DebugProviderState, now: Long): PlasmaSyncStatus {
        val ok = PlasmaRoute(enabled = true, lastSuccessMs = now - AGO_MS)
        return when (state) {
            DebugProviderState.OFF -> PlasmaSyncStatus(PlasmaSyncAuthState.DISCONNECTED, PlasmaRoute())
            DebugProviderState.OK -> PlasmaSyncStatus(PlasmaSyncAuthState.AUTHORIZED, ok)
            DebugProviderState.RUNNING -> PlasmaSyncStatus(PlasmaSyncAuthState.AUTHORIZED, ok.copy(running = true))
            DebugProviderState.CHOICE -> PlasmaSyncStatus(PlasmaSyncAuthState.AUTHORIZED, PlasmaRoute(needsChoice = true))
            DebugProviderState.OFFLINE -> PlasmaSyncStatus(PlasmaSyncAuthState.AUTHORIZED, ok.copy(problem = PlasmaProblem.OFFLINE))
            DebugProviderState.ERROR -> PlasmaSyncStatus(PlasmaSyncAuthState.AUTHORIZED, ok.copy(problem = PlasmaProblem.SERVER_FULL))
            DebugProviderState.REAUTH -> PlasmaSyncStatus(PlasmaSyncAuthState.REAUTH_REQUIRED, ok.copy(problem = PlasmaProblem.REVOKED))
            DebugProviderState.MIGRATING -> PlasmaSyncStatus(PlasmaSyncAuthState.AUTHORIZED, ok, MigrationState.PENDING)
            DebugProviderState.MIGRATION_FAILED -> PlasmaSyncStatus(PlasmaSyncAuthState.AUTHORIZED, ok, MigrationState.FAILED)
            DebugProviderState.REJECTED -> PlasmaSyncStatus(PlasmaSyncAuthState.AUTHORIZED,
                PlasmaRoute(enabled = false, switchRejected = true, problem = PlasmaProblem.UPDATE_REQUIRED))
        }
    }

    private const val AGO_MS = 5 * 60_000L
}

/** Debug-only (SYNC-EMU): the Plasma Sync sheet opens from the actions' `signedIn`, not from the route.
 *  A linked fixture answers as a signed-in TV with a saved server and no devices; everything else is real. */
internal class DebugPlasmaActions(private val real: PlasmaSyncActions, private val fixture: PlasmaSyncStatus) : PlasmaSyncActions by real {
    override val signedIn get() = fixture.linked
    override suspend fun saved() = if (fixture.linked) SavedPlasmaServer("http://debug.local:8080", "Debug server", "Debug TV") else real.saved()
    override suspend fun devices() = if (fixture.linked) emptyList() else real.devices()
}
