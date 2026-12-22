package app.plasmatv.tv.remote

import app.plasmatv.design.WatchState
import app.plasmatv.core.model.media.MediaIdentityIndex
import app.plasmatv.remote.protocol.WatchProgress
import app.plasmatv.tv.data.history.*

/** One read per command; status precedence and resume threshold belong to the TV's WatchStates. */
internal class RemoteWatchSnapshot(val rows: List<ProgressEntity>, val marks: List<WatchedEntity>, val identities: MediaIdentityIndex = MediaIdentityIndex()) {
    val states = WatchStates.of(rows, marks)
    private val latest = rows.groupBy { it.entityKey }.mapValues { (_, values) -> values.maxBy { it.updatedAtMs } }
    fun progress(key: String): WatchProgress? {
        val media = app.plasmatv.core.model.media.MediaId.parse(key)
        val keys = if (media?.type == app.plasmatv.core.model.media.MediaType.MOVIE) identities.aliasesForEntity(key) else setOf(key)
        val actual = keys.firstOrNull { it in states } ?: key
        val row = latest[actual] ?: rows.filter { parseEpisodeKey(it.entityKey)?.series?.key == actual }.maxByOrNull { it.updatedAtMs }
        return when (val state = states[actual]) {
            is WatchState.InProgress -> WatchProgress(state.positionMs, state.durationMs, false, row?.updatedAtMs)
            is WatchState.Watched -> WatchProgress(row?.positionMs ?: 0, row?.durationMs ?: 0, true, state.atMs)
            else -> null
        }
    }
}
