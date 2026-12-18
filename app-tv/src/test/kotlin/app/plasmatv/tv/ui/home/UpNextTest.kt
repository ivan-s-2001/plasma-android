package app.plasmatv.tv.ui.home

import app.plasmatv.core.model.media.*
import app.plasmatv.design.WatchState
import app.plasmatv.tv.data.history.ProgressEntity
import app.plasmatv.tv.data.history.SourceKey
import app.plasmatv.tv.data.history.UpNextSeed
import app.plasmatv.tv.data.history.WatchStates
import app.plasmatv.tv.data.history.WatchedEntity
import app.plasmatv.tv.data.history.continueEntries
import app.plasmatv.tv.data.recommendations.SeriesAiring
import app.plasmatv.tv.data.history.episodeKey
import java.time.LocalDate
import org.junit.Assert.*
import org.junit.Test

class UpNextTest {
    private val today = LocalDate.of(2026, 11, 24)
    private val id = MediaId.tmdb(MediaType.SERIES, 7)
    private val summary = MediaSummary(id, "Сериал", null, 2020, null, emptyList(), null, Artwork(null, null))
    private fun ref(season: Int, episode: Int) = EpisodeRef(id, season, episode)
    private fun viewedAt(daysAgo: Long) = today.minusDays(daysAgo).atTime(12, 0).atZone(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli()
    private fun seed(season: Int, episode: Int, viewedDaysAgo: Long = 1) = UpNextSeed(id, ref(season, episode), viewedAt(viewedDaysAgo), SourceKey("btih:aa/1"))
    private fun season(n: Int, count: Int) = SeasonSummary(n, "С$n", count, null, null)
    private fun details(aired: EpisodeRef?, daysAgo: Long = 3, vararg seasons: SeasonSummary) = SeriesAiring(summary,
        seasons.toList(), aired?.let { EpisodeSummary(it, "E", null, today.minusDays(daysAgo), null, null) })
    private val words = object : UpNextWords {
        override fun number(season: Int, episode: Int) = "S$season E$episode"
        override fun next(number: String) = "next|$number"
        override fun aired(number: String, daysAgo: Int) = "aired|$number|$daysAgo"
    }
    private val s1 = season(1, 8)
    private val s2 = season(2, 10)

    @Test fun `next episode of the same season that has aired`() {
        val next = upNextOf(seed(1, 3), details(ref(1, 8), 60, season(0, 2), s1), emptyMap(), today)!!
        assertEquals(ref(1, 4), next.episode)
        // Not the latest aired episode and long ago: «Следующая серия».
        assertFalse(next.isNew)
        assertNull(next.airDate)
        assertEquals("next|S1 E4", upNextCaption(next, today, words))
    }

    @Test fun `next episode of a series left more than sixty days ago is dropped, a new one stays`() {
        val old = details(ref(1, 8), 90, s1)
        assertNotNull(upNextOf(seed(1, 3, viewedDaysAgo = 60), old, emptyMap(), today))
        assertNull(upNextOf(seed(1, 3, viewedDaysAgo = 61), old, emptyMap(), today))
        // The same long absence, but the next episode is the fresh one: still offered as new.
        val fresh = upNextOf(seed(1, 7, viewedDaysAgo = 400), details(ref(1, 8), 3, s1), emptyMap(), today)!!
        assertTrue(fresh.isNew)
    }

    @Test fun `latest aired episode inside the window is new`() {
        val next = upNextOf(seed(1, 7), details(ref(1, 8), 3, s1), emptyMap(), today)!!
        assertEquals(ref(1, 8), next.episode)
        assertTrue(next.isNew)
        assertEquals("aired|S1 E8|3", upNextCaption(next, today, words))
    }

    @Test fun `window edge is 28 days`() {
        assertTrue(upNextOf(seed(1, 7), details(ref(1, 8), 28, s1), emptyMap(), today)!!.isNew)
        assertFalse(upNextOf(seed(1, 7), details(ref(1, 8), 29, s1), emptyMap(), today)!!.isNew)
    }

    @Test fun `new episode is behind a newer unwatched one only when it is the next one`() {
        // Two episodes behind a weekly show: the next one is older than the latest, so it is not «new».
        assertFalse(upNextOf(seed(1, 5), details(ref(1, 8), 3, s1), emptyMap(), today)!!.isNew)
    }

    @Test fun `season boundary goes to episode one of the next season`() {
        val next = upNextOf(seed(1, 8), details(ref(2, 1), 2, s1, s2), emptyMap(), today)!!
        assertEquals(ref(2, 1), next.episode)
        assertTrue(next.isNew)
        assertEquals("aired|S2 E1|2", upNextCaption(next, today, words))
    }

    @Test fun `next season not aired yet gives nothing`() {
        assertNull(upNextOf(seed(1, 8), details(ref(1, 8), 40, s1, s2), emptyMap(), today))
    }

    @Test fun `next episode not aired yet gives nothing`() {
        assertNull(upNextOf(seed(1, 8), details(ref(1, 8), 1, s1), emptyMap(), today))
        assertNull(upNextOf(seed(2, 2), details(ref(2, 1), 5, s1, s2), emptyMap(), today))
    }

    @Test fun `specials never count`() {
        assertNull(upNextOf(seed(0, 1), details(ref(1, 8), 3, season(0, 3), s1), emptyMap(), today))
        // The latest aired episode is a special: nothing to compare with.
        assertNull(upNextOf(seed(1, 3), details(ref(0, 2), 3, season(0, 3), s1), emptyMap(), today))
        // Season 0 is skipped when walking to the next season.
        val next = upNextOf(seed(1, 8), details(ref(2, 1), 2, season(0, 3), s1, s2), emptyMap(), today)!!
        assertEquals(ref(2, 1), next.episode)
    }

    @Test fun `already watched next episode is not offered`() {
        val states = mapOf(episodeKey(ref(1, 4)) to WatchState.Watched(5))
        assertEquals(ref(1, 5), upNextOf(seed(1, 3), details(ref(1, 8), 3, s1), states, today)?.episode)
        assertNull(upNextOf(seed(1, 3), details(ref(1, 4), 3, s1), states, today))
    }

    @Test fun `unknown seasons fall back to the aired episode`() {
        assertEquals(ref(1, 4), upNextOf(seed(1, 3), details(ref(1, 6), 3), emptyMap(), today)!!.episode)
        assertNull(upNextOf(seed(1, 6), details(ref(1, 6), 3), emptyMap(), today))
    }

    @Test fun `unknown latest aired episode gives nothing`() {
        assertNull(upNextOf(seed(1, 3), details(null, 3, s1), emptyMap(), today))
    }

    @Test fun `caption passes the days since airing, plural forms live in the string resources`() {
        fun caption(daysAgo: Long) = upNextCaption(UpNext(id, ref(1, 1), true, today.minusDays(daysAgo), 0), today, words)
        assertEquals("aired|S1 E1|0", caption(0))
        assertEquals("aired|S1 E1|1", caption(1))
        assertEquals("aired|S1 E1|5", caption(5))
        assertEquals("aired|S1 E1|21", caption(21))
        fun quantities(dir: String): Set<String> {
            val xml = java.io.File("src/main/res/$dir/strings.xml").readText()
            val block = Regex("<plurals name=\"home_aired_days_ago\">(.*?)</plurals>", RegexOption.DOT_MATCHES_ALL).find(xml)!!.groupValues[1]
            return Regex("quantity=\"(\\w+)\"").findAll(block).map { it.groupValues[1] }.toSet()
        }
        assertEquals(setOf("one", "few", "many", "other"), quantities("values"))
        assertEquals(setOf("one", "other"), quantities("values-en"))
    }

    @Test fun `new episodes come first, the rest by last viewing`() {
        data class Item(val name: String, val isNew: Boolean, val at: Long)
        val items = listOf(Item("old", false, 100), Item("newA", true, 50), Item("recent", false, 300), Item("newB", true, 80))
        assertEquals(listOf("newB", "newA", "recent", "old"), orderContinue(items, { it.isNew }, { it.at }).map { it.name })
    }

    // — seeds from the history —

    private fun row(key: String, finished: Boolean, at: Long) = ProgressEntity(key, "btih:aa/1", "aa", "f.mkv", null, if (finished) 5_900_000 else 1_000_000, 6_000_000, finished, 0, "s", 1, at)

    @Test fun `seed only when the latest viewing of the series is a finished episode`() {
        val finished = WatchStates.upNextSeeds(listOf(row(episodeKey(ref(1, 2)), true, 5), row(episodeKey(ref(1, 1)), true, 3)))
        assertEquals(listOf(ref(1, 2)), finished.map { it.episode })
        // Newer unfinished viewing: it is a plain continue entry, not an up-next one.
        assertTrue(WatchStates.upNextSeeds(listOf(row(episodeKey(ref(1, 2)), true, 5), row(episodeKey(ref(1, 3)), false, 9))).isEmpty())
        // A file of the series that is not a confirmed episode has no number to continue from.
        assertTrue(WatchStates.upNextSeeds(listOf(row(id.key, true, 5))).isEmpty())
        // Movies are never seeds.
        assertTrue(WatchStates.upNextSeeds(listOf(row("tmdb:movie:1", true, 5))).isEmpty())
    }

    @Test fun `manual mark seeds next season only while at least as new as the viewing`() {
        val position = row(episodeKey(ref(1, 8)), false, viewedAt(2))
        val mark = WatchedEntity(position.entityKey, true, 0, viewedAt(1))
        val seeds = WatchStates.upNextSeeds(listOf(position), listOf(mark))
        assertEquals(mark.updatedAtMs, seeds.single().updatedAtMs)
        val next = upNextOf(seeds.single(), details(ref(2, 1), 2, s1, s2), emptyMap(), today)
        assertEquals(ref(2, 1), next?.episode)
        assertEquals(ref(1, 8), next?.markedEpisode)
        assertNull(upNextOf(seeds.single(), details(ref(1, 8), 2, s1, s2), emptyMap(), today))
        assertTrue(continueEntries(listOf(position), listOf(mark), 10).isEmpty())
        for (inactiveMark in listOf(mark.copy(updatedAtMs = viewedAt(3)), mark.copy(watched = false))) {
            assertTrue(WatchStates.upNextSeeds(listOf(position), listOf(inactiveMark)).isEmpty())
            assertEquals(position.positionMs, continueEntries(listOf(position), listOf(inactiveMark), 10).single().positionMs)
        }
        assertTrue(WatchStates.upNextSeeds(emptyList(), listOf(mark)).isEmpty())
    }

    @Test fun `removed series is gone because its rows are gone`() {
        assertTrue(WatchStates.upNextSeeds(emptyList()).isEmpty())
    }

    @Test fun `new episode caption without air date is the bare number, future date counts as today`() {
        val fresh = UpNext(id, ref(3, 2), isNew = true, airDate = null, viewedAtMs = 0)
        assertEquals("S3 E2", upNextCaption(fresh, today, words))
        assertEquals("aired|S3 E2|0", upNextCaption(fresh.copy(airDate = today.plusDays(1)), today, words))
        assertEquals("aired|S3 E2|1", upNextCaption(fresh.copy(airDate = today.minusDays(1)), today, words))
    }
}
