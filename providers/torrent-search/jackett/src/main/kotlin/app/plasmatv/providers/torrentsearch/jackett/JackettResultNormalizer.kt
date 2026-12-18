package app.plasmatv.providers.torrentsearch.jackett

import app.plasmatv.core.torrentsearch.stripTrackerCredentials
import app.plasmatv.core.model.source.AttributeSource
import app.plasmatv.core.model.source.Detected
import app.plasmatv.core.model.source.DynamicRange
import app.plasmatv.core.model.source.InfoHash
import app.plasmatv.core.model.source.ProviderId
import app.plasmatv.core.model.source.ReleaseKind
import app.plasmatv.core.model.source.ReleaseAudioTrack
import app.plasmatv.core.model.source.VoiceKind
import app.plasmatv.core.model.source.SecretUrl
import app.plasmatv.core.model.source.TitleAttributeParser
import app.plasmatv.core.model.source.SourceCandidate
import app.plasmatv.core.model.source.TorrentLocator
import app.plasmatv.core.model.source.VideoResolution
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.format.DateTimeParseException
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/** Converts Jackett-style JSON results into [SourceCandidate]s. Pure; no I/O. */
internal class JackettResultNormalizer(
    private val providerId: ProviderId,
    private val dialect: JackettDialect,
) {
    fun normalize(response: JackettResponse, observedAt: Instant): List<SourceCandidate> {
        val merged = LinkedHashMap<String, SourceCandidate>()
        for (result in response.results) {
            val candidate = toCandidate(result, observedAt) ?: continue
            merged.merge(candidate.sourceId, candidate, ::mergeDuplicates)
        }
        return merged.values.toList()
    }

    private fun toCandidate(r: JackettResult, observedAt: Instant): SourceCandidate? {
        val title = r.title?.trim().takeUnless { it.isNullOrEmpty() } ?: return null
        val magnet = r.magnetUri?.takeIf { it.startsWith("magnet:", ignoreCase = true) }?.let(::stripTrackerCredentials)
        val hash = magnet?.let(InfoHash::fromMagnet) ?: r.infoHash?.let(InfoHash::parse)
        val locator: TorrentLocator = when {
            magnet != null && hash != null -> TorrentLocator.Magnet(magnet, hash)
            !r.link.isNullOrBlank() -> TorrentLocator.TorrentFile(SecretUrl(r.link), hash)
            else -> return null // nothing a torrent engine could open
        }

        val parsed = TitleAttributeParser.parse(title)
        val info = r.info
        val providerResolution = info?.quality?.takeIf { it > 0 }?.let(VideoResolution::fromLines)
        val resolution = parsed.resolution?.let { Detected(it, AttributeSource.TITLE) }
            ?: providerResolution?.let { Detected(it, AttributeSource.PROVIDER) }

        // Title formats (DV/HDR10/HDR10+) are more specific than JacRed's binary sdr/hdr flag,
        // and the flag is sometimes wrong ("4K, HEVC, HDR" titles reported as sdr).
        val (ranges, rangeSource) = when {
            parsed.dynamicRange.isNotEmpty() -> parsed.dynamicRange to AttributeSource.TITLE
            parsed.explicitSdr -> emptySet<DynamicRange>() to AttributeSource.TITLE
            info?.videotype.equals("hdr", ignoreCase = true) -> setOf(DynamicRange.HDR) to AttributeSource.PROVIDER
            info?.videotype.equals("sdr", ignoreCase = true) -> emptySet<DynamicRange>() to AttributeSource.PROVIDER
            else -> emptySet<DynamicRange>() to null
        }

        val seeders = r.seeders?.takeIf { it >= 0 }
        val leechers = dialect.leechers(r.peers, seeders)?.takeIf { it >= 0 }

        val streams = ((r.ffprobe as? JsonArray) ?: (r.ffprobe as? JsonObject)?.get("streams") as? JsonArray)
            .orEmpty().filterIsInstance<JsonObject>()
        val audioTracks = streams.filter { it.field("codec_type") == "audio" }.mapNotNull { stream ->
            val tags = stream["tags"] as? JsonObject
            val language = TitleAttributeParser.normalizeAudioLanguage(tags?.field("language"))
            val title = tags?.field("title")?.trim()?.takeIf(String::isNotEmpty)
                ?: tags?.field("handler_name")?.trim()?.takeIf {
                    it.isNotEmpty() && it.lowercase() !in genericAudioHandlers
                }
            val original = (stream["disposition"] as? JsonObject)?.field("original") in setOf("1", "true")
            ReleaseAudioTrack(language, title, original).takeIf { language != null || title != null || original }
        }.distinct()
        val videoStream = streams.firstOrNull { stream ->
            stream.field("codec_type") == "video" &&
                (stream["disposition"] as? JsonObject)?.field("attached_pic") !in setOf("1", "true")
        }
        val videoBitrate = videoStream?.videoBitrateBps()?.let { Detected(it, AttributeSource.PROVIDER) }
            ?: parsed.videoBitrateBps?.let { Detected(it, AttributeSource.TITLE) }

        val providerVoices = info?.voices.orEmpty().map(String::trim).filter(String::isNotEmpty)
        val trackVoices = audioTracks.flatMap { track ->
            if (track.original) listOf(VoiceKind.ORIGINAL)
            else track.title?.let(TitleAttributeParser::voices).orEmpty()
        }.toSet()
        val knownKinds = providerVoices.flatMap(TitleAttributeParser::voices).toSet()
        val voices = (providerVoices + parsed.studios + ((trackVoices + parsed.voices) - knownKinds).map { it.label }).distinct()
        val languages = (r.languages.mapNotNull(TitleAttributeParser::normalizeAudioLanguage) +
            audioTracks.mapNotNull { it.language } + parsed.audioLanguages).distinct()

        return SourceCandidate(
            providerId = providerId,
            sourceId = hash?.hex ?: fallbackSourceId(r, title),
            title = title,
            trackers = trackersOf(r),
            locator = locator,
            detailsUrl = r.details?.takeIf { it.startsWith("http://") || it.startsWith("https://") },
            sizeBytes = r.size?.takeIf { it > 0 },
            seeders = seeders,
            peers = leechers,
            observedAt = observedAt,
            publishDate = parseDate(r.publishDate),
            resolution = resolution,
            dynamicRange = ranges,
            dynamicRangeSource = rangeSource,
            videoCodec = parsed.codec?.let { Detected(it, AttributeSource.TITLE) },
            voices = voices,
            audioLanguages = languages,
            seasons = info?.seasons.orEmpty().filter { it >= 0 }.toSortedSet(),
            kinds = kindsOf(r),
            releaseYear = info?.relased?.takeIf { it in 1870..2200 },
            audioTracks = audioTracks,
            videoBitrateBps = videoBitrate,
        )
    }

    /** Same hash from several indexers (Jackett does not merge): keep one, union trackers, best seeders. */
    private fun mergeDuplicates(a: SourceCandidate, b: SourceCandidate): SourceCandidate {
        val primary = if ((b.seeders ?: -1) > (a.seeders ?: -1)) b else a
        return primary.copy(
            trackers = (a.trackers + b.trackers).distinct(),
            voices = (primary.voices + a.voices + b.voices).distinct(),
            audioLanguages = (primary.audioLanguages + a.audioLanguages + b.audioLanguages).distinct(),
            audioTracks = (primary.audioTracks + a.audioTracks + b.audioTracks).distinct(),
            videoBitrateBps = listOfNotNull(primary.videoBitrateBps, a.videoBitrateBps, b.videoBitrateBps)
                .firstOrNull { it.source == AttributeSource.PROVIDER } ?: primary.videoBitrateBps ?: a.videoBitrateBps ?: b.videoBitrateBps,
        )
    }

    private fun JsonObject.field(key: String): String? = (get(key) as? JsonPrimitive)?.contentOrNull

    /**
     * Reads video stream bitrate from ffprobe: top-level `bit_rate` first, then Matroska `tags.BPS`
     * or language-suffixed `tags.BPS-*` (e.g. `BPS-eng`), which ffprobe populates on 50-70% of MKVs
     * where `bit_rate` is absent (`docs/research/autopick-balance-2026-12.md` §1.1, §9.2).
     */
    private fun JsonObject.videoBitrateBps(): Long? {
        field("bit_rate")?.toLongOrNull()?.takeIf { it > 0 }?.let { return it }
        val tags = get("tags") as? JsonObject ?: return null
        tags.entries.firstOrNull { (k, _) -> k.equals("BPS", ignoreCase = true) }
            ?.let { (_, v) -> (v as? JsonPrimitive)?.contentOrNull?.toLongOrNull()?.takeIf { it > 0 } }
            ?.let { return it }
        return tags.entries.firstNotNullOfOrNull { (k, v) ->
            if (!k.startsWith("BPS-", ignoreCase = true)) null
            else (v as? JsonPrimitive)?.contentOrNull?.toLongOrNull()?.takeIf { it > 0 }
        }
    }

    private fun fallbackSourceId(r: JackettResult, title: String): String =
        "nohash:" + (r.details ?: "$title|${r.size ?: 0}")

    private fun trackersOf(r: JackettResult): List<String> {
        val raw = r.trackerId?.takeIf { it.isNotBlank() } ?: r.tracker.orEmpty()
        return raw.split(',').map(String::trim).filter(String::isNotEmpty).distinct()
    }

    private fun kindsOf(r: JackettResult): Set<ReleaseKind> {
        val fromInfo = r.info?.types.orEmpty().mapNotNullTo(LinkedHashSet()) { JACRED_TYPES[it.lowercase()] }
        if (fromInfo.isNotEmpty()) return fromInfo
        // Newznab categories: 2000-2999 movies, 5070 anime, other 5000-5999 TV.
        return r.category.mapNotNullTo(LinkedHashSet()) { cat ->
            when (cat) {
                in 2000..2999 -> ReleaseKind.MOVIE
                5070 -> ReleaseKind.ANIME
                in 5000..5999 -> ReleaseKind.SERIES
                else -> null
            }
        }
    }

    private fun parseDate(raw: String?): LocalDate? {
        if (raw.isNullOrBlank()) return null
        val date = try {
            OffsetDateTime.parse(raw).toLocalDate()
        } catch (_: DateTimeParseException) {
            try {
                LocalDateTime.parse(raw).toLocalDate()
            } catch (_: DateTimeParseException) {
                try { LocalDate.parse(raw) } catch (_: DateTimeParseException) { null }
            }
        }
        // Jackett uses 0001-01-01 for "unknown".
        return date?.takeIf { it.year >= 1990 }
    }

    private companion object {
        val genericAudioHandlers = setOf("soundhandler", "audiohandler", "audio handler", "gpac iso audio handler")
        val JACRED_TYPES = mapOf(
            "movie" to ReleaseKind.MOVIE,
            "serial" to ReleaseKind.SERIES,
            "anime" to ReleaseKind.ANIME,
            "documovie" to ReleaseKind.DOCUMENTARY_MOVIE,
            "docuserial" to ReleaseKind.DOCUMENTARY_SERIES,
            "multfilm" to ReleaseKind.ANIMATED_MOVIE,
            "multserial" to ReleaseKind.ANIMATED_SERIES,
            "tvshow" to ReleaseKind.TV_SHOW,
        )
    }
}
