package app.plasmatv.tv.data.history

import app.plasmatv.core.model.media.EpisodeRef
import app.plasmatv.core.model.media.MediaId
import app.plasmatv.core.model.media.MediaIdentityIndex
import app.plasmatv.core.model.media.MediaType
import app.plasmatv.design.EpisodeNumber
import app.plasmatv.design.WatchState

/** One line of «История»: the latest viewing of a movie or series (18-design-system.md 8.8). */
data class HistoryEntry(
    val media: MediaId,
    /** Confirmed episode of the latest viewing; null for a movie or an unmapped series file. */
    val episode: EpisodeRef?,
    val updatedAtMs: Long,
    /** Status of that latest viewing (7.3a). */
    val state: WatchState,
    /** Display cache from the time of viewing. */
    val title: String?,
)

/** A series whose latest viewing was [episode], watched to the end at [updatedAtMs] from [source]. */
data class UpNextSeed(
    val series: MediaId, val episode: EpisodeRef, val updatedAtMs: Long, val source: SourceKey,
    val manualMarkAtMs: Long? = null,
)

/**
 * Card statuses from the watch history (7.3a). Pure: the same rows give the same states on every
 * device. Keys are [MediaId.key] for movies and series and [episodeKey] for episodes.
 *
 * - «Смотрю»: the latest viewing has a resumable position, is not finished and no later manual mark
 *   overrides it.
 * - «Просмотрено»: a watched mark (or a finished viewing whose mark has not arrived yet).
 * - A series gets only «Смотрю» here: «весь сериал просмотрен» needs the list of aired episodes,
 *   which the history does not know.
 */
object WatchStates {
    fun of(progress: List<ProgressEntity>, watched: List<WatchedEntity>): Map<String, WatchState> {
        val marks = watched.associateBy { it.entityKey }
        val result = HashMap<String, WatchState>()
        // Leaves: movies, episodes and unmapped series files, each from its latest source.
        val latestByEntity = progress.groupBy { it.entityKey }.mapValues { (_, rows) -> rows.maxBy { it.updatedAtMs } }
        for ((key, row) in latestByEntity) {
            val state = leafState(row, marks[key])
            if (state != WatchState.None) result[key] = state
        }
        // Manual marks without any progress row (marked from the card).
        for (mark in watched) if (mark.watched && mark.entityKey !in result && mark.entityKey !in latestByEntity) {
            result[mark.entityKey] = WatchState.Watched(mark.updatedAtMs)
        }
        // A series shows its latest viewing while that one is in progress.
        latestByEntity.values.filter { parseEpisodeKey(it.entityKey) != null || isSeries(it.entityKey) }
            .groupBy { parseEpisodeKey(it.entityKey)?.series?.key ?: it.entityKey }
            .forEach { (series, rows) ->
                val latest = rows.maxBy { it.updatedAtMs }
                val state = result[latest.entityKey]
                if (state is WatchState.InProgress) result[series] = state
                else if (latest.entityKey != series) result.remove(series)
            }
        return result
    }

    /** One entry per movie/series, newest first. */
    fun history(progress: List<ProgressEntity>, watched: List<WatchedEntity>, ids: MediaIdentityIndex = MediaIdentityIndex(),
        configured: Set<String> = setOf(MediaId.TMDB, MediaId.KINOPOISK)): List<HistoryEntry> {
        val states = of(progress, watched)
        return progress.groupBy { row -> mediaOf(row)?.let(ids::canonical) }
            .mapNotNull { (_, rows) ->
                val latest = rows.maxBy { it.updatedAtMs }
                val media = mediaOf(latest) ?: return@mapNotNull null
                val navigation = ids.navigation(media, configured)
                val episode = parseEpisodeKey(latest.entityKey).takeIf { media == navigation }
                val state = states[latest.entityKey] ?: WatchState.None
                // Another configured provider can open the same series title, but its episode
                // ordinal is not independently verified. Do not synthesize an episode reference.
                val safeState = if (navigation != media && state is WatchState.InProgress) state.copy(episode = null) else state
                HistoryEntry(navigation, episode, latest.updatedAtMs, safeState, rows.firstNotNullOfOrNull { it.title })
            }
            .sortedByDescending { it.updatedAtMs }
    }

