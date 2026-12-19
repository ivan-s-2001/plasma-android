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

internal val AppSettings.tmdbImageBase: String
    get() = serviceManifest?.tmdbImage?.firstOrNull()?.url.orEmpty()

internal fun tmdbImageUrl(value: String?, imageBase: String, size: String): String? {
    val path = tmdbImagePath(value) ?: return null
    val base = imageBase.toHttpUrlOrNull()?.takeIf { it.isHttps }?.toString() ?: "https://image.tmdb.org/t/p/"
    return base.trimEnd('/') + "/" + size + path
}

/** Other catalog namespaces keep their own image contract. */
internal fun MediaSummary.storedArtwork(): MediaSummary = if (id.namespace != MediaId.TMDB) this else
    copy(artwork = Artwork(tmdbImagePath(artwork.posterUrl), tmdbImagePath(artwork.backdropUrl)))

internal fun MediaSummary.currentArtwork(imageBase: String): MediaSummary = if (id.namespace != MediaId.TMDB) this else
    copy(artwork = Artwork(tmdbImageUrl(artwork.posterUrl, imageBase, "w342"), tmdbImageUrl(artwork.backdropUrl, imageBase, "w1280")))
