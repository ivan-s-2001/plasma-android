package app.plasmatv.tv.ui.sync

import app.plasmatv.core.sync.SyncFreshness
import app.plasmatv.design.SyncIndicatorPhase
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/** «Синхронизация…» появляется через эту задержку после старта обмена (ДС 7.8: не мигать на быстром LAN/кеше). */
const val SYNC_INDICATOR_DELAY_MS = 1_000L
/** «Обновлено» держится это время (ДС 7.8: 1,5–2 с), только если «Синхронизация…» успела появиться. */
const val SYNC_INDICATOR_UPDATED_MS = 1_800L
/** «Нет связи с облаком» держится это время (ДС 7.8: 3 с), только если «Синхронизация…» уже была видна. */
const val SYNC_INDICATOR_OFFLINE_MS = 3_000L

/**
 * Фазы индикатора синхронизации в rail (ДС 7.8): «Синхронизация…» — только после задержки [SYNC_INDICATOR_DELAY_MS]
 * состояния CatchingUp (быстрый обмен не мигает индикатором); «Обновлено» и «Нет связи с облаком» — только
 * после видимой «Синхронизации…», каждое на своё время, потом пусто. Отказ без видимой «Синхронизации…»
 * остаётся тихим (Hidden) — детали ошибки живут в «Настройки → Синхронизация».
 */
class SyncIndicatorController(
    private val scope: CoroutineScope,
    freshness: StateFlow<SyncFreshness>,
    private val syncingDelayMs: Long = SYNC_INDICATOR_DELAY_MS,
    private val updatedMs: Long = SYNC_INDICATOR_UPDATED_MS,
    private val offlineMs: Long = SYNC_INDICATOR_OFFLINE_MS,
) {
    private val phase = MutableStateFlow(SyncIndicatorPhase.Hidden)
    val state: StateFlow<SyncIndicatorPhase> = phase.asStateFlow()

    /** «Синхронизация…» уже показана: без этого «Обновлено» и «Нет связи» не показываются. */
    private var syncingVisible = false
    private var timer: Job? = null

    init {
        scope.launch { freshness.collect { onFreshness(it) } }
    }

    private fun onFreshness(freshness: SyncFreshness) {
        timer?.cancel(); timer = null
        when (freshness) {
            SyncFreshness.CatchingUp -> timer = scope.launch {
                delay(syncingDelayMs)
                if (phase.value != SyncIndicatorPhase.Syncing) { syncingVisible = true; phase.value = SyncIndicatorPhase.Syncing }
            }
            SyncFreshness.Fresh -> if (syncingVisible) {
                syncingVisible = false
                phase.value = SyncIndicatorPhase.Updated
                timer = scope.launch { delay(updatedMs); phase.value = SyncIndicatorPhase.Hidden }
            } else phase.value = SyncIndicatorPhase.Hidden
            SyncFreshness.Failed -> if (syncingVisible) {
                syncingVisible = false
                phase.value = SyncIndicatorPhase.Offline
                timer = scope.launch { delay(offlineMs); phase.value = SyncIndicatorPhase.Hidden }
            } else phase.value = SyncIndicatorPhase.Hidden
        }
    }
}