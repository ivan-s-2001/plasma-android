package app.plasmatv.tv.data

import app.plasmatv.core.model.media.Artwork
import app.plasmatv.core.model.media.MediaId
import app.plasmatv.core.model.media.MediaSummary
import app.plasmatv.providers.catalog.tmdb.TmdbConfig
import app.plasmatv.providers.catalog.tmdb.TmdbSourceMode
import app.plasmatv.tv.data.services.TmdbImageRouting
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/** Canonical TMDB path, including a leading slash; legacy bases and sizes are discarded on read. */
internal fun tmdbImagePath(value: String?): String? {
    if (value == null) return null
    val url = value.toHttpUrlOrNull() ?: return value
    val tail = url.encodedPath.substringAfterLast("/t/p/", "")
    if (tail.contains('/')) return "/" + tail.substringAfter('/')
    // Custom bases may use any prefix; Plasma appends a size and a single filename.
    return url.encodedPathSegments.takeLast(2).takeIf { it.size == 2 && it[0] in tmdbSizes }
        ?.let { "/" + it[1] }
}

private val tmdbSizes = setOf("w342", "w1280", "w300", "w500")

internal fun tmdbImageCandidates(s: AppSettings): List<HttpUrl> = tmdbConfigFrom(s, "").imageCandidates

internal fun tmdbImageKnownBases(s: AppSettings): List<HttpUrl> =
    (listOf(TmdbConfig.DEFAULT_IMAGE) + s.serviceManifest?.tmdbImage?.mapNotNull { it.url.toHttpUrlOrNull() }.orEmpty() +
        listOfNotNull(s.tmdbImageUrl.toHttpUrlOrNull()?.takeIf { it.isHttps },
            s.tmdbImageHost.toHttpUrlOrNull()?.takeIf { it.isHttps })).distinct()

internal fun tmdbImageRouting(s: AppSettings): TmdbImageRouting {
    val config = tmdbConfigFrom(s, "")
    return TmdbImageRouting(config.imageCandidates, tmdbImageKnownBases(s), s.tmdbImageMode == TmdbSourceMode.AUTO)
}

internal val AppSettings.tmdbImageBase: String?
    get() = tmdbImageCandidates(this).firstOrNull()?.toString()

internal fun tmdbImageUrl(value: String?, imageBase: String?, size: String): String? {
    val path = tmdbImagePath(value) ?: return null
    if (imageBase == null) return null
    val base = imageBase.toHttpUrlOrNull()?.takeIf { it.isHttps }?.toString() ?: TmdbConfig.DEFAULT_IMAGE.toString()
    return base.trimEnd('/') + "/" + size + path
}

/** Other catalog namespaces keep their own image contract. */
internal fun MediaSummary.storedArtwork(): MediaSummary = if (id.namespace != MediaId.TMDB) this else
    copy(artwork = Artwork(tmdbImagePath(artwork.posterUrl), tmdbImagePath(artwork.backdropUrl)))

internal fun MediaSummary.currentArtwork(imageBase: String?): MediaSummary = if (id.namespace != MediaId.TMDB) this else
    copy(artwork = Artwork(tmdbImageUrl(artwork.posterUrl, imageBase, "w342"), tmdbImageUrl(artwork.backdropUrl, imageBase, "w1280")))
