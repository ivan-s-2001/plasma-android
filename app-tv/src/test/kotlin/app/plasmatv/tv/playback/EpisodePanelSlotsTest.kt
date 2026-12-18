package app.plasmatv.tv.playback

import app.plasmatv.design.PlasmaSize
import app.plasmatv.design.PlasmaSpace
import org.junit.Assert.assertEquals
import org.junit.Test

/** A59-P1-FIX 6: the skeleton of the panel «Серии» steps like its list, so the first row does not change its place. */
class EpisodePanelSlotsTest {
    @Test fun `skeleton rows step like the rows of the list`() {
        assertEquals(PlasmaSize.PanelEpisodeRow, PlasmaSize.EpisodeSkeletonRow + PlasmaSpace.x2)
    }
}
