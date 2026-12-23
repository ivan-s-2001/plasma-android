package app.plasmatv.tv.ui.details

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A41-REST 1 (18-design-system.md 8.2, details-series.html): the frame of an episode card is the TMDB still;
 * when the episode has none, the series artwork stands in, dimmed («нет — artwork сериала приглушённый»).
 */
class EpisodeFrameTest {
    @Test fun `the episode still is drawn as it is`() {
        val frame = episodeFrame("/still.jpg", "/backdrop.jpg")
        assertEquals("/still.jpg", frame.url)
        assertFalse(frame.dimmed)
    }

    @Test fun `without a still the series artwork stands in, dimmed`() {
        val frame = episodeFrame(null, "/backdrop.jpg")
        assertEquals("/backdrop.jpg", frame.url)
        assertTrue(frame.dimmed)
    }

    @Test fun `with nothing to draw the frame is empty`() {
        assertNull(episodeFrame(null, null).url)
    }
}