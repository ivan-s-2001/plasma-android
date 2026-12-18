package app.plasmatv.tv.ui.details

import app.plasmatv.core.model.media.EpisodeRef
import app.plasmatv.core.model.media.MediaId
import app.plasmatv.core.model.media.MediaType
import app.plasmatv.core.model.media.SeasonSummary
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DetailsWatchTest {
    private val series = MediaId.tmdb(MediaType.SERIES, 42)
    private val seasons = listOf(
        SeasonSummary(2, "Сезон 2", 2, null, null),
        SeasonSummary(0, "Спецвыпуски", 1, null, null),
        SeasonSummary(1, "Сезон 1", 2, null, null),
    )

    @Test fun `keeps current episode even after marking it`() {
        val current = EpisodeRef(series, 2, 2)
        assertEquals(current, detailsEpisode(series, seasons, current) { it == current })
    }

    @Test fun `skips watched episodes across seasons when there is no current episode`() {
        assertEquals(EpisodeRef(series, 2, 1), detailsEpisode(series, seasons, null) { it.season == 1 })
        assertNull(detailsEpisode(series, seasons, null) { true })
    }

    @Test fun `uses specials when there are no regular seasons`() {
        assertEquals(EpisodeRef(series, 0, 1), detailsEpisode(series, seasons.filter { it.number == 0 }, null) { false })
    }
}
