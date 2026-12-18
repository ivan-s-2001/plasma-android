package app.plasmatv.tv.data

import app.plasmatv.core.model.media.Artwork
import app.plasmatv.core.model.media.MediaId
import app.plasmatv.core.model.media.MediaSummary
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/** Canonical TMDB path, including a leading slash; legacy bases and sizes are discarded on read. */
internal fun tmdbImagePath(value: String?): String? {
    if (value == null) return null
    val url = value.toHttpUrlOrNull() ?: return value
    val tail = url.encodedPath.substringAfterLast("/t/p/", "")
    return if (tail.contains('/')) "/" + tail.substringAfter('/') else null
}

internal fun tmdbImageUrl(value: String?, proxy: String, size: String): String? {
    val path = tmdbImagePath(value) ?: return null
    val base = cleanTmdbProxy(proxy)?.takeIf { it.isNotEmpty() } ?: "https://image.tmdb.org/"
    return base.trimEnd('/') + "/t/p/" + size + path
}

/** Other catalog namespaces keep their own image contract. */
internal fun MediaSummary.storedArtwork(): MediaSummary = if (id.namespace != MediaId.TMDB) this else
    copy(artwork = Artwork(tmdbImagePath(artwork.posterUrl), tmdbImagePath(artwork.backdropUrl)))

internal fun MediaSummary.currentArtwork(proxy: String): MediaSummary = if (id.namespace != MediaId.TMDB) this else
    copy(artwork = Artwork(tmdbImageUrl(artwork.posterUrl, proxy, "w342"), tmdbImageUrl(artwork.backdropUrl, proxy, "w1280")))
