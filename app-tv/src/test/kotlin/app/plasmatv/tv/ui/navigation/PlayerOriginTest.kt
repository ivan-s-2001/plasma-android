package app.plasmatv.tv.ui.navigation

import kotlinx.serialization.encodeToString
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Test

/** Stack effect and saved form of the origin; the launch table itself is in SourcesBackTest. */
class PlayerOriginTest {
    private val key = "tmdb:tv:1399"
    private fun returned(origin: PlayerOrigin, initial: List<Route>): Route {
        val nav = Navigator(initial.toMutableList())
        nav.returnFromPlayer(origin)
        return nav.top
    }
    @Test fun repeatedExitKeepsTheLaunchCard() {
        val card = Details(key)
        val nav = Navigator(mutableListOf(Home, card, Sources(key)))
        repeat(2) { nav.returnFromPlayer(PlayerOrigin.Screen(card)) }
        assertEquals(card, nav.top)
    }
    @Test fun releasesAndFilesStayInTheirSourcesEntry() {
        val sources = Sources(key, season = 2, episode = 3)
        assertEquals(sources, returned(PlayerOrigin.Releases, listOf(Home, sources)))
        assertEquals(sources, returned(PlayerOrigin.Files, listOf(Home, sources)))
    }
    @Test fun serializedRouteRestoresOriginAndMissingCard() {
        val route = Sources(key, resume = true, playerOrigin = PlayerOrigin.Screen(Details(key)))
        val restored = Json.decodeFromString<Sources>(Json.encodeToString(route))
        assertEquals(route, restored)
        assertEquals(Details(key), returned(restored.playerOrigin, listOf(Home, restored)))
    }
    @Test fun cardOpenedByTheStartingLinkSurvivesSaving() {
        val card = Details(key, fromLauncher = true)
        assertEquals(card, Json.decodeFromString<Details>(Json.encodeToString(card)))
    }
    @Test fun episodeAndReleaseSwitchKeepOriginalHome() {
        val launch = Sources(key, playerOrigin = PlayerOrigin.Screen(Home))
        val next = launch.copy(season = 2, episode = 4)
        assertEquals(Home, returned(next.playerOrigin, listOf(Home, launch, next)))
    }
}
