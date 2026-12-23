package app.plasmatv.tv.data.profile

import app.plasmatv.tv.data.history.ContinueEntry
import app.plasmatv.tv.data.history.ProgressPolicy
import app.plasmatv.tv.ui.favorites.NewEpisode
import app.plasmatv.core.model.media.MediaSummary
import app.plasmatv.tv.ui.home.UpNext
import app.plasmatv.tv.ui.home.orderContinue

private const val PROGRAM_LIMIT = 10

/** The same threshold as «Продолжить просмотр» in the app, so no viewing falls between the two. */
internal fun watchNextContinuations(rows: List<ContinueEntry>): List<ContinueEntry> =
    rows.filter { it.positionMs >= ProgressPolicy.MIN_RESUME_MS }.distinctBy { it.media }.take(PROGRAM_LIMIT)

internal data class WatchNextSelection(
    val continuations: List<ContinueEntry>,
    val news: List<NewEpisode>,
    val preserved: Set<String>,
    val upcoming: List<Pair<UpNext, MediaSummary>>,
)

internal data class ExistingWatchNext(val key: String, val isNew: Boolean)

/** Allocate the remaining slots only after admitting all eligible continuations. */
internal fun selectWatchNext(
    rows: List<ContinueEntry>,
    news: List<NewEpisode>,
    preserve: Set<String>,
    existing: List<ExistingWatchNext>,
    upcoming: List<Pair<UpNext, MediaSummary>> = emptyList(),
): WatchNextSelection {
    val continuations = watchNextContinuations(rows)
    val continuingKeys = rows.mapTo(HashSet()) { it.media.key }
    val upcomingPrograms = orderContinue(upcoming.filter { it.first.series.key !in continuingKeys },
        { it.first.isNew }, { it.first.viewedAtMs }).take(PROGRAM_LIMIT - continuations.size)
    val usedKeys = continuingKeys + upcomingPrograms.map { it.first.series.key }
    val candidates = news.filter { it.series.id.key !in usedKeys }.distinctBy { it.series.id }
    val freshKeys = candidates.mapTo(HashSet()) { it.series.id.key }
    val available = PROGRAM_LIMIT - continuations.size - upcomingPrograms.size
    val preserved = existing.asSequence()
        .filter { it.isNew }.map { it.key }
        .filter { it in preserve && it !in usedKeys && it !in freshKeys }
        .take(available).toSet()
    return WatchNextSelection(continuations, candidates.take(available - preserved.size), preserved, upcomingPrograms)
}
