package app.plasmatv.tv.ui.navigation

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NavigatorTest {
    private val stack = mutableListOf<Route>()
    private val nav = Navigator(stack)

    @Test fun startsOnHome() {
        assertEquals(listOf(Home), stack)
        assertTrue(nav.atRootSection)
        assertFalse(nav.back())
    }

    @Test fun restoredStackWithoutHomeIsReset() {
        val broken = mutableListOf<Route>(Settings)
        Navigator(broken)
        assertEquals(listOf(Home), broken)
    }

    /** Owner's case: releases → "Настроить TorrServer" → Back returns to releases, menu → Главная works. */
    @Test fun settingsOpenedFromReleasesIsNestedAndHomeStaysReachable() {
        nav.open(Details("movie:tmdb:1"))
        nav.open(Sources("movie:tmdb:1"))
        nav.open(Settings)
        assertFalse(nav.atRootSection)
        assertEquals(Settings, nav.currentSection)

        assertTrue(nav.back())
        assertEquals(Sources("movie:tmdb:1"), nav.top)

        nav.open(Settings)
        nav.section(Home)
        assertEquals(listOf(Home), stack)
    }

    @Test fun menuSectionsReplaceEachOtherAboveHome() {
        nav.section(Catalog)
        nav.open(Details("movie:tmdb:2"))
        assertEquals(Catalog, nav.currentSection)
        nav.section(Search)
        assertEquals(listOf(Home, Search), stack)
        assertTrue(nav.atRootSection)
        nav.section(Home)
        assertEquals(listOf(Home), stack)
    }

    @Test fun openingTheShownPageTwiceDoesNotDuplicateIt() {
        nav.open(Details("movie:tmdb:3"))
        nav.open(Details("movie:tmdb:3"))
        assertEquals(2, stack.size)
        nav.open(Details("movie:tmdb:4"))
        assertEquals(3, stack.size)
    }

    @Test fun backFromRootSectionReturnsHome() {
        nav.section(Favorites)
        assertTrue(nav.back())
        assertEquals(listOf(Home), stack)
    }
}
