package app.plasmatv.providers.catalog.tmdb

import app.plasmatv.core.model.media.MediaType

// Offline copy of the stable genre IDs in the catalog fixtures. Unknown IDs are intentionally omitted.
internal fun fallbackGenreNames(language: String): Map<MediaType, Map<Int, String>> = when {
    language.startsWith("ru", ignoreCase = true) -> russianGenres
    language.startsWith("en", ignoreCase = true) -> englishGenres
    else -> emptyMap()
}

private val russianGenres = mapOf(
    MediaType.MOVIE to mapOf(
        28 to "Боевик",
        12 to "Приключения",
        16 to "Мультфильм",
        35 to "Комедия",
        80 to "Криминал",
        99 to "Документальный",
        18 to "Драма",
        10751 to "Семейный",
        14 to "Фэнтези",
        36 to "История",
        27 to "Ужасы",
        10402 to "Музыка",
        9648 to "Детектив",
        10749 to "Мелодрама",
        878 to "Фантастика",
        10770 to "Телевизионный фильм",
        53 to "Триллер",
        10752 to "Военный",
        37 to "Вестерн",
    ),
    MediaType.SERIES to mapOf(
        10759 to "Боевик и Приключения",
        16 to "Мультфильм",
        35 to "Комедия",
        80 to "Криминал",
        99 to "Документальный",
        18 to "Драма",
        10751 to "Семейный",
        10762 to "Детский",
        9648 to "Детектив",
        10763 to "Новости",
        10764 to "Реалити-шоу",
        10765 to "НФ и Фэнтези",
        10766 to "Мыльная опера",
        10767 to "Ток-шоу",
        10768 to "Война и Политика",
        37 to "Вестерн",
    ),
)

private val englishGenres = mapOf(
    MediaType.MOVIE to mapOf(
        28 to "Action",
        12 to "Adventure",
        16 to "Animation",
        35 to "Comedy",
        80 to "Crime",
        99 to "Documentary",
        18 to "Drama",
        10751 to "Family",
        14 to "Fantasy",
        36 to "History",
        27 to "Horror",
        10402 to "Music",
        9648 to "Mystery",
        10749 to "Romance",
        878 to "Science Fiction",
        10770 to "TV Movie",
        53 to "Thriller",
        10752 to "War",
        37 to "Western",
    ),
    MediaType.SERIES to mapOf(
        10759 to "Action & Adventure",
        16 to "Animation",
        35 to "Comedy",
        80 to "Crime",
        99 to "Documentary",
        18 to "Drama",
        10751 to "Family",
        10762 to "Kids",
        9648 to "Mystery",
        10763 to "News",
        10764 to "Reality",
        10765 to "Sci-Fi & Fantasy",
        10766 to "Soap",
        10767 to "Talk",
        10768 to "War & Politics",
        37 to "Western",
    ),
)
