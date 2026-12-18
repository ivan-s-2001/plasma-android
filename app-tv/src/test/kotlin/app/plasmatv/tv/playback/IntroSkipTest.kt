package app.plasmatv.tv.playback

import app.plasmatv.core.model.media.EpisodeRef
import app.plasmatv.core.model.media.MediaId
import app.plasmatv.core.model.media.MediaType
import app.plasmatv.tv.data.history.SourceKey
import org.junit.Assert.*
import org.junit.Test

class IntroSkipTest {
    @Test fun namesAndBounds() {
        for (name in listOf("INTRO", "Opening credits", "OP", "Заставка", "Вступление", "Опенинг")) {
            for (duration in listOf(20_000L, 180_000L)) {
                val chapter = IntroChapter(name, 600_000, 600_000 + duration)
                assertEquals(chapter, selectIntroChapter(listOf(chapter)))
            }
        }
        for (chapter in listOf(IntroChapter(null, 0, 60_000), IntroChapter("", 0, 60_000),
            IntroChapter("Episode", 0, 60_000), IntroChapter("Intro", -1, 60_000),
            IntroChapter("Intro", 600_001, 660_001), IntroChapter("Intro", 0, 19_999),
            IntroChapter("Intro", 0, 180_001), IntroChapter("Intro", 100_000, 0))) {
            assertNull(chapter.toString(), selectIntroChapter(listOf(chapter)))
        }
        assertNull(selectIntroChapter(emptyList()))
    }

    @Test fun earliestReliableChapterWins() {
        val early = IntroChapter("Opening", 30_000, 90_000)
        assertEquals(early, selectIntroChapter(listOf(IntroChapter("Intro", 120_000, 150_000), early)))
    }

    /** W6 R3: «op» must be its own word; Stop, The Operation, Pop Concert, Top Gun are not intros. */
    @Test fun opMatchesOnlyAsItsOwnWord() {
        for (name in listOf("OP", "OP 2", "OP1", "op-2", "The OP song", "ОПенинг", "Intro part")) {
            assertEquals(name, IntroChapter(name, 0, 60_000), selectIntroChapter(listOf(IntroChapter(name, 0, 60_000))))
        }
        for (name in listOf("Stop", "The Operation", "Pop Concert", "Top Gun", "Loop 1", "Opera")) {
            assertNull(name, selectIntroChapter(listOf(IntroChapter(name, 0, 60_000))))
        }
    }

    /** W6 R2: a chapter without ChapterTimeEnd borrows the start of the next chapter in time. */
    @Test fun chapterWithoutEndBorrowsNextChapterStart() {
        val repaired = normalizeIntroChapters(listOf(IntroChapter("Main", 100_000, 200_000),
            IntroChapter("Opening", 30_000, Long.MIN_VALUE + 1)))
        assertEquals(listOf(IntroChapter("Opening", 30_000, 100_000), IntroChapter("Main", 100_000, 200_000)), repaired)
        assertEquals(IntroChapter("Opening", 30_000, 100_000), selectIntroChapter(repaired))
    }

    /** W6 R2: the last chapter without an end has no next one: it never gives a button. */
    @Test fun lastChapterWithoutEndGetsNoOffer() {
        assertNull(selectIntroChapter(normalizeIntroChapters(listOf(IntroChapter("Opening", 30_000, Long.MIN_VALUE + 1)))))
        assertNull(selectIntroChapter(normalizeIntroChapters(listOf(
            IntroChapter("Episode", 0, 60_000), IntroChapter("Opening", 60_000, Long.MIN_VALUE + 1)))))
    }

    /** W6 R2: the borrowed end must still give the 20 s…3 min intro duration. */
    @Test fun borrowedEndMustStillFitIntroDuration() {
        assertEquals(IntroChapter("Opening", 30_000, 210_000), selectIntroChapter(normalizeIntroChapters(listOf(
            IntroChapter("Opening", 30_000, Long.MIN_VALUE + 1), IntroChapter("Main", 210_000, 500_000)))))
        assertNull(selectIntroChapter(normalizeIntroChapters(listOf(
            IntroChapter("Opening", 30_000, Long.MIN_VALUE + 1), IntroChapter("Main", 30_000 + 181_000, 500_000)))))
    }

    private val chapter = IntroChapter("Opening", 30_000, 90_000)

    @Test fun offerNearEndStaysUntilChapterEnd() {
        val window = IntroSkipWindow()
        assertTrue(window.visible(chapter, 87_000, 0))
        assertTrue(window.visible(chapter, 89_999, 2_999))
        assertFalse(window.visible(chapter, 90_000, 3_000))
    }

