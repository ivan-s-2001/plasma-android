package app.plasmatv.tv.data.catalog

import app.plasmatv.tv.data.CatalogCredentials
import app.plasmatv.tv.data.TmdbCredentials
import app.plasmatv.tv.data.TmdbKeySource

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

    @Test fun `chosen provider canonicalizes the same formatted hex differently`() {
        val raw = "  " + "a1".repeat(4) + "-" + "b2".repeat(2) + "-" +
            "c3".repeat(2) + "-" + "d4".repeat(2) + "-" + "e5".repeat(6) + "  "
        val compact = raw.trim().replace("-", "")
        assertEquals(compact, CatalogCredentials.tmdb(raw))
        assertEquals(compact, CatalogCredentials.tmdb(raw.replace("-", "\u2011\u00a0")))
        assertEquals(raw.trim(), CatalogCredentials.kinopoisk(raw.replace("-", "\u2212")))
        assertEquals(raw.trim(), CatalogCredentials.kinopoisk(compact))
        assertEquals(raw.trim(), CatalogCredentials.kinopoisk(raw))
        assertTrue(CatalogCredentials.validTmdb(raw))
        assertTrue(CatalogCredentials.validKinopoisk(compact))
        assertEquals(compact, TmdbCredentials("app").effective(raw))
    }

    @Test fun `bearer signature and unknown formats are not damaged`() {
        val token = "eyJ-test_header." + "payload-_.signature-_"
        assertEquals(token, CatalogCredentials.tmdb(" Bearer $token "))
        assertEquals(token, CatalogCredentials.tmdb(token))
        assertTrue(CatalogCredentials.validTmdb(token))
        assertFalse(CatalogCredentials.validKinopoisk(token))
        assertEquals("invalid-key", CatalogCredentials.tmdb(" invalid-key "))
        assertEquals("invalid-key", CatalogCredentials.kinopoisk(" invalid-key "))
        assertFalse(CatalogCredentials.validTmdb("invalid-key"))
        assertEquals("invalid-key", TmdbCredentials("app").effective(" invalid-key "))
    }
}
