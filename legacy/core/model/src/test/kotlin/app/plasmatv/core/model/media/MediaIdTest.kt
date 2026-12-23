package app.plasmatv.core.model.media

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Test

class MediaIdTest {
    @Test
    fun `round trips through key`() {
        val id = MediaId.tmdb(MediaType.SERIES, 1396)
        assertEquals("tmdb:tv:1396", id.key)
        assertEquals(id, MediaId.parse(id.key))
    }

    @Test
    fun `movie and series with same number differ`() {
        assertNotEquals(MediaId.tmdb(MediaType.MOVIE, 1396), MediaId.tmdb(MediaType.SERIES, 1396))
    }

    @Test
    fun `rejects malformed keys`() {
        assertNull(MediaId.parse("tmdb:movie"))
        assertNull(MediaId.parse("tmdb:film:1"))
        assertNull(MediaId.parse("tmdb:movie:"))
        assertNull(MediaId.parse("a:movie:1:2"))
    }

    @Test(expected = IllegalArgumentException::class)
    fun `episode requires a series`() {
        EpisodeRef(MediaId.tmdb(MediaType.MOVIE, 1), 1, 1)
    }
}
