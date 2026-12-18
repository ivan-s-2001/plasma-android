package app.plasmatv.tv.ui.settings

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * Диапазоны шагов степперов (REV-PQ1 P2-2, Q3B шаг 4): стрелка не меняет значение в
 * противоположную сторону. Сервер может задать значение вне диапазона UI (веб-интерфейс
 * TorrServer не ограничен): «Вправо» при значении выше максимума и «Влево» при значении ниже
 * минимума ничего не делают, а стрелка навстречу диапазону притягивает значение к границе.
 */
class TorrServerParamsStepTest {
    private val rate = 0L..RATE_MAX_KBS_FOR_TEST // 0..10240 КБ/с
    private val connections = 0L..CONNECTIONS_MAX_FOR_TEST // 0..1000
    private val percent = 5L..100L // «Упреждающее чтение»
    private val cache = MIN_CACHE_MB_FOR_TEST..Long.MAX_VALUE / (1024L * 1024L) // от 16 МБ

    @Test fun `right above the maximum does not decrease the value`() {
        // REV-PQ1 P2-2: сервер DownloadRateLimit=20480; coerceIn тянул «Вправо» на 10240 —
        // значение уменьшалось и это уходило на сервер.
        assertNull(stepValue(20480L, 64L, rate))
        assertNull(stepValue(1500L, 5L, connections)) // то же правило для соединений (>1000)
    }

    @Test fun `left below the minimum does not increase the value`() {
        // Зеркальный случай: значение ниже минимума UI, «Влево» не должно поднимать его до минимума.
        assertNull(stepValue(8L, -16L, cache)) // кеш ниже 16 МБ
        assertNull(stepValue(3L, -5L, percent)) // упреждающее чтение ниже 5 %
    }

    @Test fun `an arrow toward the range pulls an out-of-range value to the boundary`() {
        // Стрелка в сторону диапазона допустима: «Влево» при 20480 тянет значение к максимуму.
        assertEquals(10240L, stepValue(20480L, -64L, rate))
        assertEquals(1000L, stepValue(1500L, -5L, connections))
    }

    @Test fun `steps inside the range move by the step`() {
        assertEquals(576L, stepValue(512L, 64L, rate))
        assertEquals(448L, stepValue(512L, -64L, rate))
        assertEquals(45L, stepValue(40L, 5L, connections))
        assertEquals(35L, stepValue(40L, -5L, connections))
        assertEquals(48L, stepValue(32L, 16L, cache))
        assertEquals(100L, stepValue(95L, 5L, percent))
    }

    @Test fun `a step at the boundary does not change the value`() {
        assertNull(stepValue(10240L, 64L, rate)) // уже на максимуме
        assertNull(stepValue(0L, -64L, rate)) // уже на минимуме
        assertNull(stepValue(100L, 5L, percent))
        assertNull(stepValue(16L, -16L, cache))
    }

    @Test fun `a step that overshoots the maximum lands on it`() {
        assertEquals(10240L, stepValue(10208L, 64L, rate))
        assertEquals(1000L, stepValue(998L, 5L, connections))
    }

    private companion object {
        // Токены экрана приватны; тест повторяет их значения (см. TorrServerParams.kt).
        const val RATE_MAX_KBS_FOR_TEST = 10_240L
        const val CONNECTIONS_MAX_FOR_TEST = 1000L
        const val MIN_CACHE_MB_FOR_TEST = 16L
    }
}