package app.plasmatv.tv.ui

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * A58 / ДС 7.8: обновление, меняющее состав под фокусом, ждёт ухода фокуса; остальное приземляется сразу.
 * Мутации ключевых условий ловятся здесь: без откладки — тест 1; без релиза при уходе — тот же;
 * без «сразу» для повтор/без фокуса/без смены состава — тесты 2–4; релиз чужих строк при повторном
 * фокусе на своей — тест 6.
 */
class FocusHeldTest {
    private val landed = mutableListOf<Pair<String, String>>()
    private val held = FocusHeld<String>(land = { key, value -> landed += key to value })

    @Test fun `a change under the focus waits and lands when the focus leaves`() {
        held.focus("a")
        held.submit("a", "new", force = false, changes = true)
        assertEquals("nothing lands under the focus", emptyList<Pair<String, String>>(), landed)
        held.focus("b")
        assertEquals(listOf("a" to "new"), landed)
    }

    @Test fun `no change under the focus lands at once`() {
        held.focus("a")
        held.submit("a", "progress", force = false, changes = false)
        assertEquals(listOf("a" to "progress"), landed)
    }

    @Test fun `without the focus everything lands at once`() {
        held.focus("b")
        held.submit("a", "new", force = false, changes = true)
        assertEquals(listOf("a" to "new"), landed)
    }

    @Test fun `a retry lands at once under the focus`() {
        held.focus("a")
        held.submit("a", "retry", force = true, changes = true)
        assertEquals(listOf("a" to "retry"), landed)
    }

    @Test fun `a held value is replaced by a later one and lands once`() {
        held.focus("a")
        held.submit("a", "first", force = false, changes = true)
        held.submit("a", "second", force = false, changes = true)
        assertEquals("still nothing under the focus", emptyList<Pair<String, String>>(), landed)
        held.focus("b")
        assertEquals(listOf("a" to "second"), landed)
    }

    @Test fun `refocusing the same row releases nothing`() {
        held.focus("a")
        held.submit("a", "held", force = false, changes = true)
        held.focus("a")
        assertEquals(emptyList<Pair<String, String>>(), landed)
    }
}