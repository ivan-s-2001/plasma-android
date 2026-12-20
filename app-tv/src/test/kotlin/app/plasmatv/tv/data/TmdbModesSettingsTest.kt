package app.plasmatv.tv.data

import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.preferencesOf
import androidx.datastore.preferences.core.stringPreferencesKey
import app.plasmatv.core.sync.Address
import app.plasmatv.core.sync.Event
import app.plasmatv.core.sync.Stamp
import app.plasmatv.providers.catalog.tmdb.TmdbConfig
import app.plasmatv.providers.catalog.tmdb.TmdbSourceMode
import app.plasmatv.tv.data.services.ManifestHost
import app.plasmatv.tv.data.services.ServiceManifest
import kotlinx.serialization.json.JsonPrimitive
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.*
import org.junit.Test

/**
 * The settings layer of the source modes (задача 202, владелец 2026-12-20): missing values migrate
 * to AUTO with the custom API URL kept, every mode field changes the configuration key, and the
 * image routing follows the same rules as [TmdbConfig].
 */
class TmdbModesSettingsTest {
    // The manifest hosts differ from the TMDB defaults, so DIRECT/CHOSEN are observable against AUTO.
    private fun manifest(api: String = "https://api.themoviedb.org/3/", image: String = "https://img-manifest.example/t/p/") =
        ServiceManifest(0, listOf(ManifestHost("a", api)), listOf(ManifestHost("i", image)),
            listOf(app.plasmatv.tv.data.services.ManifestJacredServer("j", "J", "https://jac.example/", "A")))

    private val base = AppSettings("key", "tmdb", emptyMap(), "", "", "", "")

    @Test fun missingModeWordsMigrateToAuto() {
        assertEquals(TmdbSourceMode.AUTO, tmdbMode(null))
        assertEquals(TmdbSourceMode.CHOSEN, tmdbMode(JsonPrimitive("nonsense")))
        assertEquals(TmdbSourceMode.DIRECT, tmdbMode(JsonPrimitive("DIRECT")))
        assertEquals(TmdbSourceMode.CHOSEN, tmdbMode(JsonPrimitive("chosen")))
        // An install before the modes has only the proxy URL: AUTO keeps its order, the URL survives.
        val stamp = Stamp(1L, "fixture")
        val proxy = "https://legacy.example/extra/"
        val prefs = preferencesOf(stringPreferencesKey("tmdb.proxyUrl") to proxy)
        val oldRecord = Event("e1", "g1", Address("settings", "tmdb.proxyUrl"), stamp, stamp,
            value = JsonPrimitive(proxy))
        val oldSettings = listOf(
            readProfileSettings(prefs, emptyList(), null),
            readProfileSettings(emptyPreferences(), listOf(oldRecord), null),
        )
        for (settings in oldSettings) {
            val legacy = settings.copy(serviceManifest = manifest())
            assertEquals(TmdbSourceMode.AUTO, legacy.tmdbApiMode)
            assertEquals(TmdbSourceMode.AUTO, legacy.tmdbImageMode)
            assertEquals(proxy, legacy.tmdbProxyUrl)
            assertEquals(listOf("https://legacy.example/extra/3/", "https://api.themoviedb.org/3/"),
                tmdbConfigFrom(legacy, "key").apiCandidates.map { it.toString() })
        }
    }

    @Test fun everyModeFieldChangesTheConfigurationKey() {
        val auto = tmdbConfigurationKey(base.copy(serviceManifest = manifest()), "key")
        assertNotEquals(auto, tmdbConfigurationKey(base.copy(serviceManifest = manifest(), tmdbApiMode = TmdbSourceMode.DIRECT), "key"))
        assertNotEquals(auto, tmdbConfigurationKey(base.copy(serviceManifest = manifest(), tmdbImageMode = TmdbSourceMode.DIRECT), "key"))
        assertNotEquals(auto, tmdbConfigurationKey(base.copy(serviceManifest = manifest(), tmdbApiHost = "https://m.example/3/"), "key"))
        assertNotEquals(auto, tmdbConfigurationKey(base.copy(serviceManifest = manifest(), tmdbImageHost = "https://m.example/t/p/"), "key"))
        assertNotEquals(auto, tmdbConfigurationKey(base.copy(serviceManifest = manifest(), tmdbImageUrl = "https://img.example/t/p/"), "key"))
        assertEquals(auto, tmdbConfigurationKey(base.copy(serviceManifest = manifest()), "key"))
    }

