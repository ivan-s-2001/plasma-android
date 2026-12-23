package app.plasmatv.tv.ui.settings

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SyncDisconnectDialogTest {
    private val state = SyncDisconnectState()
    private var disconnects = 0

    @Test fun `request only opens the dialog`() {
        assertFalse(state.isOpen)
        state.request()
        assertTrue(state.isOpen)
        assertEquals(0, disconnects)
    }

    @Test fun `cancel closes without disconnecting`() {
        state.request()
        state.cancel()
        assertFalse(state.isOpen)
        state.confirm { disconnects++ }
        assertEquals(0, disconnects)
    }

    @Test fun `repeated confirm disconnects exactly once`() {
        state.request()
        state.confirm { disconnects++ }
        state.confirm { disconnects++ }
        assertFalse(state.isOpen)
        assertEquals(1, disconnects)
    }

    @Test fun `confirm without a request does nothing`() {
        state.confirm { disconnects++ }
        assertEquals(0, disconnects)
    }

    @Test fun `a long server name may wrap only between its parts`() {
        assertEquals("Google Диск", wrappableName("Google Диск"))
        assertEquals("мой-\u200Bсервер.\u200Blocal", wrappableName("мой-сервер.local"))
        assertEquals("NAS 192.168.1.5", wrappableName("NAS 192.168.1.5"))
    }

    @Test fun `a new request allows one more disconnect`() {
        repeat(2) {
            state.request()
            state.confirm { disconnects++ }
        }
        assertEquals(2, disconnects)
    }
}
