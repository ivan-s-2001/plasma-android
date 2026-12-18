package app.plasmatv.tv.ui.settings

import app.plasmatv.design.StatusLevel
import app.plasmatv.tv.R
import org.junit.Assert.assertEquals
import org.junit.Test

class SyncMenuStatusTest {
    private val words = mapOf(R.string.settings_status_sync_sign_in to "Нужен вход", R.string.settings_status_sync_on to "Включена")
    private fun status(enabled: Boolean, needsSignIn: Boolean) = syncMenuStatus(enabled, needsSignIn) { words.getValue(it) }

    @Test fun `a pending sign-in outweighs an enabled provider`() {
        assertEquals("Нужен вход" to StatusLevel.Warning, status(enabled = true, needsSignIn = true))
        // After a restart the revoked provider is not enabled any more.
        assertEquals("Нужен вход" to StatusLevel.Warning, status(enabled = false, needsSignIn = true))
    }

    @Test fun `without it the row says whether sync is on`() {
        assertEquals("Включена" to StatusLevel.Ok, status(enabled = true, needsSignIn = false))
        assertEquals(null to null, status(enabled = false, needsSignIn = false))
    }
}