    @Test fun configFromSettingsFollowsTheMode() {
        val withManifest = base.copy(serviceManifest = manifest(),
            tmdbApiMode = TmdbSourceMode.DIRECT, tmdbImageMode = TmdbSourceMode.DIRECT)
        val direct = tmdbConfigFrom(withManifest, "key")
        assertEquals(listOf(TmdbConfig.DEFAULT_API), direct.apiCandidates)
        assertEquals(listOf(TmdbConfig.DEFAULT_IMAGE), direct.imageCandidates)

        val chosen = tmdbConfigFrom(base.copy(serviceManifest = manifest(),
            tmdbApiMode = TmdbSourceMode.CHOSEN, tmdbApiHost = "https://chosen.example/3/", tmdbProxyUrl = "https://chosen.example/",
            tmdbImageMode = TmdbSourceMode.CHOSEN, tmdbImageHost = "https://img.example/t/p/", tmdbImageUrl = "https://img.example/t/p/"), "key")
        assertEquals(listOf("https://chosen.example/3/"), chosen.apiCandidates.map { it.toString() })
        assertEquals(listOf("https://img.example/t/p/"), chosen.imageCandidates.map { it.toString() })

        // A broken selection leaves the API unconfigured.
        val broken = tmdbConfigFrom(base.copy(serviceManifest = manifest(),
            tmdbApiMode = TmdbSourceMode.CHOSEN, tmdbApiHost = "not a url"), "key")
        assertTrue(broken.apiCandidates.isEmpty())
    }

    @Test fun imageRoutingFollowsTheMode() {
        val withManifest = base.copy(serviceManifest = manifest())
        // AUTO: no custom URL — the manifest order is unchanged, not the TMDB default.
        assertEquals(listOf("https://img-manifest.example/t/p/"), tmdbImageCandidates(withManifest).map { it.toString() })
        assertEquals(withManifest.tmdbImageBase, "https://img-manifest.example/t/p/")
        // AUTO with a custom URL: it comes first, and the failover stays on.
        val custom = withManifest.copy(tmdbImageUrl = "https://img.example/t/p/")
        assertEquals(listOf("https://img.example/t/p/", "https://img-manifest.example/t/p/"), tmdbImageCandidates(custom).map { it.toString() })
        assertTrue(tmdbImageRouting(custom).failover)
        // DIRECT: only the TMDB host, no failover — the manifest host is never used.
        val direct = withManifest.copy(tmdbImageMode = TmdbSourceMode.DIRECT)
        assertEquals(listOf("https://image.tmdb.org/t/p/"), tmdbImageCandidates(direct).map { it.toString() })
        assertFalse(tmdbImageRouting(direct).failover)
        // CHOSEN uses one endpoint or stays unconfigured.
        val chosen = withManifest.copy(tmdbImageMode = TmdbSourceMode.CHOSEN, tmdbImageHost = "https://img.example/t/p/", tmdbImageUrl = "https://img.example/t/p/")
        assertEquals(listOf("https://img.example/t/p/"), tmdbImageCandidates(chosen).map { it.toString() })
        assertFalse(tmdbImageRouting(chosen).failover)
        val broken = withManifest.copy(tmdbImageMode = TmdbSourceMode.CHOSEN, tmdbImageHost = "nope")
        assertTrue(tmdbImageCandidates(broken).isEmpty())
        assertNull(broken.tmdbImageBase)
        // A custom URL on an API host never serves images.
        val wrongHost = withManifest.copy(tmdbImageUrl = "https://api.themoviedb.org/t/p/")
        assertEquals(listOf("https://img-manifest.example/t/p/"), tmdbImageCandidates(wrongHost).map { it.toString() })
        // Known bases cover every host seen, so a stale mirror URL is rewritten, not fetched.
        val known = tmdbImageKnownBases(custom)
        assertTrue(known.any { it.toString() == "https://img.example/t/p/" })
        assertTrue(known.any { it.toString() == "https://img-manifest.example/t/p/" })
    }

    @Test fun strictApiCacheKeysCannotReadAutoOrOtherPinnedEntries() {
        val direct = base.copy(tmdbApiMode = TmdbSourceMode.DIRECT)
        val selected = base.copy(tmdbApiMode = TmdbSourceMode.CHOSEN,
            tmdbProxyUrl = "https://selected.example/", tmdbApiHost = "https://selected.example/3/")
        assertEquals("", base.tmdbApiCacheSuffix())
        assertNotEquals(base.tmdbApiCacheSuffix(), direct.tmdbApiCacheSuffix())
        assertNotEquals(direct.tmdbApiCacheSuffix(), selected.tmdbApiCacheSuffix())
        assertNotEquals(selected.tmdbApiCacheSuffix(), selected.copy(
            tmdbProxyUrl = "https://new.example/", tmdbApiHost = "https://new.example/3/").tmdbApiCacheSuffix())
    }

    @Test fun imageFieldsValidateLikeTheProxy() {
        assertEquals("", cleanTmdbProxy("  "))
        assertEquals("https://img.example/t/p/", cleanTmdbProxy("https://img.example/t/p/"))
        assertNull(cleanTmdbProxy("http://img.example/t/p/"))
        assertNull(cleanTmdbProxy("https://plasma-media.github.io"))
        assertEquals(SettingScope.SHARED, SettingKeys.TMDB_IMAGE_URL.scope)
        assertEquals(SettingScope.SHARED, SettingKeys.TMDB_API_MODE.scope)
        assertTrue(SettingKeys.TMDB_IMAGE_URL in SettingKeys.ALL)
        assertTrue(SettingKeys.TMDB_API_MODE in SettingKeys.ALL)
        assertTrue(SettingKeys.TMDB_IMAGE_HOST in SettingKeys.ALL)
    }
}