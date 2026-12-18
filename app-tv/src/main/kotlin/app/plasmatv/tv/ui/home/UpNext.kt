package app.plasmatv.tv.ui.home

import app.plasmatv.core.model.media.EpisodeRef
import app.plasmatv.core.model.media.EpisodeSummary
import app.plasmatv.core.model.media.MediaId
import app.plasmatv.core.model.media.SeasonSummary
import app.plasmatv.design.WatchState
import app.plasmatv.tv.data.history.UpNextSeed
import app.plasmatv.tv.data.recommendations.SeriesAiring
import app.plasmatv.tv.data.history.episodeKey
import app.plasmatv.tv.ui.favorites.newEpisodeOf
import java.time.LocalDate
import java.time.temporal.ChronoUnit

/**
 * A series in «Продолжить просмотр» because its last viewing was a finished episode and the next one
 * is out (docs/29-recommendations.md). [isNew]: it came out within the «Новые серии» window.
 */
data class UpNext(
    val series: MediaId, val episode: EpisodeRef, val isNew: Boolean, val airDate: LocalDate?,
    val viewedAtMs: Long, val markedEpisode: EpisodeRef? = null,
)

/**
 * The episode after [seed] when it has already aired and is not marked watched; null otherwise
 * (season 0 never counts, an unaired next episode is not offered). [isNew] reuses [newEpisodeOf], the
 * rule of «Новые серии» in the favorites, and only holds for the latest aired episode itself.
 */
internal fun upNextOf(seed: UpNextSeed, details: SeriesAiring, states: Map<String, WatchState>, today: LocalDate): UpNext? {
    val last = seed.episode
    val lastAired = details.lastAired ?: return null
    if (last.season < 1 || lastAired.ref.season < 1 || lastAired.ref.series != seed.series) return null
    val next = generateSequence(last) { nextEpisode(it, details.seasons, lastAired.ref) }
        .drop(1)
        .takeWhile { compareValuesBy(it, lastAired.ref, { ref -> ref.season }, { ref -> ref.episode }) <= 0 }
        .firstOrNull { states[episodeKey(it)] !is WatchState.Watched } ?: return null
    val isNew = next == lastAired.ref && newEpisodeOf(details.summary, lastAired, states, today) != null
    // «Следующая серия» of a series left long ago is not a continuation any more; a new episode still is news.
    if (!isNew && daysSince(seed.updatedAtMs, today) > NEXT_EPISODE_MAX_AGE_DAYS) return null
    return UpNext(seed.series, next, isNew, lastAired.airDate.takeIf { next == lastAired.ref }, seed.updatedAtMs,
        seed.episode.takeIf { seed.manualMarkAtMs != null })
}

/** «Следующая серия» (not a new one) stays in «Продолжить просмотр» this long after the last viewing (owner 2026-11-25, as NuvioTV's 60 days). */
internal const val NEXT_EPISODE_MAX_AGE_DAYS = 60L

private fun daysSince(epochMs: Long, today: LocalDate): Long =
    ChronoUnit.DAYS.between(java.time.Instant.ofEpochMilli(epochMs).atZone(java.time.ZoneId.systemDefault()).toLocalDate(), today)

/**
 * Next episode by order: the following number of the same season, else the first episode of the next
 * season that has episodes. A season missing from [seasons] falls back to the aired episode's season.
 */
internal fun nextEpisode(last: EpisodeRef, seasons: List<SeasonSummary>, lastAired: EpisodeRef): EpisodeRef? {
    val regular = seasons.filter { it.number >= 1 && it.episodeCount > 0 }.sortedBy { it.number }
    val current = regular.firstOrNull { it.number == last.season }
    if (current == null) {
        // Seasons unknown: only the plain «next number» inside the season of the latest aired episode.
        return if (lastAired.season == last.season && last.episode < lastAired.episode) EpisodeRef(last.series, last.season, last.episode + 1) else null
    }
    if (last.episode < current.episodeCount) return EpisodeRef(last.series, last.season, last.episode + 1)
    return regular.firstOrNull { it.number > last.season }?.let { EpisodeRef(last.series, it.number, 1) }
}

/** The words of [upNextCaption]; the screen backs them with profile-language strings. */
internal interface UpNextWords {
    fun number(season: Int, episode: Int): String
    fun next(number: String): String
    /** [daysAgo] 0 = today, 1 = yesterday. */
    fun aired(number: String, daysAgo: Int): String
}

/** «Следующая серия · С2 Э1» (aired long ago) or «С2 Э1 · вышла 3 дня назад» (new, under the «Новая серия» pill). */
internal fun upNextCaption(item: UpNext, today: LocalDate, words: UpNextWords): String {
    val number = words.number(item.episode.season, item.episode.episode)
    if (!item.isNew) return words.next(number)
    val aired = item.airDate ?: return number
    return words.aired(number, ChronoUnit.DAYS.between(aired, today).coerceAtLeast(0).toInt())
}

/** Row order: new episodes first, then everything else by the time of the last viewing, newest first. */
internal fun <T> orderContinue(items: List<T>, isNew: (T) -> Boolean, viewedAtMs: (T) -> Long): List<T> =
    items.sortedWith(compareByDescending<T> { isNew(it) }.thenByDescending { viewedAtMs(it) })
