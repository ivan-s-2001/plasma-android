package app.plasmatv.tv.ui.home

import app.plasmatv.core.model.media.*
import app.plasmatv.tv.ui.HomeRow
import app.plasmatv.tv.ui.LoadState
import app.plasmatv.tv.ui.UserMessage
import org.junit.Assert.assertEquals
import org.junit.Test

class HomeRowsTest {
    private fun item(id: Long) = MediaSummary(MediaId.tmdb(MediaType.MOVIE, id), "T$id", null, null, null, emptyList(), null, Artwork(null, null))
    private fun row(id: String, items: List<MediaSummary>? = listOf(item(1)), hide: Boolean = true, refreshError: UserMessage? = null) =
        HomeRow(CatalogSection(id, id, null), if (items == null) LoadState.Loading else LoadState.Content(items), hideWhenEmpty = hide, refreshError = refreshError)

    private fun ids(rows: List<HomeRow>) = rows.map { it.section.id }

    @Test fun `an empty row below the focus is removed`() {
        val rows = listOf(row("a"), row("b"), row("c", emptyList()), row("d"))
        assertEquals(listOf("a", "b", "d"), ids(hideEmptyRows(rows, focused = "b") { true }))
    }

    @Test fun `an empty row above the focus stays while it is on screen`() {
        val rows = listOf(row("a", emptyList()), row("b"), row("c"))
        assertEquals(listOf("a", "b", "c"), ids(hideEmptyRows(rows, focused = "b") { true }))
    }

    @Test fun `an empty row above the focus goes once it is off screen`() {
        val rows = listOf(row("a", emptyList()), row("b"), row("c"))
        assertEquals(listOf("b", "c"), ids(hideEmptyRows(rows, focused = "c") { id -> id != "a" }))
    }

    @Test fun `without focus every empty row is removed`() {
        val rows = listOf(row("a", emptyList()), row("b"), row("c", emptyList()))
        assertEquals(listOf("b"), ids(hideEmptyRows(rows, focused = null) { true }))
    }

    @Test fun `loading rows, rows with stale data and rows that are not hidden stay`() {
        val rows = listOf(row("a", null), row("b", emptyList(), refreshError = UserMessage("stale")), row("c", emptyList(), hide = false),
            row("d", emptyList()))
        assertEquals(listOf("a", "b", "c"), ids(hideEmptyRows(rows, focused = "a") { true }))
    }

    @Test fun `taste moves the liked genre rows first and keeps the rest in their order`() {
        val sections = listOf(CatalogSection("trending", "T", null)) +
            listOf("28" to "Боевики", "35" to "Комедии", "18" to "Драмы", "27" to "Ужасы").map { (id, title) -> CatalogSection("genre_$id", title, MediaType.MOVIE, genreId = id) }
        val genres = listOf(Genre("28", "Боевик"), Genre("35", "Комедия"), Genre("18", "Драма"), Genre("27", "Ужасы"))
        val ordered = orderGenreSections(sections, genres, mapOf("Ужасы" to 0.6, "Драма" to 0.3))
        assertEquals(listOf("trending", "genre_27", "genre_18", "genre_28", "genre_35"), ids2(ordered))
    }

    @Test fun `without taste or genre names the fixed order stays`() {
        val sections = listOf(CatalogSection("trending", "T", null)) +
            listOf("28", "35").map { CatalogSection("genre_$it", it, MediaType.MOVIE, genreId = it) }
        assertEquals(ids2(sections), ids2(orderGenreSections(sections, emptyList(), mapOf("Боевик" to 1.0))))
        assertEquals(ids2(sections), ids2(orderGenreSections(sections, listOf(Genre("28", "Боевик")), emptyMap())))
    }

    @Test fun `a genre the provider list does not know keeps a place after the known ones`() {
        val sections = listOf("28", "99", "35").map { CatalogSection("genre_$it", it, MediaType.MOVIE, genreId = it) }
        val ordered = orderGenreSections(sections, listOf(Genre("28", "Боевик"), Genre("35", "Комедия")), mapOf("Комедия" to 1.0))
        assertEquals(listOf("genre_35", "genre_28", "genre_99"), ids2(ordered))
    }

    private fun ids2(sections: List<CatalogSection>) = sections.map { it.id }

    // --- REV-A58 F7: an empty row that is still on screen keeps the height it had ---

    @Test fun `a feed row that came back empty holds the height of a skeleton row instead of showing text`() {
        assertEquals(EmptyRowView.HoldGeometry, emptyRowView(row("a", emptyList())))
        assertEquals("a row with an old copy to show is not a held one", EmptyRowView.Message,
            emptyRowView(row("a", emptyList(), refreshError = UserMessage("old"))))
        assertEquals("a row that does not hide itself says why it is empty", EmptyRowView.Message, emptyRowView(row("a", emptyList(), hide = false)))
    }

    @Test fun `the held height is the one of the skeleton row the cards replaced`() {
        assertEquals(app.plasmatv.design.skeletonRowHeight(), app.plasmatv.design.HeldRowHeight)
        assertEquals(app.plasmatv.design.PlasmaSize.PosterHeight + app.plasmatv.design.PlasmaSpace.x3 * 2, app.plasmatv.design.HeldRowHeight)
    }
}

