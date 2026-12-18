package app.plasmatv.tv.ui

import app.plasmatv.design.EpisodeNumber
import app.plasmatv.design.WatchState
import app.plasmatv.design.WatchWords
import app.plasmatv.design.remainingWords
import app.plasmatv.design.watchStatusText
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** A58-POLISH: the watch status on cards follows the profile language (docs/30), not a fixed Russian text. */
class WatchStatusLanguageTest {
    private val en = WatchWords.of("en-US")
    private val cyrillic = Regex("[А-Яа-яЁё]")
    private val states = listOf(
        WatchState.InProgress(4_360_000, 10_420_000),
        WatchState.InProgress(1_744_000, 1_744_000 + 47 * 60_000L + 30_000, EpisodeNumber(1, 3)),
        WatchState.InProgress(0, 46 * 60_000L + 10_000),
        WatchState.InProgress(0, 120 * 60_000L, EpisodeNumber(2, 7)),
        WatchState.Watched(0, seasons = 1), WatchState.Watched(0, seasons = 2), WatchState.Watched(0, seasons = 5),
        WatchState.Watched(1_731_400_000_000L), WatchState.Watched(0),
    )

    @Test fun `english profile has no Cyrillic in any watch status`() {
        for (state in states) for (wide in listOf(true, false)) {
            val text = watchStatusText(state, wide, en)
            assertTrue("$state wide=$wide -> $text", text == null || !cyrillic.containsMatchIn(text))
        }
        assertTrue(!cyrillic.containsMatchIn(remainingWords(0, 90 * 60_000L, en).orEmpty()))
        for (label in listOf(en.badgeWatching, en.badgeWatched, en.newEpisode)) assertTrue(label, !cyrillic.containsMatchIn(label))
    }

    @Test fun `english status texts`() {
        assertEquals("At 1:12:40 · 1 h 41 min left", watchStatusText(WatchState.InProgress(4_360_000, 10_420_000), true, en))
        assertEquals("S1 E3 · at 29:04 · 47 min left", watchStatusText(WatchState.InProgress(1_744_000, 1_744_000 + 47 * 60_000L + 30_000, EpisodeNumber(1, 3)), true, en))
        assertEquals("46 min left", watchStatusText(WatchState.InProgress(0, 46 * 60_000L + 10_000), false, en))
        assertEquals("S2 E7 · 2 h left", watchStatusText(WatchState.InProgress(0, 120 * 60_000L, EpisodeNumber(2, 7)), false, en))
        assertEquals("Watched · 1 season", watchStatusText(WatchState.Watched(0, seasons = 1), true, en))
        assertEquals("Watched · 5 seasons", watchStatusText(WatchState.Watched(0, seasons = 5), true, en))
        assertEquals("Watched", watchStatusText(WatchState.Watched(0), true, en))
        assertEquals("Watched November 12", watchStatusText(WatchState.Watched(1_731_400_000_000L), true, en, java.time.ZoneOffset.UTC))
        assertNull(watchStatusText(WatchState.None, true, en))
    }

    @Test fun `unknown language is Russian`() {
        assertEquals("Ещё 46 мин", watchStatusText(WatchState.InProgress(0, 46 * 60_000L + 10_000), false, WatchWords.of("de-DE")))
    }
}
