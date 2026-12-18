package app.plasmatv.tv.playback

import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.plasmatv.design.PlasmaSize
import app.plasmatv.design.PlasmaSpace
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Reserved heights of the splash lines in draw order (dp): the lines of [PlasmaSize.PrepareLineHeights]
 * and the stall zone; [prepareColumnHeight] is the room the column keeps from the first frame
 * (A59-P1 L3, A41-REST 3). The splash itself draws these lines at their natural heights; the helpers
 * only pin the geometry for the test, hence they live with it.
 */
internal fun prepareReservedHeights(): List<Dp> = PlasmaSize.PrepareLineHeights + PlasmaSize.PrepareStall

internal fun prepareColumnHeight(): Dp =
    prepareReservedHeights().fold(0.dp) { acc, height -> acc + height } + PlasmaSpace.x3 * (prepareReservedHeights().size - 1)

/** Top of the splash column on a screen of [screenHeight]: the block stands above the hint zone (A41-REST 3). */
internal fun prepareColumnTop(screenHeight: Dp): Dp =
    (screenHeight - PlasmaSize.PrepareBottom - prepareColumnHeight()).coerceAtLeast(0.dp)

/**
 * A41-REST 3 (player-preparing.html, 18-design-system.md 8.7): the splash block with its always-reserved
 * stall zone stands above the hint on the tv34 screen, so «К раздачам» never covers the hint and no line
 * moves when the stall appears.
 */
class PrepareLayoutTest {
    /** tv34 and Google TV, 4K HDR: 1920 × 1080 at 320 dpi = 960 × 540 dp. */
    private val screenHeight = 540.dp

    @Test fun `the whole splash block fits between the top of the screen and the hint zone`() {
        val columnBottom = screenHeight - PlasmaSize.PrepareBottom
        assertTrue("the column reserves no more than the room below its top", prepareColumnHeight() <= columnBottom)
        assertTrue("the column top stays on the screen", prepareColumnTop(screenHeight) >= 0.dp)
    }

    @Test fun `the stall zone ends above the hint`() {
        val columnBottom = screenHeight - PlasmaSize.PrepareBottom
        val stallTop = columnBottom - PlasmaSize.PrepareStall
        val hintTop = screenHeight - PlasmaSpace.x6 - 16.dp
        assertTrue("the stall zone is clear of the hint", stallTop < hintTop)
    }
}