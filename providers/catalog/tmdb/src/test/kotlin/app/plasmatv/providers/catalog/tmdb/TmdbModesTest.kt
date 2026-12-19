package app.plasmatv.providers.catalog.tmdb

import app.plasmatv.core.model.media.CatalogError
import app.plasmatv.core.model.media.CatalogException
import app.plasmatv.core.model.media.MediaId
import app.plasmatv.core.model.media.MediaType
import kotlinx.coroutines.runBlocking
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import org.junit.Assert.*
import org.junit.Test

/**
 * The source modes of owner 2026-12-20 (docs/32-search-plan.md): DIRECT and CHOSEN never reach a
 * mirror, AUTO keeps its previous order, the custom image URL is first in AUTO and never gets the key.
 */
class TmdbModesTest {
    private val credential = "0123456789abcdef0123456789abcdef"

    @Test fun `direct only never fails over to a mirror`() = runBlocking {
        MockWebServer().use { direct ->
            MockWebServer().use { mirror ->
                direct.start(); mirror.start()
                direct.enqueue(MockResponse.Builder().code(500).build())
                val provider = TmdbCatalogProvider(TmdbConfig(credential,
                    apiMode = TmdbSourceMode.DIRECT, directApiHost = direct.url("/3/"),
                    apiHosts = listOf(mirror.url("/3/"))), OkHttpClient())
                val failure = runCatching { provider.collectionIdOf(MediaId.tmdb(MediaType.MOVIE, 1)) }.exceptionOrNull()
                assertEquals(CatalogError.HttpError(500), (failure as? CatalogException)?.error)
                assertEquals(1, direct.requestCount)
                assertEquals(0, mirror.requestCount)
            }
        }
    }

    @Test fun `direct only serves its own host when it answers`() = runBlocking {
        MockWebServer().use { direct ->
            MockWebServer().use { mirror ->
                direct.start(); mirror.start()
                direct.enqueue(MockResponse.Builder().code(200).body("""{"id":1,"belongs_to_collection":{"id":42}}""").build())
                val provider = TmdbCatalogProvider(TmdbConfig(credential,
                    apiMode = TmdbSourceMode.DIRECT, directApiHost = direct.url("/3/"),
                    apiHosts = listOf(mirror.url("/3/"))), OkHttpClient())
                assertEquals(42L, provider.collectionIdOf(MediaId.tmdb(MediaType.MOVIE, 1)))
                assertEquals(1, direct.requestCount)
                assertEquals(0, mirror.requestCount)
            }
        }
    }

    @Test fun `a chosen source is the only host used`() = runBlocking {
        MockWebServer().use { chosen ->
            MockWebServer().use { other ->
                chosen.start(); other.start()
                chosen.enqueue(MockResponse.Builder().code(500).build())
                val provider = TmdbCatalogProvider(TmdbConfig(credential,
                    apiMode = TmdbSourceMode.CHOSEN, chosenApiHost = chosen.url("/3/").toString(),
                    apiHosts = listOf(other.url("/3/"))), OkHttpClient())
                val failure = runCatching { provider.collectionIdOf(MediaId.tmdb(MediaType.MOVIE, 1)) }.exceptionOrNull()
                assertNotNull(failure)
                assertEquals(1, chosen.requestCount)
                assertEquals(0, other.requestCount)
            }
        }
    }

    @Test fun `the chosen source can be the user proxy URL`() = runBlocking {
        MockWebServer().use { proxy ->
            MockWebServer().use { mirror ->
                proxy.start(); mirror.start()
                proxy.enqueue(MockResponse.Builder().code(200).body("""{"id":1,"belongs_to_collection":{"id":7}}""").build())
                val provider = TmdbCatalogProvider(TmdbConfig(credential, proxyUrl = proxy.url("/3/").toString(),
                    apiMode = TmdbSourceMode.CHOSEN, chosenApiHost = proxy.url("/3/").toString(),
                    apiHosts = listOf(mirror.url("/3/"))), OkHttpClient())
                assertEquals(7L, provider.collectionIdOf(MediaId.tmdb(MediaType.MOVIE, 1)))
                assertEquals(1, proxy.requestCount)
                assertEquals(0, mirror.requestCount)
            }
        }
    }

    @Test fun `a chosen host that does not parse falls back to the auto order`() {
        val config = TmdbConfig(credential, apiMode = TmdbSourceMode.CHOSEN, chosenApiHost = "not a url",
            apiHosts = listOf("https://manifest.example/3/".toHttpUrl()))
        assertEquals("https://manifest.example/3/", config.apiCandidates.first().toString())
    }

    @Test fun `direct mode keeps only the TMDB host`() {
        val config = TmdbConfig(credential, apiMode = TmdbSourceMode.DIRECT, imageMode = TmdbSourceMode.DIRECT,
            apiHosts = listOf("https://manifest.example/3/".toHttpUrl()),
            imageHosts = listOf("https://img.example/t/p/".toHttpUrl()))
        assertEquals(listOf(TmdbConfig.DEFAULT_API), config.apiCandidates)
        assertEquals(listOf(TmdbConfig.DEFAULT_IMAGE), config.imageCandidates)
    }

    @Test fun `chosen image mode keeps only the chosen host`() {
        val config = TmdbConfig(credential, imageMode = TmdbSourceMode.CHOSEN,
            chosenImageHost = "https://chosen.example/t/p/",
            imageHosts = listOf("https://img.example/t/p/".toHttpUrl()))
        assertEquals(listOf("https://chosen.example/t/p/"), config.imageCandidates.map { it.toString() })
    }

    @Test fun `the custom image URL is first in auto and never receives the key`() {
        val config = TmdbConfig(credential, imageUrl = "https://img.example/t/p/",
            imageHosts = listOf("https://other.example/t/p/".toHttpUrl()))
        assertEquals("https://img.example/t/p/", config.imageCandidates.first().toString())
        assertEquals(2, config.imageCandidates.size)
        val provider = TmdbCatalogProvider(config, OkHttpClient())
        val imageUrl = provider.image("/poster.jpg", "w342")
        assertNotNull(imageUrl)
        assertTrue(imageUrl!!.startsWith("https://img.example/t/p/"))
        assertFalse(imageUrl.contains("api_key"))
        assertFalse(imageUrl.contains(credential))
    }

    @Test fun `a custom image URL must be https`() {
        val config = TmdbConfig(credential, imageUrl = "http://img.example/t/p/",
            imageHosts = listOf("https://other.example/t/p/".toHttpUrl()))
        assertNull(config.customImageBase)
        assertEquals("https://other.example/t/p/", config.imageCandidates.first().toString())
    }

    @Test fun `auto mode keeps the previous order`() {
        val config = TmdbConfig(credential, proxyUrl = "https://user.example/",
            apiHosts = listOf("https://api.themoviedb.org/3/".toHttpUrl(), "https://mirror.example/3/".toHttpUrl()))
        assertEquals(listOf("https://user.example/3/", "https://api.themoviedb.org/3/", "https://mirror.example/3/"),
            config.apiCandidates.map { it.toString() })
        // No custom image URL: the manifest order is unchanged.
        val images = TmdbConfig(credential, imageHosts = listOf("https://image.tmdb.org/t/p/".toHttpUrl()))
        assertEquals(listOf("https://image.tmdb.org/t/p/"), images.imageCandidates.map { it.toString() })
    }
}