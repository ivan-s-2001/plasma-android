package app.plasmatv.tv.data

import app.plasmatv.core.model.media.MediaId

/** The old "tmdb" setting meant the only available catalog, including KP shelves when configured.
 * Preserve that behavior on upgrade; explicit single-source choices are independent. */
enum class CatalogChoice(val stored: String) {
    AUTO("auto"), TMDB("tmdb-only"), KINOPOISK(MediaId.KINOPOISK);

    fun activeNamespace(tmdbConfigured: Boolean, kinopoiskConfigured: Boolean): String = when (this) {
        TMDB -> MediaId.TMDB
        KINOPOISK -> MediaId.KINOPOISK
        AUTO -> if (!tmdbConfigured && kinopoiskConfigured) MediaId.KINOPOISK else MediaId.TMDB
    }

    fun combine(tmdbConfigured: Boolean, kinopoiskConfigured: Boolean): Boolean =
        this == AUTO && tmdbConfigured && kinopoiskConfigured

    companion object {
        fun fromStored(value: String): CatalogChoice = entries.firstOrNull { it.stored == value } ?: AUTO
    }
}
