package app.plasmatv.tv.data

import app.plasmatv.core.sync.SyncError
import app.plasmatv.core.sync.SyncFailure
import app.plasmatv.providers.sync.plasmasync.PlasmaSyncServer
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PlasmaSyncDiscoveryTest {
    private val announcement = mapOf("protocol" to "1", "serverId" to "server")
    private val server = PlasmaSyncServer("server", "0.2.1", "http://192.168.1.1:8080/")

    @Test fun advertisedBuildVersionTakesPriority() = runTest {
        assertEquals("0.2.1", plasmaSyncVersion(announcement + ("version" to "0.2.1")) {
            error("No HTTP lookup needed when TXT carries the version")
        })
    }

    @Test fun currentServerAnnouncementUsesInfoForTheMatchingServer() = runTest {
        assertEquals("0.2.1", plasmaSyncVersion(announcement) { server })
        assertNull(plasmaSyncVersion(announcement) { server.copy(serverId = "other") })
    }

    @Test fun unavailableInfoLeavesVersionUnknown() = runTest {
        assertNull(plasmaSyncVersion(announcement) { throw SyncFailure(SyncError.OFFLINE) })
        assertNull(plasmaSyncVersion(announcement) { awaitCancellation() })
    }
}
