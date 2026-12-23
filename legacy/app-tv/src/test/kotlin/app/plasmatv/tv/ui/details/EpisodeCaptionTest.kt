package app.plasmatv.tv.ui.details

import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Test

class EpisodeCaptionTest {
    private val day = LocalDate.of(2011, 4, 17)

    @Test fun `caption is runtime and date`() {
        assertEquals("1 ч 2 мин · 17 апр. 2011", episodeCaption(62, day))
    }

    @Test fun `caption keeps what is known`() {
        assertEquals("56 мин", episodeCaption(56, null))
        assertEquals("17 апр. 2011", episodeCaption(null, day))
        assertEquals("", episodeCaption(null, null))
    }

    @Test fun `title of an episode card is the name alone, the number goes to the badge`() {
        assertEquals("Зима близко", episodeCardTitle(1, "Зима близко"))
        assertEquals("", episodeCardTitle(7, "  "))
    }
}
