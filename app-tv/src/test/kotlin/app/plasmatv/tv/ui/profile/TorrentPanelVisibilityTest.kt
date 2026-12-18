package app.plasmatv.tv.ui.profile

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * ONB-ENGINE-3 (п. 3). При выбранном встроенном движке правая панель выбора сервера и автопоиск в сети
 * скрыты; панель и поиск существуют только при внешнем движке (решение владельца 2026-12-11).
 */
class TorrentPanelVisibilityTest {

    @Test fun `при встроенном движке панель сервера скрыта`() {
        assertFalse(torrentServerPanelShown(false))
    }

    @Test fun `при внешнем движке панель сервера видима`() {
        assertTrue(torrentServerPanelShown(true))
    }
}
