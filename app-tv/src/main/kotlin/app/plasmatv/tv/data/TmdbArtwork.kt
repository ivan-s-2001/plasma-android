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
    return if (tail.contains('/')) "/" + tail.substringAfter('/') else null
}

/**
 * The image hosts of the settings in mode order (owner 2026-12-20), the same rules as [TmdbConfig]:
 * AUTO puts the custom address first and never an API host; DIRECT and CHOSEN keep one HTTPS host.
 */
internal fun tmdbImageCandidates(s: AppSettings): List<HttpUrl> {
    val manifest = s.serviceManifest?.tmdbImage?.mapNotNull { it.url.toHttpUrlOrNull() }.orEmpty()
    val apiHostNames = s.serviceManifest?.tmdbApi?.mapNotNull { it.url.toHttpUrlOrNull()?.host }.orEmpty().toSet() + TmdbConfig.DEFAULT_API.host
    val custom = s.tmdbImageUrl.toHttpUrlOrNull()?.takeIf { it.isHttps && it.host !in apiHostNames }
    return when (s.tmdbImageMode) {
        TmdbSourceMode.DIRECT -> listOf(TmdbConfig.DEFAULT_IMAGE)
        TmdbSourceMode.CHOSEN -> s.tmdbImageHost.toHttpUrlOrNull()?.takeIf { it.isHttps }?.let { listOf(it) }
            ?: autoImageCandidates(custom, manifest)
        TmdbSourceMode.AUTO -> autoImageCandidates(custom, manifest)
    }.distinct()
}

private fun autoImageCandidates(custom: HttpUrl?, manifest: List<HttpUrl>): List<HttpUrl> =
    (listOfNotNull(custom) + manifest).ifEmpty { listOf(TmdbConfig.DEFAULT_IMAGE) }

/** Every TMDB image base seen so far, so a stale URL of another mode is rewritten, not fetched from its host. */
internal fun tmdbImageKnownBases(s: AppSettings): List<HttpUrl> =
    (listOf(TmdbConfig.DEFAULT_IMAGE) + s.serviceManifest?.tmdbImage?.mapNotNull { it.url.toHttpUrlOrNull() }.orEmpty() +
        listOfNotNull(s.tmdbImageUrl.toHttpUrlOrNull()?.takeIf { it.isHttps },
            s.tmdbImageHost.toHttpUrlOrNull()?.takeIf { it.isHttps })).distinct()

internal fun tmdbImageRouting(s: AppSettings): TmdbImageRouting =
    TmdbImageRouting(tmdbImageCandidates(s), tmdbImageKnownBases(s), s.tmdbImageMode == TmdbSourceMode.AUTO)

/** The base display artwork is built with, in mode order; empty only when no base exists at all. */
internal val AppSettings.tmdbImageBase: String
    get() = tmdbImageCandidates(this).firstOrNull()?.toString().orEmpty()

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
