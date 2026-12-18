package app.plasmatv.core.model.source

import java.time.Instant
import java.time.LocalDate

/** Identifier of a configured search endpoint, e.g. `jacred:jac-red.ru`. Not a tracker name. */
@JvmInline
value class ProviderId(val value: String) {
    override fun toString(): String = value
}

/** Where an attribute value came from; title parsing is a heuristic, provider fields may be defaults. */
enum class AttributeSource { PROVIDER, TITLE }

data class Detected<out T>(val value: T, val source: AttributeSource)

enum class VideoResolution(val lines: Int) {
    SD(480), HD(720), FULL_HD(1080), UHD_4K(2160);

    companion object {
        fun fromLines(lines: Int): VideoResolution? = when {
            lines >= 2160 -> UHD_4K
            lines >= 1080 -> FULL_HD
            lines >= 720 -> HD
            lines > 0 -> SD
            else -> null
        }
    }
}

/** Dynamic range as declared by the release; not a promise the device can decode it. */
enum class DynamicRange {
    /** HDR is declared but the format (HDR10/HDR10+/HLG) is not specified. */
    HDR,
    HDR10,
    HDR10_PLUS,
    DOLBY_VISION,
}

enum class VideoCodec { H264, HEVC, AV1 }

/** Release content kind as reported by the aggregator; independent of the TMDB media type. */
enum class ReleaseKind { MOVIE, SERIES, ANIME, DOCUMENTARY_MOVIE, DOCUMENTARY_SERIES, ANIMATED_MOVIE, ANIMATED_SERIES, TV_SHOW }

/** An audio stream reported by a provider probe. Packs may be probed on a representative file. */
data class ReleaseAudioTrack(val language: String?, val title: String?, val original: Boolean = false)

/**
 * One torrent release found by a search provider, normalized from a provider-specific response.
 *
 * Identity: [sourceId] is unique within [providerId] (info-hash when known). The original [title]
 * and [trackers] are kept verbatim; parsed attributes carry their [AttributeSource]. Unknown values
 * stay null/empty instead of being guessed.
 */
data class SourceCandidate(
    val providerId: ProviderId,
    val sourceId: String,
    val title: String,
    /** Origin trackers (e.g. `rutracker`); several when the aggregator merged identical hashes. */
    val trackers: List<String>,
    val locator: TorrentLocator,
    val detailsUrl: String?,
    val sizeBytes: Long?,
    val seeders: Int?,
    val peers: Int?,
    /** Time the seeders/peers figures were received from the provider. */
    val observedAt: Instant,
    val publishDate: LocalDate?,
    val resolution: Detected<VideoResolution>?,
    val dynamicRange: Set<DynamicRange>,
    val dynamicRangeSource: AttributeSource?,
    val videoCodec: Detected<VideoCodec>?,
    /** Translation / dub names declared by the provider or release title, e.g. `Дубляж`, `LostFilm`. */
    val voices: List<String>,
    /** Normalized ISO 639-2 audio languages declared by the provider, probe, or release title. */
    val audioLanguages: List<String>,
    /** Seasons covered by the release as reported by the provider; empty when unknown or a movie. */
    val seasons: Set<Int>,
    val kinds: Set<ReleaseKind>,
    val releaseYear: Int?,
    val audioTracks: List<ReleaseAudioTrack> = emptyList(),
    /** Video stream bitrate in bits per second. This may describe only a sample file in a pack. */
    val videoBitrateBps: Detected<Long>? = null,
) {
    val infoHash: InfoHash? get() = locator.infoHash
}
