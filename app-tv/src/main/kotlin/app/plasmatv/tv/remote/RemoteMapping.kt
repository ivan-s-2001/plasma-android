package app.plasmatv.tv.remote

import app.plasmatv.remote.protocol.*
import app.plasmatv.core.model.media.CatalogError
import app.plasmatv.core.model.media.CatalogException
import app.plasmatv.core.model.media.MediaId
import app.plasmatv.core.model.source.SourceCandidate
import app.plasmatv.core.model.torrent.*
import app.plasmatv.tv.data.history.*
import app.plasmatv.tv.data.profile.ProfileRepository

internal class RemoteFailure(val error: RemoteError) : Exception()
internal fun fail(code: ErrorCode): Nothing = throw RemoteFailure(RemoteError(code, code.name))
internal fun mediaId(key: String): MediaId = MediaId.parse(key) ?: fail(ErrorCode.BAD_REQUEST)
internal fun MediaType.core() = if (this == MediaType.movie) app.plasmatv.core.model.media.MediaType.MOVIE else app.plasmatv.core.model.media.MediaType.SERIES
internal fun app.plasmatv.core.model.media.EpisodeRef.remote() = EpisodeRef(season, episode)
internal fun EpisodeRef.core(id: MediaId) = app.plasmatv.core.model.media.EpisodeRef(id, season, episode)

internal fun app.plasmatv.core.model.media.MediaSummary.remote(progress: WatchProgress? = null) = MediaSummary(
    id.key, if (id.type == app.plasmatv.core.model.media.MediaType.MOVIE) MediaType.movie else MediaType.tv,
    title, year, safeArtwork(artwork.posterUrl), progress, rating?.value)

internal fun app.plasmatv.core.model.media.MediaSummary.libraryItem(progress: WatchProgress? = null, episode: EpisodeRef? = null,
    newEpisodes: Int? = null, addedAtMs: Long? = null, episodeAirDate: String? = null) =
    LibraryItem(remote(progress), episode, newEpisodes, safeArtwork(artwork.backdropUrl), addedAtMs, episodeAirDate)

/**
 * Name and backdrop of the playing title: what the player screen has, completed from the catalogue.
 * A launch from the phone opens the sources screen without either.
 */
internal fun playingTitle(title: String?, backdropUrl: String?, catalogue: app.plasmatv.core.model.media.MediaSummary?): Pair<String?, String?> =
    (title?.takeIf { it.isNotBlank() } ?: catalogue?.title) to
        safeArtwork(backdropUrl?.takeIf { it.isNotBlank() } ?: catalogue?.artwork?.backdropUrl)

/** Name of the playing episode from the catalogue; null when it cannot be read. Cancellation propagates. */
internal suspend fun episodeTitle(ref: app.plasmatv.core.model.media.EpisodeRef,
    season: suspend (MediaId, Int) -> List<app.plasmatv.core.model.media.EpisodeSummary>): String? = try {
    season(ref.series, ref.season).firstOrNull { it.ref.episode == ref.episode }?.name?.takeIf { it.isNotBlank() }
} catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (_: Exception) { null }

/** Do not copy any server URLs, magnets, locator strings or exception text into phone DTOs. */
internal fun safeArtwork(value: String?): String? = value?.let {
    val uri = runCatching { java.net.URI(it) }.getOrNull() ?: return@let null
    it.takeIf { uri.scheme in setOf("https", "http") && uri.userInfo == null && uri.rawQuery == null && uri.rawFragment == null }
}
internal fun SourceCandidate.remote(releaseId: String) = Release(releaseId, providerId.value, infoHash?.hex,
    title, emptyList(), seeders, sizeBytes, quality = resolution?.value?.lines?.toString(), voices = voices)

internal fun remoteError(error: Exception): RemoteError = when (error) {
    is RemoteFailure -> error.error
    is ProfileRepository.RevisionChanged -> RemoteError(ErrorCode.PROFILE_CHANGED, "Profile changed")
    is ProfileRepository.NoActiveProfile -> RemoteError(ErrorCode.NO_ACTIVE_PROFILE, "No active profile")
    is CatalogException -> RemoteError(when (error.error) {
        CatalogError.NotConfigured -> ErrorCode.NOT_CONFIGURED
        CatalogError.NotFound -> ErrorCode.NOT_FOUND
        CatalogError.Unsupported -> ErrorCode.UNSUPPORTED
        CatalogError.Unauthorized, is CatalogError.SourceUnauthorized -> ErrorCode.UNAUTHORIZED
        CatalogError.Timeout -> ErrorCode.TIMEOUT
        is CatalogError.RateLimited -> ErrorCode.RATE_LIMITED
        else -> ErrorCode.UNREACHABLE
    }, "Catalog unavailable")
    is TorrentEngineException -> RemoteError(when(error.error) {
        TorrentEngineError.Timeout, TorrentEngineError.MetadataTimeout -> ErrorCode.TIMEOUT
        is TorrentEngineError.FileNotFound -> ErrorCode.NOT_FOUND
        TorrentEngineError.UnsupportedLocator, is TorrentEngineError.UnsupportedVersion -> ErrorCode.UNSUPPORTED
        else -> ErrorCode.UNREACHABLE
    }, "Torrent unavailable")
    is IllegalArgumentException -> RemoteError(ErrorCode.BAD_REQUEST, "Invalid arguments")
    else -> RemoteError(ErrorCode.INTERNAL, "Command failed")
}
