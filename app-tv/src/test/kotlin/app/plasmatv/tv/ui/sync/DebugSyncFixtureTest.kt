package app.plasmatv.tv.ui.sync

import app.plasmatv.core.sync.MigrationState
import app.plasmatv.core.sync.ProviderPhase
import app.plasmatv.core.sync.SyncError
import app.plasmatv.providers.sync.objectstore.ProviderAuthPhase
import app.plasmatv.providers.sync.plasmasync.PlasmaSyncAuthState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * SYNC-EMU: debug-only provider states for the «Синхронизация» settings page on the emulator
 * (launch extra `plasmatv.debug.sync_fixture`). The fixture feeds the SAME mapping the real
 * controllers feed; these tests pin what each state hands to it.
 */
class DebugSyncFixtureTest {
    private val now = 1_000_000_000L

    @Test fun `parse reads one state per provider`() {
        assertEquals(mapOf("gd" to DebugProviderState.OK, "od" to DebugProviderState.CHOICE,
            "yd" to DebugProviderState.OFFLINE, "plasma" to DebugProviderState.REJECTED),
            DebugSyncFixture.parse("gd:ok,od:choice,yd:offline,plasma:rejected"))
    }

    @Test fun `parse refuses unknown input`() {
        assertNull(DebugSyncFixture.parse(null))
        assertNull(DebugSyncFixture.parse("gd:bogus"))
        assertNull(DebugSyncFixture.parse("zz:ok"))
        assertNull(DebugSyncFixture.parse("off"))
    }

    @Test fun `ok is signed in enabled and exchanged a moment ago`() {
        val cloud = DebugSyncFixture.cloud("google", DebugProviderState.OK, now)
        assertEquals(ProviderAuthPhase.AUTHORIZED, cloud.auth.phase)
        assertTrue(cloud.enabled)
        assertNull(cloud.error)
        val status = cloud.status.getValue("google")
        assertEquals(ProviderPhase.IDLE, status.phase)
        assertEquals(true, (status.lastSuccessMs ?: 0L) in 1 until now)
    }

    @Test fun `choice waits for the data question`() {
        val cloud = DebugSyncFixture.cloud("onedrive", DebugProviderState.CHOICE, now)
        assertFalse(cloud.enabled)
        assertEquals(SyncError.INITIAL_CHOICE_REQUIRED, cloud.error)
    }

    @Test fun `offline waits for the network and reauth asks to sign in`() {
        assertEquals(ProviderPhase.WAITING_NETWORK,
            DebugSyncFixture.cloud("yandex", DebugProviderState.OFFLINE, now).status.getValue("yandex").phase)
        assertEquals(ProviderAuthPhase.REAUTH_REQUIRED, DebugSyncFixture.cloud("yandex", DebugProviderState.REAUTH, now).auth.phase)
    }

    @Test fun `migration states are passed through`() {
        assertEquals(MigrationState.PENDING, DebugSyncFixture.cloud("google", DebugProviderState.MIGRATING, now).migration)
        assertEquals(MigrationState.FAILED, DebugSyncFixture.cloud("google", DebugProviderState.MIGRATION_FAILED, now).migration)
    }

    @Test fun `plasma rejected is the 409 of an old server`() {
        val status = DebugSyncFixture.plasma(DebugProviderState.REJECTED, now)
        assertEquals(PlasmaSyncAuthState.AUTHORIZED, status.auth)
        assertTrue(status.route.switchRejected)
        assertEquals(PlasmaProblem.UPDATE_REQUIRED, status.route.problem)
        assertTrue(status.linked)
    }

    @Test fun `plasma off is disconnected`() {
        assertFalse(DebugSyncFixture.plasma(DebugProviderState.OFF, now).linked)
    }

    /** The Plasma Sync sheet opens from the actions' `signedIn`, not from the route: the fixture wraps
     *  the real actions so a linked fixture opens the connected panel with its 409 row. */
    @Test fun `the sheet of a linked plasma fixture opens connected`() = kotlinx.coroutines.runBlocking {
        val real = object : PlasmaSyncActions {
            override val signedIn = false
            override suspend fun saved() = SavedPlasmaServer("", null, "")
            override suspend fun discover() = emptyList<app.plasmatv.tv.data.DiscoveredPlasmaSyncServer>()
            override suspend fun check(address: String): app.plasmatv.providers.sync.plasmasync.PlasmaSyncServer = error("unused")
            override suspend fun login(address: String, serverName: String?, password: String, deviceName: String): PendingChoice? = error("unused")
            override suspend fun saveDeviceName(name: String) = Unit
            override suspend fun connect(): PendingChoice? = error("unused")
            override suspend fun devices() = listOf(app.plasmatv.tv.data.sync.PlasmaSyncDevice("x", "Real", false, null))
            override suspend fun revoke(deviceId: String) = Unit
            override suspend fun pause() = Unit
            override suspend fun signOut() = Unit
            override fun syncNow() = Unit
        }
        val linked = DebugPlasmaActions(real, DebugSyncFixture.plasma(DebugProviderState.REJECTED, now))
        assertTrue(linked.signedIn)
        assertTrue(linked.saved().address.isNotEmpty())
        assertTrue(linked.devices().isEmpty())
        assertFalse(DebugPlasmaActions(real, DebugSyncFixture.plasma(DebugProviderState.OFF, now)).signedIn)
    }
}
