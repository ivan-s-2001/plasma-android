package app.plasmatv.tv.data

import org.junit.Assert.*
import org.junit.Test

class TmdbProxySettingsTest {
    @Test fun proxyChangesConfigurationKey() {
        val settings = AppSettings("", "", emptyMap(), "", "", "", "")
        val direct = tmdbConfigurationKey(settings, "key")
        val proxied = tmdbConfigurationKey(settings.copy(tmdbSources = settings.tmdbSources.withLegacyDataUrl("https://proxy.example/")), "key")
        assertNotEquals(direct, proxied)
        assertEquals(direct, tmdbConfigurationKey(settings.copy(tmdbSources = settings.tmdbSources.withLegacyDataUrl("")), "key"))
    }

    @Test fun proxyRecreatesCatalogInstance() {
        val settings = AppSettings("", "", emptyMap(), "", "", "", "")
        val scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Unconfined)
        val adapters = app.plasmatv.core.catalog.CatalogAdapters(listOf(
            app.plasmatv.core.catalog.CatalogRegistration<AppSettings>(
                app.plasmatv.core.model.provider.AdapterInfo("tmdb", "TMDB"),
                configKey = { tmdbConfigurationKey(it, "key") },
                create = { app.plasmatv.providers.catalog.tmdb.TmdbCatalogProvider(
                    app.plasmatv.providers.catalog.tmdb.TmdbConfig("key", proxyUrl = it.tmdbProxyUrl), okhttp3.OkHttpClient()) }
            )), cacheScope = { scope })
        val first = adapters.open("tmdb", settings)
        assertSame(first, adapters.open("tmdb", settings))
        val changed = adapters.open("tmdb", settings.copy(tmdbSources = settings.tmdbSources.withLegacyDataUrl("https://proxy.example/")))
        assertNotSame(first, changed)
        assertNotSame(first, adapters.open("tmdb", settings))
    }

    @Test fun validatesAndSanitizes() {
        assertEquals("", cleanTmdbProxy("  "))
        assertEquals("https://example.com:8080/base", cleanTmdbProxy(" https://user:password@example.com:8080/base?key=secret#fragment "))
        for (bad in listOf("http://example.com", "https://plasma-media.github.io", "example.com", "ftp://example.com", "http://", "https:///example.com", "http://example.com:99999", "http://exa mple.com")) {
            assertNull(bad, cleanTmdbProxy(bad))
        }
        assertEquals(SettingScope.SHARED, SettingKeys.TMDB_PROXY_URL.scope)
        assertTrue(SettingKeys.TMDB_PROXY_URL in SettingKeys.ALL)
        assertEquals("https://example.com/", sharedValue(SettingKeys.TMDB_PROXY_URL, "https://u:p@example.com/?secret=1").toString().trim('"'))
    }
}
