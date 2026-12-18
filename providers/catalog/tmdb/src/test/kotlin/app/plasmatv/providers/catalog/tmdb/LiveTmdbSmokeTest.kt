package app.plasmatv.providers.catalog.tmdb

import app.plasmatv.core.model.media.MediaId
import app.plasmatv.core.model.media.MediaType
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/** Skipped unless `PLASMA_LIVE_TMDB_KEY` is set. Never commit the key. */
class LiveTmdbSmokeTest {
    private val key = System.getenv("PLASMA_LIVE_TMDB_KEY")?.takeIf { it.isNotBlank() }

    @Test
    fun `home sections and details`() = runBlocking {
        assumeTrue("PLASMA_LIVE_TMDB_KEY not set", key != null)
        val p = TmdbCatalogProvider(TmdbConfig(key!!), OkHttpClient())
        p.homeSections().forEach { assertTrue(it.id, p.section(it.id).items.isNotEmpty()) }
        assertEquals("tt0816692", p.details(MediaId.tmdb(MediaType.MOVIE, 157336)).imdbId)
    }
}
