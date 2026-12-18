package app.plasmatv.tv.remote

import app.plasmatv.tv.ui.navigation.*
import kotlinx.serialization.json.Json
import kotlinx.serialization.encodeToString
import kotlinx.serialization.decodeFromString
import org.junit.Assert.*
import org.junit.Test
import app.plasmatv.remote.protocol.*

class PlayCommandsTest {
    @Test fun manualReleaseBrowserIsTheReturnScreen() {
        val previous = Sources("tmdb:movie:1")
        val stack = mutableListOf<Route>(Home, previous)
        val nav = Navigator(stack)
        assertTrue(nav.openFromRemote(Sources("tmdb:movie:2", releaseId = "release", remoteOperationId = "operation")))
        val origin = (nav.top as Sources).playerOrigin
        assertEquals(PlayerOrigin.Screen(previous), origin)
        assertTrue(stack.contains(previous))
        nav.back()
        assertEquals(previous, nav.top)
        nav.openFromRemote(Sources("tmdb:movie:2", releaseId = "release", remoteOperationId = "operation"))
        nav.returnFromPlayer(origin)
        assertEquals(previous, nav.top)
    }
    @Test fun autoUsesWatchAndReleaseRetainsEngineFileIdentity() {
        val auto = remotePlayRoute(Command("id", "play.auto", PlayAutoArgs("tmdb:tv:1", EpisodeRef(2, 7))), "operation") { _, _ -> error("auto must not resolve a release") }
        assertTrue(auto.auto)
        assertEquals(2, auto.season)
        assertEquals(7, auto.episode)
        assertEquals("operation", auto.remoteOperationId)
        val manual = remotePlayRoute(Command("id", "play.release", PlayReleaseArgs("tmdb:tv:1", "release", "endpoint", "hash", "17", EpisodeRef(2, 7))), "operation") { id, source ->
            assertEquals("release", id); assertEquals("endpoint", source); "hash"
        }
        assertFalse(manual.auto)
        assertEquals("17", manual.fileId)
        assertEquals("hash", manual.infoHash)
    }
    @Test fun remoteReleasePreservesOriginAndReplacesOldPlayer() {
        val stack = mutableListOf<Route>(Home, History)
        val nav = Navigator(stack)
        nav.openFromRemote(Sources("tmdb:movie:1", releaseId = "release", fileId = "7", remoteOperationId = "one"))
        assertEquals(PlayerOrigin.Screen(History), (nav.top as Sources).playerOrigin)
        assertFalse(nav.openFromRemote(Sources("tmdb:movie:2", auto = true, remoteOperationId = "two")))
        assertEquals(3, stack.size)
        nav.returnFromPlayer((nav.top as Sources).playerOrigin)
        assertEquals(History, nav.top)
    }
    @Test fun extendedAndLegacyStackRestore() {
        val old = Json.decodeFromString<Sources>("""{"mediaKey":"tmdb:tv:1","auto":true}""")
        assertNull(old.releaseId)
        val route = old.copy(releaseId = "opaque", sourceId = "endpoint", infoHash = "hash", fileId = "9", remoteOperationId = "op")
        assertEquals(route, Json.decodeFromString<Sources>(Json.encodeToString(route)))
        val stack: List<Route> = listOf(Home, Details("tmdb:tv:1"), route)
        assertEquals(stack, Json.decodeFromString<List<Route>>(Json.encodeToString(stack)))
    }
    @Test fun backgroundRequestIsRetainedAndLatestWins() {
        val requests = RemoteNavigationRequests()
        val first = RemoteNavigationRequests.Request(Sources("tmdb:movie:1", remoteOperationId = "a"), "profile")
        val second = first.copy(route = Sources("tmdb:movie:2", remoteOperationId = "b"))
        requests.submit(first); requests.submit(second); requests.handled(first)
        assertEquals(second, requests.requests.value)
        requests.cancel("a"); assertEquals(second, requests.requests.value)
        requests.handled(second); assertNull(requests.requests.value)
    }
}
