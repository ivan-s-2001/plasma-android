package app.plasmatv.core.model.media

enum class MediaType(val key: String) { MOVIE("movie"), SERIES("tv") }

/**
 * Portable media identity: `tmdb:movie:157336`. Used for navigation, local history and LAN sync,
 * so it never depends on a local auto-increment. A TMDB movie and TV show with the same number are
 * different media; the type is part of the identity.
 */
data class MediaId(val namespace: String, val type: MediaType, val value: String) {
    init {
        require(namespace.isNotBlank() && ':' !in namespace) { "bad namespace" }
        require(value.isNotBlank() && ':' !in value) { "bad value" }
    }

    /** Stable string form, safe for navigation arguments and storage keys. */
    val key: String get() = "$namespace:${type.key}:$value"

    override fun toString(): String = key

    companion object {
        const val TMDB = "tmdb"
        const val KINOPOISK = "kinopoisk"

        fun tmdb(type: MediaType, id: Long) = MediaId(TMDB, type, id.toString())

        fun parse(key: String): MediaId? {
            val parts = key.split(':')
            if (parts.size != 3) return null
            val type = MediaType.entries.firstOrNull { it.key == parts[1] } ?: return null
            return runCatching { MediaId(parts[0], type, parts[2]) }.getOrNull()
        }
    }
}

/** Episode identity: series + season + episode number. Specials are season 0. */
data class EpisodeRef(val series: MediaId, val season: Int, val episode: Int) {
    init {
        require(series.type == MediaType.SERIES) { "episode of a non-series" }
        require(season >= 0 && episode >= 1) { "bad episode number" }
    }
}
