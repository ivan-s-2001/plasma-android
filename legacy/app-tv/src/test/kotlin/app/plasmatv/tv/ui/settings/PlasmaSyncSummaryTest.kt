package app.plasmatv.tv.ui.settings

import app.plasmatv.core.sync.MigrationState
import app.plasmatv.core.sync.SyncError
import app.plasmatv.tv.ui.sync.plasmaRoute
import app.plasmatv.design.StatusLevel
import app.plasmatv.tv.ui.TestStrings
import app.plasmatv.providers.sync.plasmasync.PlasmaSyncAuthState
import app.plasmatv.tv.ui.sync.PlasmaRoute
import app.plasmatv.tv.ui.sync.PlasmaSyncStatus
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * REV-SYNC P1-5: лист Plasma Sync говорит о состоянии перевода словами карточек облаков —
 * «Обновляем данные…» пока перевод идёт и «Не удалось обновить» с подсказкой повтора после
 * отказа; перевод важнее вопроса о данных и обмена. Строки передаются из локализованных
 * ресурсов, как у карточек облаков (SYNC-MULTI шаг 2).
 */
class PlasmaSyncSummaryTest {
    private fun summary(migration: MigrationState?, route: PlasmaRoute = PlasmaRoute(enabled = true)) =
        plasmaSummary(PlasmaSyncStatus(PlasmaSyncAuthState.AUTHORIZED, route, migration), null, TestStrings.ru)

    @Test fun `a running migration speaks before the exchange`() {
        val s = summary(MigrationState.PENDING, PlasmaRoute(enabled = true, running = true))
        assertEquals(StatusLevel.Busy, s.level)
        assertEquals("Обновляем данные…", s.title)
        assertEquals("Обновляем данные…", s.rowStatus)
    }

    @Test fun `a failed migration offers the retry hint`() {
        val s = summary(MigrationState.FAILED, PlasmaRoute(enabled = true, needsChoice = true))
        assertEquals(StatusLevel.Warning, s.level)
        assertEquals("Не удалось обновить", s.title)
        assertEquals("Хранилище ещё не обновлено до выбранного набора данных. Повторите через «Синхронизировать сейчас».", s.detail)
        assertEquals("Не удалось обновить", s.rowStatus)
    }

    @Test fun `without migration the list keeps its own words`() {
        val s = summary(null)
        assertEquals(StatusLevel.Busy, s.level)
        assertEquals("Подключено", s.title)
    }

    @Test fun `a rejected switch offers the update and retry rather than a choice`() {
        val route = plasmaRoute(enabled = false, setupError = SyncError.GENERATION_CONFLICT, status = null)
        val status = summary(null, route)
        assertEquals(StatusLevel.Warning, status.level)
        assertEquals(TestStrings.ru(app.plasmatv.tv.R.string.sync_switch_server_old), status.title)
        assertEquals("Повторить", status.rowStatus)
    }
}
