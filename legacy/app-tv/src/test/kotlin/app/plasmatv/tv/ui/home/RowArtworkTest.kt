package app.plasmatv.tv.ui.home

import app.plasmatv.core.model.media.*
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

class RowArtworkTest {
    private fun item(id: Long) = MediaSummary(MediaId.tmdb(MediaType.MOVIE, id), "T$id", null, null, null, emptyList(), null, Artwork(null, null))
    private var mapped = 0
    private val artwork = RowArtwork { item, proxy -> mapped++; item.copy(title = "${item.title}@$proxy") }

    @Test fun `a row that grew maps only the new cards`() {
        val first = (1L..20L).map(::item)
        assertEquals(20, artwork.of("r", first, "p").size)
        assertEquals(20, mapped)
        val grown = first + (21L..40L).map(::item)
        val result = artwork.of("r", grown, "p")
        assertEquals(40, mapped)
        assertEquals((1L..40L).map { "T$it@p" }, result.map { it.title })
    }

    @Test fun `the same list is not mapped again`() {
        val list = (1L..5L).map(::item)
        val a = artwork.of("r", list, "p")
        assertSame(a, artwork.of("r", list, "p"))
        assertEquals(5, mapped)
    }

    @Test fun `a changed proxy or a replaced card maps again`() {
        val list = (1L..5L).map(::item)
        artwork.of("r", list, "p")
        artwork.of("r", list, "q")
        assertEquals(10, mapped)
        val replaced = listOf(item(1), item(2), item(30), item(4), item(5), item(6))
        val result = artwork.of("r", replaced, "q")
        assertEquals("a card of the old part changed: the row is mapped from the start", 16, mapped)
        assertEquals("T30@q", result[2].title)
    }

    @Test fun `rows do not share what they mapped`() {
        artwork.of("a", listOf(item(1)), "p")
        artwork.of("b", listOf(item(1)), "p")
        assertEquals(2, mapped)
    }
}
