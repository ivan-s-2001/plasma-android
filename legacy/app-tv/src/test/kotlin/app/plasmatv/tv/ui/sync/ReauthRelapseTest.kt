package app.plasmatv.tv.ui.sync

import app.plasmatv.providers.sync.plasmasync.PlasmaSyncServer
import app.plasmatv.tv.data.DiscoveredPlasmaSyncServer
import app.plasmatv.tv.data.sync.PlasmaSyncDevice
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Regression for the second revoke: after a successful re-sign-in the panel must be able to show
 * «Нужен вход» again. Without resetting the flag in showConnected(), serverRevoked() silently returns.
 * The test passes on the fixed code and fails if that reset is removed.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ReauthRelapseTest {
    private class Actions : PlasmaSyncActions {
        override var signedIn = false
        override suspend fun saved() = SavedPlasmaServer("http://192.0.2.10:8080/", "Дом", "ТВ")
        override suspend fun discover(): List<DiscoveredPlasmaSyncServer> = emptyList()
        override suspend fun check(address: String) = PlasmaSyncServer("srv", "1.0.0", address)
        override suspend fun login(address: String, serverName: String?, password: String, deviceName: String): PendingChoice? {
            signedIn = true
            return null
        }
        override suspend fun saveDeviceName(name: String) = Unit
        override suspend fun connect(): PendingChoice? = null
        override suspend fun devices(): List<PlasmaSyncDevice> = emptyList()
        override suspend fun revoke(deviceId: String) = Unit
        override suspend fun pause() = Unit
        override suspend fun signOut() { signedIn = false }
        override fun syncNow() = Unit
    }

    @Test fun `a second revoke after a new sign-in reopens the sign-in form`() = runTest(StandardTestDispatcher()) {
        val actions = Actions()
        val flow = PlasmaSyncFlow(backgroundScope, actions) { }
        flow.open(reauth = true)
        runCurrent()
        assertTrue(flow.state.value.revoked)
        flow.setPassword("fixture-password")
        flow.connect()
        runCurrent()
        assertEquals(PlasmaStep.CONNECTED, flow.state.value.step)
        assertFalse("a new sign-in must clear the revoke flag", flow.state.value.revoked)

        // The same server rejects the new grant while the connected panel is open.
        actions.signedIn = false
        flow.serverRevoked()
        assertEquals(PlasmaStep.LOGIN, flow.state.value.step)
        assertEquals(PlasmaCheck.Failed(PlasmaProblem.REVOKED), flow.state.value.check)
        assertTrue(flow.state.value.revoked)
    }
}
