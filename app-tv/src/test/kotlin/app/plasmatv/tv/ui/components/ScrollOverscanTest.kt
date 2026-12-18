package app.plasmatv.tv.ui.components

import app.plasmatv.design.overscanScrollDistance
import app.plasmatv.design.overscanViewport
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * A59-P2 6: a scrolled list of Settings bleeds past its box — to the screen edge instead of cutting rows and the focus
 * frame by a straight line inside the layout — while focus still keeps the rows where they were (ДС 6, 8.5).
 */
class ScrollOverscanTest {
    // The box is 800 px high, bleeds 160 px upwards and 40 px downwards: a viewport of 1000 px, the old box at 160…960.
    private val margin = 24f
    private fun distance(offset: Float, size: Float) = overscanScrollDistance(offset, size, containerSize = 1000f, topInset = 160f, bottomInset = 40f, margin = margin)

    @Test fun `the viewport grows by the bleed and the box keeps its size`() {
        val v = overscanViewport(minHeight = 800, maxHeight = 800, top = 160, bottom = 40)
        assertEquals(1000, v.maxHeight); assertEquals(1000, v.minHeight); assertEquals(800, v.layoutHeight)
    }

    @Test fun `an unbounded box is not stretched`() {
        val v = overscanViewport(minHeight = 0, maxHeight = Int.MAX_VALUE, top = 160, bottom = 40)
        assertEquals(Int.MAX_VALUE, v.maxHeight); assertEquals(0, v.minHeight)
    }

    @Test fun `a row inside the old box does not scroll the page`() {
        assertEquals(0f, distance(offset = 300f, size = 100f), 0f)
        assertEquals(0f, distance(offset = 160f + margin, size = 100f), 0f)
    }

    @Test fun `a row that reaches into the bleed is brought back below the old top edge`() {
        // At 100 px it is already in the bleed, where only the edge of a cut list lives: it goes to the old top + margin.
        assertEquals(100f - (160f + margin), distance(offset = 100f, size = 100f), 0f)
    }

    @Test fun `a row below the old bottom edge is brought up above it`() {
        assertEquals(900f + 100f - (1000f - 40f - margin), distance(offset = 900f, size = 100f), 0f)
    }

    @Test fun `a row taller than the window is aligned to its top`() {
        assertEquals(500f - (160f + margin), distance(offset = 500f, size = 900f), 0f)
    }
}
