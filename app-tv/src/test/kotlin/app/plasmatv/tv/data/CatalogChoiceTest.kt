package app.plasmatv.tv.data

import androidx.datastore.preferences.core.preferencesOf
import androidx.datastore.preferences.core.stringPreferencesKey
import app.plasmatv.core.model.media.MediaId
import org.junit.Assert.*
import org.junit.Test

class CatalogChoiceTest {
    @Test fun legacyAndDefaultUseBothWithSingleSourceFallback() {
        for (stored in listOf("", "tmdb", "auto")) {
            val choice = CatalogChoice.fromStored(stored)
            assertEquals(CatalogChoice.AUTO, choice)
            assertTrue(choice.combine(true, true))
            assertFalse(choice.combine(false, true))
            assertEquals(MediaId.KINOPOISK, choice.activeNamespace(false, true))
            assertEquals(MediaId.TMDB, choice.activeNamespace(true, false))
        }
    }

    @Test fun explicitSourcesAreIndependent() {
        assertEquals(MediaId.TMDB, CatalogChoice.TMDB.activeNamespace(false, true))
        assertEquals(MediaId.KINOPOISK, CatalogChoice.KINOPOISK.activeNamespace(true, false))
        assertFalse(CatalogChoice.TMDB.combine(true, true))
        assertFalse(CatalogChoice.KINOPOISK.combine(true, true))
        assertEquals(CatalogChoice.TMDB, CatalogChoice.fromStored(CatalogChoice.TMDB.stored))
        assertEquals(CatalogChoice.KINOPOISK, CatalogChoice.fromStored(CatalogChoice.KINOPOISK.stored))
    }

    @Test fun storedCredentialsDoNotOverwriteEachOther() {
        val prefs = preferencesOf(
            stringPreferencesKey(SettingKeys.TMDB_KEY.name) to "encrypted-tmdb",
            stringPreferencesKey(SettingKeys.KINOPOISK_KEY.name) to "encrypted-kp")
        val s = readProfileSettings(prefs, emptyList(), null, decrypt = { it.removePrefix("encrypted-") })
        assertEquals("tmdb", s.tmdbKey)
        assertEquals("kp", s.kinopoiskKey)
        for (key in listOf(SettingKeys.TMDB_KEY, SettingKeys.KINOPOISK_KEY)) {
            assertTrue(key.secret)
            assertEquals(SettingScope.DEVICE, key.scope)
            assertFalse(key.remoteWritable)
        }
    }
}
