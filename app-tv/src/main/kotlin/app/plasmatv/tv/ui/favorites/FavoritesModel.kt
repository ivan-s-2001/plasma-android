package app.plasmatv.tv.ui.favorites

import app.plasmatv.tv.R
import app.plasmatv.tv.ui.profile.UiText
import app.plasmatv.core.model.media.EpisodeSummary
import app.plasmatv.core.model.media.MediaSummary
import app.plasmatv.core.model.media.MediaType
import app.plasmatv.design.WatchState
import app.plasmatv.tv.data.FavoriteEntry
import app.plasmatv.tv.data.history.episodeKey
import app.plasmatv.tv.data.history.parseEpisodeKey
import java.text.Collator
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale

/** Sort of the «Все» grid (18-design-system.md 8.11). */
enum class FavoritesSort(val label: Int) {
    RECENT(R.string.favorites_recent), TITLE(R.string.favorites_by_title), YEAR(R.string.favorites_by_year);
}

/** Tabs of 8.11. */
enum class FavoritesFilter(val label: Int) {
    ALL(R.string.history_all), MOVIES(R.string.history_movies), SERIES(R.string.history_series), UNWATCHED(R.string.favorites_unwatched);
}

/**
 * Keys of movies and series that have anything in the history: a position, a watched mark or any
 * episode of the series. Used by «Не смотрел».
 */
internal fun startedKeys(states: Map<String, WatchState>, historyKeys: Collection<String>): Set<String> {
    val result = HashSet<String>(historyKeys)
    for ((key, state) in states) {
        if (state == WatchState.None) continue
        result += parseEpisodeKey(key)?.series?.key ?: key
    }
    return result
}

internal fun FavoritesFilter.accepts(item: MediaSummary, started: Set<String>): Boolean = when (this) {
    FavoritesFilter.ALL -> true
    FavoritesFilter.MOVIES -> item.id.type == MediaType.MOVIE
    FavoritesFilter.SERIES -> item.id.type == MediaType.SERIES
    FavoritesFilter.UNWATCHED -> item.id.key !in started
}

private val RU_COLLATOR: Collator = Collator.getInstance(Locale.forLanguageTag("ru")).apply { strength = Collator.SECONDARY }

/**
 * Newest first by the add time; entries imported without a date (0) keep their stored order after
 * the dated ones. Title: Russian alphabetical order, case-insensitive. Year: newest first, unknown last.
 */
internal fun sortFavorites(entries: List<FavoriteEntry>, sort: FavoritesSort): List<FavoriteEntry> = when (sort) {
    FavoritesSort.RECENT -> entries.withIndex()
        .sortedWith(compareByDescending<IndexedValue<FavoriteEntry>> { it.value.addedAtMs }.thenByDescending { it.index })
        .map { it.value }
    FavoritesSort.TITLE -> entries.sortedWith { a, b -> RU_COLLATOR.compare(a.summary.title, b.summary.title) }
    FavoritesSort.YEAR -> entries.sortedWith(compareBy<FavoriteEntry> { it.summary.year == null }
        .thenByDescending { it.summary.year ?: 0 }
        .thenComparator { a, b -> RU_COLLATOR.compare(a.summary.title, b.summary.title) })
}

/** A series from favorites with an aired episode the user has not watched yet (8.11 «Новые серии»). */
data class NewEpisode(val series: MediaSummary, val episode: EpisodeSummary)

/**
 * The latest aired episode counts as new when it is a regular episode (not a special), aired within
 * [windowDays] up to [today] and is not marked watched. The window keeps long-finished series out:
 * their finale is not «new» for a user who simply has not started them.
 */
internal fun newEpisodeOf(series: MediaSummary, lastAired: EpisodeSummary?, states: Map<String, WatchState>,
                          today: LocalDate, windowDays: Long = NEW_EPISODE_WINDOW_DAYS): NewEpisode? {
    if (series.id.type != MediaType.SERIES || lastAired == null) return null
    val aired = lastAired.airDate ?: return null
    if (lastAired.ref.season < 1 || lastAired.ref.series != series.id) return null
    if (aired.isAfter(today) || aired.isBefore(today.minusDays(windowDays))) return null
    if (states[episodeKey(lastAired.ref)] is WatchState.Watched) return null
    return NewEpisode(series, lastAired)
}

/** «С2 Э1 · вышла вчера» / «… · вышла сегодня» / «… · вышла 18 ноября». */
internal fun newEpisodeCaption(episode: EpisodeSummary, today: LocalDate, text: UiText, language: String): String {
    val number = text(R.string.home_episode_number, episode.ref.season, episode.ref.episode)
    val aired = episode.airDate ?: return number
    val day = when (aired) {
        today -> text(R.string.history_today)
        today.minusDays(1) -> text(R.string.history_yesterday)
        else -> DateTimeFormatter.ofPattern("d MMMM", Locale.forLanguageTag(language)).format(aired)
    }
    return text(R.string.favorites_aired, number, day)
}

/** «24 фильма и сериала», «3 фильма», «1 сериал». */
internal fun favoritesCount(items: List<MediaSummary>, text: UiText): String {
    val n = items.size
    val movies = items.count { it.id.type == MediaType.MOVIE }
    val label = when {
        movies == n -> R.plurals.favorites_movie_count
        movies == 0 -> R.plurals.favorites_series_count
        else -> R.plurals.favorites_mixed_count
    }
    return text.plural(label, n, n)
}

/** Proposal: an episode stays «new» for four weeks after it airs (owner may change it). */
internal const val NEW_EPISODE_WINDOW_DAYS = 28L
