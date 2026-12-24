package app.plasmatv.tv.ui.catalog

import app.plasmatv.core.model.media.Genre
import org.junit.Assert.assertEquals
import org.junit.Test

class GenreOrderTest {
    private val genres = listOf("Боевик", "Приключения", "Мультфильм", "Комедия", "Драма").mapIndexed { i, n -> Genre("$i", n) }

    @Test fun `liked genres first by share, the rest keep the provider order`() {
        val ordered = orderGenresByTaste(genres, mapOf("Драма" to 0.5, "Комедия" to 0.3, "Боевик" to 0.2))
        assertEquals(listOf("Драма", "Комедия", "Боевик", "Приключения", "Мультфильм"), ordered.map { it.name })
    }

    @Test fun `no profile or unknown genres change nothing`() {
        assertEquals(genres, orderGenresByTaste(genres, emptyMap()))
        assertEquals(genres, orderGenresByTaste(genres, mapOf("Вестерн" to 1.0)))
    }

    @Test fun `ties keep the provider order`() {
        assertEquals(listOf("Приключения", "Боевик", "Комедия", "Мультфильм", "Драма"),
            orderGenresByTaste(genres, mapOf("Приключения" to .4, "Комедия" to .3, "Боевик" to .3)).map { it.name })
    }
}
