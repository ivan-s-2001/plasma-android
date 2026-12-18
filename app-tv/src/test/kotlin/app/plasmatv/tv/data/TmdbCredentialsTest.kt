package app.plasmatv.tv.data

import org.junit.Assert.*
import org.junit.Test

class TmdbCredentialsTest {
    @Test fun `personal key has priority`() {
        val c = TmdbCredentials("app")
        assertEquals("mine", c.effective(" mine "))
        assertEquals(TmdbKeySource.PERSONAL, c.source("mine"))
    }

    @Test fun `empty personal key means app key`() {
        val c = TmdbCredentials("app")
        assertEquals("app", c.effective(""))
        assertEquals("app", c.effective("   "))
        assertEquals(TmdbKeySource.APP, c.source(""))
    }

    @Test fun `build without app key requires a personal key`() {
        val c = TmdbCredentials("")
        assertFalse(c.hasAppKey)
        assertEquals("", c.effective(""))
        assertEquals(TmdbKeySource.NONE, c.source(""))
    }
}
