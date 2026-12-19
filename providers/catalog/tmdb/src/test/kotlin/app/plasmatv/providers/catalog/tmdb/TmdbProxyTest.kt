package app.plasmatv.providers.catalog.tmdb

import org.junit.Assert.*
import org.junit.Test

class TmdbProxyTest {
    @Test fun endpoints() {
        val direct = TmdbConfig("test")
        assertEquals("https://api.themoviedb.org/3/", direct.apiBaseUrl.toString())
        assertEquals("https://image.tmdb.org/t/p/", direct.imageBaseUrl.toString())
        for (base in listOf("https://proxy.example", "https://proxy.example/", "https://proxy.example/base", "https://proxy.example/base/")) {
            val config = TmdbConfig("test", proxyUrl = base)
            // The user proxy migrates into the API candidates only; images keep the manifest/default list.
            assertEquals(base.trimEnd('/') + "/3/", config.apiBaseUrl.toString())
            assertEquals("https://image.tmdb.org/t/p/", config.imageBaseUrl.toString())
        }
    }
    @Test fun diagnosticsOnlyExposeHost() {
        val config = TmdbConfig("credential", proxyUrl = "https://user:password@proxy.example/private?token=secret")
        assertEquals("https://proxy.example/private/3/", config.apiBaseUrl.toString())
        for (secret in listOf("user", "password", "private", "secret")) assertFalse(config.toString().contains(secret))
    }
}
