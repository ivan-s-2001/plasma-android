package app.plasmatv.tv.remote

import app.plasmatv.design.WatchState
import app.plasmatv.remote.protocol.WatchProgress
import app.plasmatv.tv.data.history.*

/** One read per command; status precedence and resume threshold belong to the TV's WatchStates. */
internal class RemoteWatchSnapshot(val rows: List<ProgressEntity>, val marks: List<WatchedEntity>) {
    val states = WatchStates.of(rows, marks)
    private val latest = rows.groupBy { it.entityKey }.mapValues { (_, values) -> values.maxBy { it.updatedAtMs } }
    fun progress(key: String): WatchProgress? {
        val row = latest[key] ?: rows.filter { parseEpisodeKey(it.entityKey)?.series?.key == key }.maxByOrNull { it.updatedAtMs }
        return when (val state = states[key]) {
            is WatchState.InProgress -> WatchProgress(state.positionMs, state.durationMs, false, row?.updatedAtMs)
            is WatchState.Watched -> WatchProgress(row?.positionMs ?: 0, row?.durationMs ?: 0, true, state.atMs)
            else -> null
        }
    }
}
