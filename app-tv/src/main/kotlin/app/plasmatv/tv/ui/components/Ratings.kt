package app.plasmatv.tv.ui.components

import androidx.compose.runtime.*
import app.plasmatv.core.model.media.MediaId
import app.plasmatv.core.model.media.MediaSummary

/**
 * Ratings for the 7.5 badges, provided once by the shell. [imdb] is the process-wide map by
 * [MediaId.key]; it is read only where a badge is drawn, so a new rating recomposes just that place.
 */
@Stable
class TitleRatings(val imdb: State<Map<String, Double>>, private val load: (MediaId, String?) -> Unit) {
    /** Ask for the IMDb rating of [id]; [imdbId] when already known (the title card), else looked up. */
    fun request(id: MediaId, imdbId: String? = null) = load(id, imdbId)
}

val LocalTitleRatings = staticCompositionLocalOf<TitleRatings?> { null }

/** IMDb rating of [id], requested once while this is composed ([load]); null until known or when there is none. */
@Composable
fun imdbRating(id: MediaId, imdbId: String? = null, load: Boolean = true): Double? {
    val ratings = LocalTitleRatings.current ?: return null
    if (load) LaunchedEffect(ratings, id, imdbId) { ratings.request(id, imdbId) }
    return ratings.imdb.value[id.key]
}

/** TMDB rating of a summary; null without votes (the provider drops those). */
fun MediaSummary.tmdbRating(): Double? = ratingFrom("TMDB")?.value

fun MediaSummary.kinopoiskRating(): Double? = ratingFrom("Кинопоиск")?.value
