package app.plasmatv.tv.data.profile

import app.plasmatv.core.model.media.Artwork
import app.plasmatv.core.model.media.EpisodeRef
import app.plasmatv.core.model.media.EpisodeSummary
import app.plasmatv.core.model.media.MediaId
import app.plasmatv.core.model.media.MediaSummary
import app.plasmatv.core.model.media.MediaType
import app.plasmatv.tv.data.history.ContinueEntry
import app.plasmatv.tv.data.history.SourceKey
import app.plasmatv.tv.ui.favorites.NewEpisode
import app.plasmatv.tv.ui.home.UpNext
import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class WatchNextSelectionTest {
    @Test fun `continuations displace existing new rows when the provider is full`() {
        val rows = (1L..3).map(::continuation)
        val offline = (1L..10).map { series(it).key }
        val selected = selectWatchNext(rows, emptyList(), offline.toSet(), offline.map { ExistingWatchNext(it, isNew = true) })
        assertEquals(rows, selected.continuations)
        assertEquals(offline.take(7).toSet(), selected.preserved)
        assertTrue(selected.news.isEmpty())
    }

    @Test fun `both new entries and continuations obey the limit`() {
        val rows = (1L..12).map(::continuation)
        val news = (1L..12).map { number ->
            val id = series(number)
            NewEpisode(MediaSummary(id, id.key, null, null, null, emptyList(), null, Artwork(null, null)),
                EpisodeSummary(EpisodeRef(id, 1, 1), "Episode", null, LocalDate.of(2026, 12, 7), null, null))
        }
        assertEquals(rows.take(10), selectWatchNext(rows, news, emptySet(), emptyList()).continuations)
        assertEquals(news.take(10), selectWatchNext(emptyList(), news, emptySet(), emptyList()).news)
        assertTrue(selectWatchNext(rows, news, emptySet(), emptyList()).news.isEmpty())
    }

    @Test fun `an offline favorite can retain only a NEW provider row`() {
        val removedViewing = series(1).key
        val otherFavorite = series(2).key
        val existing = listOf(ExistingWatchNext(removedViewing, isNew = false), ExistingWatchNext(otherFavorite, isNew = true))
        val selected = selectWatchNext(emptyList(), emptyList(), setOf(removedViewing, otherFavorite), existing)
        assertEquals(setOf(otherFavorite), selected.preserved)
    }

    @Test fun `N3 a viewing from the continue threshold is a continuation and hides NEW`() {
        val id = series(3)
        val row = ContinueEntry(id, EpisodeRef(id, 1, 1), SourceKey("test"), "e1.mkv", 45_000, 900_000, 0, null)
        val new = NewEpisode(MediaSummary(id, id.key, null, null, null, emptyList(), null, Artwork(null, null)),
            EpisodeSummary(EpisodeRef(id, 1, 2), "E2", null, LocalDate.of(2026, 12, 7), null, null))
        for (position in listOf(30_000L, 45_000L)) {
            val selected = selectWatchNext(listOf(row.copy(positionMs = position)), listOf(new), emptySet(), emptyList())
            assertEquals(listOf(row.copy(positionMs = position)), selected.continuations)
            assertTrue(selected.news.isEmpty())
        }
        assertTrue(watchNextContinuations(listOf(row.copy(positionMs = 29_999))).isEmpty())
    }

    @Test fun `next episode uses one slot and replaces duplicate favorite news`() {
        val id = series(3)
        val media = MediaSummary(id, id.key, null, null, null, emptyList(), null, Artwork(null, null))
        val next = UpNext(id, EpisodeRef(id, 1, 4), false, null, 200) to media
        val aired = EpisodeSummary(EpisodeRef(id, 1, 7), "E7", null, LocalDate.of(2026, 12, 7), null, null)
        val news = listOf(NewEpisode(media, aired))
        val selected = selectWatchNext((1L..9).map(::continuation), news, setOf(id.key),
            listOf(ExistingWatchNext(id.key, true)), listOf(next))
        assertEquals(listOf(next), selected.upcoming)
        assertTrue(selected.news.isEmpty())
        assertTrue(selected.preserved.isEmpty())

        val resumed = continuation(1).copy(media = id, episode = EpisodeRef(id, 1, 3))
        val withPosition = selectWatchNext(listOf(resumed), news, emptySet(), emptyList(), listOf(next))
        assertEquals(listOf(resumed), withPosition.continuations)
        assertTrue(withPosition.upcoming.isEmpty())
    }

    private fun series(number: Long) = MediaId.tmdb(MediaType.SERIES, number)

    private fun continuation(number: Long): ContinueEntry {
        val movie = MediaId.tmdb(MediaType.MOVIE, number)
        return ContinueEntry(movie, null, SourceKey("test"), "movie.mkv", 90_000, 900_000, 0, null)
    }
}