    /**
     * Series whose latest viewing is a finished, confirmed episode: candidates for «следующая / новая
     * серия» in «Продолжить просмотр». A series whose latest viewing is unfinished is a plain continue
     * entry; an unmapped series file has no episode number to continue from.
     */
    fun upNextSeeds(progress: List<ProgressEntity>, watched: List<WatchedEntity> = emptyList(),
        ids: MediaIdentityIndex = MediaIdentityIndex(),
        configured: Set<String> = setOf(MediaId.TMDB, MediaId.KINOPOISK)): List<UpNextSeed> {
        val marks = watched.associateBy { it.entityKey }
        return progress.groupBy { mediaOf(it)?.let(ids::canonical) }
            .mapNotNull { (_, rows) ->
                val latest = rows.maxBy { it.updatedAtMs }
                val episode = parseEpisodeKey(latest.entityKey) ?: return@mapNotNull null
                val series = episode.series
                if (ids.navigation(series, configured) != series) return@mapNotNull null
                val mark = marks[latest.entityKey]
                val manuallyFinished = markedWatched(latest, mark)
                if (!latest.finished && !manuallyFinished) return@mapNotNull null
                val viewedAt = if (manuallyFinished) maxOf(latest.updatedAtMs, requireNotNull(mark).updatedAtMs) else latest.updatedAtMs
                UpNextSeed(series, episode, viewedAt, SourceKey(latest.sourceKey), mark?.updatedAtMs?.takeIf { manuallyFinished && !latest.finished })
            }
            .sortedByDescending { it.updatedAtMs }
    }

    /** Titles with episode marks or any saved position, including unmapped series files. */
    fun seriesWithViewing(progress: List<ProgressEntity>, watched: List<WatchedEntity>): Set<MediaId> = buildSet {
        for (row in progress) {
            val media = parseEpisodeKey(row.entityKey)?.series ?: MediaId.parse(row.entityKey.removePrefix("file:"))
            if (media?.type == MediaType.SERIES) add(media)
        }
        for (mark in watched) if (mark.watched) parseEpisodeKey(mark.entityKey)?.let { add(it.series) }
    }

    /**
     * A manual watched mark at least as new as the progress row overrides the viewing: the title is
     * «просмотрено». The one rule behind both the card status ([of]) and «Продолжить просмотр»
     * ([continueEntries]); a newer viewing or an unmark overrides the mark back.
     */
    fun markedWatched(row: ProgressEntity, mark: WatchedEntity?): Boolean =
        mark != null && mark.watched && mark.updatedAtMs >= row.updatedAtMs

    private fun leafState(row: ProgressEntity, mark: WatchedEntity?): WatchState {
        val resumable = !row.finished && row.positionMs >= ProgressPolicy.MIN_RESUME_MS
        // A newer manual mark (watched or not) wins over an older progress tick, and vice versa.
        val markIsNewer = mark != null && mark.updatedAtMs >= row.updatedAtMs
        return when {
            resumable && !markedWatched(row, mark) -> WatchState.InProgress(row.positionMs, row.durationMs,
                parseEpisodeKey(row.entityKey)?.let { EpisodeNumber(it.season, it.episode) })
            mark != null && (markIsNewer || !resumable) -> if (mark.watched) WatchState.Watched(mark.updatedAtMs) else WatchState.None
            // Movie/episode only: an unmapped series file is never marked watched.
            row.finished && !isSeries(row.entityKey) -> WatchState.Watched(row.updatedAtMs)
            else -> WatchState.None
        }
    }

    private fun mediaOf(row: ProgressEntity): MediaId? =
        parseEpisodeKey(row.entityKey)?.series ?: MediaId.parse(row.entityKey)

    private fun isSeries(key: String) = MediaId.parse(key)?.type == MediaType.SERIES
}
