package app.plasmatv.tv.ui.profile

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * ONB-FIX (п.4, REV-ONB F4): при внешнем режиме нажать встроенную карточку, пока сохранение задержано,
 * нажать «вправо» и войти в правую панель — отрисовка использует прежний режим, после эмиссии панель
 * исчезает, а фокус в уходящей панели теряется; открытый редактор адреса остаётся висеть при
 * встроенном движке. При задержанной записи переход в уходящую панель исключён: фокус остаётся на
 * карточке, редактор закрыт согласованно с режимом.
 */
class TorrentPanelEntryTest {

    @Test fun `при задержанной записи переход в панель исключён`() {
        assertFalse(panelEntryAllowed(busy = true))
    }

    @Test fun `без записи переход в панель доступен`() {
        assertTrue(panelEntryAllowed(busy = false))
    }
}