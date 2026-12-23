package app.plasmatv.tv.ui.profile

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * ONB-FIX (п.3, REV-ONB F3): при пересоздании на шаге 4 с сохранённым external начальный
 * `settings == null` показывает выбранный embedded. Если запрос фокуса опережает эмиссию настроек,
 * он ставит фокус на embedded; после эмиссии отметка меняется на external, но фокус остаётся старым.
 * Цель входа определяется после чтения режима: фокус ждёт эмиссии настроек.
 *
 * ONB-FIX-2 (п.3, REV-ONB-2 F3): пока настройка не загружена, входной фокус не запрашивается; когда
 * она загружается, запрос выполняется, только если пользователь ещё не навигировал. Если фокус уже
 * установлен пользователем (он успел перевести его, например на «Далее»), поздний запрос цель
 * сохраняет и не перехватывает фокус.
 */
class OnboardingEntryFocusTest {

    @Test fun `шаг 4 до эмиссии настроек ждёт — фокус не встаёт на карточку по умолчанию`() {
        assertTrue(entryFocusWaitsForSettings(stage = 4, restore = false, settingsLoaded = false))
    }

    @Test fun `шаг 4 с загруженными настройками получает фокус сразу`() {
        assertFalse(entryFocusWaitsForSettings(stage = 4, restore = false, settingsLoaded = true))
    }

    @Test fun `путь восстановления не ждёт — цель входа не зависит от режима движка`() {
        assertFalse(entryFocusWaitsForSettings(stage = 4, restore = true, settingsLoaded = false))
    }

    @Test fun `остальные шаги не ждут настроек`() {
        assertFalse(entryFocusWaitsForSettings(stage = 1, restore = false, settingsLoaded = false))
        assertFalse(entryFocusWaitsForSettings(stage = 3, restore = false, settingsLoaded = false))
        assertFalse(entryFocusWaitsForSettings(stage = 5, restore = false, settingsLoaded = false))
    }

    @Test fun `настройки загружены и фокус не установлен пользователем — входной запрос фокуса выполняется`() {
        assertTrue(entryFocusShouldRequest(stage = 4, restore = false, settingsLoaded = true, focusEstablished = false))
    }

    @Test fun `фокус уже установлен пользователем — поздний запрос не перехватывает его цель`() {
        assertFalse(entryFocusShouldRequest(stage = 4, restore = false, settingsLoaded = true, focusEstablished = true))
    }

    @Test fun `настройки ещё не загружены — запрос ждёт эмиссии независимо от фокуса`() {
        assertFalse(entryFocusShouldRequest(stage = 4, restore = false, settingsLoaded = false, focusEstablished = false))
        assertFalse(entryFocusShouldRequest(stage = 4, restore = false, settingsLoaded = false, focusEstablished = true))
    }

    @Test fun `остальные шаги запрашивают фокус, пока пользователь не навигировал`() {
        assertTrue(entryFocusShouldRequest(stage = 1, restore = false, settingsLoaded = false, focusEstablished = false))
        assertFalse(entryFocusShouldRequest(stage = 1, restore = false, settingsLoaded = false, focusEstablished = true))
    }
}