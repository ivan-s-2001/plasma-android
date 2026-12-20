package app.plasmatv.tv.ui.home

import app.plasmatv.core.model.media.Artwork
import app.plasmatv.core.model.media.CatalogSection
import app.plasmatv.core.model.media.MediaId
import app.plasmatv.core.model.media.MediaType
import app.plasmatv.core.model.media.MediaSummary
import app.plasmatv.tv.ui.HomeRow
import app.plasmatv.tv.ui.LoadState
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Щель 2 исследования (§7 таблицы, ДС 7.8): состав под фокусом ждёт ухода фокуса ([FocusHeld]);
 * появление/опустение ряда на месте фокуса или ниже — откладывается до подхода фокуса; остальное
 * приземляется сразу. Мутации ключевых условий ловятся здесь: без откладки появления — тесты 5, 7;
 * без публикации при подходе — тесты 5, 7; инверсия сравнения мест — тесты 4, 6.
 */
class HomeRowHoldTest {
    private fun item(n: Long) = MediaSummary(MediaId.tmdb(MediaType.MOVIE, n), "t$n", null, null, null, emptyList(), null, Artwork(null, null))
    private fun row(id: String, items: List<Long>) =
        HomeRow(CatalogSection(id, id, null), LoadState.Content(items.map(::item)))

    private val published = mutableListOf<Pair<String, HomeRow?>>()
    private val rows = mutableMapOf<String, HomeRow?>()
    private var focusedRow: String? = null
    private val hold = HomeRowHold(
        shown = { rows[it] },
        publish = { id, row -> published += id to row; rows[id] = row },
        focused = { focusedRow },
        place = ::place,
    )

    /** «Продолжить» — верхний ряд (место 0); «Рекомендуем вам» — под ним, если он показан. */
    private fun place(id: String) = when (id) {
        "continue" -> 0
        "for_you" -> if (rows["continue"] != null) 1 else 0
        else -> Int.MAX_VALUE // ряды каталога ниже рядов истории
    }

    @Test fun `new cards replace a focused placeholder in place`() {
        val old = row("for_you", listOf(1L, 2L))
        val fresh = row("for_you", listOf(3L, 4L))
        rows["for_you"] = old
        focusedRow = "for_you"
        hold.approach("for_you")
        hold.submit("for_you", fresh)
        assertEquals(old, rows["for_you"])

        hold.submit("for_you", fresh, replacingPlaceholder = true)
        assertEquals(fresh, rows["for_you"])
    }

    @Test fun `an empty result leaves the focused placeholder shelf in place`() {
        val old = row("for_you", listOf(1L, 2L))
        rows["for_you"] = old
        focusedRow = "for_you"
        hold.approach("for_you")
        hold.submit("for_you", null, replacingPlaceholder = true)
        assertEquals(old, rows["for_you"])

        focusedRow = "catalog"
        hold.approach("catalog")
        assertEquals(null, rows["for_you"])
    }

    @Test fun `a user removal under focus lands immediately`() {
        rows["continue"] = row("continue", listOf(1L, 2L))
        focusedRow = "continue"
        hold.approach("continue")
        hold.userChanged("continue", item(1).id, Any())
        hold.submit("continue", row("continue", listOf(2L)))
        assertEquals(listOf("continue" to row("continue", listOf(2L))), published)
    }

    @Test fun `an obsolete snapshot does not consume the user removal`() {
        val old = row("continue", listOf(1L, 2L))
        rows["continue"] = old
        focusedRow = "continue"
        hold.approach("continue")
        hold.userChanged("continue", item(1).id, Any())
        hold.submit("continue", old)
        hold.submit("continue", row("continue", listOf(2L)))
        assertEquals(row("continue", listOf(2L)), rows["continue"])
    }

    @Test fun `a user removal mixed with a background replacement waits`() {
        val old = row("continue", listOf(1L, 2L))
        rows["continue"] = old
        focusedRow = "continue"
        hold.approach("continue")
        hold.userChanged("continue", item(1).id, Any())
        val updated = row("continue", listOf(3L))
        hold.submit("continue", updated)
        assertEquals(old, rows["continue"])
        focusedRow = null
        hold.approach(null)
        assertEquals(updated, rows["continue"])
    }

    @Test fun `a user removal empties the row immediately with focus below`() {
        rows["continue"] = row("continue", listOf(1L))
        rows["for_you"] = row("for_you", listOf(2L))
        focusedRow = "for_you"
        hold.approach("for_you")
        hold.userChanged("continue", item(1).id, Any())
        hold.submit("continue", null)
        assertEquals(listOf("continue" to null), published)
    }

    @Test fun `rolling back a local write restores normal deferral`() {
        val before = row("continue", listOf(1L, 2L))
        rows["continue"] = before
        focusedRow = "continue"
        hold.approach("continue")
        val change = Any()
        hold.userChanged("continue", item(1).id, change)
        hold.userChangeRolledBack("continue", item(1).id, change)
        hold.submit("continue", row("continue", listOf(2L)))
        assertEquals(before, rows["continue"])
    }

