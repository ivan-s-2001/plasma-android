package app.plasmatv.tv.data

import androidx.datastore.preferences.core.preferencesOf
import androidx.datastore.preferences.core.stringPreferencesKey
import app.plasmatv.core.model.media.MediaId
import org.junit.Assert.*
import org.junit.Test

class CatalogChoiceTest {
    @Test fun availableCredentialsSelectSourcesAutomatically() {
        for ((tmdb, kp) in listOf(false to false, true to false, false to true, true to true)) {
            assertEquals(tmdb && kp, CatalogAvailability.combined(tmdb, kp))
            assertEquals(if (!tmdb && kp) MediaId.KINOPOISK else MediaId.TMDB,
                CatalogAvailability.activeNamespace(tmdb, kp))
        }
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