    @Test fun resumeAndBoundary() {
        assertFalse(IntroSkipWindow().visible(chapter, 29_999, 0))
        assertTrue(IntroSkipWindow().visible(chapter, 30_000, 0))
        assertTrue(IntroSkipWindow().visible(chapter, 87_999, 0))
        assertFalse(IntroSkipWindow().visible(chapter, 88_000, 0))
        assertFalse(IntroSkipWindow().visible(chapter, 100_000, 0))
        assertFalse(IntroSkipWindow().visible(null, 30_000, 0))
    }

    @Test fun timeoutDismissAndSeeksDoNotRepeat() {
        val window = IntroSkipWindow()
        assertTrue(window.visible(chapter, 40_000, 1_000))
        assertTrue(window.visible(chapter, 40_000, 8_999))
        assertFalse(window.visible(chapter, 40_000, 9_000))
        assertFalse(window.visible(chapter, 30_000, 10_000))
        for (position in listOf(0L, 90_000L, 100_000L)) {
            val seek = IntroSkipWindow()
            assertTrue(seek.visible(chapter, 35_000, 0))
            assertFalse(seek.visible(chapter, position, 1))
            assertFalse(seek.visible(chapter, 35_000, 2))
        }
        val dismissed = IntroSkipWindow()
        assertTrue(dismissed.visible(chapter, 30_000, 0))
        dismissed.dismiss()
        assertFalse(dismissed.visible(chapter, 31_000, 1))
    }

    /** W6 R6: the 8 s run only while the offer is on screen; hidden time does not count. */
    @Test fun timeoutCountsOnlyWhileDisplayed() {
        val window = IntroSkipWindow()
        assertTrue(window.visible(chapter, 35_000, 1_000, displayed = false))
        for (now in listOf(2_000L, 5_000L, 9_000L, 20_000L)) assertTrue(window.visible(chapter, 35_000, now, displayed = false))
        // 8 s of real display dismiss the offer; leaving the chapter dismisses it even hidden.
        assertTrue(window.visible(chapter, 35_000, 21_000, displayed = true))
        assertTrue(window.visible(chapter, 35_000, 28_999, displayed = true))
        assertFalse(window.visible(chapter, 35_000, 29_000, displayed = true))
        val hiddenExit = IntroSkipWindow()
        assertTrue(hiddenExit.visible(chapter, 35_000, 1_000, displayed = false))
        assertFalse(hiddenExit.visible(chapter, 90_000, 2_000, displayed = false))
    }

    @Test fun backDismissalScopeIsSeriesEpisodeNotRelease() {
        val series = MediaId.tmdb(MediaType.SERIES, 5)
        val episode = EpisodeRef(series, 1, 2)
        val first = SourceKey("btih:a/1")
        val second = SourceKey("btih:b/1")
        assertEquals(introScopeKey(series, episode, first), introScopeKey(series, EpisodeRef(series, 1, 2), second))
        assertNotEquals(introScopeKey(series, episode, first), introScopeKey(series, EpisodeRef(series, 1, 3), first))
        assertNotEquals(introScopeKey(series, episode, first), introScopeKey(series, null, first))
        val other = MediaId.tmdb(MediaType.SERIES, 6)
        assertNotEquals(introScopeKey(series, episode, first), introScopeKey(other, EpisodeRef(other, 1, 2), first))
    }

    @Test fun backDismissalScopeOfUnknownEpisodeIsTheFile() {
        val series = MediaId.tmdb(MediaType.SERIES, 5)
        for (media in listOf(series, null)) {
            assertEquals(introScopeKey(media, null, SourceKey("btih:a/1")), introScopeKey(media, null, SourceKey("btih:a/1")))
            assertNotEquals(introScopeKey(media, null, SourceKey("btih:a/1")), introScopeKey(media, null, SourceKey("btih:a/2")))
        }
        val movie = MediaId.tmdb(MediaType.MOVIE, 5)
        assertEquals(introScopeKey(movie, null, SourceKey("btih:a/1")), introScopeKey(movie, null, SourceKey("btih:b/1")))
    }

    /** The player is released in the background: the gap between ticks is not display time. */
    @Test fun releasedPlayerDoesNotSpendTheEightSeconds() {
        val window = IntroSkipWindow()
        assertTrue(window.visible(chapter, 35_000, 0))
        assertTrue(window.visible(chapter, 35_000, 3_000))
        window.suspendClock()
        assertTrue(window.visible(chapter, 35_000, 60_000))
        assertTrue(window.visible(chapter, 35_000, 64_999))
        assertFalse(window.visible(chapter, 35_000, 65_000))
    }
}
