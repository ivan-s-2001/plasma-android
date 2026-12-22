package app.plasmatv.tv.data

import app.plasmatv.core.model.media.MediaId

/** The viewer never picks a catalog; available credentials determine the sources. */
object CatalogAvailability {
    fun activeNamespace(tmdbConfigured: Boolean, kinopoiskConfigured: Boolean): String =
        if (!tmdbConfigured && kinopoiskConfigured) MediaId.KINOPOISK else MediaId.TMDB

    fun combined(tmdbConfigured: Boolean, kinopoiskConfigured: Boolean): Boolean =
        tmdbConfigured && kinopoiskConfigured
}
