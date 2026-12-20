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

class TmdbModesSettingsTest {
    // The manifest hosts differ from the TMDB defaults, so DIRECT/CHOSEN are observable against AUTO.
    private fun manifest(api: String = "https://api.themoviedb.org/3/", image: String = "https://img-manifest.example/t/p/") =
        ServiceManifest(0, listOf(ManifestHost("a", api)), listOf(ManifestHost("i", image)),
            listOf(app.plasmatv.tv.data.services.ManifestJacredServer("j", "J", "https://jac.example/", "A")))

    private val base = AppSettings("key", "tmdb", emptyMap(), "", "", "", "")

    private val data = TmdbCustomSource("own:1", TmdbKind.DATA, "https://custom.example/extra/")
    private val data2 = TmdbCustomSource("own:2", TmdbKind.DATA, "https://second.example/")
    private val image = TmdbCustomSource("own:3", TmdbKind.IMAGE, "https://pictures.example/t/p/")
    private val custom = TmdbSources(customSources = listOf(data, data2, image))

    @Test fun legacyAddressesSurviveInAutoAndIndependentModesAreIgnored() {
        val stamp = Stamp(1L, "fixture")
        fun event(key: String, value: String) = Event(key, "g1", Address("settings", key), stamp, stamp,
            value = JsonPrimitive(value))
        val prefs = preferencesOf(stringPreferencesKey("tmdb.proxyUrl") to data.baseUrl)
        val stored = listOf(event("tmdb.proxyUrl", data.baseUrl), event("tmdb.imageUrl", image.baseUrl),
            event("tmdb.apiMode", "direct"), event("tmdb.imageMode", "chosen"))
        for (settings in listOf(readProfileSettings(prefs, emptyList(), null),
            readProfileSettings(emptyPreferences(), stored, null))) {
            assertEquals(TmdbSourceMode.AUTO, settings.tmdbSources.mode)
            assertEquals(data.baseUrl, settings.tmdbProxyUrl)
            assertEquals(listOf(data.kind.base(data.baseUrl), TmdbConfig.DEFAULT_API),
                tmdbConfigFrom(settings.copy(serviceManifest = manifest()), "key").apiCandidates)
        }
        assertEquals(image.baseUrl, readProfileSettings(emptyPreferences(), stored, null)
            .tmdbSources.customSources.single { it.kind == TmdbKind.IMAGE }.baseUrl)
    }

    @Test fun firstChosenDefaultsToOfficialAndUpdatesOnlyOneKind() {
        val chosen = custom.withMode(TmdbSourceMode.CHOSEN)
        assertEquals(TmdbKind.entries.associateWith { it.officialId }, chosen.selectedByKind)
        val dataSelected = chosen.select(data.kind, data.id)
        assertEquals(image.kind.officialId, dataSelected.selectedId(image.kind))
        val both = dataSelected.select(image.kind, image.id)
        val config = tmdbConfigFrom(base.copy(tmdbSources = both, serviceManifest = manifest()), "key")
        assertEquals(listOf(data.kind.base(data.baseUrl)), config.apiCandidates)
        assertEquals(listOf(image.kind.base(image.baseUrl)), config.imageCandidates)
        assertEquals(both, readTmdbSources(encodeTmdbSources(both), "", ""))
        assertEquals(both, both.withMode(TmdbSourceMode.AUTO).withMode(TmdbSourceMode.CHOSEN))
    }

    @Test fun removalRestoresOnlyTheSelectedKindToOfficial() {
        val both = custom.withMode(TmdbSourceMode.CHOSEN).select(data.kind, data.id).select(image.kind, image.id)
        val updated = both.remove(data.id)
        assertEquals(listOf(data2, image), updated.customSources)
        assertEquals(data.kind.officialId, updated.selectedId(data.kind))
        assertEquals(image.id, updated.selectedId(image.kind))
        val config = tmdbConfigFrom(base.copy(tmdbSources = updated, serviceManifest = manifest()), "key")
        assertEquals(listOf(TmdbConfig.DEFAULT_API), config.apiCandidates)
        assertEquals(listOf(image.kind.base(image.baseUrl)), config.imageCandidates)
    }

