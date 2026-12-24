package app.plasmatv.tv.ui.sync

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Plasma Sync, state «Подключено» (ДС 8.12, A59-P2): the actions stand above the list of devices, so their place does not
 * depend on how many devices there are or how long their names are (it replaces the reserve of A59-P1-FIX-2).
 */
class ConnectedBlocksTest {
    @Test fun `the actions come first and the devices are the last block`() {
        for (enabled in listOf(true, false)) for (problem in listOf(true, false)) {
            val blocks = connectedBlocks(enabled, problem)
            assertEquals("devices are last: $blocks", ConnectedBlock.DEVICES, blocks.last())
            assertTrue(blocks.indexOf(ConnectedBlock.SIGN_OUT) < blocks.indexOf(ConnectedBlock.DEVICES))
        }
    }

    @Test fun `an enabled provider lists primary, disconnect, sign out, then the devices`() {
        assertEquals(listOf(ConnectedBlock.PRIMARY, ConnectedBlock.DISCONNECT, ConnectedBlock.SIGN_OUT, ConnectedBlock.DEVICES),
            connectedBlocks(enabled = true, problem = false))
    }

    @Test fun `a disabled one has no disconnect, a problem note follows the primary row`() {
        assertEquals(listOf(ConnectedBlock.PRIMARY, ConnectedBlock.PROBLEM, ConnectedBlock.SIGN_OUT, ConnectedBlock.DEVICES),
            connectedBlocks(enabled = false, problem = true))
    }
}
