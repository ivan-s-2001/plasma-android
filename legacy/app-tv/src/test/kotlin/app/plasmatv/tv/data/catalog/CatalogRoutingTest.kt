package app.plasmatv.tv.data.catalog

import app.plasmatv.core.model.media.*
import app.plasmatv.core.model.provider.AdapterInfo
import app.plasmatv.core.model.provider.AdapterRegistration
import app.plasmatv.core.model.provider.AdapterRegistry
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

class CatalogRoutingTest {
    private fun adapter(namespace: String) = AdapterRegistration<Unit, CatalogProvider>(AdapterInfo(namespace, namespace)) {
        object : CatalogProvider {
            override suspend fun details(id: MediaId) = MediaDetails(
                summary = summary(id, label(namespace)),
                releaseDate = null,
                runtimeMinutes = null,
                tagline = null,
                imdbId = null,
                countries = emptyList(),
                seasons = emptyList(),
            )

            override suspend fun search(query: String, page: Int) =
                Page(listOf(summary(MediaId(namespace, MediaType.MOVIE, "123"), label(namespace))), page, page)
        }
    }

    private fun label(namespace: String) = "From $namespace"

    private fun summary(id: MediaId, title: String) =
        MediaSummary(id, title, null, null, null, emptyList(), null, Artwork(null, null))

    @Test
    fun `switching discovery preserves routing of saved identities`() = runTest {
        val registry = AdapterRegistry(listOf(adapter(MediaId.TMDB), adapter("other")))
        val saved = MediaId.tmdb(MediaType.MOVIE, 123)
        val selected = Catalog(registry, Unit, "other")
        assertEquals("other", selected.search("Title").items.single().id.namespace)
        assertEquals(saved, selected.details(saved).id)
        assertEquals("From tmdb", selected.details(saved).summary.title)
        assertEquals("tmdb", Catalog(registry, Unit, "missing").search("Title").items.single().id.namespace)
    }
}
