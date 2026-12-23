package app.plasmatv.tv.ui.components

import android.view.KeyEvent
import app.plasmatv.design.KeySwallow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Long OK bug (18-design-system.md 8.15): hold OK on a card → the menu opens → release OK → the
 * focused menu item was clicked. The model below reproduces how tv-material 1.1.0 handles OK
 * (`SurfaceImpl.handleDPadEnter`, checked in the bytecode): KeyDown repeat 0 = press, repeat 1 =
 * onLongClick, **any** KeyUp without a long press on the same node = onClick — even when that node
 * never saw the KeyDown.
 */
class LongPressKeysTest {
    private class TvMaterialNode(val onClick: () -> Unit, val onLongClick: (() -> Unit)? = null) {
        private var isLongClick = false
        fun key(down: Boolean, repeat: Int) {
            if (down) { if (repeat == 1) onLongClick?.let { isLongClick = true; it() } }
            else if (!isLongClick) onClick() else isLongClick = false
        }
    }

    /** Dispatch of one hold-and-release of OK: [guard] (when present) sees each event before the focused node. */
    private fun holdOk(guard: KeySwallow?, focused: () -> TvMaterialNode, repeats: Int = 5) {
        fun send(down: Boolean, repeat: Int) {
            if (guard?.filter(down, KeyEvent.KEYCODE_DPAD_CENTER, repeat) == true) return
            focused().key(down, repeat)
        }
        for (r in 0..repeats) send(true, r)
        send(false, 0)
    }

    @Test fun oldBehaviourReleaseClicksTheMenuItem() {
        var menuClicks = 0
        var cardClicks = 0
        val item = TvMaterialNode({ menuClicks++ })
        var focused: TvMaterialNode? = null
        val card = TvMaterialNode({ cardClicks++ }, onLongClick = { focused = item }) // menu opens, focus moves
        focused = card
        holdOk(guard = null, focused = { focused!! })
        assertEquals("the KeyUp reached the menu item and clicked it", 1, menuClicks)
        assertEquals(0, cardClicks)
    }

    @Test fun guardFinishesThePressAboveEveryElement() {
        var menuClicks = 0
        var cardClicks = 0
        val guard = KeySwallow()
        val item = TvMaterialNode({ menuClicks++ })
        var focused: TvMaterialNode? = null
        // longPressOk: the long press acts and arms the guard in the same KeyDown.
        val card = TvMaterialNode({ cardClicks++ }, onLongClick = { focused = item; guard.arm(KeyEvent.KEYCODE_DPAD_CENTER) })
        focused = card
        holdOk(guard, focused = { focused!! })
        assertEquals(0, menuClicks)
        assertEquals(0, cardClicks)
        assertFalse("disarmed by the KeyUp", guard.armed)
        // The next short OK on the menu item works normally.
        holdOk(guard, focused = { focused!! }, repeats = 0)
        assertEquals(1, menuClicks)
    }

    @Test fun shortOkIsUntouched() {
        val guard = KeySwallow()
        var clicks = 0
        val card = TvMaterialNode({ clicks++ })
        holdOk(guard, focused = { card }, repeats = 0)
        assertEquals(1, clicks)
    }

    @Test fun staleArmIsDroppedByTheNextPress() {
        // A dialog window took the KeyUp: the guard must not eat the next press.
        val guard = KeySwallow()
        guard.arm(KeyEvent.KEYCODE_DPAD_CENTER)
        assertFalse(guard.filter(true, KeyEvent.KEYCODE_DPAD_CENTER, 0))
        assertFalse(guard.armed)
    }

    @Test fun otherKeysPassWhileArmed() {
        val guard = KeySwallow()
        guard.arm(KeyEvent.KEYCODE_DPAD_CENTER)
        assertFalse(guard.filter(true, KeyEvent.KEYCODE_DPAD_DOWN, 0))
        assertTrue(guard.filter(true, KeyEvent.KEYCODE_DPAD_CENTER, 3))
        assertTrue(guard.filter(false, KeyEvent.KEYCODE_DPAD_CENTER, 0))
        assertFalse(guard.filter(false, KeyEvent.KEYCODE_DPAD_CENTER, 0))
    }
}