    @Test fun `a composition change under the focus waits for the focus to leave`() {
        rows["continue"] = row("continue", listOf(1L))
        rows["for_you"] = row("for_you", listOf(2L))
        focusedRow = "continue"
        hold.approach("continue") // фокус встал в ряд — как это делает HomeScreen
        hold.submit("continue", row("continue", listOf(2L))) // состав заменён под фокусом
        assertEquals(emptyList<Pair<String, HomeRow?>>(), published)
        focusedRow = "for_you"
        hold.approach("for_you")
        assertEquals(listOf("continue" to row("continue", listOf(2L))), published)
    }

    @Test fun `a composition change outside the focus lands at once`() {
        rows["continue"] = row("continue", listOf(1L))
        rows["for_you"] = row("for_you", listOf(2L))
        focusedRow = "continue"
        hold.submit("for_you", row("for_you", listOf(3L)))
        assertEquals(listOf("for_you" to row("for_you", listOf(3L))), published)
    }

    @Test fun `a progress-only change under the focus lands at once`() {
        rows["continue"] = row("continue", listOf(1L))
        focusedRow = "continue"
        hold.submit("continue", row("continue", listOf(1L)).copy(progress = mapOf(MediaId.tmdb(MediaType.MOVIE, 1L) to .5f)))
        assertEquals(1, published.size) // состав не изменился — прогресс приземляется сразу (таблица §7)
    }

    @Test fun `a row appearing above the focus waits until the focus comes to it`() {
        rows["for_you"] = row("for_you", listOf(2L))
        focusedRow = "for_you" // место 1; «Продолжить» (место 0) появится из пустого — вставка сдвинет фокус
        hold.submit("continue", row("continue", listOf(1L)))
        assertEquals(emptyList<Pair<String, HomeRow?>>(), published)
        focusedRow = "continue"
        hold.approach("continue")
        assertEquals(listOf("continue" to row("continue", listOf(1L))), published)
    }

    @Test fun `a row appearing below the focus lands at once`() {
        rows["continue"] = row("continue", listOf(1L))
        focusedRow = "continue" // место 0; «Рекомендуем вам» (место 1) появится ниже фокуса — сдвига нет
        hold.submit("for_you", row("for_you", listOf(2L)))
        assertEquals(listOf("for_you" to row("for_you", listOf(2L))), published)
    }

    @Test fun `a row emptying above the focus waits until the focus comes above it`() {
        rows["continue"] = row("continue", listOf(1L))
        rows["for_you"] = row("for_you", listOf(2L))
        focusedRow = "for_you"
        hold.submit("continue", null) // удаление выше фокуса сдвинет ряды вверх
        assertEquals(emptyList<Pair<String, HomeRow?>>(), published)
        hold.approach(null) // фокуса нет — отложенное приземляется
        assertEquals(listOf("continue" to null), published)
    }

    @Test fun `a row emptying below the focus is removed at once`() {
        rows["continue"] = row("continue", listOf(1L))
        rows["for_you"] = row("for_you", listOf(2L))
        focusedRow = "continue"
        hold.submit("for_you", null)
        assertEquals(listOf("for_you" to null), published)
    }

    @Test fun `with no focus everything lands at once`() {
        focusedRow = null
        hold.submit("continue", row("continue", listOf(1L)))
        assertEquals(listOf("continue" to row("continue", listOf(1L))), published)
    }

    @Test fun `a row emptying under its own focus is held until the focus leaves`() {
        rows["continue"] = row("continue", listOf(1L))
        focusedRow = "continue"
        hold.approach("continue") // фокус встал в ряд
        hold.submit("continue", null) // не выдёргивать карточку из-под курсора
        assertEquals(emptyList<Pair<String, HomeRow?>>(), published)
        focusedRow = "for_you"
        hold.approach("for_you")
        assertEquals(listOf("continue" to null), published)
    }

    @Test fun `clearPending drops deferred rows on a configuration change`() {
        rows["for_you"] = row("for_you", listOf(2L))
        focusedRow = "for_you"
        hold.submit("continue", row("continue", listOf(1L)))
        hold.clearPending()
        hold.approach("continue")
        assertEquals(emptyList<Pair<String, HomeRow?>>(), published)
    }

    @Test fun `a deferred row does not land while the focus moves between catalog rows below it`() {
        rows["for_you"] = row("for_you", listOf(2L))
        focusedRow = "popular"
        hold.approach("popular")
        hold.submit("continue", row("continue", listOf(1L))) // вставка выше фокуса в каталоге
        focusedRow = "top_rated"
        hold.approach("top_rated")
        assertEquals(emptyList<Pair<String, HomeRow?>>(), published)
        focusedRow = "for_you"
        hold.approach("for_you") // фокус поднялся к месту вставки
        assertEquals(listOf("continue" to row("continue", listOf(1L))), published)
    }
}
