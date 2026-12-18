package app.plasmatv.tv.ui.sync

import app.plasmatv.core.sync.SyncFreshness
import app.plasmatv.design.SyncIndicatorPhase
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * ДС 7.8: «Синхронизация…» — не раньше чем через задержку; «Обновлено» и «Нет связи с облаком» —
 * только после видимой «Синхронизации…». Мутации порогов и условий ловятся здесь: без задержки —
 * тест 2; без условия видимости — тесты 5–6; без таймеров подтверждения — тесты 3–4, 7.
 */
@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class SyncIndicatorControllerTest {
    private val freshness = MutableStateFlow(SyncFreshness.Fresh)

    @Test fun `fresh without syncing stays hidden`() = runTest {
        val c = SyncIndicatorController(backgroundScope, freshness)
        runCurrent()
        assertEquals(SyncIndicatorPhase.Hidden, c.state.value)
    }

    @Test fun `a fast catch-up never shows the indicator`() = runTest {
        val c = SyncIndicatorController(backgroundScope, freshness)
        freshness.value = SyncFreshness.CatchingUp
        runCurrent()
        advanceTimeBy(SYNC_INDICATOR_DELAY_MS - 1)
        runCurrent()
        assertEquals("a fast exchange must not flicker the indicator", SyncIndicatorPhase.Hidden, c.state.value)
        freshness.value = SyncFreshness.Fresh
        runCurrent()
        advanceTimeBy(SYNC_INDICATOR_UPDATED_MS)
        runCurrent()
        assertEquals(SyncIndicatorPhase.Hidden, c.state.value)
    }

    @Test fun `catching up shows syncing after the delay, then updated`() = runTest {
        val c = SyncIndicatorController(backgroundScope, freshness)
        freshness.value = SyncFreshness.CatchingUp
        runCurrent()
        advanceTimeBy(SYNC_INDICATOR_DELAY_MS)
        runCurrent()
        assertEquals(SyncIndicatorPhase.Syncing, c.state.value)
        freshness.value = SyncFreshness.Fresh
        runCurrent()
        assertEquals(SyncIndicatorPhase.Updated, c.state.value)
        advanceTimeBy(SYNC_INDICATOR_UPDATED_MS)
        runCurrent()
        assertEquals(SyncIndicatorPhase.Hidden, c.state.value)
    }

    @Test fun `offline only after a visible syncing, then hidden`() = runTest {
        val c = SyncIndicatorController(backgroundScope, freshness)
        freshness.value = SyncFreshness.CatchingUp
        runCurrent()
        advanceTimeBy(SYNC_INDICATOR_DELAY_MS)
        runCurrent()
        assertEquals(SyncIndicatorPhase.Syncing, c.state.value)
        freshness.value = SyncFreshness.Failed
        runCurrent()
        assertEquals(SyncIndicatorPhase.Offline, c.state.value)
        advanceTimeBy(SYNC_INDICATOR_OFFLINE_MS)
        runCurrent()
        assertEquals(SyncIndicatorPhase.Hidden, c.state.value)
    }

    @Test fun `a failure without syncing stays quiet`() = runTest {
        val c = SyncIndicatorController(backgroundScope, freshness)
        freshness.value = SyncFreshness.Failed
        runCurrent()
        assertEquals("«Нет связи» только после видимой «Синхронизации…»", SyncIndicatorPhase.Hidden, c.state.value)
    }

    @Test fun `a failure before the delay never shows the indicator`() = runTest {
        val c = SyncIndicatorController(backgroundScope, freshness)
        freshness.value = SyncFreshness.CatchingUp
        runCurrent()
        advanceTimeBy(SYNC_INDICATOR_DELAY_MS - 1)
        runCurrent()
        freshness.value = SyncFreshness.Failed
        runCurrent()
        assertEquals(SyncIndicatorPhase.Hidden, c.state.value)
    }

    @Test fun `after offline a new catching up shows syncing again`() = runTest {
        val c = SyncIndicatorController(backgroundScope, freshness)
        freshness.value = SyncFreshness.CatchingUp
        runCurrent()
        advanceTimeBy(SYNC_INDICATOR_DELAY_MS)
        runCurrent()
        assertEquals(SyncIndicatorPhase.Syncing, c.state.value)
        freshness.value = SyncFreshness.Failed
        runCurrent()
        assertEquals(SyncIndicatorPhase.Offline, c.state.value)
        advanceTimeBy(SYNC_INDICATOR_OFFLINE_MS)
        runCurrent()
        assertEquals(SyncIndicatorPhase.Hidden, c.state.value)
        freshness.value = SyncFreshness.CatchingUp
        runCurrent()
        advanceTimeBy(SYNC_INDICATOR_DELAY_MS)
        runCurrent()
        assertEquals(SyncIndicatorPhase.Syncing, c.state.value)
    }
}