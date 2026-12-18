package app.plasmatv.tv.ui.files

import org.junit.Assert.assertEquals
import org.junit.Test

/** A59-P1-FIX 7: before the answer the list shows bars of the cards instead of a text line. */
class EpisodeMappingSkeletonTest {
    @Test fun `bars fill the list under the cards that are already known`() {
        assertEquals(5, mappingSkeletonRows(0))
        assertEquals(4, mappingSkeletonRows(1))
        assertEquals(1, mappingSkeletonRows(9))
    }
}
