package app.plasmatv.tv.data.history

import app.plasmatv.core.model.media.EpisodeRef
import app.plasmatv.core.model.media.MediaId
import app.plasmatv.core.model.media.MediaType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * Щель 4 исследования (DETAILS-REACTIVE-LAST): реактивный «Продолжить» на карточке должен выбирать
 * тот же просмотр, что и однократный [HistoryDao.latestFor] — тот же предикат (`entity_key = медиа`
 * или `entity_key LIKE 'медиа/%'`) и тот же порядок (новые сверху).
 */
class LatestForTest {
    private fun movie(n: Long) = MediaId.tmdb(MediaType.MOVIE, n)
    private fun series(n: Long) = MediaId.tmdb(MediaType.SERIES, n)
    private fun row(entity: String, at: Long) = ProgressEntity(
        entityKey = entity, sourceKey = "s", infoHash = "h", filePath = "f", title = null,
        positionMs = 1000, durationMs = 5000, finished = false, generation = 1,
        sessionId = "s", sequence = 1, updatedAtMs = at,
    )

    @Test fun `the newest episode of the series wins`() {
        val s = series(7)
        // Как [HistoryDao.observeAllProgress]: новые сверху.
        val rows = listOf(
            row(episodeKey(EpisodeRef(s, 1, 3)), 3000),
            row(episodeKey(EpisodeRef(s, 1, 2)), 2000),
            row(movie(3).key, 1000),
        )
        val entry = latestForOf(rows, s)
        assertEquals(s, entry?.media)
        assertEquals(EpisodeRef(s, 1, 3), entry?.episode)
    }

    @Test fun `a movie matches its own key exactly`() {
        val m = movie(5)
        val entry = latestForOf(listOf(row(m.key, 100), row(series(9).key, 200)), m)
        assertEquals(m, entry?.media)
        assertNull(entry?.episode)
    }

    @Test fun `episodes of another series never match`() {
        val entry = latestForOf(listOf(row(episodeKey(EpisodeRef(series(9), 1, 1)), 100)), series(7))
        assertNull(entry)
    }

    @Test fun `no rows means no viewing`() {
        assertNull(latestForOf(emptyList(), movie(1)))
    }
}