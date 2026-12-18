package app.plasmatv.tv.ui.catalog

import app.plasmatv.design.gridTarget
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Owner's case: 3rd card of row 3 → up keeps the 3rd card; down into an unvisited row keeps it too. */
class GridTargetTest {
    @Test fun upAndDownKeepTheColumn() {
        // 6 columns, 40 cards; index 14 = row 2 (0-based), column 2.
        assertEquals(8, gridTarget(14, 40, 6, down = false))
        assertEquals(20, gridTarget(14, 40, 6, down = true))
        assertEquals(26, gridTarget(20, 40, 6, down = true))
    }

    @Test fun shorterLastRowGoesToItsLastCard() {
        assertEquals(39, gridTarget(35, 40, 6, down = true)) // last row has cards 36..39
        assertEquals(38, gridTarget(32, 40, 6, down = true))
    }

    @Test fun edgesLeaveItToTheUsualSearch() {
        assertNull("up from the first row: to the tabs above", gridTarget(3, 40, 6, down = false))
        assertNull("down from the last row", gridTarget(37, 40, 6, down = true))
        assertNull(gridTarget(5, 0, 6, down = true))
    }

    // «Для вас»: 8 personal cards, divider, then the popular ones. 6 columns: personal rows 0..5 and 6..7.
    @Test fun rowsDoNotContinueAcrossTheDivider() {
        // Card 7 (column 1 of the short last personal row) goes down to the second block's first row, same column.
        assertEquals(9, gridTarget(7, 20, 6, down = true, split = 8))
        // Card 5 has a short row below it inside the block: its last card, as everywhere in the grid.
        assertEquals(7, gridTarget(5, 20, 6, down = true, split = 8))
        // Two full personal rows: column 5 goes on to column 5 of the second block's first row.
        assertEquals(17, gridTarget(11, 20, 6, down = true, split = 12))
        // …and into a short first row of the second block: its last card.
        assertEquals(14, gridTarget(11, 15, 6, down = true, split = 12))
        // Up from the second block's first row goes to the last personal row; column 5 has no card there → its last card.
        assertEquals(7, gridTarget(13, 20, 6, down = false, split = 8))
        assertEquals(6, gridTarget(8, 20, 6, down = false, split = 8))
        // Inside a block the usual column rule holds, and the ends stay open.
        assertEquals(14, gridTarget(8, 20, 6, down = true, split = 8))
        assertEquals(7, gridTarget(1, 20, 6, down = true, split = 8))
        assertNull(gridTarget(2, 20, 6, down = false, split = 8))
        assertNull(gridTarget(19, 20, 6, down = true, split = 8))
    }

    @Test fun noOrDegenerateSplitIsTheUsualGrid() {
        assertEquals(gridTarget(14, 40, 6, true), gridTarget(14, 40, 6, true, split = null))
        assertEquals(gridTarget(14, 40, 6, true), gridTarget(14, 40, 6, true, split = 0))
        assertEquals(gridTarget(14, 40, 6, true), gridTarget(14, 40, 6, true, split = 40))
    }
}
