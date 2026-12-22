package app.plasmatv.tv.ui.navigation

import app.plasmatv.core.model.media.MediaId
import app.plasmatv.core.model.media.MediaType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DeepLinkTest {
    private fun title(uri: String?) = (DeepLink.parse(uri) as? DeepLink.Result.Title)?.id

    @Test fun movieAndSeries() {
        assertEquals(MediaId.tmdb(MediaType.MOVIE, 157336), title("plasma://title/tmdb:movie:157336"))
        assertEquals(MediaId.tmdb(MediaType.SERIES, 1399), title("plasma://title/tmdb:tv:1399"))
    }

    @Test fun kinopoiskUsesItsOwnNamespace() {
        val id = MediaId(MediaId.KINOPOISK, MediaType.MOVIE, "123")
        assertEquals(id, title(DeepLink.title(id)))
        assertInvalid("plasma://title/kinopoisk:movie:0123")
    }

    @Test fun keyIsTheMediaIdKey() {
        val id = MediaId.tmdb(MediaType.SERIES, 42)
        assertEquals("plasma://title/tmdb:tv:42", DeepLink.title(id))
        assertEquals(id, title(DeepLink.title(id)))
    }

    @Test fun schemeAndHostIgnoreCaseTrailingSlashAndEncodedColons() {
        assertEquals(MediaId.tmdb(MediaType.MOVIE, 7), title("PLASMA://Title/tmdb:movie:7/"))
        assertEquals(MediaId.tmdb(MediaType.MOVIE, 7), title("plasma://title/tmdb%3Amovie%3a7"))
    }

    @Test fun queryAndFragmentAreIgnored() {
        assertEquals(MediaId.tmdb(MediaType.MOVIE, 5), title("plasma://title/tmdb:movie:5?utm_source=launcher&play=1#x"))
    }

    @Test fun unknownTypeIsInvalid() {
        assertInvalid("plasma://title/tmdb:person:5")
        assertInvalid("plasma://title/tmdb:series:5")
    }

    @Test fun nonNumericOrNonPositiveIdIsInvalid() {
        assertInvalid("plasma://title/tmdb:movie:abc")
        assertInvalid("plasma://title/tmdb:movie:-3")
        assertInvalid("plasma://title/tmdb:movie:0")
        assertInvalid("plasma://title/tmdb:movie:007")
        assertInvalid("plasma://title/tmdb:movie:99999999999999999999")
    }

    @Test fun extraSegmentsAreInvalid() {
        assertInvalid("plasma://title/tmdb:movie:5/play")
        assertInvalid("plasma://title/x/tmdb:movie:5")
        assertInvalid("plasma://title/tmdb:movie:5:1")
    }

    @Test fun emptyOrForeignLinksAreInvalid() {
        listOf(null, "", "   ", "plasma://title", "plasma://title/", "plasma://title//", "plasma://player/tmdb:movie:5",
            "https://title/tmdb:movie:5", "plasma:title/tmdb:movie:5", "plasma://title/imdb:movie:5", "plasma://title/tmdb:movie:")
            .forEach(::assertInvalid)
    }

    private fun assertInvalid(uri: String?) = assertEquals("$uri", DeepLink.Result.Invalid, DeepLink.parse(uri))

    @Test fun linkOpensCardAboveHomeAndBackLeadsHome() {
        val stack = mutableListOf<Route>()
        val nav = Navigator(stack)
        nav.section(Catalog)
        nav.open(Details("tmdb:movie:1"))
        nav.openFromLink(Details("tmdb:tv:2"))
        assertEquals(listOf(Home, Details("tmdb:tv:2")), stack)
        nav.back()
        assertEquals(listOf<Route>(Home), stack)
        assertFalse(nav.back())
    }

    @Test fun repeatedLinkDoesNotDuplicate() {
        val stack = mutableListOf<Route>()
        val nav = Navigator(stack)
        nav.openFromLink(Details("tmdb:movie:1"))
        nav.openFromLink(Details("tmdb:movie:1"))
        assertEquals(listOf(Home, Details("tmdb:movie:1")), stack)
    }

    @Test fun backFromTheCardOfTheStartingLinkLeavesTheApp() {
        val stack = mutableListOf<Route>()
        val nav = Navigator(stack)
        nav.openFromLink(Details("tmdb:movie:1"), cold = true)
        val card = stack.last()
        assertTrue(nav.exitsApp)
        assertFalse(nav.back())
        assertEquals(listOf(Home, card), stack)

        nav.open(Details("tmdb:movie:2"))
        assertFalse(nav.exitsApp)
        assertTrue(nav.back())
        assertTrue(nav.exitsApp)
    }

    @Test fun linkIntoARunningAppDoesNotLeaveIt() {
        val nav = Navigator(mutableListOf())
        nav.openFromLink(Details("tmdb:movie:1"))
        assertFalse(nav.exitsApp)
    }

    @Test fun newerLinkOverTheStartingCardStillLeavesTheApp() {
        val stack = mutableListOf<Route>()
        val nav = Navigator(stack)
        nav.openFromLink(Details("tmdb:movie:1"), cold = true)
        nav.openFromLink(Details("tmdb:movie:1"))
        assertEquals(listOf(Home, Details("tmdb:movie:1", fromLauncher = true)), stack)
        nav.open(Details("tmdb:movie:3"))
        nav.openFromLink(Details("tmdb:tv:2"))
        assertEquals(listOf(Home, Details("tmdb:tv:2", fromLauncher = true)), stack)
        assertTrue(nav.exitsApp)
    }

    @Test fun menuMakesTheAppScreensTheWayBack() {
        val stack = mutableListOf<Route>()
        val nav = Navigator(stack)
        nav.openFromLink(Details("tmdb:movie:1"), cold = true)
        nav.section(Catalog)
        nav.open(Details("tmdb:movie:1"))
        assertFalse(nav.exitsApp)
        nav.openFromLink(Details("tmdb:tv:2"))
        assertFalse(nav.exitsApp)
    }
}
