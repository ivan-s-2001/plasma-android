package app.plasmatv.tv.data.recommendations

import app.plasmatv.core.model.media.MediaId
import app.plasmatv.core.model.media.MediaType
import app.plasmatv.core.model.recommendations.TitleActivity
import app.plasmatv.tv.data.FavoriteEntry
import app.plasmatv.tv.data.history.ProgressEntity
import app.plasmatv.tv.data.history.ProgressPolicy
import app.plasmatv.tv.data.history.WatchedEntity
import app.plasmatv.tv.data.history.parseEpisodeKey

/**
 * [activities]: what the user did after the reset, per movie or series. [seen]: everything that must
 * not be recommended again — the whole history and bookmarks, whenever they happened: a reset forgets
 * taste, not what has been watched.
 */
class RecoInputs(val activities: List<TitleActivity>, val seen: Set<MediaId>)

/** History and bookmarks → taste signals (docs/29-recommendations.md). Pure. */
object RecoActivities {
    fun build(progress: List<ProgressEntity>, watched: List<WatchedEntity>, favorites: List<FavoriteEntry>, resetAtMs: Long): RecoInputs {
        fun after(timeMs: Long) = resetAtMs <= 0 || timeMs > resetAtMs
        fun mediaOf(key: String): MediaId? = parseEpisodeKey(key)?.series ?: MediaId.parse(key)

        val seen = HashSet<MediaId>()
        progress.filter { it.finished || it.positionMs >= ProgressPolicy.MIN_RESUME_MS }.forEach { row -> mediaOf(row.entityKey)?.let(seen::add) }
        watched.filter { it.watched }.forEach { mark -> mediaOf(mark.entityKey)?.let(seen::add) }
        favorites.forEach { seen += it.summary.id }

        val rows = progress.filter { after(it.updatedAtMs) }.groupBy { mediaOf(it.entityKey) }
        val marks = watched.filter { after(it.updatedAtMs) }.groupBy { mediaOf(it.entityKey) }
        val bookmarks = favorites.filter { after(it.addedAtMs) }.associateBy { it.summary.id }
        val ids = (rows.keys + marks.keys + bookmarks.keys).filterNotNull()

        val activities = ids.map { id ->
            val titleRows = rows[id].orEmpty()
            val titleMarks = marks[id].orEmpty()
            val movie = id.type == MediaType.MOVIE
            // One viewing per episode key: its newest row, or a newer manual mark, decides.
            val keys = (titleRows.map { it.entityKey } + titleMarks.map { it.entityKey }).toSet()
            val watchedKeys = keys.filter { key ->
                val latest = titleRows.filter { it.entityKey == key }.maxByOrNull { it.updatedAtMs }
                val mark = titleMarks.firstOrNull { it.entityKey == key }
                val markWins = mark != null && (latest == null || mark.updatedAtMs >= latest.updatedAtMs)
                if (markWins) mark!!.watched else latest?.finished == true || mark?.watched == true
            }
            val fraction = titleRows.maxOfOrNull { row ->
                if (row.finished) 1f else if (row.durationMs > 0) (row.positionMs.toFloat() / row.durationMs).coerceIn(0f, 1f) else 0f
            } ?: 0f
            TitleActivity(
                media = id,
                finished = movie && watchedKeys.isNotEmpty(),
                watchedEpisodes = if (movie) 0 else watchedKeys.count { parseEpisodeKey(it) != null },
                bestFraction = if (movie && watchedKeys.isNotEmpty()) 1f else fraction,
                started = titleRows.any { it.positionMs >= ProgressPolicy.MIN_RESUME_MS },
                favorite = id in bookmarks,
                lastEventMs = maxOf(titleRows.maxOfOrNull { it.updatedAtMs } ?: 0L, titleMarks.maxOfOrNull { it.updatedAtMs } ?: 0L,
                    bookmarks[id]?.addedAtMs ?: 0L),
            )
        }
        return RecoInputs(activities, seen)
    }
}
