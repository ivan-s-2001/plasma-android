package app.plasmatv.tv.remote.settings

import app.plasmatv.core.sync.DeliveryScope
import app.plasmatv.core.sync.ProviderPhase
import app.plasmatv.core.sync.ProviderStatus
import app.plasmatv.core.sync.SyncError
import app.plasmatv.providers.sync.plasmasync.PlasmaSyncAuthState
import app.plasmatv.remote.protocol.ConnectionReason
import org.junit.Assert.assertEquals
import org.junit.Test

class PlasmaConnectionReasonTest {
    private fun route(phase: ProviderPhase = ProviderPhase.IDLE, error: SyncError? = null) =
        ProviderStatus("plasma-sync", DeliveryScope.PEER, phase, error = error)
    private fun reason(route: ProviderStatus?, auth: PlasmaSyncAuthState = PlasmaSyncAuthState.AUTHORIZED) =
        plasmaConnectionReason(auth, route)

    @Test fun authorizedFollowsTheRoute() {
        assertEquals(ConnectionReason.notConfigured, reason(null))
        assertEquals(ConnectionReason.notConfigured, reason(route(ProviderPhase.DISABLED, SyncError.OFFLINE)))
        assertEquals(ConnectionReason.invalidCredentials, reason(route(ProviderPhase.PAUSED, SyncError.AUTHORIZATION)))
        assertEquals(ConnectionReason.unreachable, reason(route(ProviderPhase.WAITING_RETRY, SyncError.OFFLINE)))
        assertEquals(ConnectionReason.ok, reason(route()))
    }

    @Test fun signInStateWinsWithoutAuthorization() {
        PlasmaSyncAuthState.entries.filter { it != PlasmaSyncAuthState.AUTHORIZED }.forEach { auth ->
            val expected = if (auth == PlasmaSyncAuthState.REAUTH_REQUIRED) ConnectionReason.invalidCredentials
            else ConnectionReason.notConfigured
            assertEquals(auth.name, expected, reason(route(), auth))
        }
    }
}