    @Test fun autoTriesAllCustomSourcesBeforeManifestAndDirectUsesOnlyOfficial() {
        val auto = base.copy(tmdbSources = custom, serviceManifest = manifest())
        val config = tmdbConfigFrom(auto, "key")
        assertEquals(listOf(data.kind.base(data.baseUrl), data2.kind.base(data2.baseUrl), TmdbConfig.DEFAULT_API), config.apiCandidates)
        assertEquals(listOf(image.kind.base(image.baseUrl), "https://img-manifest.example/t/p/".toHttpUrl()), config.imageCandidates)
        assertTrue(tmdbImageRouting(auto).failover)
        assertTrue(tmdbImageKnownBases(auto).containsAll(config.imageCandidates))
        val direct = auto.copy(tmdbSources = custom.withMode(TmdbSourceMode.DIRECT))
        assertEquals(listOf(TmdbConfig.DEFAULT_API), tmdbConfigFrom(direct, "key").apiCandidates)
        assertEquals(listOf(TmdbConfig.DEFAULT_IMAGE), tmdbImageCandidates(direct))
        assertFalse(tmdbImageRouting(direct).failover)
    }

    @Test fun invalidChoicesStayUnconfiguredAndImageHostsNeverReceiveTheKey() {
        val dataOnImageHost = data.copy(baseUrl = image.baseUrl)
        val imageOnDataHost = image.copy(baseUrl = "https://api.themoviedb.org/t/p/")
        val invalid = custom.copy(customSources = listOf(dataOnImageHost, image, imageOnDataHost.copy(id = "wrong")))
            .withMode(TmdbSourceMode.CHOSEN).select(data.kind, data.id).select(image.kind, "wrong")
        val settings = base.copy(tmdbSources = invalid, serviceManifest = manifest())
        assertTrue(tmdbConfigFrom(settings, "key").apiCandidates.isEmpty())
        assertTrue(tmdbImageCandidates(settings).isEmpty())
        assertNull(settings.tmdbImageBase)
        assertFalse(tmdbImageRouting(settings).failover)
        assertFalse(settings.permitsTmdbProbe(TmdbKind.DATA, image.kind.base(image.baseUrl)))
        assertFalse(settings.permitsTmdbProbe(TmdbKind.IMAGE, TmdbConfig.DEFAULT_API))
        assertFalse(settings.permitsTmdbProbe(TmdbKind.DATA, "http://data.example/".toHttpUrl()))
        assertTrue(settings.permitsTmdbProbe(TmdbKind.DATA, "https://data.example/".toHttpUrl()))
        assertEquals(TmdbSourceMode.DIRECT, readTmdbSources(JsonPrimitive("bad record"), "", "").mode)
    }

    @Test fun strictApiCacheKeysCannotReadAutoOrAnotherSelectedEndpoint() {
        val auto = base.copy(tmdbSources = custom)
        val direct = auto.copy(tmdbSources = custom.withMode(TmdbSourceMode.DIRECT))
        val choice = custom.withMode(TmdbSourceMode.CHOSEN)
        val selected = auto.copy(tmdbSources = choice.select(data.kind, data.id))
        val other = auto.copy(tmdbSources = choice.select(data2.kind, data2.id))
        assertEquals("", auto.tmdbApiCacheSuffix())
        assertNotEquals(auto.tmdbApiCacheSuffix(), direct.tmdbApiCacheSuffix())
        assertNotEquals(direct.tmdbApiCacheSuffix(), selected.tmdbApiCacheSuffix())
        assertNotEquals(selected.tmdbApiCacheSuffix(), other.tmdbApiCacheSuffix())
        assertNotEquals(tmdbConfigurationKey(selected, "key"), tmdbConfigurationKey(other, "key"))
        assertNotEquals(tmdbConfigurationKey(auto, "key"), tmdbConfigurationKey(direct, "key"))
        assertNotEquals(tmdbConfigurationKey(auto, "key"), tmdbConfigurationKey(base, "key"))
    }
}
