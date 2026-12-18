package app.plasmatv.tv.ui.components

import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.unit.IntOffset
import app.plasmatv.core.model.media.EpisodeRef
import app.plasmatv.core.model.media.MediaId
import app.plasmatv.core.model.media.MediaType
import app.plasmatv.design.EpisodeNumber
import app.plasmatv.design.WatchState
import app.plasmatv.design.contextMenuPosition
import app.plasmatv.tv.ui.components.TitleAction.*
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TitleMenuTest {
    private val movie = MediaId.tmdb(MediaType.MOVIE, 1)
    private val series = MediaId.tmdb(MediaType.SERIES, 2)
    private val progress = WatchState.InProgress(10 * 60_000, 100 * 60_000)

    private fun actions(watch: WatchState, key: String? = movie.key, favorite: Boolean? = false, list: TitleList = TitleList.DEFAULT) =
        titleActions(TitleMenuContext(watch, key, favorite, list))

    @Test fun untouchedTitleOpensOrBookmarks() {
        assertEquals(listOf(OPEN, FAVORITE), actions(WatchState.None))
        assertEquals(listOf(OPEN, UNFAVORITE), actions(WatchState.None, favorite = true))
    }

    @Test fun startedTitleContinuesAndMarks() {
        assertEquals(listOf(CONTINUE, MARK_WATCHED, OPEN, FAVORITE, RESET_PROGRESS), actions(progress))
    }

    @Test fun watchedTitleCanBeUnmarked() {
        assertEquals(listOf(UNMARK_WATCHED, OPEN, FAVORITE), actions(WatchState.Watched(1)))
    }

    @Test fun historyAddsRemovalLast() {
        val list = actions(progress, list = TitleList.HISTORY)
        assertEquals(REMOVE_FROM_HISTORY, list.last())
        assertTrue(REMOVE_FROM_HISTORY.danger)
        assertFalse(REMOVE_FROM_HISTORY in actions(progress))
    }

    @Test fun seriesWithoutEpisodeHasNoMark() {
        assertEquals(listOf(CONTINUE, OPEN, FAVORITE, RESET_PROGRESS), actions(progress, key = null))
    }

    @Test fun nothingMeaningfulMeansNoMenu() {
        // No bookmarks, no history, nothing to mark: «Открыть карточку» alone is still a real action.
        assertEquals(listOf(OPEN), actions(WatchState.None, key = null, favorite = null))
    }

    @Test fun resetActionsAreLastInEveryList() {
        for (list in TitleList.entries) {
            val context = TitleMenuContext(progress, null, true, list, canResetSeries = true)
            val reset = if (list == TitleList.HISTORY) REMOVE_FROM_HISTORY else RESET_PROGRESS
            assertEquals(listOf(CONTINUE, OPEN, UNFAVORITE, reset, RESET_WATCH_STATUS), titleActions(context))
            assertFalse(removesCard(RESET_WATCH_STATUS, list, MediaType.SERIES))
            assertEquals(list == TitleList.CONTINUE, removesCard(RESET_PROGRESS, list))
            assertEquals(list == TitleList.CONTINUE, removesCard(REMOVE_FROM_ROW, list))
        }
        val upcoming = TitleMenuContext(WatchState.Watched(123), "tmdb:tv:2/s1e1", false, TitleList.CONTINUE,
            hasUpNext = true, canResetSeries = true)
        assertEquals(listOf(UNMARK_WATCHED, OPEN, FAVORITE, REMOVE_FROM_ROW, RESET_WATCH_STATUS), titleActions(upcoming))
        assertFalse(removesCard(MARK_WATCHED, TitleList.CONTINUE, MediaType.SERIES))
    }

    @Test fun watchKeys() {
        assertEquals(movie.key, watchKeyOf(movie, WatchState.None))
        assertNull(watchKeyOf(series, WatchState.None))
        assertEquals("tmdb:tv:2/s1e3", watchKeyOf(series, WatchState.InProgress(1, 2, EpisodeNumber(1, 3))))
        assertEquals("tmdb:tv:2/s2e1", watchKeyOf(series, WatchState.Watched(1), EpisodeRef(series, 2, 1)))
    }

    @Test fun cardsThatLeaveTheirList() {
        assertTrue(removesCard(REMOVE_FROM_HISTORY, TitleList.HISTORY))
        assertTrue(removesCard(UNFAVORITE, TitleList.FAVORITES))
        assertFalse(removesCard(UNFAVORITE, TitleList.DEFAULT))
        assertTrue(removesCard(MARK_WATCHED, TitleList.CONTINUE))
        assertFalse(removesCard(MARK_WATCHED, TitleList.DEFAULT))
        assertFalse(removesCard(OPEN, TitleList.HISTORY))
    }

    @Test fun menuStandsRightOfTheCardOrLeftWhenNoRoom() {
        // Screen 1920×1080 px, safe area 224…1824 × 56…1024, menu 560×400, gap 24.
        fun at(anchor: Rect) = contextMenuPosition(anchor, 560, 400, 24, 224, 1824, 56, 1024)
        assertEquals(IntOffset(624, 300), at(Rect(224f, 300f, 600f, 512f)))
        assertEquals(IntOffset(1376 - 24 - 560, 300), at(Rect(1376f, 300f, 1752f, 512f)))
        // Low card: kept on screen.
        assertEquals(IntOffset(624, 1024 - 400), at(Rect(224f, 900f, 600f, 1100f)))
    }
}
